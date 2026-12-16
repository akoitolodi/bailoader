package com.mdm.android

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mdm.android.engine.DownloadRepository
import com.mdm.android.engine.ResolvedMedia
import com.mdm.android.engine.VideoResolver
import com.mdm.android.overlay.OverlayBridge
import com.mdm.android.ui.components.QualityPickerSheet
import com.mdm.android.ui.theme.MdmTheme
import kotlinx.coroutines.launch

/**
 * Transparent overlay activity triggered by:
 * 1. Android "Share -> Download with MDM" from YouTube, TikTok, Facebook, Instagram, X, or Chrome.
 * 2. Tapping the system-wide Floating Download Bubble (`ACTION_QUICK_CAPTURE`), which checks
 *    auto-detected Chrome URLs, reads the clipboard once focused (Android 10+), or displays a
 *    1-tap Paste & Inspect sheet right over the current app.
 */
class ShareReceiverActivity : ComponentActivity() {

    private var activeSharedUrl by mutableStateOf<String?>(null)
    private var waitingForClipboard by mutableStateOf(false)
    private var showQuickPasteFallback by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)

        setContent {
            MdmTheme {
                val sharedUrl = activeSharedUrl
                val scope = rememberCoroutineScope()
                val settings by DownloadRepository.settings.collectAsState()

                if (sharedUrl != null) {
                    var loading by remember(sharedUrl) { mutableStateOf(true) }
                    var resolved by remember(sharedUrl) { mutableStateOf<ResolvedMedia?>(null) }
                    var error by remember(sharedUrl) { mutableStateOf<String?>(null) }

                    fun runLookup(targetUrl: String, forceYtdlp: Boolean = false, bypassCache: Boolean = false) {
                        loading = true
                        resolved = null
                        error = null
                        scope.launch {
                            val res = if (forceYtdlp) {
                                VideoResolver.resolveWithYtdlp(targetUrl, context = this@ShareReceiverActivity)
                            } else {
                                VideoResolver.resolveAnyUrl(
                                    this@ShareReceiverActivity,
                                    targetUrl,
                                    bypassCache = bypassCache
                                )
                            }
                            loading = false
                            res.onSuccess { resolved = it }
                                .onFailure { error = VideoResolver.formatUserError(it.message) }
                        }
                    }

                    LaunchedEffect(sharedUrl) {
                        runLookup(sharedUrl)
                    }

                    QualityPickerSheet(
                        isLoading = loading,
                        loadingMessage = "Finding available resolutions...",
                        resolved = resolved,
                        errorMessage = error,
                        defaultConnections = settings.defaultConnections,
                        onDismiss = { finish() },
                        onRetry = { runLookup(sharedUrl, forceYtdlp = false, bypassCache = true) },
                        onDeepLookup = { runLookup(sharedUrl, forceYtdlp = true, bypassCache = true) },
                        onStartDownload = { choice, customFileName, conns ->
                            DownloadRepository.enqueueChoice(
                                title = resolved?.title ?: customFileName,
                                choice = choice,
                                customFileName = customFileName,
                                maxConnections = conns,
                                pageUrl = resolved?.pageUrl
                            )
                            Toast.makeText(
                                this@ShareReceiverActivity,
                                "Downloading ${choice.height?.let { "${it}p" } ?: choice.ext.takeIf { it.isNotBlank() }?.uppercase() ?: "File"} in background...",
                                Toast.LENGTH_SHORT
                            ).show()
                            finish()
                        }
                    )
                } else if (showQuickPasteFallback) {
                    QuickCaptureFallbackSheet(
                        onInspectUrl = { url ->
                            showQuickPasteFallback = false
                            activeSharedUrl = url
                        },
                        onPasteClipboard = { readClipboardUrl() },
                        onOpenSnifferBrowser = { url ->
                            val i = Intent(this@ShareReceiverActivity, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                putExtra("tab", "browser")
                                if (!url.isNullOrBlank()) putExtra("open_url", url)
                            }
                            startActivity(i)
                            finish()
                        },
                        onDismiss = { finish() }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && waitingForClipboard) {
            waitingForClipboard = false
            val clipUrl = readClipboardUrl()
            if (!clipUrl.isNullOrBlank()) {
                activeSharedUrl = clipUrl
                showQuickPasteFallback = false
            } else {
                showQuickPasteFallback = true
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) {
            finish()
            return
        }
        when (intent.action) {
            ACTION_QUICK_CAPTURE -> {
                val detected = intent.getStringExtra(EXTRA_DETECTED_URL)
                    ?: OverlayBridge.detectedExternal.value?.url
                if (!detected.isNullOrBlank()) {
                    activeSharedUrl = detected
                    waitingForClipboard = false
                    showQuickPasteFallback = false
                } else {
                    // Android 10+ allows reading clipboard once this activity receives window focus
                    activeSharedUrl = null
                    waitingForClipboard = true
                    showQuickPasteFallback = false
                }
            }
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                    ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
                    ?: ""
                val extracted = VideoResolver.extractFirstUrl(text)
                if (!extracted.isNullOrBlank()) {
                    activeSharedUrl = extracted
                } else {
                    showQuickPasteFallback = true
                }
            }
            Intent.ACTION_VIEW -> {
                val u = intent.dataString
                if (!u.isNullOrBlank()) {
                    activeSharedUrl = u
                } else {
                    finish()
                }
            }
            else -> finish()
        }
    }

    private fun readClipboardUrl(): String? {
        return runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount == 0) return null
            val text = clip.getItemAt(0).coerceToText(this)?.toString().orEmpty()
            VideoResolver.extractFirstUrl(text)
        }.getOrNull()
    }

    companion object {
        const val ACTION_QUICK_CAPTURE = "com.mdm.android.QUICK_CAPTURE"
        const val EXTRA_DETECTED_URL = "extra_detected_url"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickCaptureFallbackSheet(
    onInspectUrl: (String) -> Unit,
    onPasteClipboard: () -> String?,
    onOpenSnifferBrowser: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Download, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Bailoader — Download Anything",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close")
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Works with ANY link (ZIP, APK, PDF, MP3, MP4, YouTube, TikTok, Facebook).\nIn TikTok/YouTube/Facebook: tap Share -> Copy link then tap the Floating Bubble, or Share -> Download with Bailoader directly!",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }

            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Video or file URL") },
                placeholder = { Text("https://...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                OutlinedButton(
                    onClick = {
                        val pasted = onPasteClipboard()
                        if (!pasted.isNullOrBlank()) {
                            onInspectUrl(pasted)
                        } else {
                            Toast.makeText(ctx, "No link found in clipboard", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Paste Link")
                }

                Button(
                    onClick = {
                        val url = VideoResolver.extractFirstUrl(text)
                        if (url != null) onInspectUrl(url)
                    },
                    enabled = VideoResolver.extractFirstUrl(text) != null,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Get Qualities")
                }
            }

            Spacer(Modifier.height(2.dp))
            OutlinedButton(
                onClick = { onOpenSnifferBrowser(null) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Public, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Open Built-in Auto-Sniffer Browser")
            }
        }
    }
}
