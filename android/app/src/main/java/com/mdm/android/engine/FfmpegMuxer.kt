package com.mdm.android.engine

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileInputStream

/**
 * Invokes the FFmpeg binary bundled by `youtubedl-android:ffmpeg` to losslessly remux
 * HLS `.ts` / fMP4 / local `.m3u8` streams or merge separate high-resolution video + audio streams into `.mp4`.
 */
object FfmpegMuxer {
    private const val TAG = "FfmpegMuxer"

    private enum class InputFormat {
        LOCAL_M3U8,
        FMP4,
        MPEG_TS,
        OTHER
    }

    private fun detectInputFormat(file: File): InputFormat {
        if (file.name.endsWith(".m3u8", ignoreCase = true)) {
            return InputFormat.LOCAL_M3U8
        }
        val head = runCatching {
            FileInputStream(file).use { input ->
                val buf = ByteArray(16)
                val n = input.read(buf)
                if (n > 0) buf.copyOf(n) else ByteArray(0)
            }
        }.getOrNull() ?: return InputFormat.OTHER

        if (head.size >= 8) {
            val box = String(head, 4, 4, Charsets.ISO_8859_1)
            if (box == "ftyp" || box == "moof" || box == "styp" || box == "sidx") {
                return InputFormat.FMP4
            }
        }
        if (head.isNotEmpty() && (head[0].toInt() and 0xFF) == 0x47) {
            return InputFormat.MPEG_TS
        }
        return InputFormat.OTHER
    }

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

    private fun appendInputArgs(args: MutableList<String>, file: File, fmt: InputFormat) {
        args += listOf("-fflags", "+genpts+igndts+discardcorrupt", "-err_detect", "ignore_err")
        if (fmt == InputFormat.LOCAL_M3U8) {
            args += listOf("-allowed_extensions", "ALL", "-protocol_whitelist", "file,crypto,data")
        }
        args += listOf("-i", file.absolutePath)
    }

    /**
     * Losslessly muxes [videoInput] (and optional [audioInput]) into [outputMp4].
     * Handles MPEG-TS, fMP4, and local `.m3u8` (discontinuity / `#EXT-X-MAP`) inputs cleanly.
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
        val hasAudioFile = audioInput != null && audioInput.exists()
        val videoFmt = detectInputFormat(videoInput)
        val audioFmt = if (hasAudioFile) detectInputFormat(audioInput!!) else InputFormat.OTHER

        // Only apply aac_adtstoasc for actual MPEG-TS inputs; never on fMP4 where AAC is already ASC.
        val useAdtsFilter = isHlsTransportStream &&
            videoFmt != InputFormat.FMP4 &&
            (!hasAudioFile || audioFmt != InputFormat.FMP4) &&
            videoFmt != InputFormat.LOCAL_M3U8

        fun buildArgs(withAdtsBsf: Boolean): List<String> {
            val args = mutableListOf(
                bin.absolutePath,
                "-y",
                "-hide_banner",
                "-loglevel", "error"
            )
            appendInputArgs(args, videoInput, videoFmt)
            if (hasAudioFile) {
                appendInputArgs(args, audioInput!!, audioFmt)
                args += listOf("-map", "0:v:0", "-map", "1:a:0")
            } else {
                args += listOf("-map", "0:v:0", "-map", "0:a?")
            }
            args += listOf("-c", "copy")
            if (withAdtsBsf) {
                args += listOf("-bsf:a", "aac_adtstoasc")
            }
            args += listOf(
                "-avoid_negative_ts", "make_zero",
                "-max_muxing_queue_size", "4096",
                "-movflags", "+faststart",
                outputMp4.absolutePath
            )
            return args
        }

        if (runProcess(buildArgs(withAdtsBsf = useAdtsFilter), ldPath) &&
            outputMp4.exists() && outputMp4.length() > 0
        ) {
            return true
        }

        // Fallback: retry with toggled aac_adtstoasc (covers local .m3u8 TS streams that need it,
        // or TS streams whose audio is MP3/Opus/already ASC).
        if (isHlsTransportStream) {
            outputMp4.delete()
            if (runProcess(buildArgs(withAdtsBsf = !useAdtsFilter), ldPath) &&
                outputMp4.exists() && outputMp4.length() > 0
            ) {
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
