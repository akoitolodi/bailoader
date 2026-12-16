package com.mdm.android.browser

/**
 * Pure navigation decision helpers for browser Back handling so unit tests can verify
 * real-browser Back priority without Android WebView dependencies.
 */
object BrowserNavigation {

    sealed class BackAction {
        data object ExitFullscreen : BackAction()
        data object CloseFindBar : BackAction()
        data object ClearAddressFocus : BackAction()
        data class GoBackInWebView(val steps: Int) : BackAction()
        data object StopPendingLoad : BackAction()
        data class CloseChildTab(val openerTabId: String) : BackAction()
        data object ReturnToHome : BackAction()
        data object PassThrough : BackAction()
    }

    /**
     * Walks backwards from [currentIndex] - 1 in [historyUrls] skipping blank or `about:blank`
     * placeholders and returns the step delta (> 0) for `WebView.goBackOrForward(-steps)`,
     * or `null` if no valid prior entry exists.
     */
    fun resolveBackStep(historyUrls: List<String>, currentIndex: Int): Int? {
        if (historyUrls.isEmpty() || currentIndex <= 0) return null
        val start = minOf(currentIndex - 1, historyUrls.lastIndex)
        for (i in start downTo 0) {
            val candidate = historyUrls[i].trim()
            if (candidate.isNotEmpty() && !candidate.equals("about:blank", ignoreCase = true)) {
                return currentIndex - i
            }
        }
        return null
    }

    fun decideBackAction(
        fullscreenOpen: Boolean,
        findBarOpen: Boolean,
        addressFocused: Boolean,
        showHome: Boolean,
        historyUrls: List<String>,
        currentHistoryIndex: Int,
        webViewCanGoBack: Boolean,
        hasPendingNavigation: Boolean,
        hasCommittedPage: Boolean,
        openerTabId: String?,
        openerExists: Boolean
    ): BackAction {
        if (fullscreenOpen) return BackAction.ExitFullscreen
        if (findBarOpen) return BackAction.CloseFindBar
        if (addressFocused) return BackAction.ClearAddressFocus
        if (showHome) return BackAction.PassThrough

        resolveBackStep(historyUrls, currentHistoryIndex)?.let { steps ->
            return BackAction.GoBackInWebView(steps)
        }
        if (webViewCanGoBack) {
            return BackAction.GoBackInWebView(1)
        }
        if (hasPendingNavigation && hasCommittedPage) {
            return BackAction.StopPendingLoad
        }
        if (openerTabId != null && openerExists) {
            return BackAction.CloseChildTab(openerTabId)
        }
        return BackAction.ReturnToHome
    }
}
