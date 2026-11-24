package com.mdm.android.overlay

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.mdm.android.browser.VideoSniffer
import com.mdm.android.engine.VideoResolver

/**
 * Optional local-only AccessibilityService that reads the visible address bar of mobile web
 * browsers (Chrome, Brave, Edge, Firefox, Opera, Vivaldi, Samsung Internet) so the Floating
 * MDM Download Bubble lights up green automatically whenever a video page is open in Chrome.
 *
 * Never inspects non-browser apps, password fields, or private messages.
 */
class MdmUrlWatcherService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        OverlayBridge.setAccessibilityRunning(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return

        val browserInfo = SUPPORTED_BROWSERS[pkg]
        if (browserInfo == null) {
            // Left a browser (e.g. switched to TikTok/YouTube/Home): clear stale Chrome URL
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                pkg != packageName &&
                !pkg.startsWith("com.android.systemui")
            ) {
                OverlayBridge.clearDetected()
            }
            return
        }

        val root = rootInActiveWindow ?: return
        try {
            val rawUrl = extractAddressBarText(root, browserInfo.urlBarIds)
            val normalized = normalizeUrl(rawUrl)
            if (normalized != null && isDownloadablePageOrMedia(normalized)) {
                OverlayBridge.reportBrowserUrl(normalized, browserInfo.label)
            } else if (normalized != null) {
                OverlayBridge.clearDetected()
            }
        } finally {
            runCatching { root.recycle() }
        }
    }

    override fun onInterrupt() {
        OverlayBridge.clearDetected()
    }

    override fun onDestroy() {
        OverlayBridge.setAccessibilityRunning(false)
        super.onDestroy()
    }

    private fun extractAddressBarText(
        root: AccessibilityNodeInfo,
        viewIds: List<String>
    ): String? {
        for (id in viewIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            if (!nodes.isNullOrEmpty()) {
                val text = nodes.firstOrNull()?.text?.toString()?.trim()
                nodes.forEach { runCatching { it.recycle() } }
                if (!text.isNullOrBlank()) return text
            }
        }
        return null
    }

    companion object {
        private data class BrowserSpec(val label: String, val urlBarIds: List<String>)

        private val SUPPORTED_BROWSERS = mapOf(
            "com.android.chrome" to BrowserSpec("Chrome", listOf("com.android.chrome:id/url_bar")),
            "com.chrome.beta" to BrowserSpec("Chrome Beta", listOf("com.chrome.beta:id/url_bar")),
            "com.chrome.dev" to BrowserSpec("Chrome Dev", listOf("com.chrome.dev:id/url_bar")),
            "com.brave.browser" to BrowserSpec("Brave", listOf("com.brave.browser:id/url_bar")),
            "com.microsoft.emmx" to BrowserSpec("Edge", listOf("com.microsoft.emmx:id/url_bar")),
            "com.opera.browser" to BrowserSpec("Opera", listOf("com.opera.browser:id/url_field")),
            "com.vivaldi.browser" to BrowserSpec("Vivaldi", listOf("com.vivaldi.browser:id/url_bar")),
            "com.sec.android.app.sbrowser" to BrowserSpec(
                "Samsung Internet",
                listOf("com.sec.android.app.sbrowser:id/location_bar_edit_text")
            ),
            "org.mozilla.firefox" to BrowserSpec(
                "Firefox",
                listOf(
                    "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
                    "org.mozilla.firefox:id/url_bar_title"
                )
            ),
            "org.mozilla.fenix" to BrowserSpec(
                "Firefox",
                listOf("org.mozilla.fenix:id/mozac_browser_toolbar_url_view")
            )
        )

        internal fun normalizeUrl(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            if (trimmed.contains(' ')) return null
            val withScheme = when {
                trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) -> trimmed
                trimmed.contains('.') -> "https://$trimmed"
                else -> return null
            }
            return withScheme
        }

        private val DIRECT_FILE_EXTS = listOf(
            ".mp4", ".webm", ".mkv", ".mov", ".m4v", ".avi",
            ".mp3", ".m4a", ".opus", ".flac", ".wav", ".ogg",
            ".zip", ".rar", ".7z", ".tar", ".gz", ".tgz", ".xz", ".bz2",
            ".apk", ".apks", ".xapk", ".pdf", ".epub", ".iso", ".img",
            ".exe", ".msi", ".dmg", ".deb", ".rpm", ".bin", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx"
        )

        internal fun isDownloadablePageOrMedia(url: String): Boolean {
            if (VideoSniffer.detectCanonicalVideoPage(url, "", "") != null) return true
            if (VideoResolver.isHlsUrl(url) || VideoResolver.isDashUrl(url)) return true
            val lower = url.lowercase().substringBefore('?')
            return DIRECT_FILE_EXTS.any { lower.endsWith(it) }
        }
    }
}
