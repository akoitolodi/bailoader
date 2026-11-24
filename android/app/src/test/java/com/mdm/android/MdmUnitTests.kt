package com.mdm.android

import com.mdm.android.browser.VideoSniffer
import com.mdm.android.engine.DownloadKind
import com.mdm.android.engine.EngineJson
import com.mdm.android.engine.FormatUtils
import com.mdm.android.engine.SniffedKind
import com.mdm.android.engine.VideoResolver
import com.yausername.youtubedl_android.mapper.VideoFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MdmUnitTests {

    @Test
    fun snifferPreservesCaseInYoutubeWatchShortsLiveAndShortLinks() {
        val watch = VideoSniffer.detectCanonicalVideoPage(
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ&index=2",
            "Test Video",
            "UA"
        )
        assertNotNull(watch)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", watch!!.url)
        assertEquals(SniffedKind.VIDEO_PAGE, watch.kind)

        val shorts = VideoSniffer.detectCanonicalVideoPage(
            "https://www.youtube.com/shorts/AbCdEf12345?feature=share",
            "Short",
            "UA"
        )
        assertNotNull(shorts)
        assertEquals("https://www.youtube.com/shorts/AbCdEf12345", shorts!!.url)

        val live = VideoSniffer.detectCanonicalVideoPage(
            "https://www.youtube.com/live/XyZ98765432?si=abc",
            "Live",
            "UA"
        )
        assertNotNull(live)
        assertEquals("https://www.youtube.com/watch?v=XyZ98765432", live!!.url)

        val shortLink = VideoSniffer.detectCanonicalVideoPage(
            "https://youtu.be/dQw4w9WgXcQ?t=42",
            "ShortLink",
            "UA"
        )
        assertNotNull(shortLink)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", shortLink!!.url)
    }

    @Test
    fun snifferDetectsSocialVideoPagesAndRejectsHomeFeeds() {
        assertNull(VideoSniffer.detectCanonicalVideoPage("https://m.youtube.com/", "Home", "UA"))
        assertNull(VideoSniffer.detectCanonicalVideoPage("https://www.tiktok.com/foryou", "For You", "UA"))

        assertNotNull(
            VideoSniffer.detectCanonicalVideoPage(
                "https://www.tiktok.com/@creator/video/7400000000000000001",
                "TikTok Clip",
                "UA"
            )
        )
        assertNotNull(
            VideoSniffer.detectCanonicalVideoPage(
                "https://www.instagram.com/reel/CxYz12345/",
                "Reel",
                "UA"
            )
        )
        assertNotNull(
            VideoSniffer.detectCanonicalVideoPage(
                "https://x.com/user/status/1850000000000000000",
                "X Video",
                "UA"
            )
        )
        assertNotNull(
            VideoSniffer.detectCanonicalVideoPage(
                "https://vt.tiktok.com/ZSj123456/",
                "TikTok Short",
                "UA"
            )
        )
        assertNotNull(
            VideoSniffer.detectCanonicalVideoPage(
                "https://fb.watch/abc123XYZ/",
                "FB Watch",
                "UA"
            )
        )
        assertNotNull(
            VideoSniffer.detectCanonicalVideoPage(
                "https://www.facebook.com/share/r/1A2B3C4D/",
                "FB Reel Share",
                "UA"
            )
        )
        assertEquals(
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
            com.mdm.android.overlay.MdmUrlWatcherService.normalizeUrl("m.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        assertTrue(
            com.mdm.android.overlay.MdmUrlWatcherService.isDownloadablePageOrMedia(
                "https://m.youtube.com/watch?v=dQw4w9WgXcQ"
            )
        )
        assertFalse(
            com.mdm.android.overlay.MdmUrlWatcherService.isDownloadablePageOrMedia(
                "https://www.google.com/search?q=cats"
            )
        )
    }

    @Test
    fun snifferClassifiesHlsDashDirectAndFiltersTsChunksAndYoutubeSegments() {
        val hls = VideoSniffer.classifyNetworkRequest(
            "https://cdn.example.com/hls/master.m3u8?token=abc",
            "https://example.com/watch",
            "My Movie",
            emptyMap(),
            "Mozilla"
        )
        assertNotNull(hls)
        assertEquals(SniffedKind.HLS, hls!!.kind)
        assertEquals("https://example.com/watch", hls.headers["Referer"])

        // Must ignore individual HLS .ts / .m4s segments so the list isn't flooded
        assertNull(
            VideoSniffer.classifyNetworkRequest(
                "https://cdn.example.com/hls/seg_0001.ts",
                "https://example.com/watch",
                "My Movie",
                emptyMap(),
                "Mozilla"
            )
        )
        assertNull(
            VideoSniffer.classifyNetworkRequest(
                "https://rr1---sn.googlevideo.com/videoplayback?expire=123&range=0-10000&mime=video/mp4",
                "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
                "YT",
                emptyMap(),
                "Mozilla"
            )
        )

        val mp4 = VideoSniffer.classifyNetworkRequest(
            "https://files.example.com/clip.mp4?dl=1",
            "https://example.com/",
            "Clip",
            emptyMap(),
            "Mozilla"
        )
        assertNotNull(mp4)
        assertEquals(SniffedKind.DIRECT_VIDEO, mp4!!.kind)

        assertTrue(VideoSniffer.isAdRequest("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"))
        assertFalse(VideoSniffer.isAdRequest("https://cdn.example.com/video/master.m3u8"))
    }

    @Test
    fun videoResolverHandlesNullAcodecMuxedStreamsAndYoutubeSplitStreams() {
        // Case 1: TikTok / X / generic site where acodec is null (muxed audio)
        val muxed = VideoFormat().apply {
            setField(this, "formatId", "h264_720p")
            setField(this, "ext", "mp4")
            setField(this, "height", 720)
            setField(this, "fps", 30)
            setField(this, "vcodec", "avc1.64001f")
            setField(this, "acodec", null)
            setField(this, "fileSize", 15_000_000L)
            setField(this, "url", "https://v16.tiktokcdn.com/video.mp4")
        }
        val tiktokChoices = VideoResolver.buildQualityChoicesFromYtdlp(
            pageUrl = "https://www.tiktok.com/@user/video/123",
            formats = listOf(muxed),
            durationSecs = 30.0,
            headers = emptyMap()
        )
        val topTikTok = tiktokChoices.first()
        assertEquals(720, topTikTok.height)
        assertTrue(topTikTok.ytdlpFormatSelector!!.startsWith("h264_720p/best[height<=720]"))
        assertEquals("Bailoader Multi-Conn", topTikTok.badge)
        assertEquals(DownloadKind.DIRECT, topTikTok.downloadKind)
        assertEquals("https://v16.tiktokcdn.com/video.mp4", topTikTok.streamUrl)

        // Case 1b: Non-YouTube HLS stream (e.g. X / Vimeo) routes to high-speed Rust HLS engine with yt-dlp fallback
        val hlsFormat = VideoFormat().apply {
            setField(this, "formatId", "hls-1080")
            setField(this, "ext", "mp4")
            setField(this, "height", 1080)
            setField(this, "fps", 30)
            setField(this, "vcodec", "avc1.640028")
            setField(this, "acodec", null)
            setField(this, "tbr", 3200)
            setField(this, "url", "https://video.twimg.com/ext_tw_video/123/pu/pl/1080x1920.m3u8")
        }
        val xChoices = VideoResolver.buildQualityChoicesFromYtdlp(
            pageUrl = "https://x.com/user/status/1850000000000000000",
            formats = listOf(hlsFormat),
            durationSecs = 45.0,
            headers = emptyMap()
        )
        val topX = xChoices.first()
        assertEquals(DownloadKind.HLS, topX.downloadKind)
        assertEquals("HLS · Rust", topX.badge)
        assertEquals("https://video.twimg.com/ext_tw_video/123/pu/pl/1080x1920.m3u8", topX.streamUrl)
        assertTrue(topX.ytdlpFormatSelector!!.startsWith("hls-1080/best[height<=1080]"))

        // Case 1c: Direct file with WebView-provided knownSize resolves immediately with exact size
        val directInstant = VideoResolver.resolveDirectFile(
            url = "https://files.example.com/archive.zip",
            headers = emptyMap(),
            hintTitle = "archive.zip",
            pageUrl = "https://files.example.com/",
            isArbitraryFile = true,
            knownSize = 12_345_678L
        ).getOrThrow()
        assertEquals("archive.zip", directInstant.title)
        assertEquals(12_345_678L, directInstant.choices.first().estimatedBytes)
        assertEquals(DownloadKind.DIRECT, directInstant.choices.first().downloadKind)

        // Case 2: YouTube split 1080p AV1 video-only + Opus audio-only + H.264 compatible fallback
        val av1 = VideoFormat().apply {
            setField(this, "formatId", "399")
            setField(this, "ext", "mp4")
            setField(this, "height", 1080)
            setField(this, "fps", 60)
            setField(this, "vcodec", "av01.0.08M.08")
            setField(this, "acodec", "none")
            setField(this, "tbr", 4200)
            setField(this, "fileSize", 50_000_000L)
        }
        val h264 = VideoFormat().apply {
            setField(this, "formatId", "137")
            setField(this, "ext", "mp4")
            setField(this, "height", 1080)
            setField(this, "fps", 30)
            setField(this, "vcodec", "avc1.640028")
            setField(this, "acodec", "none")
            setField(this, "tbr", 3500)
            setField(this, "fileSize", 42_000_000L)
        }
        val opus = VideoFormat().apply {
            setField(this, "formatId", "251")
            setField(this, "ext", "webm")
            setField(this, "vcodec", "none")
            setField(this, "acodec", "opus")
            setField(this, "abr", 160)
            setField(this, "fileSize", 3_000_000L)
        }
        val ytChoices = VideoResolver.buildQualityChoicesFromYtdlp(
            pageUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            formats = listOf(av1, h264, opus),
            durationSecs = 120.0,
            headers = emptyMap()
        )
        assertEquals(1080, ytChoices[0].height)
        assertEquals(DownloadKind.YTDLP_DIRECT, ytChoices[0].downloadKind)
        assertTrue(ytChoices[0].ytdlpFormatSelector!!.startsWith("399+251"))
        assertEquals(53_000_000L, ytChoices[0].estimatedBytes)
        assertTrue(ytChoices.any { it.label.contains("Most Compatible") && it.codec == "H.264" })
        assertTrue(ytChoices.any { it.isAudioOnly && it.ext == "mp3" })
    }

    @Test
    fun engineJsonAndFormatUtilsWorkAccurately() {
        val snapJson = """
            [{
              "id": "task-1",
              "state": "downloading",
              "url": "https://example.com/file.bin",
              "file": "/tmp/file.bin",
              "audioFile": null,
              "stateFile": "/tmp/file.bin.mdmstate",
              "size": 1000,
              "downloaded": 450,
              "speedBytesPerSec": 512000,
              "activeConnections": 8,
              "resumable": true,
              "segments": [{"start": 0, "cursor": 250, "end": 500}, {"start": 500, "cursor": 700, "end": 1000}],
              "error": null
            }]
        """.trimIndent()
        val parsed = EngineJson.parseSnapshots(snapJson)
        assertEquals(1, parsed.size)
        assertEquals(2, parsed[0].segments.size)
        assertEquals(8, parsed[0].activeConnections)
        assertEquals("/tmp/file.bin.mdmstate", parsed[0].stateFile)

        assertEquals(
            "https://youtu.be/dQw4w9WgXcQ",
            VideoResolver.extractFirstUrl("Check out this video! https://youtu.be/dQw4w9WgXcQ.")
        )
        assertEquals("My Clip.mp4", FormatUtils.sanitizeFileName("My:Clip?", "mp4").replace("  ", " "))
        assertEquals("1.0 MB", FormatUtils.bytes(1024L * 1024L))
    }

    @Test
    fun bailoaderShieldsAndArbitraryFileDetectionWork() {
        val cfg = com.mdm.android.browser.ShieldConfig()

        // Ad & tracker blocking
        assertNotNull(
            com.mdm.android.browser.BailoaderShields.matchBlockedReason(
                "https://securepubads.g.doubleclick.net/gampad/ads",
                "https://news.example.com/article",
                cfg
            )
        )
        assertNotNull(
            com.mdm.android.browser.BailoaderShields.matchBlockedReason(
                "https://connect.facebook.net/en_US/fbevents.js",
                "https://shop.example.com/item",
                cfg
            )
        )
        assertNull(
            com.mdm.android.browser.BailoaderShields.matchBlockedReason(
                "https://cdn.example.com/video/master.m3u8",
                "https://example.com/watch",
                cfg
            )
        )
        assertNull(
            com.mdm.android.browser.BailoaderShields.matchBlockedReason(
                "https://t.co/abc123",
                "https://x.com/user/status/1",
                cfg
            )
        )

        // Per-site Shields DOWN bypasses blocking for that host only
        val siteDisabled = cfg.copy(disabledDomains = setOf("news.example.com"))
        assertNull(
            com.mdm.android.browser.BailoaderShields.matchBlockedReason(
                "https://securepubads.g.doubleclick.net/gampad/ads",
                "https://news.example.com/article",
                siteDisabled
            )
        )

        // Deterministic setSiteShields when global shields were OFF
        com.mdm.android.browser.BrowserStore.updateShields { it.copy(shieldsEnabled = false, disabledDomains = emptySet()) }
        com.mdm.android.browser.BrowserStore.setSiteShields("www.news.example.com", true)
        assertTrue(com.mdm.android.browser.BrowserStore.shieldConfig.value.isUpForHost("news.example.com"))
        com.mdm.android.browser.BrowserStore.setSiteShields("www.news.example.com", false)
        assertFalse(com.mdm.android.browser.BrowserStore.shieldConfig.value.isUpForHost("news.example.com"))
        assertTrue(com.mdm.android.browser.BrowserStore.shieldConfig.value.isUpForHost("other.example.com"))
        com.mdm.android.browser.BrowserStore.updateShields { com.mdm.android.browser.ShieldConfig() }

        // Tracking query param stripping preserves video ID `v` while stripping `utm_*`, `si`, `fbclid`
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            com.mdm.android.browser.BailoaderShields.cleanTrackingParams(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ&si=tracking123&utm_source=share&fbclid=abc",
                cfg
            )
        )

        // HTTPS upgrade upgrades public HTTP but leaves LAN/localhost untouched
        assertEquals(
            "https://example.com/file.zip",
            com.mdm.android.browser.BailoaderShields.maybeUpgradeToHttps("http://example.com/file.zip", cfg)
        )
        assertEquals(
            "http://192.168.1.5:8080/test.zip",
            com.mdm.android.browser.BailoaderShields.maybeUpgradeToHttps("http://192.168.1.5:8080/test.zip", cfg)
        )

        // Arbitrary file detection (ZIP, APK, PDF, ISO) in browser URL watcher
        assertTrue(com.mdm.android.overlay.MdmUrlWatcherService.isDownloadablePageOrMedia("https://github.com/org/repo/releases/download/v1/app.apk"))
        assertTrue(com.mdm.android.overlay.MdmUrlWatcherService.isDownloadablePageOrMedia("https://files.example.com/archive.zip?dl=1"))
        assertTrue(com.mdm.android.overlay.MdmUrlWatcherService.isDownloadablePageOrMedia("https://docs.example.com/manual.pdf"))
    }

    @Test
    fun bugHuntRegressionsFixed() {
        // 1. Bare Facebook Watch home feed MUST NOT be falsely detected as a single downloadable video
        assertNull(VideoSniffer.detectCanonicalVideoPage("https://m.facebook.com/watch", "Facebook Watch", "UA"))
        assertNull(VideoSniffer.detectCanonicalVideoPage("https://m.facebook.com/watch/", "Facebook Watch", "UA"))
        assertNull(VideoSniffer.detectCanonicalVideoPage("https://www.facebook.com/reel/", "Reels", "UA"))
        assertNull(VideoSniffer.detectCanonicalVideoPage("https://www.facebook.com/videos/", "Videos", "UA"))
        assertNull(VideoSniffer.detectCanonicalVideoPage("https://www.instagram.com/reel/", "Reels", "UA"))
        assertNull(VideoSniffer.detectCanonicalVideoPage("https://x.com/user/status/", "Status", "UA"))

        // Real individual Facebook videos MUST be detected
        assertNotNull(VideoSniffer.detectCanonicalVideoPage("https://m.facebook.com/watch/?v=1234567890", "FB Video", "UA"))
        assertNotNull(VideoSniffer.detectCanonicalVideoPage("https://m.facebook.com/reel/987654321", "FB Reel", "UA"))
        assertNotNull(VideoSniffer.detectCanonicalVideoPage("https://www.facebook.com/story.php?story_fbid=111&id=222", "FB Story", "UA"))

        // 2. Facebook/Instagram DASH byte-range fragments MUST be ignored
        assertNull(
            VideoSniffer.classifyNetworkRequest(
                "https://video.fmnl4-1.fna.fbcdn.net/v/t42.1790-2/12345_n.mp4?bytestart=0&byteend=65535&oh=abc",
                "https://m.facebook.com/watch/",
                "Facebook",
                emptyMap(),
                "UA"
            )
        )

        // 3. Netscape cookie file generator produces valid scoped lines with zero header deprecation
        val netscape = VideoResolver.buildNetscapeCookieContent(
            "https://m.facebook.com/watch/?v=123",
            "c_user=999; xs=abc%3A123; datr=xyz"
        )
        assertNotNull(netscape)
        assertTrue(netscape!!.startsWith("# Netscape HTTP Cookie File"))
        assertTrue(netscape.contains(".facebook.com\tTRUE\t/\tFALSE\t2147483647\tc_user\t999"))
        assertTrue(netscape.contains(".facebook.com\tTRUE\t/\tFALSE\t2147483647\txs\tabc%3A123"))

        // 4. Clean error formatting strips Deprecated Feature noise & clarifies Unsupported URL
        val rawScreenshotErr = """
            Deprecated Feature: Passing cookies as a header is a potential security risk; they will be scoped to the domain of the downloaded urls. Please consider loading cookies from a file or browser instead.
            ERROR: Unsupported URL: https://m.facebook.com/watch/
        """.trimIndent()
        val friendly = VideoResolver.formatUserError(rawScreenshotErr)
        assertFalse(friendly.contains("Deprecated Feature"))
        assertTrue(friendly.contains("individual video post", ignoreCase = true))

        // 5. Direct file URLs (ZIP/APK/MP4) detected accurately even on known hosts
        assertTrue(VideoResolver.isDirectFileUrl("https://files.example.com/app-release.apk?dl=1"))
        assertTrue(VideoResolver.isDirectFileUrl("https://archive.org/download/test/bundle.zip"))
        assertFalse(VideoResolver.isDirectFileUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))

        // 6. Shields cosmetic CSS toggles operate independently
        val adsOnlyJs = com.mdm.android.browser.BailoaderShields.buildInjectionScript(
            com.mdm.android.browser.ShieldConfig(blockAdsAndTrackers = true, hideCookieBanners = false),
            "example.com"
        )
        assertTrue(adsOnlyJs.contains("adsbygoogle"))
        assertFalse(adsOnlyJs.contains("onetrust-banner-sdk"))
    }

    @Test
    fun snifferStrictlyRejectsVideoAdsAndAllowsRealVideos() {
        val adVideoUrls = listOf(
            "https://gcdn.2mdn.net/videoplayback/id/12345/creative.mp4",
            "https://s0.2mdn.net/ads/video/preroll.m3u8",
            "https://v.fwmrm.net/ad/g/1/vast_creative.mp4",
            "https://cdn.exoclick.com/media/12345.mp4",
            "https://v16-ad.tiktokcdn.com/obj/tos-ad/promo.mp4",
            "https://cdn.site.com/videos/preroll/spot_15s.mp4",
            "https://cdn.site.com/stream/midroll_ad.m3u8?token=1",
            "https://cdn.site.com/ads/banner.mp4",
            "https://cdn.site.com/vast/creative.mp4"
        )
        for (adUrl in adVideoUrls) {
            assertTrue("Expected ad URL to be flagged: $adUrl", VideoSniffer.isAdRequest(adUrl))
            assertNull(
                "Ad URL must NEVER enter detected media: $adUrl",
                VideoSniffer.classifyNetworkRequest(adUrl, "https://site.com/watch", "Movie", emptyMap(), "UA")
            )
        }

        // Legitimate videos containing substrings like "download", "upload", "shadow", "header", "broadcast" MUST NOT be falsely rejected!
        val realVideoUrls = listOf(
            "https://cdn.example.com/uploads/download_movie_1080p.mp4",
            "https://media.example.com/broadcast/shadow_episode_01/master.m3u8",
            "https://videos.example.com/headers/trailer_hd.webm"
        )
        for (realUrl in realVideoUrls) {
            assertFalse("Legitimate video falsely flagged as ad: $realUrl", VideoSniffer.isAdRequest(realUrl))
            assertNotNull(
                "Legitimate video must be detected: $realUrl",
                VideoSniffer.classifyNetworkRequest(realUrl, "https://example.com/watch", "Movie", emptyMap(), "UA")
            )
        }

        // Search engine URL templates
        assertEquals(
            "https://search.brave.com/search?q=bailoader+apk",
            com.mdm.android.browser.SearchEngine.BRAVE.buildQueryUrl("bailoader apk")
        )
        assertEquals(
            "https://duckduckgo.com/?q=hello+world",
            com.mdm.android.browser.SearchEngine.DUCKDUCKGO.buildQueryUrl("hello world")
        )
    }

    @Test
    fun incognitoUniversalSitesHeadersAndErrorDiagnosticsWork() {
        // 1. Strip Android WebView `; wv)` and `Version/4.0 ` markers so sites treat Bailoader as real Chrome
        val rawWvUa = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UQ1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.81 Mobile Safari/537.36"
        val cleanedUa = VideoSniffer.cleanUserAgent(rawWvUa)
        assertFalse(cleanedUa.contains("; wv"))
        assertFalse(cleanedUa.contains("Version/4.0"))
        assertTrue(cleanedUa.contains("Chrome/131.0.6778.81 Mobile Safari/537.36"))

        // 2. Preserve iframe sub-request lowercase `referer` & synthesize cross-origin `Origin` (MDM #769)
        val headers = VideoSniffer.buildHeaders(
            targetUrl = "https://cdn-edge.streamhost.net/hls/master.m3u8?token=xyz",
            pageUrl = "https://moviesite.example/watch/episode-1",
            extra = mapOf("referer" to "https://embedplayer.io/e/abc123"),
            userAgent = rawWvUa
        )
        assertEquals("https://embedplayer.io/e/abc123", headers["Referer"])
        assertEquals("https://embedplayer.io", headers["Origin"])
        assertFalse(headers.containsKey("referer"))
        assertFalse(headers["User-Agent"]!!.contains("; wv"))

        // 3. Reject silent grid hover-preview clips while keeping full streams
        assertTrue(VideoSniffer.isPreviewMediaUrl("https://ev-ph.phncdn.com/videos/202501/01/123/180P_225K_123_preview.mp4"))
        assertTrue(VideoSniffer.isPreviewMediaUrl("https://cdn.site.com/mediabook/clip_123.webm"))
        assertNull(
            VideoSniffer.classifyNetworkRequest(
                "https://cdn.site.com/mediabook/clip_123.webm",
                "https://site.com/",
                "Incognito Tab",
                emptyMap(),
                cleanedUa
            )
        )

        // 4. Universal watch-page detection works across all video sites (zero content guardrails)
        assertNotNull(VideoSniffer.detectCanonicalVideoPage("https://www.bilibili.com/video/BV1xx411c7mD/", "Bilibili", cleanedUa))
        assertNotNull(VideoSniffer.detectCanonicalVideoPage("https://www.pornhub.com/view_video.php?viewkey=65a1b2c3d4", "Incognito Tab", cleanedUa))
        assertNotNull(VideoSniffer.detectCanonicalVideoPage("https://www.xvideos.com/video.kabcdef123/sample_clip", "Clip", cleanedUa))
        assertNotNull(VideoSniffer.detectCanonicalVideoPage("https://www.redgifs.com/watch/exampleclip", "Clip", cleanedUa))
        assertNotNull(VideoSniffer.detectCanonicalVideoPage("https://streamable.com/abc123", "Streamable", cleanedUa))
        // Bare home/search pages are still excluded
        assertTrue(VideoSniffer.isBareFeedOrSearchPage("https://www.pornhub.com/"))
        assertTrue(VideoSniffer.isBareFeedOrSearchPage("https://duckduckgo.com/?q=video"))
        assertFalse(VideoSniffer.isBareFeedOrSearchPage("https://indie-cinema.org/films/short-film-2026"))

        // 5. Shortener cookie domains map to canonical parent domains
        val ytShortCookies = VideoResolver.buildNetscapeCookieContent("https://youtu.be/dQw4w9WgXcQ", "VISITOR_INFO1_LIVE=xyz")
        assertTrue(ytShortCookies!!.contains(".youtube.com\tTRUE\t/\tFALSE\t2147483647\tVISITOR_INFO1_LIVE\txyz"))

        // 6. Accurate error diagnostics: "Requested format is not available" & "404" are NOT misreported as removed!
        val fmtErr = VideoResolver.formatUserError("ERROR: [youtube] dQw4w9WgXcQ: Requested format is not available.")
        assertFalse(fmtErr.contains("has been removed", ignoreCase = true))
        val err404 = VideoResolver.formatUserError("ERROR: Unable to download webpage: HTTP Error 404: Not Found")
        assertTrue(err404.contains("404"))
        assertFalse(err404.contains("has been removed", ignoreCase = true))
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.set(target, value)
    }
}
