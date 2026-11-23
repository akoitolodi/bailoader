package com.mdm.android.browser

import android.net.Uri
import android.webkit.CookieManager
import com.mdm.android.engine.SniffedKind
import com.mdm.android.engine.SniffedMedia
import com.mdm.android.engine.VideoResolver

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
        ".ts", ".m4s", ".cmfv", ".cmfa", ".vtt", ".srt", ".key", ".jpg", ".jpeg", ".png", ".webp", ".gif", ".svg", ".css", ".js", ".woff", ".woff2"
    )

    fun isAdRequest(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull() ?: return false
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
        val path = runCatching { Uri.parse(requestUrl).path?.lowercase().orEmpty() }.getOrDefault("")

        // Ignore tiny streaming fragments, subtitles, images, scripts
        if (IGNORED_SEGMENT_EXTS.any { path.endsWith(it) }) return null
        // Ignore YouTube/Googlevideo chunked range requests (those are resolved cleanly via page URL + yt-dlp!)
        if (lower.contains("googlevideo.com/videoplayback")) return null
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

    /**
     * Checks if the current browser page itself is a canonical watch page (YouTube, TikTok,
     * Instagram Reel, Vimeo, Twitch, X post, etc.) that yt-dlp can resolve into all resolutions.
     */
    fun detectCanonicalVideoPage(
        pageUrl: String,
        pageTitle: String,
        userAgent: String
    ): SniffedMedia? {
        if (!pageUrl.startsWith("http://", true) && !pageUrl.startsWith("https://", true)) return null
        val uri = runCatching { Uri.parse(pageUrl) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.path?.lowercase().orEmpty()

        val canonicalUrl: String? = when {
            (host.endsWith("youtube.com") || host == "youtu.be") -> {
                val vid = uri.getQueryParameter("v")
                when {
                    !vid.isNullOrBlank() -> "https://www.youtube.com/watch?v=$vid"
                    path.startsWith("/shorts/") && path.length > 9 ->
                        "https://www.youtube.com/shorts/${path.removePrefix("/shorts/").substringBefore('/')}"
                    host == "youtu.be" && path.length > 2 ->
                        "https://www.youtube.com/watch?v=${path.trim('/')}"
                    else -> null
                }
            }
            host.endsWith("tiktok.com") && (path.contains("/video/") || path.contains("/t/")) -> pageUrl
            host.endsWith("instagram.com") && (path.contains("/reel/") || path.contains("/p/") || path.contains("/tv/")) -> pageUrl
            host.endsWith("vimeo.com") && Regex("/\\d+").containsMatchIn(path) -> pageUrl
            host.endsWith("dailymotion.com") && path.contains("/video/") -> pageUrl
            (host.endsWith("x.com") || host.endsWith("twitter.com")) && path.contains("/status/") -> pageUrl
            host.endsWith("twitch.tv") && (path.contains("/videos/") || path.contains("/clip/")) -> pageUrl
            host.endsWith("reddit.com") && path.contains("/comments/") -> pageUrl
            host.endsWith("facebook.com") && (path.contains("/watch") || path.contains("/reel/") || path.contains("/videos/")) -> pageUrl
            host.endsWith("soundcloud.com") && path.count { it == '/' } >= 2 -> pageUrl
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
     * Hooks `<video>`/`<audio>` playback, `fetch`, and `XMLHttpRequest` so streaming manifests and
     * direct media sources are reported back to Kotlin the instant a video plays.
     */
    const val SNIFFER_INJECTION_JS = """
        (function() {
          if (window.__mdmAndroidSniffer) return;
          window.__mdmAndroidSniffer = true;

          function reportMedia(url, kind) {
            try {
              if (!url || typeof url !== 'string') return;
              if (url.startsWith('blob:') || url.startsWith('data:')) {
                if (window.MdmSniffer && window.MdmSniffer.onVideoPlaying) {
                  window.MdmSniffer.onVideoPlaying(location.href, document.title || '');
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
            if (src) reportMedia(src, el.tagName === 'AUDIO' ? 'audio' : 'video');
            var sources = el.querySelectorAll ? el.querySelectorAll('source[src]') : [];
            for (var i = 0; i < sources.length; i++) {
              reportMedia(sources[i].src, el.tagName === 'AUDIO' ? 'audio' : 'video');
            }
          }

          function attachMediaListeners(el) {
            if (!el || el.__mdmHooked) return;
            el.__mdmHooked = true;
            ['play', 'playing', 'loadedmetadata', 'loadeddata'].forEach(function(ev) {
              el.addEventListener(ev, function() {
                scanElement(el);
                if (window.MdmSniffer && window.MdmSniffer.onVideoPlaying) {
                  window.MdmSniffer.onVideoPlaying(location.href, document.title || '');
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
                  reportMedia(u, 'fetch');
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
                  reportMedia(url, 'xhr');
                }
              } catch (e) {}
              return origOpen.apply(this, arguments);
            };
          }

          // Track SPA URL changes (YouTube, TikTok, X, Instagram)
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
