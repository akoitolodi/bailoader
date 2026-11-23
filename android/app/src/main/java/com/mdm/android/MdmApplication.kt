package com.mdm.android

import android.app.Application
import android.util.Log
import com.mdm.android.engine.DownloadRepository
import com.mdm.android.service.DownloadForegroundService
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
                Log.i(TAG, "YoutubeDL + FFmpeg initialized (version=${_ytdlpVersion.value})")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize YoutubeDL / FFmpeg", e)
            }
        }
    }

    companion object {
        private const val TAG = "MdmApplication"

        private val _ytdlpReady = MutableStateFlow(false)
        val ytdlpReady: StateFlow<Boolean> = _ytdlpReady.asStateFlow()

        private val _ytdlpVersion = MutableStateFlow("Initializing...")
        val ytdlpVersion: StateFlow<String> = _ytdlpVersion.asStateFlow()

        fun refreshYtdlpVersion(version: String) {
            _ytdlpVersion.value = version
        }
    }
}
