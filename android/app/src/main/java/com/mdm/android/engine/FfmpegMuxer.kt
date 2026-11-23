package com.mdm.android.engine

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Invokes the FFmpeg binary bundled by `youtubedl-android:ffmpeg` to losslessly remux
 * HLS `.ts` streams or merge separate high-resolution video + audio streams into `.mp4`.
 */
object FfmpegMuxer {
    private const val TAG = "FfmpegMuxer"

    private fun findFfmpegBinary(context: Context): Pair<File, String>? {
        val nativeLibDir = File(context.applicationInfo.nativeLibraryDir)
        val ffmpegBin = File(nativeLibDir, "libffmpeg.so")
        val packagesDir = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val ffmpegLibDir = File(packagesDir, "ffmpeg/usr/lib")
        val pythonLibDir = File(packagesDir, "python/usr/lib")
        val ffmpegBinFallback = File(packagesDir, "ffmpeg/usr/bin/ffmpeg")

        val executable = when {
            ffmpegBin.exists() && ffmpegBin.canExecute() -> ffmpegBin
            ffmpegBinFallback.exists() && ffmpegBinFallback.canExecute() -> ffmpegBinFallback
            else -> return null
        }

        val ldPaths = listOf(
            ffmpegLibDir.absolutePath,
            pythonLibDir.absolutePath,
            nativeLibDir.absolutePath
        )
            .filter { File(it).exists() }
            .joinToString(":")
        return executable to ldPaths
    }

    /**
     * Losslessly muxes [videoInput] (and optional [audioInput]) into [outputMp4].
     * Returns true on success.
     */
    fun remuxToMp4(
        context: Context,
        videoInput: File,
        audioInput: File?,
        outputMp4: File,
        isHlsTransportStream: Boolean = false
    ): Boolean {
        val found = findFfmpegBinary(context) ?: run {
            Log.w(TAG, "Bundled FFmpeg executable not found")
            return false
        }
        val (bin, ldPath) = found

        // First attempt: stream copy with faststart (+ aac_adtstoasc for HLS MPEG-TS -> MP4)
        val primaryArgs = mutableListOf(
            bin.absolutePath,
            "-y",
            "-hide_banner",
            "-loglevel", "error",
            "-i", videoInput.absolutePath
        )
        if (audioInput != null && audioInput.exists()) {
            primaryArgs += listOf("-i", audioInput.absolutePath)
        }
        primaryArgs += listOf("-c", "copy")
        if (isHlsTransportStream) {
            primaryArgs += listOf("-bsf:a", "aac_adtstoasc")
        }
        primaryArgs += listOf("-movflags", "+faststart", outputMp4.absolutePath)

        if (runProcess(primaryArgs, ldPath) && outputMp4.exists() && outputMp4.length() > 0) {
            return true
        }

        // Second attempt without bitstream filter (e.g., if audio is already MP4/Opus/MP3 or fMP4 HLS)
        if (isHlsTransportStream) {
            outputMp4.delete()
            val fallbackArgs = mutableListOf(
                bin.absolutePath,
                "-y",
                "-hide_banner",
                "-loglevel", "error",
                "-i", videoInput.absolutePath
            )
            if (audioInput != null && audioInput.exists()) {
                fallbackArgs += listOf("-i", audioInput.absolutePath)
            }
            fallbackArgs += listOf("-c", "copy", "-movflags", "+faststart", outputMp4.absolutePath)
            if (runProcess(fallbackArgs, ldPath) && outputMp4.exists() && outputMp4.length() > 0) {
                return true
            }
        }
        outputMp4.delete()
        return false
    }

    private fun runProcess(cmd: List<String>, ldLibraryPath: String): Boolean {
        return try {
            val pb = ProcessBuilder(cmd)
            if (ldLibraryPath.isNotEmpty()) {
                pb.environment()["LD_LIBRARY_PATH"] = ldLibraryPath
            }
            pb.redirectErrorStream(true)
            val proc = pb.start()
            val output = proc.inputStream.bufferedReader().use { it.readText() }
            val exit = proc.waitFor()
            if (exit != 0) {
                Log.w(TAG, "FFmpeg exited with $exit: $output")
            }
            exit == 0
        } catch (e: Exception) {
            Log.e(TAG, "FFmpeg execution error", e)
            false
        }
    }
}
