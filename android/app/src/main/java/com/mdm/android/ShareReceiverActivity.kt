package com.mdm.android

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.mdm.android.engine.DownloadRepository
import com.mdm.android.engine.ResolvedMedia
import com.mdm.android.engine.VideoResolver
import com.mdm.android.ui.components.QualityPickerSheet
import com.mdm.android.ui.theme.MdmTheme
import kotlinx.coroutines.launch

/**
 * Transparent overlay activity triggered when the user taps "Share -> Download with MDM"
 * from YouTube, TikTok, Instagram, X, Reddit, or Chrome. Opens the resolution picker right
 * on top of the underlying app, starts the download in the background, and returns seamlessly.
 */
class ShareReceiverActivity : ComponentActivity() {

    private var activeSharedUrl by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val initialUrl = extractSharedUrl(intent)
        if (initialUrl.isNullOrBlank()) {
            Toast.makeText(this, "No downloadable link found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        activeSharedUrl = initialUrl

        setContent {
            MdmTheme {
                val sharedUrl = activeSharedUrl ?: return@MdmTheme
                val scope = rememberCoroutineScope()
                val settings by DownloadRepository.settings.collectAsState()
                var loading by remember { mutableStateOf(true) }
                var resolved by remember { mutableStateOf<ResolvedMedia?>(null) }
                var error by remember { mutableStateOf<String?>(null) }

                fun runLookup(targetUrl: String, forceYtdlp: Boolean = false) {
                    loading = true
                    resolved = null
                    error = null
                    scope.launch {
                        val res = if (forceYtdlp) {
                            VideoResolver.resolveWithYtdlp(targetUrl)
                        } else {
                            VideoResolver.resolveAnyUrl(this@ShareReceiverActivity, targetUrl)
                        }
                        loading = false
                        res.onSuccess { resolved = it }
                            .onFailure { error = it.message ?: "Could not inspect link" }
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
                    onRetry = { runLookup(sharedUrl, forceYtdlp = false) },
                    onDeepLookup = { runLookup(sharedUrl, forceYtdlp = true) },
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
                            "Downloading ${choice.height?.let { "${it}p" } ?: choice.ext.uppercase()} in background...",
                            Toast.LENGTH_SHORT
                        ).show()
                        finish()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextUrl = extractSharedUrl(intent)
        if (!nextUrl.isNullOrBlank()) {
            activeSharedUrl = nextUrl
        }
    }

    private fun extractSharedUrl(intent: Intent?): String? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                    ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
                    ?: ""
                VideoResolver.extractFirstUrl(text)
            }
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
    }
}
