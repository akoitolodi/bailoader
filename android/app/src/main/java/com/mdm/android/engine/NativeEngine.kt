package com.mdm.android.engine

import android.util.Log

/**
 * Direct JNI bridge to Mister Download Manager's Rust core (`libmdm_android.so`).
 * Wraps `mdm-engine` (multi-connection dynamic segmentation + resume) and
 * `mdm-tools::pieces` (parallel HLS segment downloading + AES-128 decryption).
 */
object NativeEngine {
    private const val TAG = "NativeEngine"

    @Volatile
    var isLoaded: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("mdm_android")
            isLoaded = true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load libmdm_android.so", t)
            isLoaded = false
        }
    }

    @JvmStatic
    external fun initEngine(stateDir: String): String

    @JvmStatic
    external fun setGlobalSpeedLimit(bytesPerSec: Long)

    @JvmStatic
    external fun probeUrl(url: String, headersJson: String): String

    @JvmStatic
    external fun parseHlsMaster(url: String, headersJson: String): String

    @JvmStatic
    external fun extractPageVideos(url: String, headersJson: String): String

    @JvmStatic
    external fun startDownload(
        id: String,
        url: String,
        destDir: String,
        fileName: String,
        headersJson: String,
        maxConnections: Int,
        speedLimit: Long
    ): String

    @JvmStatic
    external fun resumeDownload(
        id: String,
        stateFile: String,
        url: String,
        destDir: String,
        fileName: String,
        headersJson: String,
        maxConnections: Int,
        speedLimit: Long
    ): String

    @JvmStatic
    external fun startHlsDownload(
        id: String,
        videoPlaylistUrl: String,
        audioPlaylistUrl: String,
        destDir: String,
        fileName: String,
        headersJson: String,
        maxConnections: Int,
        estimatedBytes: Long
    ): String

    @JvmStatic
    external fun pauseDownload(id: String)

    @JvmStatic
    external fun removeDownload(id: String)

    @JvmStatic
    external fun setTaskSpeedLimit(id: String, bytesPerSec: Long)

    @JvmStatic
    external fun getSnapshotsJson(): String
}
