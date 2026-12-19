package com.mdm.android.browser

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.mdm.android.R
import com.mdm.android.engine.DownloadRepository
import com.mdm.android.engine.FileNameResolver
import com.mdm.android.engine.ResolvedMedia
import com.mdm.android.engine.SniffedKind
import com.mdm.android.engine.SniffedMedia
import com.mdm.android.engine.VideoResolver
import com.mdm.android.ui.components.QualityPickerSheet
import com.mdm.android.ui.theme.MdmCyan
import com.mdm.android.ui.theme.MdmEmerald
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.UUID

private data class QuickBookmark(val name: String, val subtitle: String, val url: String)

private val QUICK_BOOKMARKS = listOf(
    QuickBookmark("YouTube", "1080p / 4K / MP3", "https://m.youtube.com"),
    QuickBookmark("TikTok", "Auto-Detect Clips", "https://www.tiktok.com"),
    QuickBookmark("Facebook", "Reels & Watch", "https://m.facebook.com/watch"),
    QuickBookmark("Vimeo", "HD & HLS Streams", "https://vimeo.com"),
    QuickBookmark("Archive.org", "ZIP / ISO / Videos", "https://archive.org"),
    QuickBookmark("HLS Test Player", "Test Auto-Detect", "https://hlsjs.video-dev.org/demo/")
)

private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

internal class BrowserTabState(
    val id: String = UUID.randomUUID().toString(),
    val isIncognito: Boolean = false,
    val openerTabId: String? = null
) {
    var showHome by mutableStateOf(true)
    var addressText by mutableStateOf("")
    var url by mutableStateOf("")
    var title by mutableStateOf(if (isIncognito) "Incognito Tab" else "New Tab")
    var progress by mutableIntStateOf(0)
    var isLoading by mutableStateOf(false)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var hasCommittedPage by mutableStateOf(false)
    var pendingNavigationUrl by mutableStateOf<String?>(null)
    var canReturnFromHome by mutableStateOf(false)
    var desktopMode by mutableStateOf(false)
    var blockedCount by mutableIntStateOf(0)
    val blockedDomains = mutableStateListOf<String>()
    val detectedMedia = mutableStateListOf<SniffedMedia>()
    var autoPoppedForUrl: String? = null
    var lastUpgradedHost: String? = null
    var webView: WebView? = null

    // Volatile mirrors read off main thread (Chromium IO & JavaBridge)
    @Volatile var vUrl: String = ""
    @Volatile var vTitle: String = ""
    @Volatile var vDesktop: Boolean = false
}

internal interface BrowserUiCallbacks {
    val isAddressFocused: Boolean
    val isPickerOpen: Boolean
    fun openQualityPicker(media: SniffedMedia, forceYtdlp: Boolean = false)
    fun onShowFullscreen(view: View?, callback: WebChromeClient.CustomViewCallback?)
    fun onHideFullscreen()
    fun onOpenInNewTab(url: String, incognito: Boolean, openerTabId: String? = null)
    fun onCloseEmptyDownloadTab(tabId: String)
    fun onLongPressTarget(target: LongPressTarget)
}

/**
 * Activity-scoped browser session so switching between Browser, Downloads, and Settings tabs
 * keeps all open Normal & Incognito tabs, live WebViews, scroll positions, and detected media
 * intact instead of destroying and resetting them.
 */
object BrowserSession {
    internal val tabs = mutableStateListOf(BrowserTabState(isIncognito = false))
    internal var activeTabId by mutableStateOf(tabs.first().id)
    internal val httpsFallbackHosts: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    internal val incognitoVisitedUrls: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    @Volatile internal var shieldConfig: ShieldConfig = ShieldConfig()
    @Volatile internal var autoPopup: Boolean = false
    @Volatile internal var callbacks: BrowserUiCallbacks? = null

    internal fun activeTab(): BrowserTabState =
        tabs.firstOrNull { it.id == activeTabId } ?: tabs.first()

    fun destroyAll() {
        val hadIncognito = tabs.any { it.isIncognito }
        tabs.forEach { t ->
            t.webView?.apply {
                (parent as? ViewGroup)?.removeView(this)
                if (t.isIncognito) {
                    clearCache(true)
                    clearHistory()
                    clearFormData()
                }
                destroy()
            }
            t.webView = null
        }
        if (hadIncognito) {
            BrowserStore.clearIncognitoSessionData(incognitoVisitedUrls.toSet(), hasOpenNormalPages = false)
            incognitoVisitedUrls.clear()
        }
        callbacks = null
        tabs.clear()
        val fresh = BrowserTabState(isIncognito = false)
        tabs.add(fresh)
        activeTabId = fresh.id
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SnifferBrowserScreen(
    onOpenDownloadsTab: () -> Unit,
    pendingOpenUrl: String? = null,
    onConsumedOpenUrl: () -> Unit = {}
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    val settings by DownloadRepository.settings.collectAsState()
    val shieldConfig by BrowserStore.shieldConfig.collectAsState()
    val totalBlocked by BrowserStore.totalBlocked.collectAsState()
    val bookmarks by BrowserStore.bookmarks.collectAsState()
    val history by BrowserStore.history.collectAsState()

    // Multi-tab state hosted in BrowserSession (survives bottom-nav switches!)
    val tabs = BrowserSession.tabs
    val activeTab = BrowserSession.activeTab()

    // Browser sheets & overlays
    var showMenu by remember { mutableStateOf(false) }
    var showShieldsSheet by remember { mutableStateOf(false) }
    var showTabsSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showFindBar by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var showDetectedListSheet by remember { mutableStateOf(false) }
    var longPressTarget by remember { mutableStateOf<LongPressTarget?>(null) }
    var isAddressFocused by remember { mutableStateOf(false) }

    // Fullscreen HTML5 video overlay
    var fullscreenView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

    // Active Download / Quality Picker state
    var pickerTarget by remember { mutableStateOf<SniffedMedia?>(null) }
    var pickerLoading by remember { mutableStateOf(false) }
    var pickerResolved by remember { mutableStateOf<ResolvedMedia?>(null) }
    var pickerError by remember { mutableStateOf<String?>(null) }

    fun mediaPriority(kind: SniffedKind): Int = when (kind) {
        SniffedKind.VIDEO_PAGE -> 0
        SniffedKind.HLS -> 1
        SniffedKind.DASH -> 2
        SniffedKind.DIRECT_VIDEO -> 3
        SniffedKind.DIRECT_AUDIO -> 4
        SniffedKind.DIRECT_FILE -> 5
    }

    fun isGenericMediaTitle(t: String): Boolean {
        val trimmed = t.trim()
        return trimmed.isEmpty() ||
            trimmed.equals("Incognito Tab", ignoreCase = true) ||
            trimmed.equals("New Tab", ignoreCase = true) ||
            trimmed.equals("Video Page", ignoreCase = true) ||
            trimmed.equals("Detected Video", ignoreCase = true)
    }

    fun addDetected(tab: BrowserTabState, media: SniffedMedia, allowPrefetch: Boolean = true) {
        // Defense-in-depth: never let an ad creative or silent hover preview into the download list
        if (media.kind != SniffedKind.DIRECT_FILE &&
            (VideoSniffer.isAdRequest(media.url) || VideoSniffer.isPreviewMediaUrl(media.url))
        ) {
            return
        }

        val existingIdx = tab.detectedMedia.indexOfFirst { it.url == media.url }
        if (existingIdx >= 0) {
            val prev = tab.detectedMedia[existingIdx]
            val mergedHeaders = VideoSniffer.mergeHeaders(prev.headers, media.headers)
            val betterTitle = if (isGenericMediaTitle(prev.pageTitle) && !isGenericMediaTitle(media.pageTitle)) {
                media.pageTitle
            } else {
                prev.pageTitle
            }
            val updated = prev.copy(
                pageTitle = betterTitle,
                headers = mergedHeaders,
                pageUrl = media.pageUrl.ifBlank { prev.pageUrl }
            )
            if (updated != prev) {
                tab.detectedMedia[existingIdx] = updated
            }
            if (allowPrefetch && tab.id == BrowserSession.activeTabId && existingIdx == 0) {
                VideoResolver.prefetchSniffed(context, updated)
            }
            return
        }

        fun isLikelyMasterHls(m: SniffedMedia): Boolean {
            if (m.kind != SniffedKind.HLS) return false
            val u = m.url.lowercase()
            return u.contains("master") || u.contains("playlist.m3u8") || u.contains("index.m3u8")
        }
        val newPrio = mediaPriority(media.kind)
        val newIsMaster = isLikelyMasterHls(media)
        val insertIdx = tab.detectedMedia.indexOfFirst { cur ->
            val curPrio = mediaPriority(cur.kind)
            curPrio > newPrio || (curPrio == newPrio && newIsMaster && !isLikelyMasterHls(cur))
        }
        if (insertIdx >= 0) {
            tab.detectedMedia.add(insertIdx, media)
        } else {
            tab.detectedMedia.add(media)
        }
        if (tab.detectedMedia.size > 25) {
            tab.detectedMedia.removeAt(tab.detectedMedia.lastIndex)
        }
        // Silently pre-warm quality resolutions for the top detected media of the active tab
        // so tapping "Download Video" opens the Download panel instantly!
        if (allowPrefetch && tab.id == BrowserSession.activeTabId && tab.detectedMedia.firstOrNull()?.url == media.url) {
            VideoResolver.prefetchSniffed(context, media)
        }
    }

    fun openQualityPicker(media: SniffedMedia, forceYtdlp: Boolean = false, bypassCache: Boolean = false) {
        pickerTarget = media
        pickerLoading = true
        pickerResolved = null
        pickerError = null
        scope.launch {
            val res = VideoResolver.resolveSniffed(
                context,
                media,
                forceYtdlp = forceYtdlp,
                bypassCache = bypassCache
            )
            pickerLoading = false
            res.onSuccess { pickerResolved = it }
                .onFailure { pickerError = VideoResolver.formatUserError(it.message) }
        }
    }

    fun applyCookiePolicy(wv: WebView, isIncognito: Boolean, cfg: ShieldConfig, host: String?) {
        val cm = CookieManager.getInstance()
        val shieldsUp = cfg.isUpForHost(host)
        when {
            !shieldsUp || cfg.cookieMode == CookieBlockMode.ALLOW_ALL -> {
                // Allow 1st-party + embedded 3rd-party player cookies (wiped on Incognito tab close)
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(wv, true)
            }
            cfg.cookieMode == CookieBlockMode.BLOCK_THIRD_PARTY -> {
                // Brave default in both Normal & Incognito: allow 1st-party session/age/CSRF cookies, block 3rd-party trackers
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(wv, false)
            }
            else -> {
                // Strict BLOCK_ALL mode (user explicitly requested zero cookies)
                cm.setAcceptCookie(isIncognito && false)
                cm.setAcceptThirdPartyCookies(wv, false)
            }
        }
    }

    fun maybeUpgradeSafe(tab: BrowserTabState, rawUrl: String, cfg: ShieldConfig): String {
        val host = BailoaderShields.extractHost(rawUrl)
        if (host != null && host in BrowserSession.httpsFallbackHosts) {
            return rawUrl
        }
        val upgraded = BailoaderShields.maybeUpgradeToHttps(rawUrl, cfg)
        if (upgraded != rawUrl && host != null) {
            tab.lastUpgradedHost = host
        }
        return upgraded
    }

    fun syncNavState(tab: BrowserTabState, view: WebView?) {
        if (view == null) {
            tab.canGoBack = false
            tab.canGoForward = false
            return
        }
        val list = view.copyBackForwardList()
        val urls = buildList(list.size) {
            for (i in 0 until list.size) {
                add(list.getItemAtIndex(i)?.url.orEmpty())
            }
        }
        tab.canGoBack = BrowserNavigation.resolveBackStep(urls, list.currentIndex) != null || view.canGoBack()
        tab.canGoForward = view.canGoForward()
    }

    fun buildWebViewForTab(tab: BrowserTabState): WebView {
        tab.webView?.let { return it }
        val defaultUa = VideoSniffer.cleanUserAgent(WebSettings.getDefaultUserAgent(context))
        val wv = WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            getSettings().apply {
                javaScriptEnabled = true
                domStorageEnabled = true // cleared via WebStorage.deleteAllData() when Incognito closes
                @Suppress("DEPRECATION")
                databaseEnabled = !tab.isIncognito
                cacheMode = WebSettings.LOAD_DEFAULT // cleared via clearCache(true) when Incognito closes
                mediaPlaybackRequiresUserGesture = false
                allowContentAccess = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = if (tab.desktopMode) DESKTOP_UA else defaultUa
            }
            applyCookiePolicy(this, tab.isIncognito, BrowserSession.shieldConfig, null)

            // Long-press any link or image to download with Bailoader, open in new/Incognito tab, or copy URL
            setOnLongClickListener { view ->
                val web = view as? WebView ?: return@setOnLongClickListener false
                val hit = web.hitTestResult
                when (hit.type) {
                    WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                        val u = hit.extra
                        if (!u.isNullOrBlank() && u.startsWith("http", true)) {
                            BrowserSession.callbacks?.onLongPressTarget(LongPressTarget(u, isImage = false))
                            return@setOnLongClickListener true
                        }
                    }
                    WebView.HitTestResult.IMAGE_TYPE -> {
                        val u = hit.extra
                        if (!u.isNullOrBlank() && u.startsWith("http", true)) {
                            BrowserSession.callbacks?.onLongPressTarget(LongPressTarget(u, isImage = true))
                            return@setOnLongClickListener true
                        }
                    }
                    WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                        val fallbackImg = hit.extra
                        val handler = Handler(Looper.getMainLooper()) { m ->
                            val linkUrl = m.data.getString("url")
                            val imgUrl = m.data.getString("src") ?: fallbackImg
                            val chosen = linkUrl?.takeIf { it.startsWith("http", true) }
                                ?: imgUrl?.takeIf { it.startsWith("http", true) }
                            if (chosen != null) {
                                BrowserSession.callbacks?.onLongPressTarget(
                                    LongPressTarget(chosen, isImage = chosen == imgUrl && linkUrl.isNullOrBlank())
                                )
                            }
                            true
                        }
                        web.requestFocusNodeHref(Message.obtain(handler))
                        return@setOnLongClickListener true
                    }
                }
                false
            }

            val jsBridge = object {
                @JavascriptInterface
                fun onMediaUrl(url: String, kindHint: String, pageUrl: String, title: String) {
                    val ua = if (tab.vDesktop) DESKTOP_UA else defaultUa
                    val sniffed = VideoSniffer.classifyNetworkRequest(
                        requestUrl = url,
                        pageUrl = pageUrl,
                        pageTitle = title,
                        requestHeaders = emptyMap(),
                        userAgent = ua
                    ) ?: return
                    post { addDetected(tab, sniffed) }
                }

                @JavascriptInterface
                fun onVideoPlaying(pageUrl: String, title: String) {
                    val ua = if (tab.vDesktop) DESKTOP_UA else defaultUa
                    val autoPopup = BrowserSession.autoPopup
                    post {
                        if (tab.isIncognito && pageUrl.startsWith("http", true)) {
                            BrowserSession.incognitoVisitedUrls.add(pageUrl)
                        }
                        val cb = BrowserSession.callbacks
                        val canonical = VideoSniffer.detectCanonicalVideoPage(pageUrl, title, ua)
                        if (canonical != null) {
                            addDetected(tab, canonical)
                        } else if (tab.detectedMedia.isEmpty() && !VideoSniffer.isBareFeedOrSearchPage(pageUrl)) {
                            // Universal fallback for unlisted video sites using MSE blob: streams
                            addDetected(
                                tab,
                                SniffedMedia(
                                    url = pageUrl,
                                    pageUrl = pageUrl,
                                    pageTitle = VideoSniffer.cleanDetectedTitle(title, tab.vTitle.ifBlank { "Video Page" }),
                                    mimeType = "text/html",
                                    kind = SniffedKind.VIDEO_PAGE,
                                    headers = VideoSniffer.buildHeaders(pageUrl, pageUrl, emptyMap(), ua)
                                )
                            )
                        }
                        if (autoPopup &&
                            cb != null &&
                            tab.id == BrowserSession.activeTabId &&
                            tab.detectedMedia.isNotEmpty() &&
                            tab.autoPoppedForUrl != pageUrl &&
                            !cb.isPickerOpen
                        ) {
                            tab.autoPoppedForUrl = pageUrl
                            cb.openQualityPicker(tab.detectedMedia.first())
                        }
                    }
                }

                @JavascriptInterface
                fun onPageUrlChanged(newUrl: String, title: String) {
                    val ua = if (tab.vDesktop) DESKTOP_UA else defaultUa
                    post {
                        if (tab.isIncognito && newUrl.startsWith("http", true)) {
                            BrowserSession.incognitoVisitedUrls.add(newUrl)
                        }
                        val changed = !VideoSniffer.samePageIgnoringFragment(tab.url, newUrl)
                        tab.url = newUrl
                        tab.vUrl = newUrl
                        if (BrowserSession.callbacks?.isAddressFocused != true) {
                            tab.addressText = newUrl
                        }
                        if (title.isNotBlank()) {
                            tab.title = title
                            tab.vTitle = title
                        }
                        tab.canGoBack = canGoBack()
                        tab.canGoForward = canGoForward()
                        syncNavState(tab, this@apply)
                        if (changed) {
                            tab.detectedMedia.clear()
                            tab.autoPoppedForUrl = null
                            BrowserStore.recordHistory(tab.title, newUrl, tab.isIncognito)
                        }
                        VideoSniffer.detectCanonicalVideoPage(newUrl, title, ua)?.let {
                            addDetected(tab, it)
                        }
                    }
                }
            }
            addJavascriptInterface(jsBridge, "MdmSniffer")

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    tab.progress = newProgress
                    tab.isLoading = newProgress in 1..99
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        tab.title = title
                        tab.vTitle = title
                        BrowserStore.recordHistory(title, tab.url, tab.isIncognito)
                    }
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    BrowserSession.callbacks?.onShowFullscreen(view, callback)
                }

                override fun onHideCustomView() {
                    BrowserSession.callbacks?.onHideFullscreen()
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean {
                    // Block unsolicited JS popups/popunders; allow user-clicked target=_blank links in a new tab
                    if (!isUserGesture) {
                        tab.blockedCount += 1
                        BrowserStore.incrementBlocked()
                        return false
                    }
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val temp = WebView(context)
                    temp.webViewClient = object : WebViewClient() {
                        private var handled = false
                        private fun routeUrl(targetUrl: String) {
                            if (handled) return
                            handled = true
                            val blockedHost = BailoaderShields.matchAdOrTrackerHost(targetUrl)
                            if (blockedHost != null) {
                                tab.blockedCount += 1
                                if (blockedHost !in tab.blockedDomains && tab.blockedDomains.size < 30) {
                                    tab.blockedDomains.add(blockedHost)
                                }
                                BrowserStore.incrementBlocked()
                            } else if (targetUrl.startsWith("http://", true) || targetUrl.startsWith("https://", true)) {
                                BrowserSession.callbacks?.onOpenInNewTab(targetUrl, tab.isIncognito, tab.id)
                            }
                            temp.post { temp.destroy() }
                        }

                        override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                            val u = req?.url?.toString()
                            if (!u.isNullOrBlank()) routeUrl(u)
                            return true
                        }

                        override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                            if (!url.isNullOrBlank() && !url.equals("about:blank", ignoreCase = true)) {
                                routeUrl(url)
                            }
                        }
                    }
                    transport.webView = temp
                    resultMsg.sendToTarget()
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val raw = request?.url?.toString() ?: return false
                    if (raw.equals("about:blank", ignoreCase = true)) return false
                    if (!raw.startsWith("http://", true) && !raw.startsWith("https://", true)) {
                        return true // Keep app-hijack schemes (fb://, intent://, etc.) safely inside browser
                    }
                    val host = BailoaderShields.extractHost(raw)
                    // If server redirected an HTTPS-upgraded URL back to HTTP, remember HTTP fallback to prevent loops
                    if (raw.startsWith("http://", true) && host != null && host == tab.lastUpgradedHost) {
                        BrowserSession.httpsFallbackHosts.add(host)
                        tab.lastUpgradedHost = null
                        return false
                    }
                    val cfg = BrowserSession.shieldConfig
                    val cleaned = BailoaderShields.cleanTrackingParams(
                        maybeUpgradeSafe(tab, raw, cfg),
                        cfg
                    )
                    if (!request.isRedirect && cleaned != raw && request.isForMainFrame) {
                        view?.loadUrl(cleaned)
                        return true
                    }
                    return false
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    syncNavState(tab, view)
                    if (!url.isNullOrBlank() && !url.equals("about:blank", ignoreCase = true)) {
                        tab.hasCommittedPage = true
                        tab.pendingNavigationUrl = null
                        tab.canReturnFromHome = false
                        if (tab.isIncognito && url.startsWith("http", true)) {
                            BrowserSession.incognitoVisitedUrls.add(url)
                        }
                        val changed = !VideoSniffer.samePageIgnoringFragment(tab.url, url)
                        tab.url = url
                        tab.vUrl = url
                        if (BrowserSession.callbacks?.isAddressFocused != true) {
                            tab.addressText = url
                        }
                        if (changed) {
                            tab.detectedMedia.clear()
                            tab.autoPoppedForUrl = null
                            BrowserStore.recordHistory(tab.title, url, tab.isIncognito)
                            val ua = if (tab.vDesktop) DESKTOP_UA else defaultUa
                            VideoSniffer.detectCanonicalVideoPage(url, tab.vTitle, ua)?.let {
                                addDetected(tab, it, allowPrefetch = true)
                            }
                        }
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        tab.pendingNavigationUrl = null
                        val failedUrl = request.url?.toString().orEmpty()
                        val host = BailoaderShields.extractHost(failedUrl)
                        if (failedUrl.startsWith("https://", true) && host != null && host == tab.lastUpgradedHost) {
                            BrowserSession.httpsFallbackHosts.add(host)
                            tab.lastUpgradedHost = null
                            view?.loadUrl("http://" + failedUrl.substring("https://".length))
                        }
                    }
                }

                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?
                ) {
                    handler?.cancel()
                    tab.pendingNavigationUrl = null
                    val failedUrl = error?.url.orEmpty()
                    val host = BailoaderShields.extractHost(failedUrl)
                    if (failedUrl.startsWith("https://", true) && host != null && host == tab.lastUpgradedHost) {
                        BrowserSession.httpsFallbackHosts.add(host)
                        tab.lastUpgradedHost = null
                        view?.loadUrl("http://" + failedUrl.substring("https://".length))
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (url != null && !url.equals("about:blank", ignoreCase = true)) {
                        if (tab.isIncognito && url.startsWith("http", true)) {
                            BrowserSession.incognitoVisitedUrls.add(url)
                        }
                        val changed = !VideoSniffer.samePageIgnoringFragment(tab.url, url)
                        if (tab.hasCommittedPage && changed) {
                            tab.pendingNavigationUrl = url
                        }
                        tab.url = url
                        tab.vUrl = url
                        if (BrowserSession.callbacks?.isAddressFocused != true) {
                            tab.addressText = url
                        }
                        tab.isLoading = true
                        if (view != null) {
                            applyCookiePolicy(view, tab.isIncognito, BrowserSession.shieldConfig, BailoaderShields.extractHost(url))
                        }
                        if (changed) {
                            tab.detectedMedia.clear()
                            tab.blockedCount = 0
                            tab.blockedDomains.clear()
                            tab.autoPoppedForUrl = null
                        }
                        val ua = if (tab.vDesktop) DESKTOP_UA else defaultUa
                        // Show button immediately, but wait for onPageFinished (Set-Cookie!) before prefetching
                        VideoSniffer.detectCanonicalVideoPage(url, tab.vTitle, ua)?.let {
                            addDetected(tab, it, allowPrefetch = false)
                        }
                    }
                    syncNavState(tab, view)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    tab.isLoading = false
                    if (!url.isNullOrBlank() && !url.equals("about:blank", ignoreCase = true)) {
                        tab.hasCommittedPage = true
                        tab.canReturnFromHome = false
                    }
                    tab.pendingNavigationUrl = null
                    syncNavState(tab, view)

                    // Inject Brave-style Bailoader Shields (cosmetic ad/cookie-banner hider + GPC + anti-popup)
                    val shieldsJs = BailoaderShields.buildInjectionScript(
                        BrowserSession.shieldConfig,
                        BailoaderShields.extractHost(url)
                    )
                    if (shieldsJs.isNotEmpty()) {
                        view?.evaluateJavascript(shieldsJs, null)
                    }
                    // Inject Video Sniffer hook
                    view?.evaluateJavascript(VideoSniffer.SNIFFER_INJECTION_JS, null)

                    if (url != null) {
                        if (tab.isIncognito && url.startsWith("http", true)) {
                            BrowserSession.incognitoVisitedUrls.add(url)
                        }
                        runCatching { CookieManager.getInstance().flush() }
                        val pageTitle = view?.title?.takeIf { it.isNotBlank() } ?: tab.vTitle
                        tab.title = pageTitle
                        tab.vTitle = pageTitle
                        BrowserStore.recordHistory(pageTitle, url, tab.isIncognito)
                        val ua = if (tab.vDesktop) DESKTOP_UA else defaultUa
                        VideoSniffer.detectCanonicalVideoPage(url, pageTitle, ua)?.let {
                            addDetected(tab, it, allowPrefetch = true)
                        }
                    }
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val reqUrl = request?.url?.toString() ?: return null
                    val cfg = BrowserSession.shieldConfig

                    // Brave-style network Ad & Tracker Blocking (sub-resources: scripts, iframes, XHR, pixels, beacons)
                    if (!request.isForMainFrame) {
                        val blockedDomain = BailoaderShields.matchBlockedReason(reqUrl, tab.vUrl, cfg)
                        if (blockedDomain != null) {
                            view?.post {
                                tab.blockedCount += 1
                                if (blockedDomain !in tab.blockedDomains && tab.blockedDomains.size < 30) {
                                    tab.blockedDomains.add(blockedDomain)
                                }
                                BrowserStore.incrementBlocked()
                            }
                            return WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                    }

                    // Sniff real HLS / DASH / direct video & audio streams (ads are strictly rejected inside classifyNetworkRequest)
                    val ua = if (tab.vDesktop) DESKTOP_UA else defaultUa
                    val sniffed = VideoSniffer.classifyNetworkRequest(
                        requestUrl = reqUrl,
                        pageUrl = tab.vUrl,
                        pageTitle = tab.vTitle,
                        requestHeaders = request.requestHeaders ?: emptyMap(),
                        userAgent = ua
                    )
                    if (sniffed != null) {
                        view?.post { addDetected(tab, sniffed) }
                    }
                    return null
                }
            }

            // Catch ANY downloadable file click (ZIP, APK, PDF, RAR, 7Z, ISO, MP4, MP3, etc.) straight into Bailoader!
            setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
                val headers = VideoSniffer.buildHeaders(url, tab.vUrl, emptyMap(), userAgent)
                val resolvedName = FileNameResolver.resolveBestFileName(
                    url = url,
                    contentDisposition = contentDisposition,
                    mimeType = mimetype,
                    fallbackTitle = null
                )
                val ext = resolvedName.ext.orEmpty()
                val isVideo = mimetype?.startsWith("video/", true) == true ||
                    ext in setOf("mp4", "mkv", "webm", "m4v", "mov", "avi", "ts")
                val isAudio = mimetype?.startsWith("audio/", true) == true ||
                    ext in setOf("mp3", "m4a", "opus", "aac", "ogg", "flac", "wav")
                val kind = when {
                    isVideo -> SniffedKind.DIRECT_VIDEO
                    isAudio -> SniffedKind.DIRECT_AUDIO
                    else -> SniffedKind.DIRECT_FILE
                }
                val direct = SniffedMedia(
                    url = url,
                    pageUrl = tab.vUrl,
                    pageTitle = resolvedName.fileName,
                    mimeType = mimetype ?: "application/octet-stream",
                    kind = kind,
                    headers = headers,
                    contentLength = contentLength.takeIf { it > 0L },
                    contentDisposition = contentDisposition,
                    suggestedFileName = resolvedName.fileName.takeIf { resolvedName.isAuthoritative || resolvedName.ext != null }
                )
                post {
                    BrowserSession.callbacks?.openQualityPicker(direct)
                    if (tab.openerTabId != null && !tab.hasCommittedPage) {
                        BrowserSession.callbacks?.onCloseEmptyDownloadTab(tab.id)
                    }
                }
            }
        }
        tab.webView = wv
        return wv
    }

    fun navigateTab(tab: BrowserTabState, input: String) {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return
        val rawTarget = when {
            trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) -> trimmed
            trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
            else -> shieldConfig.searchEngine.buildQueryUrl(trimmed)
        }
        val target = BailoaderShields.cleanTrackingParams(
            maybeUpgradeSafe(tab, rawTarget, shieldConfig),
            shieldConfig
        )
        if (tab.showHome && tab.webView != null) {
            tab.webView?.apply {
                (parent as? ViewGroup)?.removeView(this)
                if (tab.isIncognito) {
                    clearCache(true)
                    clearHistory()
                    clearFormData()
                }
                destroy()
            }
            tab.webView = null
            tab.hasCommittedPage = false
            tab.canReturnFromHome = false
            tab.pendingNavigationUrl = null
            tab.canGoBack = false
            tab.canGoForward = false
        } else {
            tab.webView?.onResume()
        }
        tab.showHome = false
        tab.canReturnFromHome = false
        tab.addressText = target
        tab.url = target
        tab.vUrl = target
        tab.detectedMedia.clear()
        tab.blockedCount = 0
        tab.blockedDomains.clear()
        tab.autoPoppedForUrl = null
        buildWebViewForTab(tab).loadUrl(target)
        focusManager.clearFocus()
    }

    fun createNewTab(incognito: Boolean, openerTabId: String? = null): BrowserTabState {
        val t = BrowserTabState(isIncognito = incognito, openerTabId = openerTabId)
        tabs.add(t)
        BrowserSession.activeTabId = t.id
        return t
    }

    // Keep live UI callbacks & settings synced into BrowserSession so preserved WebViews always
    // dispatch to the currently active Compose scope and state!
    SideEffect {
        BrowserSession.shieldConfig = shieldConfig
        BrowserSession.autoPopup = settings.autoPopupOnVideoPlay
        val readAddressFocused = { isAddressFocused }
        val dispatchOpenPicker: (SniffedMedia, Boolean) -> Unit = { m, force ->
            openQualityPicker(m, forceYtdlp = force, bypassCache = false)
        }
        BrowserSession.callbacks = object : BrowserUiCallbacks {
            override val isAddressFocused: Boolean get() = readAddressFocused()
            override val isPickerOpen: Boolean get() = pickerTarget != null
            override fun openQualityPicker(media: SniffedMedia, forceYtdlp: Boolean) {
                dispatchOpenPicker(media, forceYtdlp)
            }
            override fun onShowFullscreen(view: View?, callback: WebChromeClient.CustomViewCallback?) {
                fullscreenView = view
                fullscreenCallback = callback
            }
            override fun onHideFullscreen() {
                fullscreenCallback?.onCustomViewHidden()
                fullscreenCallback = null
                fullscreenView = null
            }
            override fun onOpenInNewTab(url: String, incognito: Boolean, openerTabId: String?) {
                val created = createNewTab(incognito, openerTabId)
                navigateTab(created, url)
            }
            override fun onCloseEmptyDownloadTab(tabId: String) {
                val target = tabs.firstOrNull { it.id == tabId } ?: return
                if (target.openerTabId != null && !target.hasCommittedPage) {
                    val opener = target.openerTabId
                    target.webView?.apply {
                        (parent as? ViewGroup)?.removeView(this)
                        destroy()
                    }
                    target.webView = null
                    tabs.remove(target)
                    if (BrowserSession.activeTabId == tabId && tabs.any { it.id == opener }) {
                        BrowserSession.activeTabId = opener
                    }
                }
            }
            override fun onLongPressTarget(target: LongPressTarget) {
                longPressTarget = target
            }
        }
    }

    fun closeTab(id: String) {
        val target = tabs.firstOrNull { it.id == id } ?: return
        val wasIncognito = target.isIncognito
        val openerId = target.openerTabId
        target.webView?.apply {
            (parent as? ViewGroup)?.removeView(this)
            if (wasIncognito) {
                clearCache(true)
                clearHistory()
                clearFormData()
            }
            destroy()
        }
        target.webView = null
        tabs.remove(target)

        if (wasIncognito && tabs.none { it.isIncognito }) {
            BrowserStore.clearCookiesAndSiteStorage()
            Toast.makeText(context, "Incognito data & cookies wiped", Toast.LENGTH_SHORT).show()
        }

        if (tabs.isEmpty()) {
            val fresh = BrowserTabState(isIncognito = false)
            tabs.add(fresh)
            BrowserSession.activeTabId = fresh.id
        } else if (BrowserSession.activeTabId == id) {
            BrowserSession.activeTabId = if (openerId != null && tabs.any { it.id == openerId }) {
                openerId
            } else {
                tabs.last().id
            }
        }
    }

    fun closeAllIncognitoTabs() {
        val incTabs = tabs.filter { it.isIncognito }
        incTabs.forEach { t ->
            t.webView?.apply {
                (parent as? ViewGroup)?.removeView(this)
                clearCache(true)
                clearHistory()
                clearFormData()
                destroy()
            }
            t.webView = null
        }
        tabs.removeAll { it.isIncognito }
        BrowserStore.clearCookiesAndSiteStorage()
        if (tabs.isEmpty()) {
            tabs.add(BrowserTabState(isIncognito = false))
        }
        if (tabs.none { it.id == BrowserSession.activeTabId }) {
            BrowserSession.activeTabId = tabs.last().id
        }
        Toast.makeText(context, "Closed all Incognito tabs & cleared data", Toast.LENGTH_SHORT).show()
    }

    fun handleTabBack() {
        val wv = activeTab.webView
        val (historyUrls, currentIndex) = if (wv != null) {
            val list = wv.copyBackForwardList()
            val urls = buildList(list.size) {
                for (i in 0 until list.size) {
                    add(list.getItemAtIndex(i)?.url.orEmpty())
                }
            }
            urls to list.currentIndex
        } else {
            emptyList<String>() to -1
        }
        val action = BrowserNavigation.decideBackAction(
            fullscreenOpen = fullscreenView != null,
            findBarOpen = showFindBar,
            addressFocused = isAddressFocused,
            showHome = activeTab.showHome,
            historyUrls = historyUrls,
            currentHistoryIndex = currentIndex,
            webViewCanGoBack = wv?.canGoBack() == true,
            hasPendingNavigation = activeTab.pendingNavigationUrl != null || (activeTab.isLoading && activeTab.hasCommittedPage),
            hasCommittedPage = activeTab.hasCommittedPage,
            openerTabId = activeTab.openerTabId,
            openerExists = activeTab.openerTabId?.let { oid -> tabs.any { it.id == oid } } == true
        )
        when (action) {
            BrowserNavigation.BackAction.ExitFullscreen -> {
                fullscreenCallback?.onCustomViewHidden()
                fullscreenCallback = null
                fullscreenView = null
            }
            BrowserNavigation.BackAction.CloseFindBar -> {
                showFindBar = false
                findQuery = ""
                wv?.clearMatches()
            }
            BrowserNavigation.BackAction.ClearAddressFocus -> {
                focusManager.clearFocus()
                activeTab.addressText = if (activeTab.showHome) "" else activeTab.url
            }
            is BrowserNavigation.BackAction.GoBackInWebView -> {
                activeTab.pendingNavigationUrl = null
                if (action.steps > 1 && wv?.canGoBackOrForward(-action.steps) == true) {
                    wv.goBackOrForward(-action.steps)
                } else {
                    wv?.goBack()
                }
                syncNavState(activeTab, wv)
            }
            BrowserNavigation.BackAction.StopPendingLoad -> {
                wv?.stopLoading()
                activeTab.isLoading = false
                activeTab.pendingNavigationUrl = null
                val committed = wv?.url?.takeIf { it.isNotBlank() && !it.equals("about:blank", ignoreCase = true) }
                if (committed != null) {
                    activeTab.url = committed
                    activeTab.vUrl = committed
                    activeTab.addressText = committed
                }
                syncNavState(activeTab, wv)
            }
            is BrowserNavigation.BackAction.CloseChildTab -> {
                closeTab(activeTab.id)
            }
            BrowserNavigation.BackAction.ReturnToHome -> {
                wv?.onPause()
                activeTab.showHome = true
                activeTab.canReturnFromHome = wv != null
                activeTab.addressText = ""
                activeTab.isLoading = false
                activeTab.pendingNavigationUrl = null
                activeTab.detectedMedia.clear()
            }
            BrowserNavigation.BackAction.PassThrough -> Unit
        }
    }

    fun handleTabForward() {
        val wv = activeTab.webView
        if (activeTab.showHome && activeTab.canReturnFromHome && wv != null) {
            wv.onResume()
            activeTab.showHome = false
            activeTab.canReturnFromHome = false
            activeTab.addressText = activeTab.url
            syncNavState(activeTab, wv)
        } else if (wv?.canGoForward() == true) {
            wv.goForward()
            syncNavState(activeTab, wv)
        }
    }

    LaunchedEffect(pendingOpenUrl) {
        if (!pendingOpenUrl.isNullOrBlank()) {
            navigateTab(activeTab, pendingOpenUrl)
            onConsumedOpenUrl()
        }
    }

    BackHandler(enabled = fullscreenView != null || showFindBar || isAddressFocused || !activeTab.showHome) {
        handleTabBack()
    }

    LaunchedEffect(activeTab.id, shieldConfig) {
        showFindBar = false
        findQuery = ""
        syncNavState(activeTab, activeTab.webView)
        activeTab.webView?.let { wv ->
            applyCookiePolicy(wv, activeTab.isIncognito, shieldConfig, BailoaderShields.extractHost(activeTab.url))
        }
    }

    // Only detach WebViews from the outgoing FrameLayout on tab switch — NEVER destroy them here!
    DisposableEffect(Unit) {
        onDispose {
            BrowserSession.callbacks = null
            tabs.forEach { t ->
                val wv = t.webView
                if (wv != null) {
                    (wv.parent as? ViewGroup)?.removeView(wv)
                }
            }
        }
    }

    val currentHost = BailoaderShields.extractHost(activeTab.url)
    val siteShieldsUp = shieldConfig.isUpForHost(currentHost)
    val isHttps = activeTab.url.startsWith("https://", ignoreCase = true)
    val isBookmarked = !activeTab.showHome && bookmarks.any { it.url == activeTab.url }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Brave-style Browser Bar (turns deep purple in Incognito Mode!)
            Surface(
                color = if (activeTab.isIncognito) IncognitoSurface else MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!activeTab.showHome) {
                            IconButton(
                                onClick = { handleTabBack() },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "Back",
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // Address Bar Pill
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(21.dp))
                                .background(
                                    if (activeTab.isIncognito) Color(0xFF2D1B4E)
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = when {
                                    activeTab.isIncognito -> Icons.Rounded.VisibilityOff
                                    isHttps -> Icons.Rounded.Lock
                                    else -> Icons.Rounded.Search
                                },
                                contentDescription = null,
                                tint = when {
                                    activeTab.isIncognito -> IncognitoPurple
                                    isHttps -> MdmEmerald
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            BasicTextField(
                                value = activeTab.addressText,
                                onValueChange = { activeTab.addressText = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(
                                    if (activeTab.isIncognito) IncognitoPurple
                                    else MaterialTheme.colorScheme.primary
                                ),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(onGo = { navigateTab(activeTab, activeTab.addressText) }),
                                decorationBox = { inner ->
                                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                                        if (activeTab.addressText.isEmpty()) {
                                            Text(
                                                text = if (activeTab.isIncognito) "Incognito search or URL..." else "Search or enter URL...",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        inner()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .onFocusChanged { state ->
                                        isAddressFocused = state.isFocused
                                        if (!state.isFocused && activeTab.addressText.isBlank() && !activeTab.showHome) {
                                            activeTab.addressText = activeTab.url
                                        }
                                    }
                            )
                            if (activeTab.addressText.isNotEmpty()) {
                                IconButton(
                                    onClick = { activeTab.addressText = "" },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(15.dp))
                                }
                            }
                        }

                        Spacer(Modifier.width(6.dp))

                        // Brave-style Bailoader Shields button with live blocked count
                        Surface(
                            onClick = { showShieldsSheet = true },
                            shape = RoundedCornerShape(14.dp),
                            color = if (siteShieldsUp) MdmEmerald.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.dp,
                                if (siteShieldsUp) MdmEmerald.copy(alpha = 0.6f) else Color.Transparent
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Shield,
                                    contentDescription = "Bailoader Shields",
                                    tint = if (siteShieldsUp) MdmEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp)
                                )
                                if (activeTab.blockedCount > 0 && siteShieldsUp) {
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        text = activeTab.blockedCount.toString(),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MdmEmerald
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.width(6.dp))

                        // Tab Switcher Counter Box [N]
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(
                                    width = 1.8.dp,
                                    color = if (activeTab.isIncognito) IncognitoPurple else MaterialTheme.colorScheme.onSurfaceVariant,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable { showTabsSheet = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tabs.size.toString(),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (activeTab.isIncognito) IncognitoPurple else MaterialTheme.colorScheme.onSurface
                            )
                        }

                        // Overflow Browser Menu
                        Box {
                            IconButton(
                                onClick = { showMenu = true },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Browser menu")
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { showMenu = false }
                            ) {
                                // Top navigation icon bar (Back, Forward, Reload, Bookmark, Share)
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    IconButton(
                                        onClick = {
                                            showMenu = false
                                            handleTabBack()
                                        },
                                        enabled = !activeTab.showHome
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                                    }
                                    IconButton(
                                        onClick = {
                                            showMenu = false
                                            handleTabForward()
                                        },
                                        enabled = (!activeTab.showHome && activeTab.canGoForward) ||
                                            (activeTab.showHome && activeTab.canReturnFromHome)
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Forward")
                                    }
                                    IconButton(
                                        onClick = {
                                            showMenu = false
                                            if (activeTab.isLoading) activeTab.webView?.stopLoading()
                                            else activeTab.webView?.reload()
                                        },
                                        enabled = !activeTab.showHome
                                    ) {
                                        Icon(
                                            if (activeTab.isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                                            contentDescription = "Reload"
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            showMenu = false
                                            val saved = BrowserStore.toggleBookmark(activeTab.title, activeTab.url)
                                            Toast.makeText(
                                                context,
                                                if (saved) "Bookmarked" else "Bookmark removed",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        },
                                        enabled = !activeTab.showHome && activeTab.url.isNotBlank()
                                    ) {
                                        Icon(
                                            imageVector = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                            contentDescription = "Bookmark",
                                            tint = if (isBookmarked) MdmEmerald else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            showMenu = false
                                            if (activeTab.url.isNotBlank()) {
                                                val share = Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/plain"
                                                    putExtra(Intent.EXTRA_TEXT, activeTab.url)
                                                }
                                                context.startActivity(Intent.createChooser(share, "Share link"))
                                            }
                                        },
                                        enabled = !activeTab.showHome && activeTab.url.isNotBlank()
                                    ) {
                                        Icon(Icons.Rounded.Share, contentDescription = "Share")
                                    }
                                }
                                HorizontalDivider()

                                DropdownMenuItem(
                                    text = { Text("New Tab") },
                                    leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        createNewTab(incognito = false)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("New Incognito Tab", color = IncognitoPurple) },
                                    leadingIcon = { Icon(Icons.Rounded.VisibilityOff, contentDescription = null, tint = IncognitoPurple) },
                                    onClick = {
                                        showMenu = false
                                        createNewTab(incognito = true)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Bookmarks") },
                                    leadingIcon = { Icon(Icons.Rounded.Bookmark, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        showBookmarksSheet = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("History") },
                                    leadingIcon = { Icon(Icons.Rounded.History, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        showHistorySheet = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Inspect / Download Page") },
                                    leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null, tint = MdmEmerald) },
                                    enabled = !activeTab.showHome && activeTab.url.startsWith("http", true),
                                    onClick = {
                                        showMenu = false
                                        val ua = if (activeTab.desktopMode) DESKTOP_UA else VideoSniffer.cleanUserAgent(WebSettings.getDefaultUserAgent(context))
                                        val headers = VideoSniffer.buildHeaders(activeTab.url, activeTab.url, emptyMap(), ua)
                                        openQualityPicker(
                                            SniffedMedia(
                                                url = activeTab.url,
                                                pageUrl = activeTab.url,
                                                pageTitle = activeTab.title,
                                                mimeType = "text/html",
                                                kind = SniffedKind.VIDEO_PAGE,
                                                headers = headers
                                            ),
                                            forceYtdlp = true,
                                            bypassCache = true
                                        )
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Find in Page") },
                                    leadingIcon = { Icon(Icons.Rounded.FindInPage, contentDescription = null) },
                                    enabled = !activeTab.showHome,
                                    onClick = {
                                        showMenu = false
                                        showFindBar = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (activeTab.desktopMode) "Desktop Site (ON)" else "Desktop Site") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Computer,
                                            contentDescription = null,
                                            tint = if (activeTab.desktopMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    onClick = {
                                        showMenu = false
                                        activeTab.desktopMode = !activeTab.desktopMode
                                        activeTab.vDesktop = activeTab.desktopMode
                                        activeTab.webView?.let { wv ->
                                            wv.settings.userAgentString = if (activeTab.desktopMode) {
                                                DESKTOP_UA
                                            } else {
                                                VideoSniffer.cleanUserAgent(WebSettings.getDefaultUserAgent(context))
                                            }
                                            wv.settings.useWideViewPort = activeTab.desktopMode
                                            wv.settings.loadWithOverviewMode = activeTab.desktopMode
                                            if (!activeTab.showHome) wv.reload()
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Home Page") },
                                    leadingIcon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        activeTab.webView?.onPause()
                                        activeTab.canReturnFromHome = activeTab.webView != null
                                        activeTab.showHome = true
                                        activeTab.addressText = ""
                                    }
                                )
                            }
                        }
                    }

                    // Inline Find-in-Page Bar
                    if (showFindBar) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            BasicTextField(
                                value = findQuery,
                                onValueChange = { q ->
                                    findQuery = q
                                    activeTab.webView?.findAllAsync(q)
                                },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                decorationBox = { inner ->
                                    Box(Modifier.fillMaxWidth()) {
                                        if (findQuery.isEmpty()) {
                                            Text("Find in page...", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        inner()
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { activeTab.webView?.findNext(false) }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Previous")
                            }
                            IconButton(onClick = { activeTab.webView?.findNext(true) }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Next")
                            }
                            IconButton(
                                onClick = {
                                    showFindBar = false
                                    findQuery = ""
                                    activeTab.webView?.clearMatches()
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Close find")
                            }
                        }
                    }

                    if (activeTab.isLoading && !activeTab.showHome) {
                        LinearProgressIndicator(
                            progress = { activeTab.progress / 100f },
                            color = if (activeTab.isIncognito) IncognitoPurple else MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.5.dp)
                        )
                    }
                }
            }

            // Viewport: Active Tab's WebView container OR New Tab Start Page
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx -> FrameLayout(ctx) },
                    update = { container ->
                        val desired = if (!activeTab.showHome) buildWebViewForTab(activeTab) else null
                        if (desired == null) {
                            container.removeAllViews()
                        } else if (container.childCount != 1 || container.getChildAt(0) !== desired) {
                            container.removeAllViews()
                            (desired.parent as? ViewGroup)?.removeView(desired)
                            container.addView(desired)
                        }
                    }
                )

                // Home / New Tab Dashboard
                if (activeTab.showHome) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                if (activeTab.isIncognito) Color(0xFF130B20)
                                else MaterialTheme.colorScheme.background
                            )
                            .padding(horizontal = 18.dp, vertical = 16.dp)
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            // Branded Header + Incognito indicator
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (activeTab.isIncognito) {
                                    Box(
                                        modifier = Modifier
                                            .size(46.dp)
                                            .clip(CircleShape)
                                            .background(IncognitoPurple.copy(alpha = 0.25f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Rounded.VisibilityOff,
                                            contentDescription = null,
                                            tint = IncognitoPurple,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                } else {
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_bailoader_logo),
                                        contentDescription = "Bailoader",
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                    )
                                }
                                Column {
                                    Text(
                                        text = if (activeTab.isIncognito) "Incognito Mode" else "Bailoader",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = if (activeTab.isIncognito) {
                                            "Private browsing · Zero history · Cookies wiped on close"
                                        } else {
                                            "Download anything · Brave-style Shields active"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            Spacer(Modifier.height(14.dp))

                            // Brave-style Privacy Stats Card
                            Surface(
                                onClick = { showShieldsSheet = true },
                                color = if (activeTab.isIncognito) IncognitoSurface else MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            text = "$totalBlocked",
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MdmEmerald
                                        )
                                        Text(
                                            text = "Ads & Trackers Blocked",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = shieldConfig.cookieMode.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MdmCyan
                                        )
                                        Text(
                                            text = if (shieldConfig.upgradeHttps) "HTTPS Upgrade ON" else "Tap to configure",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(16.dp))

                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(QUICK_BOOKMARKS) { bm ->
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable { navigateTab(activeTab, bm.url) },
                                        shape = RoundedCornerShape(14.dp),
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (activeTab.isIncognito) IncognitoSurface else MaterialTheme.colorScheme.surface
                                        )
                                    ) {
                                        Column(modifier = Modifier.padding(13.dp)) {
                                            Icon(
                                                imageVector = Icons.Rounded.PlayCircle,
                                                contentDescription = null,
                                                tint = if (activeTab.isIncognito) IncognitoPurple else MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(26.dp)
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                text = bm.name,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = bm.subtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Floating Auto-Detected Download Pill inside Browser
                androidx.compose.animation.AnimatedVisibility(
                    visible = !activeTab.showHome && activeTab.detectedMedia.isNotEmpty(),
                    enter = scaleIn() + fadeIn(),
                    exit = scaleOut() + fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                ) {
                    val count = activeTab.detectedMedia.size
                    ExtendedFloatingActionButton(
                        onClick = {
                            if (count == 1) {
                                openQualityPicker(activeTab.detectedMedia.first())
                            } else {
                                showDetectedListSheet = true
                            }
                        },
                        containerColor = MdmEmerald,
                        contentColor = Color.White,
                        shape = RoundedCornerShape(28.dp),
                        icon = { Icon(Icons.Rounded.Download, contentDescription = "Download detected media") },
                        text = {
                            val singleKind = activeTab.detectedMedia.firstOrNull()?.kind
                            val label = when {
                                count > 1 -> "$count Items Detected"
                                singleKind == SniffedKind.DIRECT_FILE -> "Download File"
                                singleKind == SniffedKind.DIRECT_AUDIO -> "Download Audio"
                                else -> "Download Video"
                            }
                            Text(
                                text = label,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    )
                }
            }
        }

        // Fullscreen HTML5 Video Container Overlay
        if (fullscreenView != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        FrameLayout(ctx).apply {
                            val v = fullscreenView
                            if (v != null) {
                                (v.parent as? ViewGroup)?.removeView(v)
                                addView(v)
                            }
                        }
                    }
                )
            }
        }
    }

    // Shields Sheet
    if (showShieldsSheet) {
        ShieldsBottomSheet(
            currentHost = currentHost,
            pageBlockedCount = activeTab.blockedCount,
            pageBlockedDomains = activeTab.blockedDomains.toList(),
            totalBlockedLifetime = totalBlocked,
            config = shieldConfig,
            onDismiss = { showShieldsSheet = false },
            onShieldsChanged = {
                val cfg = BrowserStore.shieldConfig.value
                BrowserSession.shieldConfig = cfg
                activeTab.webView?.let { wv ->
                    applyCookiePolicy(wv, activeTab.isIncognito, cfg, currentHost)
                    if (!activeTab.showHome) wv.reload()
                }
            }
        )
    }

    // Tab Switcher Sheet
    if (showTabsSheet) {
        TabsBottomSheet(
            tabs = tabs.map { BrowserTabSummary(it.id, it.title, it.url, it.isIncognito) },
            activeTabId = activeTab.id,
            onSelectTab = { BrowserSession.activeTabId = it },
            onCloseTab = { closeTab(it) },
            onNewTab = { createNewTab(it) },
            onCloseAllIncognito = {
                closeAllIncognitoTabs()
                showTabsSheet = false
            },
            onDismiss = { showTabsSheet = false }
        )
    }

    // Bookmarks / History Sheet
    if (showBookmarksSheet || showHistorySheet) {
        BookmarksHistorySheet(
            showHistoryInitially = showHistorySheet,
            bookmarks = bookmarks,
            history = history,
            onOpenUrl = { navigateTab(activeTab, it) },
            onDeleteBookmark = { BrowserStore.removeBookmark(it) },
            onDeleteHistory = { BrowserStore.removeHistoryItem(it) },
            onClearHistory = { BrowserStore.clearHistory() },
            onDismiss = {
                showBookmarksSheet = false
                showHistorySheet = false
            }
        )
    }

    // Long-press link / image context menu sheet
    if (longPressTarget != null) {
        val lp = longPressTarget!!
        LinkLongPressSheet(
            target = lp,
            onDownloadWithBailoader = { targetUrl, isImg ->
                val ua = if (activeTab.desktopMode) DESKTOP_UA else WebSettings.getDefaultUserAgent(context)
                val headers = VideoSniffer.buildHeaders(targetUrl, activeTab.url, emptyMap(), ua)
                val kind = when {
                    isImg || VideoResolver.isDirectFileUrl(targetUrl) -> SniffedKind.DIRECT_FILE
                    VideoResolver.isHlsUrl(targetUrl) -> SniffedKind.HLS
                    VideoResolver.isDashUrl(targetUrl) -> SniffedKind.DASH
                    VideoSniffer.detectCanonicalVideoPage(targetUrl, activeTab.title, ua) != null -> SniffedKind.VIDEO_PAGE
                    else -> SniffedKind.DIRECT_FILE
                }
                val urlName = if (kind == SniffedKind.DIRECT_FILE) {
                    FileNameResolver.extractFileNameFromUrl(targetUrl)
                } else null
                openQualityPicker(
                    SniffedMedia(
                        url = targetUrl,
                        pageUrl = if (kind == SniffedKind.VIDEO_PAGE) targetUrl else activeTab.url,
                        pageTitle = if (kind == SniffedKind.DIRECT_FILE) urlName.orEmpty() else activeTab.title,
                        mimeType = if (isImg) "image/*" else "application/octet-stream",
                        kind = kind,
                        headers = headers,
                        suggestedFileName = urlName
                    )
                )
            },
            onOpenNewTab = { targetUrl, incognito ->
                val created = createNewTab(incognito, openerTabId = activeTab.id)
                navigateTab(created, targetUrl)
            },
            onCopyUrl = { targetUrl ->
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Link", targetUrl))
                Toast.makeText(context, "Copied link", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { longPressTarget = null }
        )
    }

    // Multiple detected videos chooser sheet
    if (showDetectedListSheet) {
        ModalBottomSheet(onDismissRequest = { showDetectedListSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Detected Media on Page (${activeTab.detectedMedia.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    TextButton(
                        onClick = {
                            activeTab.detectedMedia.clear()
                            showDetectedListSheet = false
                        }
                    ) {
                        Text("Clear")
                    }
                }
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(activeTab.detectedMedia, key = { idx, it -> "${idx}_${it.url}" }) { _, item ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    showDetectedListSheet = false
                                    openQualityPicker(item)
                                },
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.PlayCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.pageTitle.ifBlank { "Detected Stream" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${item.kind.name.replace('_', ' ')} · ${item.url.take(64)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        activeTab.detectedMedia.remove(item)
                                        if (activeTab.detectedMedia.isEmpty()) {
                                            showDetectedListSheet = false
                                        }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "Dismiss",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Resolution & File Download Sheet
    if (pickerTarget != null) {
        val target = pickerTarget!!
        QualityPickerSheet(
            isLoading = pickerLoading,
            loadingMessage = when (target.kind) {
                SniffedKind.HLS -> "Reading HLS resolutions with Bailoader Rust engine..."
                SniffedKind.DIRECT_FILE -> "Probing file size & name with Bailoader engine..."
                else -> "Extracting available resolutions..."
            },
            resolved = pickerResolved,
            errorMessage = pickerError,
            defaultConnections = settings.defaultConnections,
            onDismiss = { pickerTarget = null },
            onRetry = { openQualityPicker(target, forceYtdlp = false, bypassCache = true) },
            onDeepLookup = if (target.kind == SniffedKind.DIRECT_FILE) null else {
                { openQualityPicker(target, forceYtdlp = true, bypassCache = true) }
            },
            onStartDownload = { choice, customFileName, conns ->
                DownloadRepository.enqueueChoice(
                    title = pickerResolved?.title ?: target.pageTitle,
                    choice = choice,
                    customFileName = customFileName,
                    maxConnections = conns,
                    pageUrl = target.pageUrl
                )
                pickerTarget = null
                Toast.makeText(context, "Bailoader started ($conns connections)", Toast.LENGTH_SHORT).show()
                onOpenDownloadsTab()
            }
        )
    }
}
