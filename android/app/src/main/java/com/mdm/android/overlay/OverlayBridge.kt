package com.mdm.android.overlay

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DetectedExternalMedia(
    val url: String,
    val sourceApp: String,
    val detectedAt: Long = System.currentTimeMillis()
)

/**
 * Shared live state bridging the browser URL watcher (`MdmUrlWatcherService`),
 * the system-wide floating bubble (`FloatingBubbleService`), and `ShareReceiverActivity`.
 */
object OverlayBridge {
    private val _bubbleRunning = MutableStateFlow(false)
    val bubbleRunning: StateFlow<Boolean> = _bubbleRunning.asStateFlow()

    private val _accessibilityRunning = MutableStateFlow(false)
    val accessibilityRunning: StateFlow<Boolean> = _accessibilityRunning.asStateFlow()

    private val _detectedExternal = MutableStateFlow<DetectedExternalMedia?>(null)
    val detectedExternal: StateFlow<DetectedExternalMedia?> = _detectedExternal.asStateFlow()

    fun setBubbleRunning(running: Boolean) {
        _bubbleRunning.value = running
    }

    fun setAccessibilityRunning(running: Boolean) {
        _accessibilityRunning.value = running
        if (!running) {
            _detectedExternal.value = null
        }
    }

    fun reportBrowserUrl(url: String?, sourceApp: String) {
        if (url.isNullOrBlank()) {
            _detectedExternal.value = null
        } else {
            val prev = _detectedExternal.value
            if (prev?.url != url) {
                _detectedExternal.value = DetectedExternalMedia(url = url, sourceApp = sourceApp)
            }
        }
    }

    fun clearDetected() {
        _detectedExternal.value = null
    }
}
