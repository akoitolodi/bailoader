package com.mdm.android.engine

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln
import kotlin.math.pow

enum class DownloadKind {
    DIRECT,
    HLS,
    YTDLP_STREAM,
    YTDLP_DIRECT
}

enum class DownloadStatus {
    PROBING,
    DOWNLOADING,
    MERGING,
    PAUSED,
    DONE,
    FAILED
}

data class SegmentProgress(
    val start: Long,
    val cursor: Long,
    val end: Long
)

data class DownloadTaskItem(
    val id: String,
    val title: String,
    val fileName: String,
    val url: String,
    val audioUrl: String? = null,
    val pageUrl: String? = null,
    val ytdlpFormatSelector: String? = null,
    val withoutCookies: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val kind: DownloadKind,
    val status: DownloadStatus = DownloadStatus.PROBING,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val speedBytesPerSec: Long = 0L,
    val activeConnections: Int = 0,
    val maxConnections: Int = 8,
    val resumable: Boolean = true,
    val segments: List<SegmentProgress> = emptyList(),
    val stagingPath: String? = null,
    val stagingAudioPath: String? = null,
    val stateFilePath: String? = null,
    val publicUri: String? = null,
    val publicPath: String? = null,
    val mimeType: String = "application/octet-stream",
    val qualityLabel: String? = null,
    val fromByteSniff: Boolean = false,
    val error: String? = null,
    val overrideProgress: Float? = null,
    val createdAt: Long = System.currentTimeMillis()
) {
    val progressFraction: Float
        get() {
            val total = totalBytes
            if (total != null && total > 0L) {
                return (downloadedBytes.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
            }
            return (overrideProgress ?: 0f).coerceIn(0f, 1f)
        }

    val isVideo: Boolean
        get() = mimeType.startsWith("video/") ||
            fileName.endsWith(".mp4", true) ||
            fileName.endsWith(".mkv", true) ||
            fileName.endsWith(".webm", true) ||
            fileName.endsWith(".ts", true)

    val isAudio: Boolean
        get() = mimeType.startsWith("audio/") ||
            fileName.endsWith(".mp3", true) ||
            fileName.endsWith(".m4a", true) ||
            fileName.endsWith(".opus", true)

    val isActive: Boolean
        get() = status == DownloadStatus.PROBING ||
            status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.MERGING
}

data class QualityChoice(
    val id: String,
    val label: String,
    val badge: String,
    val ext: String,
    val height: Int? = null,
    val fps: Int? = null,
    val codec: String? = null,
    val estimatedBytes: Long? = null,
    val approxSize: Boolean = false,
    val isAudioOnly: Boolean = false,
    val downloadKind: DownloadKind,
    val streamUrl: String,
    val audioStreamUrl: String? = null,
    val ytdlpFormatSelector: String? = null,
    val withoutCookies: Boolean = false,
    val fromByteSniff: Boolean = false,
    val headers: Map<String, String> = emptyMap()
)

data class ResolvedMedia(
    val title: String,
    val sourceUrl: String,
    val pageUrl: String? = null,
    val thumbnailUrl: String? = null,
    val durationSecs: Double? = null,
    val isLive: Boolean = false,
    val isDrm: Boolean = false,
    val sourceKindLabel: String,
    val choices: List<QualityChoice>,
    val canDeepLookupWithYtdlp: Boolean = false
)

data class SniffedMedia(
    val url: String,
    val pageUrl: String,
    val pageTitle: String,
    val mimeType: String,
    val kind: SniffedKind,
    val headers: Map<String, String>,
    val contentLength: Long? = null,
    val contentDisposition: String? = null,
    val suggestedFileName: String? = null,
    val detectedAt: Long = System.currentTimeMillis()
)

enum class SniffedKind {
    HLS,
    DASH,
    DIRECT_VIDEO,
    DIRECT_AUDIO,
    DIRECT_FILE,
    VIDEO_PAGE
}

data class ProbeResult(
    val ok: Boolean,
    val finalUrl: String?,
    val fileName: String?,
    val size: Long?,
    val webPage: Boolean,
    val error: String?
)

data class NativeSnapshot(
    val id: String,
    val state: String,
    val url: String,
    val file: String?,
    val audioFile: String?,
    val stateFile: String?,
    val size: Long?,
    val downloaded: Long,
    val speedBytesPerSec: Long,
    val activeConnections: Int,
    val resumable: Boolean?,
    val segments: List<SegmentProgress>,
    val error: String?
)

object EngineJson {
    fun headersToJson(headers: Map<String, String>): String {
        val obj = JSONObject()
        for ((k, v) in headers) {
            if (k.isNotBlank() && v.isNotBlank()) {
                obj.put(k, v)
            }
        }
        return obj.toString()
    }

    fun parseProbe(json: String): ProbeResult {
        return try {
            val o = JSONObject(json)
            ProbeResult(
                ok = o.optBoolean("ok", false),
                finalUrl = o.optStringOrNull("finalUrl"),
                fileName = o.optStringOrNull("fileName"),
                size = if (o.isNull("size")) null else o.optLong("size"),
                webPage = o.optBoolean("webPage", false),
                error = o.optStringOrNull("error")
            )
        } catch (e: Exception) {
            ProbeResult(false, null, null, null, false, e.message)
        }
    }

    fun parseSnapshots(json: String): List<NativeSnapshot> {
        return try {
            val arr = JSONArray(json)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val segArr = o.optJSONArray("segments") ?: JSONArray()
                    val segs = buildList(segArr.length()) {
                        for (j in 0 until segArr.length()) {
                            val s = segArr.getJSONObject(j)
                            add(
                                SegmentProgress(
                                    start = s.optLong("start"),
                                    cursor = s.optLong("cursor"),
                                    end = s.optLong("end")
                                )
                            )
                        }
                    }
                    add(
                        NativeSnapshot(
                            id = o.optString("id"),
                            state = o.optString("state"),
                            url = o.optString("url"),
                            file = o.optStringOrNull("file"),
                            audioFile = o.optStringOrNull("audioFile"),
                            stateFile = o.optStringOrNull("stateFile"),
                            size = if (o.isNull("size")) null else o.optLong("size"),
                            downloaded = o.optLong("downloaded"),
                            speedBytesPerSec = o.optLong("speedBytesPerSec"),
                            activeConnections = o.optInt("activeConnections"),
                            resumable = if (o.isNull("resumable")) null else o.optBoolean("resumable"),
                            segments = segs,
                            error = o.optStringOrNull("error")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val v = optString(key)
        return v.ifBlank { null }
    }
}

object FormatUtils {
    fun bytes(count: Long?): String {
        if (count == null || count < 0) return "Unknown"
        if (count < 1024) return "$count B"
        val exp = (ln(count.toDouble()) / ln(1024.0)).toInt().coerceAtMost(4)
        val unit = "KMGT"[exp - 1]
        val value = count / 1024.0.pow(exp.toDouble())
        return String.format("%.1f %sB", value, unit)
    }

    fun speed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0) return "0 KB/s"
        return "${bytes(bytesPerSec)}/s"
    }

    fun eta(downloaded: Long, total: Long?, speed: Long): String {
        if (total == null || total <= downloaded || speed <= 0) return ""
        val secs = (total - downloaded) / speed
        return when {
            secs < 60 -> "${secs}s left"
            secs < 3600 -> "${secs / 60}m ${secs % 60}s left"
            else -> "${secs / 3600}h ${(secs % 3600) / 60}m left"
        }
    }

    fun duration(secs: Double?): String {
        if (secs == null || secs <= 0) return ""
        val total = secs.toLong()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s)
        else String.format("%d:%02d", m, s)
    }

    fun sanitizeFileName(raw: String, fallbackExt: String = "mp4"): String {
        val cleaned = raw
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val (rawStem, rawExt) = FileNameResolver.splitStemAndExtension(cleaned)
        val stem = rawStem
            .take(100)
            .trimEnd('.', ' ')
            .ifBlank { "download_${System.currentTimeMillis() / 1000}" }
        val cleanFallback = fallbackExt.trim().trimStart('.').lowercase()
        val finalExt = when {
            rawExt != null && (
                !FileNameResolver.isGenericOrPlaceholderExtension(rawExt) ||
                    cleanFallback.isEmpty() ||
                    (rawExt == "bin" && cleanFallback == "bin")
                ) -> rawExt
            cleanFallback.isNotEmpty() -> cleanFallback
            else -> return stem
        }
        return "$stem.$finalExt"
    }
}
