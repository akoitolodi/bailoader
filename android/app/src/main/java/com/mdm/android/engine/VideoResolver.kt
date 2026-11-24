package com.mdm.android.engine

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves any URL (sniffed HLS stream, direct video/file link, or YouTube/TikTok/Instagram
 * web page) into a clean list of selectable resolutions and audio tracks.
 *
 * Includes a 10-minute result cache + in-flight deduplication + speculative background prefetch
 * so opening the Download panel on detected browser videos is instant (0ms).
 */
object VideoResolver {
    private const val TAG = "VideoResolver"
    private const val CACHE_TTL_MS = 10L * 60L * 1000L
    private const val MAX_CACHE_ENTRIES = 32

    private data class CachedEntry(val media: ResolvedMedia, val savedAtMs: Long)

    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = ConcurrentHashMap<String, CachedEntry>()
    private val inFlight = ConcurrentHashMap<String, Deferred<Result<ResolvedMedia>>>()

    private val KNOWN_VIDEO_PAGE_HOSTS = listOf(
        "youtube.com", "youtu.be", "music.youtube.com",
        "tiktok.com", "vm.tiktok.com", "vt.tiktok.com",
        "instagram.com", "facebook.com", "fb.watch",
        "x.com", "twitter.com", "vimeo.com", "dailymotion.com",
        "twitch.tv", "clips.twitch.tv", "reddit.com", "v.redd.it",
        "bilibili.com", "soundcloud.com", "streamable.com", "rumble.com"
    )

    private val DIRECT_FILE_EXTS = setOf(
        "zip", "rar", "7z", "tar", "gz", "tgz", "xz", "bz2",
        "apk", "apks", "xapk", "pdf", "epub", "iso", "img",
        "exe", "msi", "dmg", "deb", "rpm", "bin",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "mp4", "mkv", "webm", "mov", "m4v", "avi",
        "mp3", "m4a", "opus", "flac", "wav", "ogg"
    )

    private fun isYoutubeHost(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
    }

    fun isKnownVideoPage(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return KNOWN_VIDEO_PAGE_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    fun isDirectFileUrl(url: String): Boolean {
        val path = runCatching { URI(url).path?.lowercase() }.getOrNull() ?: return false
        val ext = path.substringAfterLast('/', "").substringAfterLast('.', "")
        return ext.isNotEmpty() && ext in DIRECT_FILE_EXTS
    }

    fun isHlsUrl(url: String, mimeType: String = ""): Boolean {
        val lower = url.lowercase()
        val mime = mimeType.lowercase()
        return lower.contains(".m3u8") ||
            mime.contains("mpegurl") ||
            mime.contains("vnd.apple.mpegurl")
    }

    fun isDashUrl(url: String, mimeType: String = ""): Boolean {
        val lower = url.lowercase()
        val mime = mimeType.lowercase()
        return lower.contains(".mpd") || mime.contains("dash+xml")
    }

    private fun cacheKey(url: String, forceYtdlp: Boolean): String =
        "${if (forceYtdlp) "yt:" else ""}$url"

    private fun getCached(key: String): ResolvedMedia? {
        val entry = cache[key] ?: return null
        if (System.currentTimeMillis() - entry.savedAtMs > CACHE_TTL_MS) {
            cache.remove(key)
            return null
        }
        return entry.media
    }

    private fun putCached(key: String, media: ResolvedMedia) {
        if (cache.size >= MAX_CACHE_ENTRIES) {
            val oldest = cache.entries.minByOrNull { it.value.savedAtMs }?.key
            if (oldest != null) cache.remove(oldest)
        }
        cache[key] = CachedEntry(media, System.currentTimeMillis())
    }

    /**
     * Silently warms the resolution cache in the background while the user is browsing/watching,
     * so tapping the green "Download Video" button opens the quality sheet in 0ms!
     */
    fun prefetchSniffed(context: Context, sniffed: SniffedMedia) {
        if (sniffed.kind == SniffedKind.DIRECT_FILE) return
        val targetUrl = if (sniffed.kind == SniffedKind.VIDEO_PAGE) sniffed.pageUrl else sniffed.url
        val key = cacheKey(targetUrl, forceYtdlp = false)
        if (getCached(key) != null || inFlight.containsKey(key)) return
        val appCtx = context.applicationContext
        lateinit var deferred: Deferred<Result<ResolvedMedia>>
        deferred = prefetchScope.async {
            try {
                val res = resolveSniffedUncached(appCtx, sniffed, forceYtdlp = false)
                res.onSuccess { putCached(key, it) }
                res
            } finally {
                inFlight.remove(key, deferred)
            }
        }
        if (inFlight.putIfAbsent(key, deferred) != null) {
            deferred.cancel()
        }
    }

    /**
     * Resolves a sniffed media item from the built-in browser.
     * Returns immediately from cache/in-flight prefetch when available, otherwise uses fast
     * pure-Rust parsing for HLS/direct streams or embedded yt-dlp for video pages.
     */
    suspend fun resolveSniffed(
        context: Context,
        sniffed: SniffedMedia,
        forceYtdlp: Boolean = false,
        bypassCache: Boolean = false
    ): Result<ResolvedMedia> = withContext(Dispatchers.IO) {
        val targetUrl = if (sniffed.kind == SniffedKind.VIDEO_PAGE) sniffed.pageUrl else sniffed.url
        val key = cacheKey(targetUrl, forceYtdlp)

        if (bypassCache) {
            cache.remove(key)
            inFlight.remove(key)?.cancel()
        } else {
            getCached(key)?.let { return@withContext Result.success(it) }
            inFlight[key]?.let { existing ->
                val awaited = runCatching { existing.await() }.getOrNull()
                if (awaited != null && awaited.isSuccess) return@withContext awaited
            }
        }

        val appCtx = context.applicationContext
        lateinit var deferred: Deferred<Result<ResolvedMedia>>
        deferred = prefetchScope.async {
            try {
                val res = resolveSniffedUncached(appCtx, sniffed, forceYtdlp)
                res.onSuccess { putCached(key, it) }
                res
            } finally {
                inFlight.remove(key, deferred)
            }
        }
        val active = if (bypassCache) {
            inFlight[key] = deferred
            deferred
        } else {
            inFlight.putIfAbsent(key, deferred) ?: deferred
        }
        if (active !== deferred) deferred.cancel()
        active.await()
    }

    private suspend fun resolveSniffedUncached(
        context: Context,
        sniffed: SniffedMedia,
        forceYtdlp: Boolean
    ): Result<ResolvedMedia> {
        if (forceYtdlp || sniffed.kind == SniffedKind.VIDEO_PAGE || sniffed.kind == SniffedKind.DASH) {
            val targetUrl = if (sniffed.kind == SniffedKind.VIDEO_PAGE) sniffed.pageUrl else sniffed.url
            return resolveWithYtdlp(targetUrl, sniffed.headers, sniffed.pageTitle, context)
        }

        if (sniffed.kind == SniffedKind.HLS || isHlsUrl(sniffed.url, sniffed.mimeType)) {
            val rustHls = resolveHlsFast(sniffed.url, sniffed.headers, sniffed.pageTitle, sniffed.pageUrl)
            if (rustHls.isSuccess) return rustHls
            // Fall back to yt-dlp if HLS uses unusual features
            return resolveWithYtdlp(sniffed.url, sniffed.headers, sniffed.pageTitle, context)
        }

        // Direct video/audio/any file (ZIP, APK, PDF, ISO, etc.) captured from WebView
        return resolveDirectFile(
            url = sniffed.url,
            headers = sniffed.headers,
            hintTitle = sniffed.pageTitle,
            pageUrl = sniffed.pageUrl,
            isArbitraryFile = sniffed.kind == SniffedKind.DIRECT_FILE,
            knownSize = sniffed.contentLength
        )
    }

    /**
     * Resolves any arbitrary URL (pasted into Add URL or received via Android Share Sheet).
     */
    suspend fun resolveAnyUrl(
        context: Context,
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        hintTitle: String? = null,
        bypassCache: Boolean = false
    ): Result<ResolvedMedia> = withContext(Dispatchers.IO) {
        val url = extractFirstUrl(rawUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("No valid HTTP/HTTPS URL found"))

        val key = cacheKey(url, forceYtdlp = false)
        if (bypassCache) {
            cache.remove(key)
            inFlight.remove(key)?.cancel()
        } else {
            getCached(key)?.let { return@withContext Result.success(it) }
            inFlight[key]?.let { existing ->
                val awaited = runCatching { existing.await() }.getOrNull()
                if (awaited != null && awaited.isSuccess) return@withContext awaited
            }
        }

        if (isHlsUrl(url)) {
            val fast = resolveHlsFast(url, headers, hintTitle, null)
            if (fast.isSuccess) {
                fast.onSuccess { putCached(key, it) }
                return@withContext fast
            }
        }

        if (!isDirectFileUrl(url) && (isKnownVideoPage(url) || isDashUrl(url))) {
            val yt = resolveWithYtdlp(url, headers, hintTitle, context)
            yt.onSuccess { putCached(key, it) }
            return@withContext yt
        }

        // Probe first using Bailoader's Rust engine to distinguish direct files (ZIP, APK, PDF, MP4, etc.) vs web pages
        if (NativeEngine.isLoaded) {
            val probeJson = NativeEngine.probeUrl(url, EngineJson.headersToJson(headers))
            val probe = EngineJson.parseProbe(probeJson)
            if (probe.ok && !probe.webPage) {
                val fileName = probe.fileName?.ifBlank { null }
                    ?: FormatUtils.sanitizeFileName(hintTitle ?: "download")
                val ext = fileName.substringAfterLast('.', "bin").lowercase()
                val isAudio = ext in setOf("mp3", "m4a", "opus", "flac", "aac", "ogg", "wav")
                val choice = QualityChoice(
                    id = "direct-0",
                    label = "Original File (${ext.uppercase()})",
                    badge = "Bailoader Multi-Conn",
                    ext = ext,
                    estimatedBytes = probe.size,
                    approxSize = false,
                    isAudioOnly = isAudio,
                    downloadKind = DownloadKind.DIRECT,
                    streamUrl = probe.finalUrl ?: url,
                    headers = headers
                )
                val resolved = ResolvedMedia(
                    title = fileName,
                    sourceUrl = probe.finalUrl ?: url,
                    sourceKindLabel = "Direct File (Bailoader Rust Engine)",
                    choices = listOf(choice),
                    canDeepLookupWithYtdlp = false
                )
                putCached(key, resolved)
                return@withContext Result.success(resolved)
            }
        }

        // Web page: ask embedded yt-dlp to extract video resolutions
        val ytdlp = resolveWithYtdlp(url, headers, hintTitle, context)
        if (ytdlp.isSuccess) {
            ytdlp.onSuccess { putCached(key, it) }
            return@withContext ytdlp
        }

        // Last fallback: ask Rust `page_videos` (og:video / JSON-LD)
        if (NativeEngine.isLoaded) {
            val pvJson = NativeEngine.extractPageVideos(url, EngineJson.headersToJson(headers))
            val pvObj = runCatching { JSONObject(pvJson) }.getOrNull()
            val arr = pvObj?.optJSONArray("videos")
            if (arr != null && arr.length() > 0) {
                val first = arr.getJSONObject(0)
                val videoUrl = first.optString("url")
                val title = first.optString("title").ifBlank { hintTitle ?: "video" }
                if (videoUrl.isNotBlank()) {
                    val fallback = if (isHlsUrl(videoUrl)) {
                        resolveHlsFast(videoUrl, headers, title, url)
                    } else {
                        resolveDirectFile(videoUrl, headers, title, url, isArbitraryFile = false)
                    }
                    fallback.onSuccess { putCached(key, it) }
                    return@withContext fallback
                }
            }
        }

        ytdlp
    }

    private fun resolveHlsFast(
        url: String,
        headers: Map<String, String>,
        hintTitle: String?,
        pageUrl: String?
    ): Result<ResolvedMedia> {
        if (!NativeEngine.isLoaded) {
            return Result.failure(IllegalStateException("Rust engine library not loaded"))
        }
        val raw = NativeEngine.parseHlsMaster(url, EngineJson.headersToJson(headers))
        return try {
            val obj = JSONObject(raw)
            if (!obj.optBoolean("ok", false)) {
                return Result.failure(
                    IllegalStateException(obj.optString("error", "Failed to parse HLS playlist"))
                )
            }
            val parsedTitle = obj.optString("title", "video")
            val title = hintTitle?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: parsedTitle
            val duration = if (obj.isNull("durationSecs")) null else obj.optDouble("durationSecs")
            val isLive = obj.optBoolean("isLive", false)
            val isDrm = obj.optBoolean("isDrm", false)
            val arr = obj.optJSONArray("variants")
            val choices = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val v = arr.getJSONObject(i)
                        val isAudio = v.optBoolean("isAudioOnly", false)
                        val height = if (v.isNull("height")) null else v.optInt("height")
                        val fps = if (v.isNull("fps")) null else v.optDouble("fps").toInt()
                        val estBytes = if (v.isNull("estimatedBytes")) null else v.optLong("estimatedBytes")
                        val audioUrl = if (v.isNull("audioUrl")) null else v.optString("audioUrl").ifBlank { null }
                        add(
                            QualityChoice(
                                id = v.optString("id", "hls-$i"),
                                label = v.optString("label", "HLS Stream"),
                                badge = if (isAudio) "AUDIO" else "HLS · Rust",
                                ext = if (isAudio) "m4a" else "mp4",
                                height = height,
                                fps = fps,
                                codec = if (v.isNull("codecs")) null else friendlyCodec(v.optString("codecs")),
                                estimatedBytes = estBytes,
                                approxSize = true,
                                isAudioOnly = isAudio,
                                downloadKind = DownloadKind.HLS,
                                streamUrl = v.optString("url"),
                                audioStreamUrl = audioUrl,
                                headers = headers
                            )
                        )
                    }
                }
            }
            if (choices.isEmpty()) {
                return Result.failure(IllegalStateException("No playable HLS variants found"))
            }
            Result.success(
                ResolvedMedia(
                    title = title,
                    sourceUrl = url,
                    pageUrl = pageUrl,
                    durationSecs = duration,
                    isLive = isLive,
                    isDrm = isDrm,
                    sourceKindLabel = "HLS Stream (Bailoader Rust Engine)",
                    choices = choices,
                    canDeepLookupWithYtdlp = pageUrl != null
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal fun resolveDirectFile(
        url: String,
        headers: Map<String, String>,
        hintTitle: String?,
        pageUrl: String?,
        isArbitraryFile: Boolean = false,
        knownSize: Long? = null
    ): Result<ResolvedMedia> {
        var fileName = hintTitle?.takeIf { it.isNotBlank() } ?: if (isArbitraryFile) "download.bin" else "video.mp4"
        var size: Long? = knownSize?.takeIf { it > 0L }
        var finalUrl = url
        // Fast-path: if WebView.setDownloadListener already gave us filename + Content-Length,
        // skip the redundant HTTP HEAD probe so the Download panel opens in 0ms!
        val needsProbe = size == null || hintTitle.isNullOrBlank()
        if (needsProbe && NativeEngine.isLoaded) {
            val probe = EngineJson.parseProbe(NativeEngine.probeUrl(url, EngineJson.headersToJson(headers)))
            if (probe.ok) {
                finalUrl = probe.finalUrl ?: url
                if (probe.size != null && probe.size > 0L) size = probe.size
                if (!probe.fileName.isNullOrBlank() && probe.fileName != "videoplayback") {
                    fileName = probe.fileName
                }
            }
        }
        val ext = fileName.substringAfterLast('.', "")
            .ifBlank { finalUrl.substringBefore('?').substringAfterLast('.', if (isArbitraryFile) "bin" else "mp4") }
            .lowercase()
            .takeIf { it.length in 1..6 && it.all(Char::isLetterOrDigit) }
            ?: if (isArbitraryFile) "bin" else "mp4"
        val isAudio = ext in setOf("mp3", "m4a", "opus", "aac", "ogg", "flac", "wav")
        val isVideo = ext in setOf("mp4", "mkv", "webm", "m4v", "mov", "avi", "ts")
        val label = when {
            isAudio -> "Original Audio (${ext.uppercase()})"
            isVideo -> "Original Video (${ext.uppercase()})"
            else -> "Direct File (${ext.uppercase()})"
        }
        val choice = QualityChoice(
            id = "direct-media",
            label = label,
            badge = "Bailoader Multi-Conn",
            ext = ext,
            estimatedBytes = size,
            approxSize = false,
            isAudioOnly = isAudio,
            downloadKind = DownloadKind.DIRECT,
            streamUrl = finalUrl,
            headers = headers
        )
        return Result.success(
            ResolvedMedia(
                title = fileName,
                sourceUrl = finalUrl,
                pageUrl = pageUrl,
                sourceKindLabel = if (isArbitraryFile) "Direct File (Bailoader Multi-Conn)" else "Direct Stream (Bailoader Multi-Conn)",
                choices = listOf(choice),
                canDeepLookupWithYtdlp = !isArbitraryFile && pageUrl != null
            )
        )
    }

    suspend fun resolveWithYtdlp(
        url: String,
        headers: Map<String, String> = emptyMap(),
        hintTitle: String? = null,
        context: Context? = null
    ): Result<ResolvedMedia> = withContext(Dispatchers.IO) {
        if (!com.mdm.android.MdmApplication.awaitYtdlpReady()) {
            return@withContext Result.failure(
                IllegalStateException("Video extractor is still initializing. Please try again in a moment.")
            )
        }
        var cookieFile: File? = null
        try {
            val cacheDir = context?.cacheDir ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
            cookieFile = writeTempCookieFile(cacheDir, url, headers["Cookie"])

            val request = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--socket-timeout", "10")
                addOption("--extractor-retries", "1")
                headers["Referer"]?.let { addOption("--referer", it) }
                headers["User-Agent"]?.let { addOption("--user-agent", it) }
                cookieFile?.let { addOption("--cookies", it.absolutePath) }
            }
            val info = YoutubeDL.getInstance().getInfo(request)
            val title = info.title?.takeIf { it.isNotBlank() } ?: hintTitle ?: "video"
            val duration = info.duration.takeIf { it > 0 }?.toDouble()
            val rawFormats = info.formats.orEmpty()

            val choices = buildQualityChoicesFromYtdlp(url, rawFormats, duration, headers)
            if (choices.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("No downloadable formats found on this page"))
            }

            Result.success(
                ResolvedMedia(
                    title = title,
                    sourceUrl = url,
                    pageUrl = url,
                    thumbnailUrl = info.thumbnail,
                    durationSecs = duration,
                    sourceKindLabel = "Video Extractor (yt-dlp + FFmpeg)",
                    choices = choices,
                    canDeepLookupWithYtdlp = false
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "yt-dlp resolution failed for $url", e)
            Result.failure(IllegalStateException(formatUserError(e.message)))
        } finally {
            cookieFile?.delete()
        }
    }

    internal fun buildQualityChoicesFromYtdlp(
        pageUrl: String,
        formats: List<VideoFormat>,
        durationSecs: Double?,
        headers: Map<String, String>
    ): List<QualityChoice> {
        val result = mutableListOf<QualityChoice>()

        fun estimateBytes(f: VideoFormat): Pair<Long?, Boolean> {
            if (f.fileSize > 0L) return f.fileSize to false
            if (f.fileSizeApproximate > 0L) return f.fileSizeApproximate to true
            if (durationSecs != null && durationSecs > 0 && f.tbr > 0) {
                return ((f.tbr * 1000.0 * durationSecs) / 8.0).toLong() to true
            }
            return null to true
        }

        // Best audio track for pairing with video-only 1080p/4K streams
        val audioOnly = formats.filter {
            it.vcodec == "none" && !it.acodec.isNullOrBlank() && it.acodec != "none"
        }.sortedByDescending { it.abr.takeIf { a -> a > 0 } ?: it.tbr }

        val bestAudio = audioOnly.firstOrNull()
        val bestAacAudio = audioOnly.firstOrNull {
            it.acodec?.contains("mp4a", true) == true || it.ext.equals("m4a", true)
        } ?: bestAudio

        val (bestAudioBytes, bestAudioApprox) = bestAudio?.let(::estimateBytes) ?: (null to true)
        val (bestAacBytes, _) = bestAacAudio?.let(::estimateBytes) ?: (null to true)

        // Video formats grouped by height (best codec/bitrate per resolution, MDM style)
        val videoFormats = formats.filter {
            it.height > 0 && (it.vcodec != "none")
        }

        val byHeight = videoFormats
            .groupBy { it.height }
            .toSortedMap(compareByDescending { it })

        var addedCompatible = false
        for ((height, list) in byHeight) {
            // Prefer MP4/H.264/VP9/AV1 with highest bitrate
            val best = list.sortedWith(
                compareByDescending<VideoFormat> { it.fps }
                    .thenByDescending { it.tbr }
                    .thenByDescending { it.fileSize }
            ).firstOrNull() ?: continue

            // Per yt-dlp & MDM desktop (resolve.rs): only explicit "none" means video-only;
            // null/blank acodec on TikTok, X, Instagram, and HLS streams means muxed audio.
            val hasAudio = best.acodec != "none"
            val (vBytes, vApprox) = estimateBytes(best)
            val totalBytes = when {
                hasAudio -> vBytes
                vBytes != null && bestAudioBytes != null -> vBytes + bestAudioBytes
                else -> vBytes
            }
            val approx = vApprox || (!hasAudio && bestAudioApprox)
            val codec = friendlyCodec(best.vcodec)
            val fps = best.fps.takeIf { it > 0 }

            val selector = if (hasAudio) {
                best.formatId ?: "best[height<=$height]"
            } else {
                val fid = best.formatId
                val aid = bestAudio?.formatId
                if (!fid.isNullOrBlank() && !aid.isNullOrBlank()) "$fid+$aid/bestvideo[height<=$height]+bestaudio/best"
                else "bestvideo[height<=$height]+bestaudio/best"
            }

            val labelParts = buildList {
                add("${height}p")
                if (fps != null && fps >= 48) add("${fps}fps")
                if (codec != null) add(codec)
                add("MP4")
            }

            // Route non-YouTube progressive MP4 & HLS streams onto the high-speed multi-connection
            // Rust mdm-engine (with automatic yt-dlp fallback in DownloadRepository if CDN rejects).
            // YouTube stays on yt-dlp (SABR / POToken / split A+V muxing + 10M chunk anti-throttle).
            val directUrl = best.url
            val isHttpUrl = !directUrl.isNullOrBlank() &&
                (directUrl.startsWith("http://", true) || directUrl.startsWith("https://", true))
            val isDirectHttp = isHttpUrl &&
                best.manifestUrl.isNullOrBlank() &&
                !isHlsUrl(directUrl!!) &&
                !isDashUrl(directUrl)
            val isNonYoutube = !isYoutubeHost(pageUrl)
            val canUseRustDirect = hasAudio && isDirectHttp && isNonYoutube
            val canUseRustHls = hasAudio && isHttpUrl && isHlsUrl(directUrl!!) && isNonYoutube

            val mergedHeaders = buildMap {
                putAll(headers)
                best.httpHeaders?.forEach { (k, v) -> put(k, v) }
            }

            val (downloadKind, streamUrl, badge) = when {
                canUseRustDirect -> Triple(DownloadKind.DIRECT, directUrl!!, "Bailoader Multi-Conn")
                canUseRustHls -> Triple(DownloadKind.HLS, directUrl!!, "HLS · Rust")
                else -> Triple(
                    DownloadKind.YTDLP_DIRECT,
                    pageUrl,
                    if (hasAudio) "Direct" else "Video+Audio"
                )
            }

            result += QualityChoice(
                id = "yt-${best.formatId ?: height}",
                label = labelParts.joinToString(" · "),
                badge = badge,
                ext = "mp4",
                height = height,
                fps = fps,
                codec = codec,
                estimatedBytes = totalBytes,
                approxSize = approx,
                isAudioOnly = false,
                downloadKind = downloadKind,
                streamUrl = streamUrl,
                ytdlpFormatSelector = selector,
                headers = mergedHeaders
            )

            // Also offer MDM's "Most Compatible (H.264 + AAC)" at 1080p if top pick was AV1/VP9
            if (!addedCompatible && height <= 1080 && codec != "H.264") {
                val h264 = list.firstOrNull { friendlyCodec(it.vcodec) == "H.264" }
                if (h264 != null) {
                    val (hb, ha) = estimateBytes(h264)
                    val hHasAudio = h264.acodec != "none"
                    val hTotal = if (hHasAudio) hb else if (hb != null && bestAacBytes != null) hb + bestAacBytes else hb
                    val hSel = if (hHasAudio) {
                        h264.formatId ?: "best[height<=$height][vcodec^=avc1]"
                    } else {
                        val fid = h264.formatId
                        val aid = bestAacAudio?.formatId
                        if (!fid.isNullOrBlank() && !aid.isNullOrBlank()) "$fid+$aid"
                        else "bestvideo[height<=$height][vcodec^=avc1]+bestaudio[acodec^=mp4a]/best"
                    }
                    result += QualityChoice(
                        id = "yt-compat-$height",
                        label = "Most Compatible · ${height}p · H.264 + AAC",
                        badge = "Best Compat",
                        ext = "mp4",
                        height = height,
                        fps = h264.fps.takeIf { it > 0 },
                        codec = "H.264",
                        estimatedBytes = hTotal,
                        approxSize = ha,
                        isAudioOnly = false,
                        downloadKind = DownloadKind.YTDLP_DIRECT,
                        streamUrl = pageUrl,
                        ytdlpFormatSelector = hSel,
                        headers = headers
                    )
                    addedCompatible = true
                }
            }
        }

        // Fallback if site only exposes unlabeled streams
        if (result.isEmpty()) {
            result += QualityChoice(
                id = "yt-best",
                label = "Best Available Quality",
                badge = "Auto",
                ext = "mp4",
                downloadKind = DownloadKind.YTDLP_DIRECT,
                streamUrl = pageUrl,
                ytdlpFormatSelector = "bestvideo+bestaudio/best",
                headers = headers
            )
        }

        // Audio-only options (matching MDM desktop)
        if (bestAudio != null) {
            val kbps = (bestAudio.abr.takeIf { it > 0 } ?: bestAudio.tbr).toInt()
            val ext = if (bestAudio.ext.equals("webm", true)) "opus" else (bestAudio.ext ?: "m4a")
            result += QualityChoice(
                id = "yt-audio-orig",
                label = if (kbps > 0) "Audio Only · Original (${kbps} kbps)" else "Audio Only · Original",
                badge = ext.uppercase(),
                ext = ext,
                estimatedBytes = bestAudioBytes,
                approxSize = bestAudioApprox,
                isAudioOnly = true,
                downloadKind = DownloadKind.YTDLP_DIRECT,
                streamUrl = pageUrl,
                ytdlpFormatSelector = bestAudio.formatId ?: "bestaudio/best",
                headers = headers
            )
        }

        result += QualityChoice(
            id = "yt-audio-mp3",
            label = "Audio Only · MP3 (320 kbps)",
            badge = "MP3",
            ext = "mp3",
            estimatedBytes = durationSecs?.let { (320_000.0 * it / 8.0).toLong() },
            approxSize = true,
            isAudioOnly = true,
            downloadKind = DownloadKind.YTDLP_DIRECT,
            streamUrl = pageUrl,
            ytdlpFormatSelector = "bestaudio/best",
            headers = headers
        )

        return result
    }

    fun extractFirstUrl(text: String): String? {
        val regex = Regex("https?://[^\\s\"'<>]+", RegexOption.IGNORE_CASE)
        return regex.find(text.trim())?.value?.trimEnd('.', ',', ')', ']', ';')
    }

    /**
     * Converts a `Cookie` header string (`name=val; name2=val2`) into a Netscape HTTP Cookie File
     * scoped to the target URL's registrable domain so yt-dlp receives `--cookies <file>` without
     * emitting the "Deprecated Feature: Passing cookies as a header" warning.
     */
    fun buildNetscapeCookieContent(url: String, cookieHeader: String?): String? {
        if (cookieHeader.isNullOrBlank()) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.trim('.') ?: return null
        val isSecure = uri.scheme.equals("https", ignoreCase = true)
        val domain = cookieDomainForHost(host)
        val includeSubdomains = if (domain.startsWith(".")) "TRUE" else "FALSE"
        val secureFlag = if (isSecure) "TRUE" else "FALSE"

        val lines = mutableListOf("# Netscape HTTP Cookie File")
        for (rawPair in cookieHeader.split(';')) {
            val pair = rawPair.trim()
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val name = pair.substring(0, eq).trim().replace(Regex("[\\r\\n\\t]"), "")
            val value = pair.substring(eq + 1).trim().replace(Regex("[\\r\\n\\t]"), "")
            if (name.isEmpty()) continue
            lines += "$domain\t$includeSubdomains\t/\t$secureFlag\t2147483647\t$name\t$value"
        }
        return if (lines.size > 1) lines.joinToString("\n") + "\n" else null
    }

    fun writeTempCookieFile(cacheDir: File, url: String, cookieHeader: String?): File? {
        val content = buildNetscapeCookieContent(url, cookieHeader) ?: return null
        return runCatching {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val f = File.createTempFile("bailoader_cookies_", ".txt", cacheDir)
            f.writeText(content)
            f
        }.getOrNull()
    }

    private fun cookieDomainForHost(host: String): String {
        if (host == "localhost" || host.all { it.isDigit() || it == '.' }) return host
        val parts = host.split('.')
        if (parts.size < 2) return host
        val twoPartTlds = setOf("co", "com", "org", "net", "gov", "edu")
        val keep = if (parts.size >= 3 && parts.last().length == 2 && parts[parts.size - 2] in twoPartTlds) 3 else 2
        return "." + parts.takeLast(keep).joinToString(".")
    }

    /**
     * Strips noisy `Deprecated Feature:` / `WARNING:` stderr lines from yt-dlp and turns common
     * failure reasons into clear, actionable messages for the user.
     */
    fun formatUserError(rawMessage: String?): String {
        if (rawMessage.isNullOrBlank()) return "Could not inspect this link."
        val cleanedLines = rawMessage
            .lineSequence()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    !line.startsWith("Deprecated Feature:", ignoreCase = true) &&
                    !line.startsWith("WARNING:", ignoreCase = true) &&
                    !line.startsWith("Please consider loading cookies", ignoreCase = true) &&
                    !line.startsWith("or browser instead", ignoreCase = true)
            }
            .toList()

        val errorLine = cleanedLines.lastOrNull { it.startsWith("ERROR:", ignoreCase = true) }
            ?: cleanedLines.lastOrNull()
            ?: rawMessage.trim()
        val body = errorLine.removePrefix("ERROR:").removePrefix("error:").trim()
        val lower = body.lowercase()

        return when {
            lower.contains("unsupported url") ->
                "This page is a feed or unsupported link rather than a single video. Tap into an individual video post first, then tap Download."
            lower.contains("sign in") || lower.contains("login required") || lower.contains("private video") || lower.contains("registered users") ->
                "This video is private or requires login. Sign in inside Bailoader Browser, open the video, and try again."
            lower.contains("video unavailable") || lower.contains("has been removed") || lower.contains("not available") ->
                "This video is unavailable or has been removed."
            lower.contains("http error 403") || lower.contains("http error 429") ->
                "The site temporarily rate-limited or blocked extraction (403/429). Try updating yt-dlp in Settings or retrying shortly."
            lower.contains("unable to extract") ->
                "Could not extract video streams from this page. Try tapping 'Update yt-dlp' in Settings."
            body.isNotEmpty() -> body.take(240)
            else -> "Could not inspect this link."
        }
    }

    private fun friendlyCodec(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "none") return null
        val lower = raw.lowercase()
        return when {
            lower.contains("av01") -> "AV1"
            lower.contains("vp09") || lower.contains("vp9") -> "VP9"
            lower.contains("hvc1") || lower.contains("hev1") || lower.contains("hevc") -> "HEVC"
            lower.contains("avc") || lower.contains("h264") -> "H.264"
            else -> null
        }
    }
}
