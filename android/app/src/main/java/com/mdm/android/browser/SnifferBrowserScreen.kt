package com.mdm.android.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mdm.android.engine.DownloadRepository
import com.mdm.android.engine.ResolvedMedia
import com.mdm.android.engine.SniffedKind
import com.mdm.android.engine.SniffedMedia
import com.mdm.android.engine.VideoResolver
import com.mdm.android.ui.components.QualityPickerSheet
import com.mdm.android.ui.theme.MdmEmerald
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.net.URLEncoder

private data class QuickBookmark(val name: String, val subtitle: String, val url: String)

private val QUICK_BOOKMARKS = listOf(
    QuickBookmark("YouTube", "1080p / 4K / MP3", "https://m.youtube.com"),
    QuickBookmark("Vimeo", "HD & HLS Streams", "https://vimeo.com"),
    QuickBookmark("Dailymotion", "Multi-Res Video", "https://www.dailymotion.com"),
    QuickBookmark("Archive.org", "Direct MP4 & Files", "https://archive.org/details/movies"),
    QuickBookmark("SoundCloud", "Audio Streams", "https://soundcloud.com"),
    QuickBookmark("HLS Test Player", "Test Auto-Detect", "https://hlsjs.video-dev.org/demo/")
)

private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SnifferBrowserScreen(
    onOpenDownloadsTab: () -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val settings by DownloadRepository.settings.collectAsState()

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showHome by remember { mutableStateOf(true) }
    var addressText by remember { mutableStateOf("") }
    var currentUrl by remember { mutableStateOf("") }
    var currentTitle by remember { mutableStateOf("") }
    var pageProgress by remember { mutableIntStateOf(0) }
    var isLoadingPage by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var desktopMode by remember { mutableStateOf(false) }

    // Thread-safe mirror read by Chromium's IO thread (shouldInterceptRequest) & JavaBridge thread
    val sharedState = remember {
        object {
            @Volatile var url: String = ""
            @Volatile var title: String = ""
            @Volatile var desktop: Boolean = false
            @Volatile var adBlock: Boolean = true
            @Volatile var autoPopup: Boolean = false
        }
    }
    sharedState.desktop = desktopMode
    sharedState.adBlock = settings.adBlockEnabled
    sharedState.autoPopup = settings.autoPopupOnVideoPlay

    val detectedMedia = remember { mutableStateListOf<SniffedMedia>() }
    var showDetectedListSheet by remember { mutableStateOf(false) }

    // Active quality picker state
    var pickerTarget by remember { mutableStateOf<SniffedMedia?>(null) }
    var pickerLoading by remember { mutableStateOf(false) }
    var pickerResolved by remember { mutableStateOf<ResolvedMedia?>(null) }
    var pickerError by remember { mutableStateOf<String?>(null) }
    var autoPoppedForUrl by remember { mutableStateOf<String?>(null) }

    fun addDetected(media: SniffedMedia) {
        if (detectedMedia.none { it.url == media.url }) {
            // Put HLS manifests and canonical video pages at top
            if (media.kind == SniffedKind.HLS || media.kind == SniffedKind.VIDEO_PAGE) {
                detectedMedia.add(0, media)
            } else {
                detectedMedia.add(media)
            }
        }
    }

    fun openQualityPicker(media: SniffedMedia, forceYtdlp: Boolean = false) {
        pickerTarget = media
        pickerLoading = true
        pickerResolved = null
        pickerError = null
        scope.launch {
            val res = VideoResolver.resolveSniffed(context, media, forceYtdlp = forceYtdlp)
            pickerLoading = false
            res.onSuccess { pickerResolved = it }
                .onFailure { pickerError = it.message ?: "Lookup failed" }
        }
    }

    fun navigateTo(input: String) {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return
        val target = when {
            trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) -> trimmed
            trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${URLEncoder.encode(trimmed, "UTF-8")}"
        }
        showHome = false
        addressText = target
        sharedState.url = target
        detectedMedia.clear()
        autoPoppedForUrl = null
        webViewRef?.loadUrl(target)
        focusManager.clearFocus()
    }

    BackHandler(enabled = !showHome) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            showHome = true
            detectedMedia.clear()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Top Browser Bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            if (!showHome && webViewRef?.canGoBack() == true) {
                                webViewRef?.goBack()
                            } else {
                                showHome = true
                                detectedMedia.clear()
                            }
                        },
                        enabled = !showHome
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }

                    // Address input pill
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(21.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        BasicTextField(
                            value = addressText,
                            onValueChange = { addressText = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { navigateTo(addressText) }),
                            decorationBox = { inner ->
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                                    if (addressText.isEmpty()) {
                                        Text(
                                            text = "Search or enter video URL...",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    inner()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        if (addressText.isNotEmpty()) {
                            IconButton(
                                onClick = { addressText = "" },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    IconButton(onClick = {
                        desktopMode = !desktopMode
                        sharedState.desktop = desktopMode
                        webViewRef?.let { wv ->
                            wv.settings.userAgentString = if (desktopMode) DESKTOP_UA else WebSettings.getDefaultUserAgent(context)
                            wv.settings.useWideViewPort = desktopMode
                            wv.settings.loadWithOverviewMode = desktopMode
                            if (!showHome) wv.reload()
                        }
                        Toast.makeText(
                            context,
                            if (desktopMode) "Desktop mode ON" else "Mobile mode ON",
                            Toast.LENGTH_SHORT
                        ).show()
                    }) {
                        Icon(
                            imageVector = if (desktopMode) Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                            contentDescription = "Toggle Desktop Mode",
                            tint = if (desktopMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    IconButton(onClick = {
                        if (showHome) {
                            navigateTo(addressText)
                        } else if (isLoadingPage) {
                            webViewRef?.stopLoading()
                        } else {
                            webViewRef?.reload()
                        }
                    }) {
                        Icon(
                            imageVector = if (isLoadingPage) Icons.Rounded.Close else Icons.Rounded.Refresh,
                            contentDescription = "Reload"
                        )
                    }

                    IconButton(onClick = {
                        showHome = true
                        detectedMedia.clear()
                    }) {
                        Icon(Icons.Rounded.Home, contentDescription = "Home")
                    }
                }

                if (isLoadingPage && !showHome) {
                    LinearProgressIndicator(
                        progress = { pageProgress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                    )
                }
            }
        }

        // Main Browser Viewport
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // Keep WebView alive while switching between Home and active page
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        val defaultUa = WebSettings.getDefaultUserAgent(ctx)
                        getSettings().apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            mediaPlaybackRequiresUserGesture = false
                            allowContentAccess = true
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            userAgentString = defaultUa
                        }
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                        val jsBridge = object {
                            @JavascriptInterface
                            fun onMediaUrl(url: String, kindHint: String, pageUrl: String, title: String) {
                                val ua = if (sharedState.desktop) DESKTOP_UA else defaultUa
                                val sniffed = VideoSniffer.classifyNetworkRequest(
                                    requestUrl = url,
                                    pageUrl = pageUrl,
                                    pageTitle = title,
                                    requestHeaders = emptyMap(),
                                    userAgent = ua
                                ) ?: return
                                post { addDetected(sniffed) }
                            }

                            @JavascriptInterface
                            fun onVideoPlaying(pageUrl: String, title: String) {
                                val ua = if (sharedState.desktop) DESKTOP_UA else defaultUa
                                val autoPopup = sharedState.autoPopup
                                post {
                                    VideoSniffer.detectCanonicalVideoPage(pageUrl, title, ua)?.let { canonical ->
                                        addDetected(canonical)
                                    }
                                    if (autoPopup &&
                                        detectedMedia.isNotEmpty() &&
                                        autoPoppedForUrl != pageUrl &&
                                        pickerTarget == null
                                    ) {
                                        autoPoppedForUrl = pageUrl
                                        openQualityPicker(detectedMedia.first())
                                    }
                                }
                            }

                            @JavascriptInterface
                            fun onPageUrlChanged(newUrl: String, title: String) {
                                val ua = if (sharedState.desktop) DESKTOP_UA else defaultUa
                                post {
                                    val changed = !VideoSniffer.samePageIgnoringFragment(currentUrl, newUrl)
                                    currentUrl = newUrl
                                    sharedState.url = newUrl
                                    addressText = newUrl
                                    if (title.isNotBlank()) {
                                        currentTitle = title
                                        sharedState.title = title
                                    }
                                    if (changed) {
                                        detectedMedia.clear()
                                        autoPoppedForUrl = null
                                    }
                                    VideoSniffer.detectCanonicalVideoPage(newUrl, title, ua)?.let {
                                        addDetected(it)
                                    }
                                }
                            }
                        }
                        addJavascriptInterface(jsBridge, "MdmSniffer")

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                pageProgress = newProgress
                                isLoadingPage = newProgress in 1..99
                            }

                            override fun onReceivedTitle(view: WebView?, title: String?) {
                                if (!title.isNullOrBlank()) {
                                    currentTitle = title
                                    sharedState.title = title
                                }
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                super.onPageStarted(view, url, favicon)
                                if (url != null) {
                                    val changed = !VideoSniffer.samePageIgnoringFragment(currentUrl, url)
                                    currentUrl = url
                                    sharedState.url = url
                                    addressText = url
                                    isLoadingPage = true
                                    if (changed) {
                                        detectedMedia.clear()
                                        autoPoppedForUrl = null
                                    }
                                    val ua = if (sharedState.desktop) DESKTOP_UA else defaultUa
                                    VideoSniffer.detectCanonicalVideoPage(url, sharedState.title, ua)?.let {
                                        addDetected(it)
                                    }
                                }
                                canGoBack = view?.canGoBack() == true
                                canGoForward = view?.canGoForward() == true
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                isLoadingPage = false
                                canGoBack = view?.canGoBack() == true
                                canGoForward = view?.canGoForward() == true
                                view?.evaluateJavascript(VideoSniffer.SNIFFER_INJECTION_JS, null)
                                if (url != null) {
                                    val title = view?.title?.takeIf { it.isNotBlank() } ?: sharedState.title
                                    sharedState.title = title
                                    val ua = if (sharedState.desktop) DESKTOP_UA else defaultUa
                                    VideoSniffer.detectCanonicalVideoPage(url, title, ua)?.let {
                                        addDetected(it)
                                    }
                                }
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val reqUrl = request?.url?.toString() ?: return null
                                if (sharedState.adBlock && VideoSniffer.isAdRequest(reqUrl)) {
                                    return WebResourceResponse(
                                        "text/plain",
                                        "utf-8",
                                        ByteArrayInputStream(ByteArray(0))
                                    )
                                }
                                val ua = if (sharedState.desktop) DESKTOP_UA else defaultUa
                                val sniffed = VideoSniffer.classifyNetworkRequest(
                                    requestUrl = reqUrl,
                                    pageUrl = sharedState.url,
                                    pageTitle = sharedState.title,
                                    requestHeaders = request.requestHeaders ?: emptyMap(),
                                    userAgent = ua
                                )
                                if (sniffed != null) {
                                    view?.post { addDetected(sniffed) }
                                }
                                return null
                            }
                        }

                        // Catch direct file clicks (.zip, .apk, .mp4, .pdf) straight into MDM!
                        setDownloadListener { url, userAgent, _, mimetype, _ ->
                            val headers = VideoSniffer.buildHeaders(url, currentUrl, emptyMap(), userAgent)
                            val direct = SniffedMedia(
                                url = url,
                                pageUrl = currentUrl,
                                pageTitle = currentTitle,
                                mimeType = mimetype ?: "application/octet-stream",
                                kind = SniffedKind.DIRECT_VIDEO,
                                headers = headers
                            )
                            openQualityPicker(direct)
                        }

                        webViewRef = this
                    }
                }
            )

            // Home Quick-Launch Overlay
            if (showHome) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(horizontal = 18.dp, vertical = 20.dp)
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Text(
                            text = "MDM Video Sniffer Browser",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Play any video below or open any website. When a video plays, the floating Download button lights up automatically so you can pick a resolution.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(20.dp))

                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(QUICK_BOOKMARKS) { bm ->
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { navigateTo(bm.url) },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surface
                                    )
                                ) {
                                    Column(modifier = Modifier.padding(14.dp)) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(28.dp)
                                        )
                                        Spacer(Modifier.height(8.dp))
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

                        Spacer(Modifier.height(22.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VideoLibrary,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = "Tip: You can also tap Share -> Download with MDM inside the YouTube, TikTok, Instagram, or Chrome apps!",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }

            // Floating Auto-Detected Video Download Pill (IDM-style!)
            androidx.compose.animation.AnimatedVisibility(
                visible = !showHome && detectedMedia.isNotEmpty(),
                enter = scaleIn() + fadeIn(),
                exit = scaleOut() + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
            ) {
                val count = detectedMedia.size
                ExtendedFloatingActionButton(
                    onClick = {
                        if (count == 1) {
                            openQualityPicker(detectedMedia.first())
                        } else {
                            showDetectedListSheet = true
                        }
                    },
                    containerColor = MdmEmerald,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = RoundedCornerShape(28.dp),
                    icon = {
                        Icon(Icons.Rounded.Download, contentDescription = "Download detected video")
                    },
                    text = {
                        Text(
                            text = if (count == 1) "Download Video" else "$count Videos Detected",
                            fontWeight = FontWeight.Bold
                        )
                    }
                )
            }
        }
    }

    // Multiple detected videos chooser sheet
    if (showDetectedListSheet) {
        ModalBottomSheet(onDismissRequest = { showDetectedListSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Detected Media on Page (${detectedMedia.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(detectedMedia, key = { it.url }) { item ->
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
                                modifier = Modifier.padding(12.dp),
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
                                        text = item.pageTitle.ifBlank { "Video Stream" },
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
                            }
                        }
                    }
                }
            }
        }
    }

    // Resolution & Quality Picker Sheet
    if (pickerTarget != null) {
        val target = pickerTarget!!
        QualityPickerSheet(
            isLoading = pickerLoading,
            loadingMessage = if (target.kind == SniffedKind.HLS) {
                "Reading HLS resolutions with MDM Rust engine..."
            } else {
                "Extracting available resolutions..."
            },
            resolved = pickerResolved,
            errorMessage = pickerError,
            defaultConnections = settings.defaultConnections,
            onDismiss = { pickerTarget = null },
            onRetry = { openQualityPicker(target, forceYtdlp = false) },
            onDeepLookup = { openQualityPicker(target, forceYtdlp = true) },
            onStartDownload = { choice, customFileName, conns ->
                DownloadRepository.enqueueChoice(
                    title = pickerResolved?.title ?: target.pageTitle,
                    choice = choice,
                    customFileName = customFileName,
                    maxConnections = conns,
                    pageUrl = target.pageUrl
                )
                pickerTarget = null
                Toast.makeText(context, "Download started (${conns} connections)", Toast.LENGTH_SHORT).show()
                onOpenDownloadsTab()
            }
        )
    }
}
