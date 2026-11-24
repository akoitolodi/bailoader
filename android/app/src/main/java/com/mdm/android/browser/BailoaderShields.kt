package com.mdm.android.browser

import java.net.URI
import java.net.URLEncoder

enum class CookieBlockMode(val label: String, val description: String) {
    BLOCK_THIRD_PARTY("Block 3rd-Party", "Blocks cross-site tracking cookies (Brave default)"),
    BLOCK_ALL("Block All Cookies", "Strict mode: blocks all site cookies"),
    ALLOW_ALL("Allow All Cookies", "Allows all cookies (use if a site login breaks)")
}

enum class SearchEngine(val label: String, private val template: String) {
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q=%s"),
    BRAVE("Brave Search", "https://search.brave.com/search?q=%s"),
    GOOGLE("Google", "https://www.google.com/search?q=%s"),
    STARTPAGE("Startpage", "https://www.startpage.com/do/search?q=%s");

    fun buildQueryUrl(query: String): String {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return template.replace("%s", encoded)
    }
}

data class ShieldConfig(
    val shieldsEnabled: Boolean = true,
    val blockAdsAndTrackers: Boolean = true,
    val hideCookieBanners: Boolean = true,
    val cookieMode: CookieBlockMode = CookieBlockMode.BLOCK_THIRD_PARTY,
    val upgradeHttps: Boolean = true,
    val stripTrackingParams: Boolean = true,
    val blockFingerprintingAndPopups: Boolean = true,
    val searchEngine: SearchEngine = SearchEngine.DUCKDUCKGO,
    val disabledDomains: Set<String> = emptySet()
) {
    fun isUpForHost(host: String?): Boolean {
        if (!shieldsEnabled) return false
        val normalized = host?.lowercase()?.removePrefix("www.") ?: return true
        return normalized !in disabledDomains
    }
}

/**
 * Brave-inspired privacy & ad-blocking engine ("Bailoader Shields"):
 * - Blocks 260+ ad, video-ad (IMA/VAST/VPAID), tracker, telemetry, popunder, session-replay, and crypto-miner hosts
 * - Blocks ad/tracker URL path patterns
 * - Strips URL tracking parameters (`utm_*`, `fbclid`, `gclid`, `si`, `igshid`, etc.)
 * - Upgrades insecure `http://` navigations to `https://`
 * - Enforces 3rd-party or strict cookie blocking
 * - Injects cosmetic CSS hiding ad slots & cookie consent walls, plus anti-fingerprinting & popunder blocking
 */
object BailoaderShields {

    private val BLOCKED_HOSTS = setOf(
        // Major Display & Video Ad Networks (Google IMA / DoubleClick / VAST / VPAID)
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "pagead2.googlesyndication.com", "tpc.googlesyndication.com",
        "video-ad-stats.googlesyndication.com", "imasdk.googleapis.com",
        "2mdn.net", "gcdn.2mdn.net", "s0.2mdn.net", "redirector.gvt1.com",
        "ads.youtube.com", "ad.doubleclick.net", "securepubads.g.doubleclick.net",
        "pubads.g.doubleclick.net", "adclick.g.doubleclick.net",
        "googleads.g.doubleclick.net", "googleads4.g.doubleclick.net",
        "partner.googleadservices.com", "fundingchoicesmessages.google.com",
        "amazon-adsystem.com", "aax.amazon-adsystem.com", "fls-na.amazon-adsystem.com",
        "adnxs.com", "ib.adnxs.com", "rubiconproject.com", "fastlane.rubiconproject.com",
        "pubmatic.com", "ads.pubmatic.com", "openx.net", "casalemedia.com", "indexww.com",
        "criteo.com", "criteo.net", "bidswitch.net", "smartadserver.com", "yieldmo.com",
        "sharethrough.com", "triplelift.com", "33across.com", "sonobi.com", "spotxchange.com",
        "spotx.tv", "fwmrm.net", "v.fwmrm.net", "freewheel.tv", "stickyadstv.com", "ads.stickyadstv.com",
        "teads.tv", "sync.teads.tv", "vidazoo.com", "vdo.ai", "brid.tv", "jwpltx.com",
        "adswizz.com", "tritondigital.com", "tubemogul.com", "adap.tv", "liverail.com",
        "celtra.com", "extremereach.io", "ad-delivery.net", "streamad.net",
        "outbrain.com", "widgets.outbrain.com", "taboola.com", "cdn.taboola.com",
        "trc.taboola.com", "mgid.com", "revcontent.com", "zergnet.com", "zemanta.com",
        "adroll.com", "advertising.com", "adcolony.com", "applovin.com", "unityads.unity3d.com",
        "vungle.com", "ironsrc.com", "inmobi.com", "mopub.com", "flurry.com", "tapjoy.com",
        "chartboost.com", "medianet.com", "media.net", "contextual.media.net", "adform.net",
        "adsrvr.org", "mathtag.com", "rlcdn.com", "bluekai.com", "demdex.net", "krxd.net",
        "everesttech.net", "sizmek.com", "serving-sys.com", "flashtalking.com", "innovid.com",
        "moatads.com", "doubleverify.com", "adsafeprotected.com", "iasds01.com", "gumgum.com",
        "lijit.com", "sovrn.com", "kargo.com", "nativo.com", "connatix.com", "primis.tech",
        "aniview.com", "springserve.com", "lkqd.net", "brightroll.com", "tremorhub.com",
        // Social Ad Subdomains
        "ads.tiktok.com", "ads-sg.tiktok.com", "v16-ad.tiktokcdn.com",
        "ads.instagram.com", "ads.reddit.com", "ads.twitch.tv",
        // Popunder / Aggressive Mobile & Streaming Video Ads
        "popads.net", "popcash.net", "propellerads.com", "propellerclick.com", "onclickads.net",
        "onclickmax.com", "adsterra.com", "highperformanceformat.com", "profitablegatecpm.com",
        "exoclick.com", "exosrv.com", "realsrv.com", "juicyads.com", "trafficjunky.net",
        "trafficjunky.com", "trafficfactory.biz", "trafficstars.com", "admaven.com",
        "hilltopads.net", "clickadu.com", "adcash.com", "zeropark.com", "richpush.co",
        "evadav.com", "pushame.com", "tsyndicate.com", "syndication.exdynsrv.com",
        "a.realsrv.com", "acscdn.com", "alwingulla.com", "betterbannerscloud.com",
        "dolohen.com", "go.onclasrv.com", "oclasrv.com", "pemsrv.com",
        // Analytics, Telemetry, Session Replay & Fingerprinting
        "google-analytics.com", "ssl.google-analytics.com", "www.google-analytics.com",
        "analytics.google.com", "googletagmanager.com", "googletagservices.com",
        "stats.g.doubleclick.net", "connect.facebook.net", "pixel.facebook.com",
        "an.facebook.com", "analytics.tiktok.com", "business-api.tiktok.com",
        "ads-twitter.com", "analytics.twitter.com", "static.ads-twitter.com",
        "bat.bing.com", "clarity.ms", "c.bing.com", "scorecardresearch.com",
        "sb.scorecardresearch.com", "quantserve.com", "pixel.quantserve.com", "chartbeat.com",
        "static.chartbeat.com", "ping.chartbeat.net", "hotjar.com", "static.hotjar.com",
        "script.hotjar.com", "vars.hotjar.com", "fullstory.com", "rs.fullstory.com",
        "mouseflow.com", "crazyegg.com", "luckyorange.com", "inspectlet.com", "smartlook.com",
        "logrocket.io", "cdn.lr-ingest.io", "mixpanel.com", "api.mixpanel.com", "cdn.mxpnl.com",
        "segment.io", "api.segment.io", "cdn.segment.com", "amplitude.com", "api.amplitude.com",
        "heapanalytics.com", "cdn.heapanalytics.com", "kissmetrics.com", "optimizely.com",
        "cdn.optimizely.com", "omtrdc.net", "2o7.net", "newrelic.com", "bam.nr-data.net",
        "js-agent.newrelic.com", "bugsnag.com", "sentry.io", "browser.sentry-cdn.com",
        "datadoghq-browser-agent.com", "branch.io", "app.link", "adjust.com", "appsflyer.com",
        "kochava.com", "singular.net", "onesignal.com", "braze.com", "klaviyo.com",
        "js.hs-analytics.net", "js.hs-scripts.com", "js.hscollectedforms.net",
        "marketo.net", "munchkin.marketo.net", "pardot.com", "pi.pardot.com", "snap.licdn.com",
        "px.ads.linkedin.com", "tr.snapchat.com", "sc-static.net", "ct.pinterest.com",
        "alb.reddit.com", "events.redditmedia.com", "pixel.redditmedia.com",
        "fpjs.io", "api.fpjs.io", "fingerprintjs.com", "cdn.cookielaw.org", "geolocation.onetrust.com",
        "consent.cookiebot.com", "consentcdn.cookiebot.com", "quantcast.mgr.consensu.org",
        "cmp.quantcast.com", "cdn.privacy-mgmt.com",
        // Crypto Miners
        "coinhive.com", "coin-hive.com", "authedmine.com", "cryptoloot.pro", "minero.cc",
        "webminepool.com", "monerominer.rocks", "jsecoin.com"
    )

    private val BLOCKED_URL_PATTERNS = listOf(
        "/pagead/", "/gampad/", "/adserver/", "/adservice/", "/ads/js/", "/ad_banner", "/popunder",
        "/vast/", "/vpaid/", "/preroll/", "/midroll/", "/postroll/", "/adtag", "vast.xml", "ima3.js",
        "adsbygoogle.js", "fbevents.js", "gtag/js", "gtm.js", "analytics.js",
        "prebid.js", "gpt.js", "pubads_impl", "pixel.gif", "/tr?id=", "/collect?v=",
        "beacon.min.js", "sentry.min.js", "/track.js", "/tracker.js"
    )

    private val TRACKING_QUERY_PARAMS = setOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id",
        "utm_cid", "utm_reader", "utm_name", "utm_social", "utm_social-type",
        "fbclid", "gclid", "gclsrc", "dclid", "yclid", "msclkid", "twclid", "ttclid",
        "igshid", "igsh", "si", "mc_cid", "mc_eid", "mkt_tok", "_hsenc", "_hsmi",
        "ref_src", "ref_url", "spm", "scm", "wickedid", "oly_anon_id", "oly_enc_id",
        "vero_id", "nr_email_referer", "_openstat", "s_cid", "icid", "rb_clickid",
        "epik", "pp", "feature"
    )

    fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return runCatching { URI(url).host?.lowercase() }.getOrNull()
    }

    /**
     * Unconditional ad/tracker/video-ad-server check (independent of per-site Shields settings),
     * used by both Shields blocking and [VideoSniffer] so ad creatives never pollute the download panel.
     */
    fun matchAdOrTrackerHost(requestUrl: String): String? {
        val reqUri = runCatching { URI(requestUrl) }.getOrNull() ?: return null
        val reqHost = reqUri.host?.lowercase() ?: return null

        // 1. Exact or subdomain match against 260+ ad/video-ad/tracker hosts
        var candidate = reqHost
        while (candidate.isNotEmpty()) {
            if (candidate in BLOCKED_HOSTS) {
                return candidate
            }
            val dot = candidate.indexOf('.')
            if (dot < 0) break
            candidate = candidate.substring(dot + 1)
        }

        // 2. Heuristic ad/tracker subdomain prefixes (e.g. ads.example.com, adserver.example.com)
        if (reqHost.startsWith("ads.") || reqHost.startsWith("ad.") ||
            reqHost.startsWith("adserver.") || reqHost.startsWith("adservice.") ||
            reqHost.startsWith("adcdn.") || reqHost.startsWith("admedia.") ||
            reqHost.startsWith("advideo.") || reqHost.startsWith("vast.") ||
            reqHost.startsWith("metrics.") || reqHost.startsWith("telemetry.") ||
            reqHost.startsWith("pixel.") || reqHost.startsWith("track.") ||
            reqHost.startsWith("tracker.")
        ) {
            return reqHost
        }

        // 3. URL path/script patterns
        val lower = requestUrl.lowercase()
        for (pattern in BLOCKED_URL_PATTERNS) {
            if (lower.contains(pattern)) {
                return reqHost
            }
        }
        return null
    }

    /**
     * Returns the matched blocked domain/reason if [requestUrl] should be blocked by Bailoader Shields,
     * or `null` if allowed.
     */
    fun matchBlockedReason(
        requestUrl: String,
        pageUrl: String,
        config: ShieldConfig
    ): String? {
        if (!config.blockAdsAndTrackers) return null
        val pageHost = extractHost(pageUrl)
        if (!config.isUpForHost(pageHost)) return null

        // Never block the main page's own exact URL
        if (requestUrl == pageUrl) return null

        return matchAdOrTrackerHost(requestUrl)
    }

    /**
     * Strips marketing/tracking query parameters (Brave URL cleaning) while preserving video IDs
     * and signed stream tokens.
     */
    fun cleanTrackingParams(rawUrl: String, config: ShieldConfig): String {
        if (!config.shieldsEnabled || !config.stripTrackingParams) return rawUrl
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return rawUrl
        if (!config.isUpForHost(uri.host)) return rawUrl
        val rawQuery = uri.rawQuery ?: return rawUrl
        val kept = rawQuery.split('&').filter { pair ->
            val key = pair.substringBefore('=').lowercase()
            key.isNotEmpty() && key !in TRACKING_QUERY_PARAMS
        }
        if (kept.size == rawQuery.split('&').size) return rawUrl
        val base = rawUrl.substringBefore('?')
        val frag = uri.rawFragment?.let { "#$it" }.orEmpty()
        return if (kept.isEmpty()) "$base$frag" else "$base?${kept.joinToString("&")}$frag"
    }

    /**
     * Upgrades plain `http://` external URLs to `https://` (Brave HTTPS Upgrade),
     * skipping local/LAN addresses.
     */
    fun maybeUpgradeToHttps(rawUrl: String, config: ShieldConfig): String {
        if (!config.shieldsEnabled || !config.upgradeHttps) return rawUrl
        if (!rawUrl.startsWith("http://", ignoreCase = true)) return rawUrl
        val host = extractHost(rawUrl) ?: return rawUrl
        if (!config.isUpForHost(host)) return rawUrl
        if (host == "localhost" || host == "127.0.0.1" || host.startsWith("192.168.") ||
            host.startsWith("10.") || host.endsWith(".local")
        ) {
            return rawUrl
        }
        return "https://" + rawUrl.substring("http://".length)
    }

    /**
     * Returns JavaScript implementing Brave-style cosmetic ad & cookie-banner hiding,
     * Global Privacy Control (GPC), tracker `sendBeacon` blocking, popunder blocking,
     * and lightweight fingerprint noise.
     */
    fun buildInjectionScript(config: ShieldConfig, pageHost: String?): String {
        if (!config.isUpForHost(pageHost)) return ""
        val selectors = buildList {
            if (config.blockAdsAndTrackers) {
                add("ins.adsbygoogle, [id^=\"google_ads_\"], [id^=\"div-gpt-ad\"], [data-ad-slot], [data-google-query-id]")
                add(".adsbygoogle, .ad-container, .ad-banner, .ad-wrapper, .sponsored-ad, .OUTBRAIN, .trc_rbox, .taboola-container, #taboola-below-article-thumbnails")
            }
            if (config.hideCookieBanners) {
                add("#onetrust-banner-sdk, #onetrust-consent-sdk, .qc-cmp2-container, .fc-consent-root, #CybotCookiebotDialog, .cc-window, .cookie-consent-banner, #cookie-notice, #cookie-banner, [aria-label*=\"cookie\" i][role=\"dialog\"]")
            }
        }
        val hideCosmetic = selectors.isNotEmpty()
        val cssSelectorsEscaped = selectors.joinToString(",").replace("'", "\\'")
        val antiFp = config.blockFingerprintingAndPopups
        return """
            (function() {
              if (window.__bailoaderShieldsApplied) return;
              window.__bailoaderShieldsApplied = true;

              if ($hideCosmetic) {
                try {
                  var css = '$cssSelectorsEscaped' + ' { display: none !important; visibility: hidden !important; opacity: 0 !important; pointer-events: none !important; }';
                  var style = document.createElement('style');
                  style.id = 'bailoader-shields-css';
                  style.textContent = css;
                  (document.head || document.documentElement).appendChild(style);
                } catch (e) {}
              }

              if ($antiFp) {
                try {
                  // Global Privacy Control (GPC) & Do Not Track
                  Object.defineProperty(navigator, 'globalPrivacyControl', { get: function() { return true; }, configurable: true });
                  Object.defineProperty(navigator, 'doNotTrack', { get: function() { return '1'; }, configurable: true });
                } catch (e) {}

                try {
                  // Block tracker sendBeacon calls
                  if (navigator.sendBeacon) {
                    var origBeacon = navigator.sendBeacon.bind(navigator);
                    navigator.sendBeacon = function(url, data) {
                      if (typeof url === 'string' && /(google-analytics|doubleclick|facebook|hotjar|segment|mixpanel|amplitude|clarity|taboola|outbrain|pixel|track|collect)/i.test(url)) {
                        return true;
                      }
                      return origBeacon(url, data);
                    };
                  }
                } catch (e) {}

                try {
                  // Block popunder ad windows
                  var origOpen = window.open;
                  window.open = function(url) {
                    if (typeof url === 'string' && /(popads|popcash|propeller|exoclick|juicyads|adsterra|clickadu|doubleclick|googlesyndication|admaven|hilltopads|onclasrv)/i.test(url)) {
                      return null;
                    }
                    return origOpen.apply(this, arguments);
                  };
                } catch (e) {}

                try {
                  // Mild hardware fingerprinting reduction (Brave farbling-style)
                  if (navigator.deviceMemory) {
                    Object.defineProperty(navigator, 'deviceMemory', { get: function() { return 4; }, configurable: true });
                  }
                } catch (e) {}
              }
            })();
        """.trimIndent()
    }
}
