package com.mdm.android.browser

import android.webkit.CookieManager
import com.mdm.android.engine.SniffedKind
import com.mdm.android.engine.SniffedMedia
import java.net.URI
import java.net.URLDecoder

/**
 * Classifies WebView network traffic & DOM events to auto-detect playing videos
 * (HLS `.m3u8`, DASH `.mpd`, direct `.mp4`/`.webm`, and canonical video pages like
 * YouTube/TikTok/Vimeo) while filtering out ads and individual HLS `.ts` chunks.
 */
object VideoSniffer {

    private val AD_HOST_FRAGMENTS = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.", "ads.youtube.com", "pagead2.googlesyndication.com",
        "adnxs.com", "taboola.com", "outbrain.com", "popads.net", "exoclick.com",
        "juicyads.com", "propellerads.com", "amazon-adsystem.com", "facebook.net",
        "scorecardresearch.com", "criteo.com", "rubiconproject.com", "pubmatic.com"
    )

    private val IGNORED_SEGMENT_EXTS = listOf(
        ".ts", ".m4s", ".cmfv", ".cmfa", ".vtt", ".srt", ".key",
        ".jpg", ".jpeg", ".png", ".webp", ".gif", ".svg", ".css", ".js", ".woff", ".woff2"
    )

    private fun parseUri(url: String): URI? = runCatching { URI(url) }.getOrNull()

    private fun queryParam(uri: URI, key: String): String? {
        val raw = uri.rawQuery ?: return null
        for (pair in raw.split('&')) {
            val idx = pair.indexOf('=')
            val k = if (idx >= 0) pair.substring(0, idx) else pair
            if (k == key && idx >= 0) {
                return runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrNull()
            }
        }
        return null
    }

    fun samePageIgnoringFragment(a: String, b: String): Boolean {
        return a.substringBefore('#') == b.substringBefore('#')
    }

    fun isAdRequest(url: String): Boolean {
        val host = parseUri(url)?.host?.lowercase() ?: return false
        return AD_HOST_FRAGMENTS.any { host == it || host.endsWith(".$it") || host.contains(it) }
    }

    /**
     * Evaluates a WebView sub-resource URL and returns a [SniffedMedia] if it represents
     * a downloadable video/audio manifest or media file.
     */
    fun classifyNetworkRequest(
        requestUrl: String,
        pageUrl: String,
        pageTitle: String,
        requestHeaders: Map<String, String>,
        userAgent: String
    ): SniffedMedia? {
        if (!requestUrl.startsWith("http://", true) && !requestUrl.startsWith("https://", true)) {
            return null
        }
        val lower = requestUrl.lowercase()
        val path = parseUri(requestUrl)?.path?.lowercase().orEmpty()

        // Ignore tiny streaming fragments, subtitles, images, scripts
        if (IGNORED_SEGMENT_EXTS.any { path.endsWith(it) }) return null
        // Ignore YouTube/Googlevideo and Facebook/Instagram DASH byte-range chunk requests
        if (lower.contains("googlevideo.com/videoplayback")) return null
        if (lower.contains("bytestart=") || lower.contains("byteend=")) return null
        if (lower.contains("range=") && (lower.contains("mime=video") || lower.contains("mime=audio"))) {
            return null
        }

        val kind = when {
            path.endsWith(".m3u8") || lower.contains(".m3u8?") || lower.contains("format=m3u8") -> SniffedKind.HLS
            path.endsWith(".mpd") || lower.contains(".mpd?") -> SniffedKind.DASH
            path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv") ||
                path.endsWith(".m4v") || path.endsWith(".mov") ||
                lower.contains(".mp4?") || lower.contains(".webm?") -> SniffedKind.DIRECT_VIDEO
            path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".opus") ||
                path.endsWith(".aac") || path.endsWith(".flac") -> SniffedKind.DIRECT_AUDIO
            else -> return null
        }

        val mime = when (kind) {
            SniffedKind.HLS -> "application/vnd.apple.mpegurl"
            SniffedKind.DASH -> "application/dash+xml"
            SniffedKind.DIRECT_VIDEO -> "video/mp4"
            SniffedKind.DIRECT_AUDIO -> "audio/mpeg"
            SniffedKind.DIRECT_FILE -> "application/octet-stream"
            SniffedKind.VIDEO_PAGE -> "text/html"
        }

        val headers = buildHeaders(requestUrl, pageUrl, requestHeaders, userAgent)
        return SniffedMedia(
            url = requestUrl,
            pageUrl = pageUrl,
            pageTitle = pageTitle.ifBlank { "Detected Video" },
            mimeType = mime,
            kind = kind,
            headers = headers
        )
    }

    private fun hasSegmentAfter(pathLower: String, marker: String): Boolean {
        val idx = pathLower.indexOf(marker)
        if (idx < 0) return false
        val rest = pathLower.substring(idx + marker.length).trim('/')
        return rest.isNotEmpty()
    }

    /**
     * Checks if the current browser page itself is a canonical watch page (YouTube, TikTok,
     * Instagram Reel, Facebook Watch video with `?v=`, Vimeo, Twitch, X post, etc.) that yt-dlp
     * can resolve into all resolutions. Deliberately rejects home/discovery feeds such as
     * `m.facebook.com/watch/` (without `?v=`) or `tiktok.com/foryou`.
     */
    fun detectCanonicalVideoPage(
        pageUrl: String,
        pageTitle: String,
        userAgent: String
    ): SniffedMedia? {
        if (!pageUrl.startsWith("http://", true) && !pageUrl.startsWith("https://", true)) return null
        val uri = parseUri(pageUrl) ?: return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.path.orEmpty()
        val pathLower = path.lowercase()

        val canonicalUrl: String? = when {
            (host.endsWith("youtube.com") || host == "youtu.be") -> {
                val vid = queryParam(uri, "v")
                when {
                    !vid.isNullOrBlank() -> "https://www.youtube.com/watch?v=$vid"
                    pathLower.startsWith("/shorts/") && path.length > 9 ->
                        "https://www.youtube.com/shorts/${path.substring(8).substringBefore('/')}"
                    pathLower.startsWith("/live/") && path.length > 7 ->
                        "https://www.youtube.com/watch?v=${path.substring(6).substringBefore('/')}"
                    host == "youtu.be" && path.length > 2 ->
                        "https://www.youtube.com/watch?v=${path.trim('/').substringBefore('/')}"
                    else -> null
                }
            }
            (host.endsWith("tiktok.com") &&
                (hasSegmentAfter(pathLower, "/video/") || hasSegmentAfter(pathLower, "/t/") ||
                    hasSegmentAfter(pathLower, "/v/") ||
                    ((host.startsWith("vm.") || host.startsWith("vt.")) && path.trim('/').isNotEmpty()))) -> pageUrl
            host.endsWith("instagram.com") &&
                (hasSegmentAfter(pathLower, "/reel/") || hasSegmentAfter(pathLower, "/p/") ||
                    hasSegmentAfter(pathLower, "/tv/")) -> pageUrl
            host.endsWith("vimeo.com") && Regex("/\\d+").containsMatchIn(pathLower) -> pageUrl
            host.endsWith("dailymotion.com") && hasSegmentAfter(pathLower, "/video/") -> pageUrl
            (host.endsWith("x.com") || host.endsWith("twitter.com")) &&
                Regex("/status/\\d+").containsMatchIn(pathLower) -> pageUrl
            host.endsWith("twitch.tv") &&
                (hasSegmentAfter(pathLower, "/videos/") || hasSegmentAfter(pathLower, "/clip/")) -> pageUrl
            host.endsWith("reddit.com") && hasSegmentAfter(pathLower, "/comments/") -> pageUrl
            host == "fb.watch" && path.trim('/').isNotEmpty() -> pageUrl
            host.endsWith("facebook.com") -> {
                val watchV = queryParam(uri, "v")
                val storyId = queryParam(uri, "story_fbid")
                when {
                    !watchV.isNullOrBlank() -> pageUrl
                    hasSegmentAfter(pathLower, "/reel/") -> pageUrl
                    hasSegmentAfter(pathLower, "/videos/") -> pageUrl
                    hasSegmentAfter(pathLower, "/share/v/") -> pageUrl
                    hasSegmentAfter(pathLower, "/share/r/") -> pageUrl
                    pathLower.startsWith("/watch/") && Regex("/watch/\\d+").containsMatchIn(pathLower) -> pageUrl
                    pathLower.contains("/story.php") && !storyId.isNullOrBlank() -> pageUrl
                    else -> null // Reject bare m.facebook.com/watch/ home feed!
                }
            }
            host.endsWith("soundcloud.com") && pathLower.trim('/').count { it == '/' } >= 1 -> pageUrl
            else -> null
        }

        if (canonicalUrl == null) return null
        return SniffedMedia(
            url = canonicalUrl,
            pageUrl = canonicalUrl,
            pageTitle = pageTitle.ifBlank { "Video Page" },
            mimeType = "text/html",
            kind = SniffedKind.VIDEO_PAGE,
            headers = buildHeaders(canonicalUrl, canonicalUrl, emptyMap(), userAgent)
        )
    }

    fun buildHeaders(
        targetUrl: String,
        pageUrl: String,
        extra: Map<String, String>,
        userAgent: String
    ): Map<String, String> = buildMap {
        putAll(extra)
        if (!containsKey("User-Agent") && userAgent.isNotBlank()) {
            put("User-Agent", userAgent)
        }
        if (!containsKey("Referer") && pageUrl.startsWith("http", true)) {
            put("Referer", pageUrl)
        }
        val cookie = runCatching {
            CookieManager.getInstance().getCookie(targetUrl)
                ?: CookieManager.getInstance().getCookie(pageUrl)
        }.getOrNull()
        if (!cookie.isNullOrBlank() && !containsKey("Cookie")) {
            put("Cookie", cookie)
        }
    }

    /**
     * Injected into every loaded page in the built-in browser (inspired by MDM's `extension/video.js`).
     * Hooks `<video>`/`<audio>` playback, `fetch`, and `XMLHttpRequest` so streaming manifests,
     * direct media sources, and individual post permalinks on feed pages (Facebook Watch, TikTok,
     * Instagram, X) are reported back to Kotlin the instant a video plays.
     */
    const val SNIFFER_INJECTION_JS = """
        (function() {
          if (window.__mdmAndroidSniffer) return;
          window.__mdmAndroidSniffer = true;

          function findNearestVideoPermalink(el) {
            try {
              var cur = el;
              var selectors = 'a[href*="/watch/?v="], a[href*="/watch?v="], a[href*="/reel/"], a[href*="/videos/"], a[href*="/share/v/"], a[href*="/share/r/"], a[href*="/video/"], a[href*="/status/"], a[href*="/shorts/"], a[href*="story_fbid="]';
              for (var depth = 0; cur && depth < 12; depth++) {
                if (cur.querySelector) {
                  var link = cur.querySelector(selectors);
                  if (link && link.href && /^https?:\/\//i.test(link.href)) {
                    return link.href;
                  }
                }
                cur = cur.parentElement;
              }
            } catch (e) {}
            return location.href;
          }

          function reportMedia(url, kind, el) {
            try {
              if (!url || typeof url !== 'string') return;
              if (url.startsWith('blob:') || url.startsWith('data:')) {
                if (window.MdmSniffer && window.MdmSniffer.onVideoPlaying) {
                  var target = el ? findNearestVideoPermalink(el) : location.href;
                  window.MdmSniffer.onVideoPlaying(target, document.title || '');
                }
                return;
              }
              var abs = new URL(url, location.href).href;
              if (window.MdmSniffer && window.MdmSniffer.onMediaUrl) {
                window.MdmSniffer.onMediaUrl(abs, kind || 'media', location.href, document.title || '');
              }
            } catch (e) {}
          }

          function scanElement(el) {
            if (!el) return;
            var src = el.currentSrc || el.src;
            if (src) reportMedia(src, el.tagName === 'AUDIO' ? 'audio' : 'video', el);
            var sources = el.querySelectorAll ? el.querySelectorAll('source[src]') : [];
            for (var i = 0; i < sources.length; i++) {
              reportMedia(sources[i].src, el.tagName === 'AUDIO' ? 'audio' : 'video', el);
            }
          }

          function attachMediaListeners(el) {
            if (!el || el.__mdmHooked) return;
            el.__mdmHooked = true;
            ['play', 'playing', 'loadedmetadata', 'loadeddata'].forEach(function(ev) {
              el.addEventListener(ev, function() {
                scanElement(el);
                if (window.MdmSniffer && window.MdmSniffer.onVideoPlaying) {
                  var target = findNearestVideoPermalink(el);
                  window.MdmSniffer.onVideoPlaying(target, document.title || '');
                }
              }, { passive: true });
            });
            scanElement(el);
          }

          function scanAll() {
            var els = document.querySelectorAll('video, audio');
            for (var i = 0; i < els.length; i++) attachMediaListeners(els[i]);
          }

          // Hook fetch() for dynamically loaded .m3u8 / .mpd / .mp4 streams
          if (window.fetch) {
            var origFetch = window.fetch;
            window.fetch = function(input) {
              try {
                var u = typeof input === 'string' ? input : (input && input.url);
                if (u && /\.(m3u8|mpd|mp4|webm|m4a|mp3)(\?|$)/i.test(u)) {
                  reportMedia(u, 'fetch', null);
                }
              } catch (e) {}
              return origFetch.apply(this, arguments);
            };
          }

          // Hook XMLHttpRequest.open() for HLS.js / Shaka / Dash.js players
          if (window.XMLHttpRequest) {
            var origOpen = XMLHttpRequest.prototype.open;
            XMLHttpRequest.prototype.open = function(method, url) {
              try {
                if (typeof url === 'string' && /\.(m3u8|mpd|mp4|webm|m4a|mp3)(\?|$)/i.test(url)) {
                  reportMedia(url, 'xhr', null);
                }
              } catch (e) {}
              return origOpen.apply(this, arguments);
            };
          }

          // Track SPA URL changes (YouTube, TikTok, Facebook, X, Instagram)
          var lastHref = location.href;
          setInterval(function() {
            if (location.href !== lastHref) {
              lastHref = location.href;
              if (window.MdmSniffer && window.MdmSniffer.onPageUrlChanged) {
                window.MdmSniffer.onPageUrlChanged(location.href, document.title || '');
              }
            }
            scanAll();
          }, 1200);

          scanAll();
        })();
    """
}
