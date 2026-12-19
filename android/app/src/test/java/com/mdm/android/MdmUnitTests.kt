package com.mdm.android

import com.mdm.android.browser.BrowserNavigation
import com.mdm.android.browser.VideoSniffer
import com.mdm.android.engine.DownloadKind
import com.mdm.android.engine.EngineJson
import com.mdm.android.engine.FileNameResolver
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    @Test
    fun contentDispositionAndUrlFileNameResolutionAvoidsBin() {
        assertEquals("modpack.zip", FileNameResolver.parseContentDisposition("attachment; filename=\"modpack.zip\""))
        assertEquals("my pack.zip", FileNameResolver.parseContentDisposition("attachment; filename=my pack.zip; size=42"))
        assertEquals(
            "naïve pack.zip",
            FileNameResolver.parseContentDisposition("attachment; filename=\"fallback.zip\"; filename*=UTF-8''na%C3%AFve%20pack.zip")
        )
        assertEquals(
            "报告 v5.pdf",
            FileNameResolver.parseContentDisposition("attachment; filename=\"=?UTF-8?B?5oql5ZGKIHY1LnBkZg==?=\"")
        )
        assertEquals(
            "s3_bundle.7z",
            FileNameResolver.extractFileNameFromUrl(
                "https://cdn.example.com/obj/98471?response-content-disposition=attachment%3B%20filename%3D%22s3_bundle.7z%22&X-Amz-Signature=abc"
            )
        )
        assertEquals(
            "pack.7z",
            FileNameResolver.extractFileNameFromUrl("https://host.example/dl.php?file=pack.7z&token=xyz")
        )

        // Generic opaque & HTML MIME types must NEVER produce `.bin`
        assertNull(FileNameResolver.extensionFromMimeType("application/octet-stream"))
        assertNull(FileNameResolver.extensionFromMimeType("binary/octet-stream"))
        assertNull(FileNameResolver.extensionFromMimeType("application/force-download"))
        assertNull(FileNameResolver.extensionFromMimeType("text/html; charset=utf-8"))

        // Concrete archive / package / document MIME mappings
        assertEquals("zip", FileNameResolver.extensionFromMimeType("application/x-zip-compressed"))
        assertEquals("rar", FileNameResolver.extensionFromMimeType("application/vnd.rar"))
        assertEquals("7z", FileNameResolver.extensionFromMimeType("application/x-7z-compressed"))
        assertEquals("apk", FileNameResolver.extensionFromMimeType("application/vnd.android.package-archive"))

        // Opaque URL + application/octet-stream never defaults to `.bin`
        val unresolved = FileNameResolver.resolveBestFileName(
            url = "https://example.com/download.php?id=99",
            contentDisposition = null,
            mimeType = "application/octet-stream",
            fallbackTitle = "Nightly Build"
        )
        assertEquals("Nightly Build", unresolved.fileName)
        assertNull(unresolved.ext)
        assertFalse(unresolved.isAuthoritative)

        // Opaque URL + application/zip resolves cleanly to `.zip`
        val resolvedZip = FileNameResolver.resolveBestFileName(
            url = "https://example.com/download.php?id=99",
            contentDisposition = null,
            mimeType = "application/zip",
            fallbackTitle = "Nightly Build"
        )
        assertEquals("Nightly Build.zip", resolvedZip.fileName)
        assertEquals("zip", resolvedZip.ext)
        assertTrue(resolvedZip.isAuthoritative)
    }

    @Test
    fun magicByteAndZipContainerSniffingFixesBinDownloads() {
        val tempDir = Files.createTempDirectory("bailoader_sniff_test").toFile()
        try {
            fun makeZip(vararg entries: Pair<String, ByteArray>): File {
                val f = File(tempDir, "zip_${System.nanoTime()}.dat")
                ZipOutputStream(f.outputStream()).use { zos ->
                    for ((name, data) in entries) {
                        zos.putNextEntry(ZipEntry(name))
                        zos.write(data)
                        zos.closeEntry()
                    }
                }
                return f
            }

            fun makeRaw(bytes: ByteArray): File {
                val f = File(tempDir, "raw_${System.nanoTime()}.dat")
                f.writeBytes(bytes)
                return f
            }

            val zipFile = makeZip("readme.txt" to "hello".toByteArray())
            val apkFile = makeZip("classes.dex" to ByteArray(32), "AndroidManifest.xml" to ByteArray(16))
            val docxFile = makeZip("[Content_Types].xml" to "<Types/>".toByteArray(), "word/document.xml" to "<w:document/>".toByteArray())
            val rarFile = makeRaw(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00, 0x00))
            val sevenZFile = makeRaw(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0x00, 0x04))
            val xzFile = makeRaw(byteArrayOf(0xFD.toByte(), 0x37, 0x7A, 0x58, 0x5A, 0x00, 0x00))
            val bz2File = makeRaw(byteArrayOf(0x42, 0x5A, 0x68, 0x39, 0x31, 0x41))
            val zstFile = makeRaw(byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte(), 0x00))
            val pdfFile = makeRaw("%PDF-1.7\n1 0 obj".toByteArray())
            val pngFile = makeRaw(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00))
            val jpgFile = makeRaw(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
            val gifFile = makeRaw("GIF89a\u0001\u0000".toByteArray())
            val webpFile = makeRaw("RIFF\u0020\u0000\u0000\u0000WEBP".toByteArray())
            val mp4File = makeRaw(byteArrayOf(0x00, 0x00, 0x00, 0x18) + "ftypisom\u0000\u0000\u0002\u0000".toByteArray())
            val mp3File = makeRaw("ID3\u0004\u0000\u0000\u0000".toByteArray())
            val mkvFile = makeRaw(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + "matroska".toByteArray())
            val torrentFile = makeRaw("d8:announce20:http://tracker.local".toByteArray())
            val htmlFile = makeRaw("<!doctype html><html><body>Error</body></html>".toByteArray())
            val unknownBinFile = makeRaw(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(), 0x01, 0x02, 0x03, 0x04))

            val gzPlainBytes = ByteArrayOutputStream().apply {
                GZIPOutputStream(this).use { it.write("plain text inside gzip".toByteArray()) }
            }.toByteArray()
            val gzFile = makeRaw(gzPlainBytes)

            val tarBytes = ByteArray(512).apply {
                "ustar".toByteArray().copyInto(this, destinationOffset = 257)
            }
            val tarGzBytes = ByteArrayOutputStream().apply {
                GZIPOutputStream(this).use { it.write(tarBytes) }
            }.toByteArray()
            val tarGzFile = makeRaw(tarGzBytes)

            assertEquals("downloadfile.zip", FileNameResolver.finalizeDirectFileName("downloadfile.bin", zipFile))
            assertEquals("downloadfile.apk", FileNameResolver.finalizeDirectFileName("downloadfile.bin", apkFile))
            assertEquals("downloadfile.docx", FileNameResolver.finalizeDirectFileName("downloadfile.bin", docxFile))
            assertEquals("bundle.apk", FileNameResolver.finalizeDirectFileName("bundle.zip", apkFile, recheckSniffedContainer = true))
            assertEquals("explicit.zip", FileNameResolver.finalizeDirectFileName("explicit.zip", apkFile, recheckSniffedContainer = false))
            assertEquals("pack.rar", FileNameResolver.finalizeDirectFileName("pack.bin", rarFile))
            assertEquals("987654.7z", FileNameResolver.finalizeDirectFileName("987654", sevenZFile))
            assertEquals("archive.gz", FileNameResolver.finalizeDirectFileName("archive.bin", gzFile))
            assertEquals("archive.tar.gz", FileNameResolver.finalizeDirectFileName("archive.bin", tarGzFile))
            assertEquals("kernel.xz", FileNameResolver.finalizeDirectFileName("kernel.bin", xzFile))
            assertEquals("backup.bz2", FileNameResolver.finalizeDirectFileName("backup.bin", bz2File))
            assertEquals("data.zst", FileNameResolver.finalizeDirectFileName("data.bin", zstFile))
            assertEquals("dl.pdf", FileNameResolver.finalizeDirectFileName("dl.php", pdfFile))
            assertEquals("photo.png", FileNameResolver.finalizeDirectFileName("photo.bin", pngFile))
            assertEquals("photo.jpg", FileNameResolver.finalizeDirectFileName("photo.bin", jpgFile))
            assertEquals("anim.gif", FileNameResolver.finalizeDirectFileName("anim.bin", gifFile))
            assertEquals("img.webp", FileNameResolver.finalizeDirectFileName("img.bin", webpFile))
            assertEquals("clip.mp4", FileNameResolver.finalizeDirectFileName("clip.bin", mp4File))
            assertEquals("song.mp3", FileNameResolver.finalizeDirectFileName("song.bin", mp3File))
            assertEquals("movie.mkv", FileNameResolver.finalizeDirectFileName("movie.bin", mkvFile))
            assertEquals("ubuntu.torrent", FileNameResolver.finalizeDirectFileName("ubuntu.bin", torrentFile))
            assertEquals("page.bin", FileNameResolver.finalizeDirectFileName("page.bin", htmlFile))
            assertEquals("firmware.bin", FileNameResolver.finalizeDirectFileName("firmware.bin", unknownBinFile))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun sanitizeFileNamePreservesLongAndLongExtNames() {
        val longName = "${"a".repeat(120)}.zip"
        val sanitizedLong = FormatUtils.sanitizeFileName(longName, "bin")
        assertTrue("Long filename must keep .zip extension: $sanitizedLong", sanitizedLong.endsWith(".zip"))
        assertFalse(sanitizedLong.endsWith(".bin"))

        assertEquals("linux.torrent", FormatUtils.sanitizeFileName("linux.torrent", "bin"))
        assertEquals("world.mcpack", FormatUtils.sanitizeFileName("world.mcpack", "bin"))
        assertEquals("notes.sqlite3", FormatUtils.sanitizeFileName("notes.sqlite3", "bin"))
        assertEquals("App v1.2.apk", FormatUtils.sanitizeFileName("App v1.2", "apk"))
        assertEquals("my_archive", FormatUtils.sanitizeFileName("my_archive", ""))
    }

    @Test
    fun browserBackNavigationActsLikeRealBrowser() {
        // 1. Priority order: Fullscreen > FindBar > AddressFocus
        assertEquals(
            BrowserNavigation.BackAction.ExitFullscreen,
            BrowserNavigation.decideBackAction(
                fullscreenOpen = true, findBarOpen = true, addressFocused = true, showHome = false,
                historyUrls = listOf("https://a.com", "https://b.com"), currentHistoryIndex = 1,
                webViewCanGoBack = true, hasPendingNavigation = true, hasCommittedPage = true,
                openerTabId = "parent", openerExists = true
            )
        )
        assertEquals(
            BrowserNavigation.BackAction.CloseFindBar,
            BrowserNavigation.decideBackAction(
                fullscreenOpen = false, findBarOpen = true, addressFocused = true, showHome = false,
                historyUrls = listOf("https://a.com"), currentHistoryIndex = 0,
                webViewCanGoBack = true, hasPendingNavigation = false, hasCommittedPage = true,
                openerTabId = null, openerExists = false
            )
        )
        assertEquals(
            BrowserNavigation.BackAction.ClearAddressFocus,
            BrowserNavigation.decideBackAction(
                fullscreenOpen = false, findBarOpen = false, addressFocused = true, showHome = false,
                historyUrls = listOf("https://a.com"), currentHistoryIndex = 0,
                webViewCanGoBack = true, hasPendingNavigation = false, hasCommittedPage = true,
                openerTabId = null, openerExists = false
            )
        )

        // 2. Navigates back in web history instead of jumping to Homepage
        assertEquals(
            BrowserNavigation.BackAction.GoBackInWebView(1),
            BrowserNavigation.decideBackAction(
                fullscreenOpen = false, findBarOpen = false, addressFocused = false, showHome = false,
                historyUrls = listOf("https://a.com", "https://a.com/page2"), currentHistoryIndex = 1,
                webViewCanGoBack = true, hasPendingNavigation = false, hasCommittedPage = true,
                openerTabId = null, openerExists = false
            )
        )

        // 3. Skips `about:blank` placeholder entries when stepping backwards
        assertEquals(
            2,
            BrowserNavigation.resolveBackStep(
                listOf("https://a.com", "about:blank", "https://a.com/final"),
                currentIndex = 2
            )
        )
        assertNull(BrowserNavigation.resolveBackStep(listOf("about:blank", "https://a.com"), currentIndex = 1))

        // 4. Respects SPA pushState (`webViewCanGoBack = true`) even if snapshot history lags
        assertEquals(
            BrowserNavigation.BackAction.GoBackInWebView(1),
            BrowserNavigation.decideBackAction(
                fullscreenOpen = false, findBarOpen = false, addressFocused = false, showHome = false,
                historyUrls = listOf("https://app.example/feed"), currentHistoryIndex = 0,
                webViewCanGoBack = true, hasPendingNavigation = false, hasCommittedPage = true,
                openerTabId = null, openerExists = false
            )
        )

        // 5. Cancels pending slow load on an already-committed single page before leaving page
        assertEquals(
            BrowserNavigation.BackAction.StopPendingLoad,
            BrowserNavigation.decideBackAction(
                fullscreenOpen = false, findBarOpen = false, addressFocused = false, showHome = false,
                historyUrls = listOf("https://a.com"), currentHistoryIndex = 0,
                webViewCanGoBack = false, hasPendingNavigation = true, hasCommittedPage = true,
                openerTabId = null, openerExists = false
            )
        )

        // 6. Closes child tab back to parent tab when opened via link/window
        assertEquals(
            BrowserNavigation.BackAction.CloseChildTab("tab-parent"),
            BrowserNavigation.decideBackAction(
                fullscreenOpen = false, findBarOpen = false, addressFocused = false, showHome = false,
                historyUrls = listOf("https://child.example"), currentHistoryIndex = 0,
                webViewCanGoBack = false, hasPendingNavigation = false, hasCommittedPage = true,
                openerTabId = "tab-parent", openerExists = true
            )
        )

        // 7. Returns to Homepage ONLY when at root of a non-child tab
        assertEquals(
            BrowserNavigation.BackAction.ReturnToHome,
            BrowserNavigation.decideBackAction(
                fullscreenOpen = false, findBarOpen = false, addressFocused = false, showHome = false,
                historyUrls = listOf("https://a.com"), currentHistoryIndex = 0,
                webViewCanGoBack = false, hasPendingNavigation = false, hasCommittedPage = true,
                openerTabId = null, openerExists = false
            )
        )
        assertEquals(
            BrowserNavigation.BackAction.ReturnToHome,
            BrowserNavigation.decideBackAction(
                fullscreenOpen = false, findBarOpen = false, addressFocused = false, showHome = false,
                historyUrls = listOf("https://child.example"), currentHistoryIndex = 0,
                webViewCanGoBack = false, hasPendingNavigation = false, hasCommittedPage = true,
                openerTabId = "closed-parent", openerExists = false
            )
        )
    }


    @Test
    fun bailoaderV9SegmentFilteringAndManifestSniffingWork() {
        // Tiny fMP4/CMAF init & segment URLs must be rejected by VideoSniffer
        assertTrue(com.mdm.android.browser.VideoSniffer.isPreviewMediaUrl("https://cdn.example.com/hls/init.mp4"))
        assertTrue(com.mdm.android.browser.VideoSniffer.isPreviewMediaUrl("https://cdn.example.com/v/seg_0001.mp4"))
        assertTrue(com.mdm.android.browser.VideoSniffer.isPreviewMediaUrl("https://cdn.example.com/v/chunk-042.m4s"))
        assertTrue(com.mdm.android.browser.VideoSniffer.isPreviewMediaUrl("https://cdn.example.com/thumbs/preview_loop.mp4"))
        assertFalse(com.mdm.android.browser.VideoSniffer.isPreviewMediaUrl("https://cdn.example.com/movies/full_movie_1080p.mp4"))
        assertFalse(com.mdm.android.browser.VideoSniffer.isPreviewMediaUrl("https://cdn.example.com/hls/master.m3u8"))

        // Extensionless HLS/DASH manifests detected by response body head bytes
        assertEquals(
            true to false,
            VideoResolver.detectManifestContent(
                "application/octet-stream",
                "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6".toByteArray()
            )
        )
        assertEquals(
            false to true,
            VideoResolver.detectManifestContent(
                "application/octet-stream",
                "<?xml version=\"1.0\"?><MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\">".toByteArray()
            )
        )
        assertEquals(
            false to false,
            VideoResolver.detectManifestContent(
                "video/mp4",
                byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
            )
        )
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.set(target, value)
    }
}
