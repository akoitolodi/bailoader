package com.mdm.android

import android.app.Application
import android.content.Context
import android.util.Log
import com.mdm.android.engine.DownloadRepository
import com.mdm.android.service.DownloadForegroundService
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MdmApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        DownloadForegroundService.ensureChannels(this)
        DownloadRepository.init(this)
        com.mdm.android.browser.BrowserStore.init(this)

        appScope.launch {
            try {
                YoutubeDL.getInstance().init(this@MdmApplication)
                FFmpeg.getInstance().init(this@MdmApplication)
                _ytdlpReady.value = true
                val initialVer = runCatching {
                    YoutubeDL.getInstance().version(this@MdmApplication)
                }.getOrNull() ?: "Bundled"
                _ytdlpVersion.value = initialVer
                initDeferred.complete(true)
                Log.i(TAG, "YoutubeDL + FFmpeg initialized (version=$initialVer)")

                // Auto-update yt-dlp silently if bundled copy is stale or >24h since last check
                maybeAutoUpdateYtdlp(this@MdmApplication, initialVer)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize YoutubeDL / FFmpeg", e)
                _ytdlpVersion.value = "Init failed"
                initDeferred.complete(false)
            }
        }
    }

    private fun maybeAutoUpdateYtdlp(context: Context, currentVersion: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastCheck = prefs.getLong(KEY_LAST_YTDLP_UPDATE, 0L)
        val now = System.currentTimeMillis()
        val isBundledStale = currentVersion.startsWith("2025.") || currentVersion == "Bundled"
        if (!isBundledStale && (now - lastCheck) < UPDATE_INTERVAL_MS) return

        _ytdlpUpdating.value = true
        try {
            val status = runCatching {
                YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._STABLE)
            }.recoverCatching {
                YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._NIGHTLY)
            }.getOrNull()

            if (status != null) {
                prefs.edit().putLong(KEY_LAST_YTDLP_UPDATE, now).apply()
                val updatedVer = runCatching {
                    YoutubeDL.getInstance().version(context)
                }.getOrNull()
                if (!updatedVer.isNullOrBlank()) {
                    _ytdlpVersion.value = updatedVer
                }
                Log.i(TAG, "yt-dlp auto-update finished: status=$status version=${_ytdlpVersion.value}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "yt-dlp auto-update skipped: ${e.message}")
        } finally {
            _ytdlpUpdating.value = false
        }
    }

    companion object {
        private const val TAG = "MdmApplication"
        private const val PREFS_NAME = "mdm_prefs"
        private const val KEY_LAST_YTDLP_UPDATE = "last_ytdlp_update_ms"
        private const val UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L

        private val initDeferred = CompletableDeferred<Boolean>()

        private val _ytdlpReady = MutableStateFlow(false)
        val ytdlpReady: StateFlow<Boolean> = _ytdlpReady.asStateFlow()

        private val _ytdlpUpdating = MutableStateFlow(false)
        val ytdlpUpdating: StateFlow<Boolean> = _ytdlpUpdating.asStateFlow()

        private val _ytdlpVersion = MutableStateFlow("Initializing...")
        val ytdlpVersion: StateFlow<String> = _ytdlpVersion.asStateFlow()

        /**
         * Suspends until embedded yt-dlp + FFmpeg finish first-launch extraction so
         * cold-start Share intents never race against initialization.
         */
        suspend fun awaitYtdlpReady(timeoutMs: Long = 30_000L): Boolean {
            if (_ytdlpReady.value) return true
            return withTimeoutOrNull(timeoutMs) { initDeferred.await() } ?: false
        }

        fun refreshYtdlpVersion(version: String) {
            _ytdlpVersion.value = version
        }
    }
}
