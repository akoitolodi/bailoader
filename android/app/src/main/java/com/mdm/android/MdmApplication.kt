package com.mdm.android

import android.app.Application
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

        appScope.launch {
            try {
                YoutubeDL.getInstance().init(this@MdmApplication)
                FFmpeg.getInstance().init(this@MdmApplication)
                _ytdlpReady.value = true
                _ytdlpVersion.value = runCatching {
                    YoutubeDL.getInstance().version(this@MdmApplication)
                }.getOrNull() ?: "Bundled"
                initDeferred.complete(true)
                Log.i(TAG, "YoutubeDL + FFmpeg initialized (version=${_ytdlpVersion.value})")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize YoutubeDL / FFmpeg", e)
                _ytdlpVersion.value = "Init failed"
                initDeferred.complete(false)
            }
        }
    }

    companion object {
        private const val TAG = "MdmApplication"

        private val initDeferred = CompletableDeferred<Boolean>()

        private val _ytdlpReady = MutableStateFlow(false)
        val ytdlpReady: StateFlow<Boolean> = _ytdlpReady.asStateFlow()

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
