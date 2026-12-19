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
    // Reject tiny (<512 KB) sniffed direct-video stubs/init-chunks so yt-dlp resolves the real stream
    private const val MIN_DIRECT_VIDEO_BYTES = 512L * 1024L

    private data class CachedEntry(val media: ResolvedMedia, val savedAtMs: Long)

    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = ConcurrentHashMap<String, CachedEntry>()
    private val inFlight = ConcurrentHashMap<String, Deferred<Result<ResolvedMedia>>>()

    private val KNOWN_VIDEO_PAGE_HOSTS = listOf(
        "youtube.com", "youtu.be", "music.youtube.com", "youtube-nocookie.com",
        "tiktok.com", "vm.tiktok.com", "vt.tiktok.com",
        "instagram.com", "facebook.com", "fb.watch",
        "x.com", "twitter.com", "vimeo.com", "dailymotion.com",
        "twitch.tv", "clips.twitch.tv", "reddit.com", "v.redd.it",
        "bilibili.com", "soundcloud.com", "streamable.com", "rumble.com",
        "odysee.com", "vk.com", "vkvideo.ru", "nicovideo.jp", "kick.com", "coub.com",
        "pornhub.com", "xvideos.com", "xnxx.com", "spankbang.com",
        "xhamster.com", "eporner.com", "redgifs.com", "youporn.com", "tube8.com", "tnaflix.com"
    )

    private val DIRECT_FILE_EXTS = setOf(
        "zip", "rar", "7z", "tar", "gz", "tgz", "xz", "bz2", "zst", "cab",
        "apk", "apks", "xapk", "jar", "pdf", "epub", "iso", "img",
        "exe", "msi", "dmg", "deb", "rpm", "bin", "torrent",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "json", "txt",
        "jpg", "jpeg", "png", "webp", "gif", "svg",
        "mp4", "mkv", "webm", "mov", "m4v", "avi",
        "mp3", "m4a", "opus", "flac", "wav", "ogg"
    )

    internal fun isYoutubeHost(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return host == "youtu.be" ||
            host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com" ||
            host.endsWith(".youtube-nocookie.com")
    }

    internal fun headerValue(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.takeIf { it.isNotBlank() }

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
    internal fun detectManifestContent(contentType: String?, headBytes: ByteArray): Pair<Boolean, Boolean> {
        val ct = contentType?.lowercase().orEmpty()
        val prefix = if (headBytes.isNotEmpty()) {
            String(headBytes, 0, headBytes.size.coerceAtMost(512), Charsets.ISO_8859_1)
                .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        } else ""
        val isHls = ct.contains("mpegurl") || prefix.startsWith("#EXTM3U")
        val isDash = ct.contains("dash+xml") || prefix.startsWith("<MPD", ignoreCase = true) ||
            (prefix.startsWith("<?xml", ignoreCase = true) && prefix.contains("<MPD", ignoreCase = true))
        return isHls to isDash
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
        val targetUrl = if (sniffed.kind == SniffedKind.VIDEO_PAGE) sniffed.url else sniffed.url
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
        val targetUrl = sniffed.url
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
        val liveHeaders = com.mdm.android.browser.VideoSniffer.refreshLiveHeaders(sniffed)
        val hasDistinctWatchPage = sniffed.pageUrl.startsWith("http", true) &&
            sniffed.pageUrl != sniffed.url &&
            !com.mdm.android.browser.VideoSniffer.isBareFeedOrSearchPage(sniffed.pageUrl)

        if (forceYtdlp) {
            val primaryTarget = if (hasDistinctWatchPage) sniffed.pageUrl else sniffed.url
            val primary = resolveWithYtdlp(primaryTarget, liveHeaders, sniffed.pageTitle, context, extraCookieUrl = sniffed.url)
            if (primary.isSuccess || primaryTarget == sniffed.url) return primary
            return resolveWithYtdlp(sniffed.url, liveHeaders, sniffed.pageTitle, context, extraCookieUrl = sniffed.pageUrl)
        }

        if (sniffed.kind == SniffedKind.VIDEO_PAGE || sniffed.kind == SniffedKind.DASH) {
            return resolveWithYtdlp(
                url = sniffed.url,
                headers = liveHeaders,
                hintTitle = sniffed.pageTitle,
                context = context,
                extraCookieUrl = sniffed.pageUrl
            )
        }

        if (sniffed.kind == SniffedKind.HLS || isHlsUrl(sniffed.url, sniffed.mimeType)) {
            val rustHls = resolveHlsFast(sniffed.url, liveHeaders, sniffed.pageTitle, sniffed.pageUrl)
            if (rustHls.isSuccess) return rustHls
            // Single-use / Origin-bound / encrypted HLS manifest returned 404/403:
            // ask yt-dlp on the actual watch page first so site extractors mint fresh stream URLs!
            if (hasDistinctWatchPage) {
                val fromPage = resolveWithYtdlp(
                    url = sniffed.pageUrl,
                    headers = liveHeaders,
                    hintTitle = sniffed.pageTitle,
                    context = context,
                    extraCookieUrl = sniffed.url
                )
                if (fromPage.isSuccess) return fromPage
            }
            return resolveWithYtdlp(
                url = sniffed.url,
                headers = liveHeaders,
                hintTitle = sniffed.pageTitle,
                context = context,
                extraCookieUrl = sniffed.pageUrl
            )
        }

        // Direct video/audio/any file (ZIP, APK, PDF, ISO, MP4, etc.) captured from WebView
        val isArbitraryFile = sniffed.kind == SniffedKind.DIRECT_FILE
        val directRes = resolveDirectFile(
            url = sniffed.url,
            headers = liveHeaders,
            hintTitle = sniffed.pageTitle,
            pageUrl = sniffed.pageUrl,
            isArbitraryFile = isArbitraryFile,
            knownSize = sniffed.contentLength,
            verifyStreamReachable = !isArbitraryFile && hasDistinctWatchPage,
            contentDisposition = sniffed.contentDisposition,
            mimeType = sniffed.mimeType,
            suggestedFileName = sniffed.suggestedFileName
        )
        if (directRes.isSuccess) return directRes

        // Direct stream probe failed (e.g., 404 single-use token or HTML error page): extract fresh URLs from watch page!
        if (hasDistinctWatchPage) {
            val fromPage = resolveWithYtdlp(
                url = sniffed.pageUrl,
                headers = liveHeaders,
                hintTitle = sniffed.pageTitle,
                context = context,
                extraCookieUrl = sniffed.url
            )
            if (fromPage.isSuccess) return fromPage
        }
        return resolveDirectFile(
            url = sniffed.url,
            headers = liveHeaders,
            hintTitle = sniffed.pageTitle,
            pageUrl = sniffed.pageUrl,
            isArbitraryFile = isArbitraryFile,
            knownSize = sniffed.contentLength,
            verifyStreamReachable = false,
            contentDisposition = sniffed.contentDisposition,
            mimeType = sniffed.mimeType,
            suggestedFileName = sniffed.suggestedFileName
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
                var finalUrl = probe.finalUrl ?: url
                var size = probe.size?.takeIf { it > 0L }
                // Extensionless HLS/DASH manifests (e.g. /playlist?token=...) probe as small non-HTML files;
                // sniff head bytes before treating them as a KB-sized direct file.
                if (size != null && size < MIN_DIRECT_VIDEO_BYTES) {
                    val quickProbe = FileNameResolver.probeHttpFile(finalUrl, headers)
                    if (quickProbe != null) {
                        val (isHlsBody, isDashBody) = detectManifestContent(quickProbe.contentType, quickProbe.headBytes)
                        if (isHlsBody) {
                            val fast = resolveHlsFast(quickProbe.finalUrl, headers, hintTitle, null)
                            if (fast.isSuccess) {
                                fast.onSuccess { putCached(key, it) }
                                return@withContext fast
                            }
                        } else if (isDashBody) {
                            val yt = resolveWithYtdlp(quickProbe.finalUrl, headers, hintTitle, context)
                            if (yt.isSuccess) {
                                yt.onSuccess { putCached(key, it) }
                                return@withContext yt
                            }
                        }
                    }
                }
                var resolvedName = FileNameResolver.resolveBestFileName(
                    url = finalUrl,
                    contentDisposition = null,
                    mimeType = null,
                    fallbackTitle = probe.fileName?.ifBlank { null } ?: hintTitle
                )
                if (!probe.fileName.isNullOrBlank() &&
                    probe.fileName != "videoplayback" &&
                    !FileNameResolver.needsTypeResolution(probe.fileName)
                ) {
                    val pExt = FileNameResolver.extractValidExtension(probe.fileName)
                    resolvedName = ResolvedFileName(probe.fileName, pExt, isAuthoritative = true)
                } else if (!resolvedName.isAuthoritative || FileNameResolver.needsTypeResolution(resolvedName.fileName)) {
                    val httpProbe = FileNameResolver.probeHttpFile(finalUrl, headers)
                    if (httpProbe != null) {
                        finalUrl = httpProbe.finalUrl
                        if (size == null && httpProbe.contentLength != null && httpProbe.contentLength > 0L) {
                            size = httpProbe.contentLength
                        }
                        val sniffedExt = FileNameResolver.sniffExtensionFromBytes(httpProbe.headBytes)
                        resolvedName = FileNameResolver.resolveBestFileName(
                            url = httpProbe.finalUrl,
                            contentDisposition = httpProbe.contentDisposition,
                            mimeType = httpProbe.contentType,
                            fallbackTitle = probe.fileName?.ifBlank { null } ?: hintTitle,
                            sniffedExt = sniffedExt
                        )
                    }
                }
                val resolved = buildDirectResolvedMedia(
                    finalUrl = finalUrl,
                    headers = headers,
                    fileName = resolvedName.fileName,
                    ext = resolvedName.ext.orEmpty(),
                    fromByteSniff = resolvedName.fromByteSniff,
                    size = size,
                    pageUrl = null,
                    isArbitraryFile = true,
                    sourceKindLabel = "Direct File (Bailoader Rust Engine)",
                    choiceId = "direct-0"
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
        knownSize: Long? = null,
        verifyStreamReachable: Boolean = false,
        contentDisposition: String? = null,
        mimeType: String? = null,
        suggestedFileName: String? = null
    ): Result<ResolvedMedia> {
        val initial = FileNameResolver.resolveBestFileName(
            url = url,
            contentDisposition = contentDisposition,
            mimeType = mimeType,
            fallbackTitle = suggestedFileName ?: hintTitle
        )
        var fileName = if (initial.isAuthoritative || initial.ext != null || isArbitraryFile) {
            initial.fileName
        } else {
            hintTitle?.takeIf { it.isNotBlank() } ?: "video.mp4"
        }
        var resolvedExt = initial.ext ?: if (isArbitraryFile) null else (FileNameResolver.extractValidExtension(fileName) ?: "mp4")
        var isAuthoritative = initial.isAuthoritative
        var fromByteSniff = initial.fromByteSniff
        var size: Long? = knownSize?.takeIf { it > 0L }
        var finalUrl = url

        // Fast-path: if WebView.setDownloadListener already gave an authoritative filename + Content-Length,
        // skip the redundant network probe so the Download panel opens in 0ms!
        val needsProbe = verifyStreamReachable ||
            size == null ||
            !isAuthoritative ||
            FileNameResolver.needsTypeResolution(fileName)
        if (needsProbe && NativeEngine.isLoaded) {
            val probe = EngineJson.parseProbe(NativeEngine.probeUrl(url, EngineJson.headersToJson(headers)))
            if (!probe.ok || probe.webPage) {
                if (verifyStreamReachable) {
                    return Result.failure(
                        IllegalStateException(probe.error ?: "Direct stream probe returned unavailable/HTML")
                    )
                }
            } else {
                finalUrl = probe.finalUrl ?: url
                if (probe.size != null && probe.size > 0L) size = probe.size
                if (!probe.fileName.isNullOrBlank() && probe.fileName != "videoplayback") {
                    val probeExt = FileNameResolver.extractValidExtension(probe.fileName)
                    if ((probeExt != null && !FileNameResolver.isGenericOrPlaceholderExtension(probeExt)) || !isAuthoritative) {
                        fileName = probe.fileName
                        resolvedExt = probeExt
                        isAuthoritative = probeExt != null && !FileNameResolver.isGenericOrPlaceholderExtension(probeExt)
                        fromByteSniff = false
                    }
                }
            }
        }

        // For arbitrary files whose extension is still missing or generic/`.bin` (e.g. `application/octet-stream`),
        // fetch a 4 KB range to inspect final Content-Disposition, Content-Type, and magic bytes.
        if (isArbitraryFile && (!isAuthoritative || FileNameResolver.needsTypeResolution(fileName))) {
            val httpProbe = FileNameResolver.probeHttpFile(finalUrl, headers)
            if (httpProbe != null) {
                finalUrl = httpProbe.finalUrl
                if (size == null && httpProbe.contentLength != null && httpProbe.contentLength > 0L) {
                    size = httpProbe.contentLength
                }
                val sniffedExt = FileNameResolver.sniffExtensionFromBytes(httpProbe.headBytes)
                val resolved = FileNameResolver.resolveBestFileName(
                    url = httpProbe.finalUrl,
                    contentDisposition = httpProbe.contentDisposition ?: contentDisposition,
                    mimeType = httpProbe.contentType ?: mimeType,
                    fallbackTitle = suggestedFileName ?: hintTitle,
                    sniffedExt = sniffedExt
                )
                fileName = resolved.fileName
                resolvedExt = resolved.ext
                fromByteSniff = resolved.fromByteSniff
            }
        }

        // Guard against extensionless HLS/DASH playlists or tiny init/preview chunks masquerading
        // as full direct videos with the real page title (e.g., 4 KB - 300 KB stubs).
        if (!isArbitraryFile && size != null && size < MIN_DIRECT_VIDEO_BYTES) {
            val headProbe = FileNameResolver.probeHttpFile(finalUrl, headers)
            if (headProbe != null) {
                val (isHlsBody, isDashBody) = detectManifestContent(headProbe.contentType, headProbe.headBytes)
                if (isHlsBody) {
                    val hlsRes = resolveHlsFast(headProbe.finalUrl, headers, hintTitle, pageUrl)
                    if (hlsRes.isSuccess) return hlsRes
                }
                if (isDashBody) {
                    return Result.failure(IllegalStateException("Detected DASH manifest; delegating to yt-dlp"))
                }
                if (headProbe.contentLength != null && headProbe.contentLength > size) {
                    size = headProbe.contentLength
                }
            }
            if (verifyStreamReachable && size < MIN_DIRECT_VIDEO_BYTES) {
                return Result.failure(
                    IllegalStateException("Direct video candidate too small ($size bytes); falling back to page extractor")
                )
            }
        }

        val ext = (resolvedExt ?: FileNameResolver.extractValidExtension(fileName) ?: if (isArbitraryFile) "" else "mp4").lowercase()
        return Result.success(
            buildDirectResolvedMedia(
                finalUrl = finalUrl,
                headers = headers,
                fileName = fileName,
                ext = ext,
                fromByteSniff = fromByteSniff,
                size = size,
                pageUrl = pageUrl,
                isArbitraryFile = isArbitraryFile,
                sourceKindLabel = if (isArbitraryFile) "Direct File (Bailoader Multi-Conn)" else "Direct Stream (Bailoader Multi-Conn)",
                choiceId = "direct-media"
            )
        )
    }

    private fun buildDirectResolvedMedia(
        finalUrl: String,
        headers: Map<String, String>,
        fileName: String,
        ext: String,
        fromByteSniff: Boolean,
        size: Long?,
        pageUrl: String?,
        isArbitraryFile: Boolean,
        sourceKindLabel: String,
        choiceId: String
    ): ResolvedMedia {
        val isAudio = ext in setOf("mp3", "m4a", "opus", "aac", "ogg", "flac", "wav")
        val isVideo = ext in setOf("mp4", "mkv", "webm", "m4v", "mov", "avi", "ts")
        val label = when {
            isAudio -> "Original Audio (${ext.uppercase()})"
            isVideo -> "Original Video (${ext.uppercase()})"
            ext.isNotBlank() -> "Direct File (${ext.uppercase()})"
            else -> "Direct File (Auto-Detect)"
        }
        val choice = QualityChoice(
            id = choiceId,
            label = label,
            badge = "Bailoader Multi-Conn",
            ext = ext,
            estimatedBytes = size,
            approxSize = false,
            isAudioOnly = isAudio,
            downloadKind = DownloadKind.DIRECT,
            streamUrl = finalUrl,
            fromByteSniff = fromByteSniff,
            headers = headers
        )
        return ResolvedMedia(
            title = fileName,
            sourceUrl = finalUrl,
            pageUrl = pageUrl,
            sourceKindLabel = sourceKindLabel,
            choices = listOf(choice),
            canDeepLookupWithYtdlp = !isArbitraryFile && pageUrl != null
        )
    }

    suspend fun resolveWithYtdlp(
        url: String,
        headers: Map<String, String> = emptyMap(),
        hintTitle: String? = null,
        context: Context? = null,
        extraCookieUrl: String? = null
    ): Result<ResolvedMedia> = withContext(Dispatchers.IO) {
        if (!com.mdm.android.MdmApplication.awaitYtdlpReady()) {
            return@withContext Result.failure(
                IllegalStateException("Video extractor is still initializing. Please try again in a moment.")
            )
        }
        var cookieFile: File? = null
        try {
            val cacheDir = context?.cacheDir ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
            val cookieHeader = headerValue(headers, "Cookie")
            cookieFile = writeTempCookieFile(cacheDir, url, cookieHeader, extraCookieUrl)

            val referer = headerValue(headers, "Referer")
            val origin = headerValue(headers, "Origin")
            val cleanUa = headerValue(headers, "User-Agent")
                ?.let { com.mdm.android.browser.VideoSniffer.cleanUserAgent(it) }
                ?.takeIf { it.isNotBlank() && !isYoutubeHost(url) }

            fun buildLookupRequest(includeCookiesAndUa: Boolean): YoutubeDLRequest =
                YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("--no-warnings")
                    addOption("--socket-timeout", "10")
                    addOption("--extractor-retries", "1")
                    referer?.let { addOption("--referer", it) }
                    origin?.let { addOption("--add-header", "Origin:$it") }
                    if (includeCookiesAndUa) {
                        cleanUa?.let { addOption("--user-agent", it) }
                        cookieFile?.let { addOption("--cookies", it.absolutePath) }
                    }
                }

            var usedWithoutCookies = false
            val info = try {
                YoutubeDL.getInstance().getInfo(buildLookupRequest(includeCookiesAndUa = true))
            } catch (firstErr: Exception) {
                // Upstream MDM #352 / #686 parity: on Android (without a Deno JS runtime), browser
                // cookies or custom mobile User-Agents can cause YouTube & certain extractors to drop
                // formats ("Requested format is not available") or return 403/bot-check. Retry once
                // cleanly without cookies/custom UA before giving up!
                if (cookieFile != null || cleanUa != null) {
                    Log.w(TAG, "yt-dlp lookup with cookies/UA failed for $url (${firstErr.message}); retrying cleanly")
                    try {
                        usedWithoutCookies = true
                        YoutubeDL.getInstance().getInfo(buildLookupRequest(includeCookiesAndUa = false))
                    } catch (_: Exception) {
                        throw firstErr
                    }
                } else {
                    throw firstErr
                }
            }

            val title = info.title?.takeIf { it.isNotBlank() }
                ?: com.mdm.android.browser.VideoSniffer.cleanDetectedTitle(hintTitle, "video")
            val duration = info.duration.takeIf { it > 0 }?.toDouble()
            val rawFormats = info.formats.orEmpty()

            val effectiveHeaders = if (usedWithoutCookies) {
                headers.filterKeys { !it.equals("Cookie", ignoreCase = true) && !it.equals("User-Agent", ignoreCase = true) }
            } else {
                headers
            }

            val choices = buildQualityChoicesFromYtdlp(
                pageUrl = url,
                formats = rawFormats,
                durationSecs = duration,
                headers = effectiveHeaders,
                withoutCookies = usedWithoutCookies
            )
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
        headers: Map<String, String>,
        withoutCookies: Boolean = false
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
            // Prefer highest fps first (preserving 1080p60 choices), then Android-compatible H.264 (avc1) at <=1080p
            val best = list.sortedWith(
                compareByDescending<VideoFormat> { it.fps }
                    .thenByDescending {
                        if (height <= 1080 && friendlyCodec(it.vcodec) == "H.264") 1 else 0
                    }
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

            // Always attach height/best fallbacks after exact formatId so dynamic HLS bitrate IDs
            // (e.g. `hls-2843` -> `hls-2819` on next request) NEVER fail with "Requested format is not available"!
            val selector = if (hasAudio) {
                val fid = best.formatId
                if (!fid.isNullOrBlank()) "$fid/best[height<=$height]/bestvideo[height<=$height]+bestaudio/best"
                else "best[height<=$height]/bestvideo[height<=$height]+bestaudio/best"
            } else {
                val fid = best.formatId
                val aid = bestAudio?.formatId
                if (!fid.isNullOrBlank() && !aid.isNullOrBlank()) {
                    "$fid+$aid/bestvideo[height<=$height]+bestaudio/best[height<=$height]/best"
                } else {
                    "bestvideo[height<=$height]+bestaudio/best[height<=$height]/best"
                }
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

            val mergedHeaders = LinkedHashMap<String, String>(headers).apply {
                best.httpHeaders?.forEach { (k, v) ->
                    val cleanedVal = if (k.equals("User-Agent", ignoreCase = true)) {
                        com.mdm.android.browser.VideoSniffer.cleanUserAgent(v)
                    } else {
                        v
                    }
                    val existingKey = keys.firstOrNull { it.equals(k, ignoreCase = true) } ?: k
                    put(existingKey, cleanedVal)
                }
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
                withoutCookies = withoutCookies,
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
                        val fid = h264.formatId
                        if (!fid.isNullOrBlank()) "$fid/best[height<=$height][vcodec^=avc1]/best[height<=$height]/best"
                        else "best[height<=$height][vcodec^=avc1]/best[height<=$height]/best"
                    } else {
                        val fid = h264.formatId
                        val aid = bestAacAudio?.formatId
                        if (!fid.isNullOrBlank() && !aid.isNullOrBlank()) {
                            "$fid+$aid/bestvideo[height<=$height][vcodec^=avc1]+bestaudio[acodec^=mp4a]/best[height<=$height]/best"
                        } else {
                            "bestvideo[height<=$height][vcodec^=avc1]+bestaudio[acodec^=mp4a]/best[height<=$height]/best"
                        }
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
                        withoutCookies = withoutCookies,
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
                withoutCookies = withoutCookies,
                headers = headers
            )
        }

        // Audio-only options (matching MDM desktop)
        if (bestAudio != null) {
            val kbps = (bestAudio.abr.takeIf { it > 0 } ?: bestAudio.tbr).toInt()
            val ext = if (bestAudio.ext.equals("webm", true)) "opus" else (bestAudio.ext ?: "m4a")
            val afid = bestAudio.formatId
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
                ytdlpFormatSelector = if (!afid.isNullOrBlank()) "$afid/bestaudio/best" else "bestaudio/best",
                withoutCookies = withoutCookies,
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
            withoutCookies = withoutCookies,
            headers = headers
        )

        return result
    }

    fun extractFirstUrl(text: String): String? {
        val regex = Regex("https?://[^\\s\"'<>]+", RegexOption.IGNORE_CASE)
        return regex.find(text.trim())?.value?.trimEnd('.', ',', ')', ']', ';')
    }

    /**
     * Converts a `Cookie` header string (`name=val; name2=val2`) plus any live WebView cookies
     * for [url] and [extraUrl] into a Netscape HTTP Cookie File scoped to each site's registrable
     * domain (handling shortener aliases like `youtu.be` -> `.youtube.com`, `fb.watch` -> `.facebook.com`).
     */
    fun buildNetscapeCookieContent(
        url: String,
        cookieHeader: String?,
        extraUrl: String? = null
    ): String? {
        val lines = LinkedHashSet<String>()
        lines += "# Netscape HTTP Cookie File"

        fun appendCookiesForUrl(target: String, rawCookies: String?) {
            if (rawCookies.isNullOrBlank()) return
            val uri = runCatching { URI(target) }.getOrNull() ?: return
            val host = uri.host?.lowercase()?.trim('.') ?: return
            val domain = cookieDomainForHost(host)
            val includeSubdomains = if (domain.startsWith(".")) "TRUE" else "FALSE"
            for (rawPair in rawCookies.split(';')) {
                val pair = rawPair.trim()
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val name = pair.substring(0, eq).trim().replace(Regex("[\\r\\n\\t]"), "")
                val value = pair.substring(eq + 1).trim().replace(Regex("[\\r\\n\\t]"), "")
                if (name.isEmpty()) continue
                lines += "$domain\t$includeSubdomains\t/\tFALSE\t2147483647\t$name\t$value"
            }
        }

        appendCookiesForUrl(url, cookieHeader)

        // Also pull live per-domain cookies from CookieManager when running inside Android process
        val candidateUrls = buildList {
            add(url)
            if (!extraUrl.isNullOrBlank() && extraUrl != url) add(extraUrl)
            val h = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
            if (h == "youtu.be") add("https://www.youtube.com/")
            if (h == "fb.watch") add("https://www.facebook.com/")
            if (h == "v.redd.it") add("https://www.reddit.com/")
            if (h.endsWith("tiktok.com") && h != "www.tiktok.com") add("https://www.tiktok.com/")
        }
        runCatching {
            val cm = android.webkit.CookieManager.getInstance()
            for (u in candidateUrls) {
                val jar = cm.getCookie(u)
                if (!jar.isNullOrBlank()) {
                    appendCookiesForUrl(u, jar)
                }
            }
        }

        return if (lines.size > 1) lines.joinToString("\n") + "\n" else null
    }

    fun writeTempCookieFile(
        cacheDir: File,
        url: String,
        cookieHeader: String?,
        extraUrl: String? = null
    ): File? {
        val content = buildNetscapeCookieContent(url, cookieHeader, extraUrl) ?: return null
        return runCatching {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val f = File.createTempFile("bailoader_cookies_", ".txt", cacheDir)
            f.writeText(content)
            f
        }.getOrNull()
    }

    private fun cookieDomainForHost(host: String): String {
        val clean = host.lowercase().trim('.')
        when {
            clean == "youtu.be" || clean.endsWith(".youtube.com") || clean == "youtube.com" -> return ".youtube.com"
            clean == "fb.watch" || clean.endsWith(".facebook.com") || clean == "facebook.com" -> return ".facebook.com"
            clean == "v.redd.it" || clean.endsWith(".reddit.com") || clean == "reddit.com" -> return ".reddit.com"
        }
        if (clean == "localhost" || clean.all { it.isDigit() || it == '.' }) return clean
        val stripped = clean.removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
        val parts = stripped.split('.')
        if (parts.size < 2) return clean
        val twoPartTlds = setOf("co", "com", "org", "net", "gov", "edu")
        val keep = if (parts.size >= 3 && parts.last().length == 2 && parts[parts.size - 2] in twoPartTlds) 3 else 2
        return "." + parts.takeLast(keep).joinToString(".")
    }

    /**
     * Strips noisy `Deprecated Feature:` / `WARNING:` stderr lines from yt-dlp and turns common
     * failure reasons into clear, accurate messages for the user.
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
        val cookiesBlocked = runCatching {
            com.mdm.android.browser.BrowserStore.shieldConfig.value.let {
                it.shieldsEnabled && it.cookieMode == com.mdm.android.browser.CookieBlockMode.BLOCK_ALL
            }
        }.getOrDefault(false)
        val cookieHint = if (cookiesBlocked) {
            " (Note: Shields Cookies is set to 'Block All' — switch to 'Block 3rd-Party' in Shields if this site needs session cookies.)"
        } else ""

        return when {
            lower.contains("unsupported url") ->
                "This page is a feed or unsupported link rather than a single video. Tap into an individual video post first, then tap Download."
            lower.contains("requested format is not available") || lower.contains("no video formats found") ->
                "That specific stream format changed on the server. Tap Retry to refresh available qualities.$cookieHint"
            lower.contains("not available in your country") || lower.contains("geo-restricted") || lower.contains("georestricted") ->
                "This video is geo-restricted by the site in your current region."
            lower.contains("confirm your age") || lower.contains("age-restricted") || lower.contains("inappropriate for some users") ->
                "This video has an age gate. Pass the age prompt or sign in inside Bailoader Browser, play the video, and tap Download.$cookieHint"
            lower.contains("sign in") || lower.contains("login required") || lower.contains("private video") || lower.contains("registered users") ->
                "This video is private or requires login. Sign in inside Bailoader Browser, open the video, and try again.$cookieHint"
            lower.contains("http error 404") || lower.contains("status 404") || lower.contains("404 not found") ->
                "The temporary stream link expired (HTTP 404). Reload the page, play the video briefly, and tap Download again.$cookieHint"
            lower.contains("video unavailable") || lower.contains("has been removed") || lower.contains("has been deleted") ->
                "This video is unavailable or has been removed by the site.$cookieHint"
            lower.contains("http error 403") || lower.contains("http error 429") ->
                "The site temporarily rejected or rate-limited extraction (403/429). Tap Retry or update yt-dlp in Settings.$cookieHint"
            lower.contains("unable to extract") ->
                "Could not extract video streams from this page. Try tapping 'Update Stable / Nightly' under yt-dlp in Settings."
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
