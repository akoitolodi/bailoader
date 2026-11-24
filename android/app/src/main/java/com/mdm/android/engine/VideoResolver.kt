package com.mdm.android.engine

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI

/**
 * Resolves any URL (sniffed HLS stream, direct video/file link, or YouTube/TikTok/Instagram
 * web page) into a clean list of selectable resolutions and audio tracks.
 */
object VideoResolver {
    private const val TAG = "VideoResolver"

    private val KNOWN_VIDEO_PAGE_HOSTS = listOf(
        "youtube.com", "youtu.be", "music.youtube.com",
        "tiktok.com", "vm.tiktok.com", "vt.tiktok.com",
        "instagram.com", "facebook.com", "fb.watch",
        "x.com", "twitter.com", "vimeo.com", "dailymotion.com",
        "twitch.tv", "clips.twitch.tv", "reddit.com", "v.redd.it",
        "bilibili.com", "soundcloud.com", "streamable.com", "rumble.com"
    )

    fun isKnownVideoPage(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return KNOWN_VIDEO_PAGE_HOSTS.any { host == it || host.endsWith(".$it") }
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

    /**
     * Resolves a sniffed media item from the built-in browser.
     * Uses fast pure-Rust parsing for HLS/direct streams (milliseconds!) and embedded
     * yt-dlp for video pages or DASH streams.
     */
    suspend fun resolveSniffed(
        context: Context,
        sniffed: SniffedMedia,
        forceYtdlp: Boolean = false
    ): Result<ResolvedMedia> = withContext(Dispatchers.IO) {
        if (forceYtdlp || sniffed.kind == SniffedKind.VIDEO_PAGE || sniffed.kind == SniffedKind.DASH) {
            val targetUrl = if (sniffed.kind == SniffedKind.VIDEO_PAGE) sniffed.pageUrl else sniffed.url
            return@withContext resolveWithYtdlp(targetUrl, sniffed.headers, sniffed.pageTitle)
        }

        if (sniffed.kind == SniffedKind.HLS || isHlsUrl(sniffed.url, sniffed.mimeType)) {
            val rustHls = resolveHlsFast(sniffed.url, sniffed.headers, sniffed.pageTitle, sniffed.pageUrl)
            if (rustHls.isSuccess) return@withContext rustHls
            // Fall back to yt-dlp if HLS uses unusual features
            return@withContext resolveWithYtdlp(sniffed.url, sniffed.headers, sniffed.pageTitle)
        }

        // Direct video/audio/any file (ZIP, APK, PDF, ISO, etc.) captured from WebView
        resolveDirectFile(
            sniffed.url,
            sniffed.headers,
            sniffed.pageTitle,
            sniffed.pageUrl,
            isArbitraryFile = sniffed.kind == SniffedKind.DIRECT_FILE
        )
    }

    /**
     * Resolves any arbitrary URL (pasted into Add URL or received via Android Share Sheet).
     */
    suspend fun resolveAnyUrl(
        context: Context,
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        hintTitle: String? = null
    ): Result<ResolvedMedia> = withContext(Dispatchers.IO) {
        val url = extractFirstUrl(rawUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("No valid HTTP/HTTPS URL found"))

        if (isHlsUrl(url)) {
            val fast = resolveHlsFast(url, headers, hintTitle, null)
            if (fast.isSuccess) return@withContext fast
        }

        if (isKnownVideoPage(url) || isDashUrl(url)) {
            return@withContext resolveWithYtdlp(url, headers, hintTitle)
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
                return@withContext Result.success(
                    ResolvedMedia(
                        title = fileName,
                        sourceUrl = probe.finalUrl ?: url,
                        sourceKindLabel = "Direct File (Bailoader Rust Engine)",
                        choices = listOf(choice),
                        canDeepLookupWithYtdlp = false
                    )
                )
            }
        }

        // Web page: ask embedded yt-dlp to extract video resolutions
        val ytdlp = resolveWithYtdlp(url, headers, hintTitle)
        if (ytdlp.isSuccess) return@withContext ytdlp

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
                    if (isHlsUrl(videoUrl)) {
                        return@withContext resolveHlsFast(videoUrl, headers, title, url)
                    }
                    return@withContext resolveDirectFile(videoUrl, headers, title, url, isArbitraryFile = false)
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

    private fun resolveDirectFile(
        url: String,
        headers: Map<String, String>,
        hintTitle: String?,
        pageUrl: String?,
        isArbitraryFile: Boolean = false
    ): Result<ResolvedMedia> {
        var fileName = hintTitle?.takeIf { it.isNotBlank() } ?: if (isArbitraryFile) "download.bin" else "video.mp4"
        var size: Long? = null
        var finalUrl = url
        if (NativeEngine.isLoaded) {
            val probe = EngineJson.parseProbe(NativeEngine.probeUrl(url, EngineJson.headersToJson(headers)))
            if (probe.ok) {
                finalUrl = probe.finalUrl ?: url
                size = probe.size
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
        hintTitle: String? = null
    ): Result<ResolvedMedia> = withContext(Dispatchers.IO) {
        if (!com.mdm.android.MdmApplication.awaitYtdlpReady()) {
            return@withContext Result.failure(
                IllegalStateException("Video extractor is still initializing. Please try again in a moment.")
            )
        }
        try {
            val request = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("--no-warnings")
                headers["Referer"]?.let { addOption("--referer", it) }
                headers["User-Agent"]?.let { addOption("--user-agent", it) }
                headers["Cookie"]?.let { addOption("--add-header", "Cookie:$it") }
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
            Result.failure(e)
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

            // Can we download a progressive single HTTP stream directly with Rust mdm-engine?
            val directUrl = best.url
            val isDirectHttp = !directUrl.isNullOrBlank() &&
                (directUrl.startsWith("http://", true) || directUrl.startsWith("https://", true)) &&
                best.manifestUrl.isNullOrBlank() &&
                !isHlsUrl(directUrl) &&
                !isDashUrl(directUrl)
            val canUseRustDirect = hasAudio && isDirectHttp &&
                !isKnownVideoPage(pageUrl) // Non-YouTube progressive direct files fly on Rust engine!

            val mergedHeaders = buildMap {
                putAll(headers)
                best.httpHeaders?.forEach { (k, v) -> put(k, v) }
            }

            result += QualityChoice(
                id = "yt-${best.formatId ?: height}",
                label = labelParts.joinToString(" · "),
                badge = if (canUseRustDirect) "MDM Multi-Conn" else if (hasAudio) "Direct" else "Video+Audio",
                ext = "mp4",
                height = height,
                fps = fps,
                codec = codec,
                estimatedBytes = totalBytes,
                approxSize = approx,
                isAudioOnly = false,
                downloadKind = if (canUseRustDirect) DownloadKind.DIRECT else DownloadKind.YTDLP_DIRECT,
                streamUrl = if (canUseRustDirect) best.url!! else pageUrl,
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
