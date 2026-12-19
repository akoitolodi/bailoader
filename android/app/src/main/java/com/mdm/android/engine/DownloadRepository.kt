package com.mdm.android.engine

import android.content.Context
import android.content.Intent
import android.util.Log
import com.mdm.android.service.DownloadForegroundService
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class AppSettings(
    val defaultConnections: Int = 16,
    val speedLimitKbPerSec: Long = 0L, // 0 = unlimited
    val adBlockEnabled: Boolean = true,
    val autoPopupOnVideoPlay: Boolean = false
)

/**
 * Single source of truth for all downloads, coordinating:
 * - Rust `mdm-engine` multi-connection downloads & pause/resume
 * - Rust `mdm-tools::pieces` parallel HLS downloads + FFmpeg remux to MP4
 * - Embedded `yt-dlp` + FFmpeg downloads for YouTube/TikTok/1000+ sites
 * - Persistent history, stall auto-recovery watchdog & Android Foreground Service lifecycle
 */
object DownloadRepository {
    private const val TAG = "DownloadRepository"
    private const val PREFS_NAME = "mdm_prefs"
    private const val KEY_HISTORY = "download_history_json"
    private const val KEY_CONNS = "default_connections"
    private const val KEY_SPEED = "speed_limit_kbps"
    private const val KEY_ADBLOCK = "adblock_enabled"
    private const val KEY_AUTOPOPUP = "auto_popup_video"

    private const val STALL_TIMEOUT_MS = 22_000L
    private const val MAX_STALL_RECOVERIES = 3

    private data class StallTracker(
        var lastBytes: Long,
        var lastAdvanceMs: Long,
        var recoveries: Int = 0
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appContext: Context

    private val _tasks = MutableStateFlow<List<DownloadTaskItem>>(emptyList())
    val tasks: StateFlow<List<DownloadTaskItem>> = _tasks.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val finalizingIds = ConcurrentHashMap.newKeySet<String>()
    private val stallTrackers = ConcurrentHashMap<String, StallTracker>()
    private val ytdlpFallbackAttempted = ConcurrentHashMap.newKeySet<String>()
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext

        loadSettings()
        loadHistory()

        if (NativeEngine.isLoaded) {
            val staging = MediaPublisher.stagingDir(appContext).absolutePath
            NativeEngine.initEngine(staging)
            val limitBytes = _settings.value.speedLimitKbPerSec * 1024L
            NativeEngine.setGlobalSpeedLimit(limitBytes)
        }

        startNativePoller()
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        if (NativeEngine.isLoaded) {
            NativeEngine.setGlobalSpeedLimit(next.speedLimitKbPerSec * 1024L)
        }
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putInt(KEY_CONNS, next.defaultConnections)
            .putLong(KEY_SPEED, next.speedLimitKbPerSec)
            .putBoolean(KEY_ADBLOCK, next.adBlockEnabled)
            .putBoolean(KEY_AUTOPOPUP, next.autoPopupOnVideoPlay)
            .apply()
    }

    fun enqueueChoice(
        title: String,
        choice: QualityChoice,
        customFileName: String? = null,
        maxConnections: Int = _settings.value.defaultConnections,
        pageUrl: String? = null
    ): DownloadTaskItem {
        val id = UUID.randomUUID().toString()
        val fileName = FormatUtils.sanitizeFileName(
            customFileName?.takeIf { it.isNotBlank() } ?: title,
            fallbackExt = choice.ext
        )
        val task = DownloadTaskItem(
            id = id,
            title = title,
            fileName = fileName,
            url = choice.streamUrl,
            audioUrl = choice.audioStreamUrl,
            pageUrl = pageUrl,
            ytdlpFormatSelector = choice.ytdlpFormatSelector,
            withoutCookies = choice.withoutCookies,
            headers = choice.headers,
            kind = choice.downloadKind,
            status = DownloadStatus.PROBING,
            totalBytes = choice.estimatedBytes,
            maxConnections = maxConnections.coerceIn(1, 32),
            mimeType = MediaPublisher.guessMimeType(fileName),
            qualityLabel = choice.label,
            fromByteSniff = choice.fromByteSniff
        )

        _tasks.update { listOf(task) + it }
        saveHistory()
        ensureForegroundService()

        when (choice.downloadKind) {
            DownloadKind.DIRECT -> startNativeDirect(task)
            DownloadKind.HLS -> startNativeHls(task)
            DownloadKind.YTDLP_DIRECT, DownloadKind.YTDLP_STREAM -> startYtdlpTask(task, choice.ext == "mp3")
        }
        return task
    }

    fun pauseTask(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        when (task.kind) {
            DownloadKind.DIRECT, DownloadKind.HLS -> {
                if (NativeEngine.isLoaded) NativeEngine.pauseDownload(id)
                updateTask(id) { it.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0, activeConnections = 0) }
            }
            DownloadKind.YTDLP_DIRECT, DownloadKind.YTDLP_STREAM -> {
                runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
                updateTask(id) { it.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0, activeConnections = 0) }
            }
        }
        saveHistory()
    }

    fun resumeTask(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        ensureForegroundService()
        updateTask(id) { it.copy(status = DownloadStatus.PROBING, error = null) }
        when (task.kind) {
            DownloadKind.DIRECT -> {
                val staging = MediaPublisher.stagingDir(appContext).absolutePath
                val headersJson = EngineJson.headersToJson(task.headers)
                scope.launch {
                    if (!NativeEngine.isLoaded) {
                        markFailed(id, "Native Rust engine not available")
                        return@launch
                    }
                    val raw = NativeEngine.resumeDownload(
                        id = task.id,
                        stateFile = task.stateFilePath ?: "",
                        url = task.url,
                        destDir = staging,
                        fileName = task.fileName,
                        headersJson = headersJson,
                        maxConnections = task.maxConnections,
                        speedLimit = 0L
                    )
                    checkActionResult(id, raw)
                }
            }
            DownloadKind.HLS -> startNativeHls(task)
            DownloadKind.YTDLP_DIRECT, DownloadKind.YTDLP_STREAM -> {
                startYtdlpTask(task, task.fileName.endsWith(".mp3", true))
            }
        }
    }

    fun deleteTask(id: String, deleteFiles: Boolean = true) {
        val task = _tasks.value.firstOrNull { it.id == id }
        if (NativeEngine.isLoaded) {
            NativeEngine.removeDownload(id)
        }
        runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
        if (deleteFiles && task != null) {
            task.stagingPath?.let { File(it).delete() }
            task.stagingAudioPath?.let { File(it).delete() }
            task.stateFilePath?.let { File(it).delete() }
            File(MediaPublisher.stagingDir(appContext), "yt_${task.id.take(8)}").deleteRecursively()
        }
        _tasks.update { list -> list.filterNot { it.id == id } }
        saveHistory()
    }

    fun pauseAll() {
        _tasks.value.filter { it.isActive }.forEach { pauseTask(it.id) }
    }

    fun resumeAll() {
        _tasks.value.filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED }
            .forEach { resumeTask(it.id) }
    }

    fun clearCompleted(): Int {
        val count = _tasks.value.count { it.status == DownloadStatus.DONE }
        if (count > 0) {
            _tasks.update { list -> list.filterNot { it.status == DownloadStatus.DONE } }
            saveHistory()
        }
        return count
    }

    private fun startNativeDirect(task: DownloadTaskItem) {
        scope.launch {
            if (!NativeEngine.isLoaded) {
                markFailed(task.id, "Native Rust engine (libmdm_android.so) failed to load")
                return@launch
            }
            val staging = MediaPublisher.stagingDir(appContext).absolutePath
            val raw = NativeEngine.startDownload(
                id = task.id,
                url = task.url,
                destDir = staging,
                fileName = task.fileName,
                headersJson = EngineJson.headersToJson(task.headers),
                maxConnections = task.maxConnections,
                speedLimit = 0L
            )
            checkActionResult(task.id, raw)
        }
    }

    private fun startNativeHls(task: DownloadTaskItem) {
        scope.launch {
            if (!NativeEngine.isLoaded) {
                markFailed(task.id, "Native Rust engine (libmdm_android.so) failed to load")
                return@launch
            }
            val staging = MediaPublisher.stagingDir(appContext).absolutePath
            val raw = NativeEngine.startHlsDownload(
                id = task.id,
                videoPlaylistUrl = task.url,
                audioPlaylistUrl = task.audioUrl ?: "",
                destDir = staging,
                fileName = task.fileName,
                headersJson = EngineJson.headersToJson(task.headers),
                maxConnections = task.maxConnections,
                estimatedBytes = task.totalBytes ?: 0L
            )
            checkActionResult(task.id, raw)
        }
    }

    private fun startYtdlpTask(task: DownloadTaskItem, extractMp3: Boolean) {
        scope.launch {
            var cookieFile: File? = null
            try {
                if (!com.mdm.android.MdmApplication.awaitYtdlpReady()) {
                    markFailed(task.id, "Video extractor is still initializing. Please retry.")
                    return@launch
                }
                val staging = MediaPublisher.stagingDir(appContext)
                val taskDir = File(staging, "yt_${task.id.take(8)}").apply { mkdirs() }
                val stem = task.fileName.substringBeforeLast('.', task.fileName)
                val outTemplate = File(taskDir, "$stem.%(ext)s").absolutePath
                val isYt = VideoResolver.isYoutubeHost(task.url)
                val cookieHeader = VideoResolver.headerValue(task.headers, "Cookie")
                if (!task.withoutCookies) {
                    cookieFile = VideoResolver.writeTempCookieFile(
                        appContext.cacheDir,
                        task.url,
                        cookieHeader,
                        task.pageUrl
                    )
                }
                val referer = VideoResolver.headerValue(task.headers, "Referer")
                val origin = VideoResolver.headerValue(task.headers, "Origin")
                val cleanUa = VideoResolver.headerValue(task.headers, "User-Agent")
                    ?.let { com.mdm.android.browser.VideoSniffer.cleanUserAgent(it) }
                    ?.takeIf { it.isNotBlank() && !isYt }

                fun buildDownloadRequest(includeCookiesAndUa: Boolean): YoutubeDLRequest =
                    YoutubeDLRequest(task.url).apply {
                        addOption("--no-playlist")
                        addOption("--no-warnings")
                        addOption("--continue")
                        addOption("--no-mtime")
                        addOption("--socket-timeout", "15")
                        addOption("--retries", "15")
                        addOption("--fragment-retries", "15")
                        addOption("--retry-sleep", "1")
                        addOption("--file-access-retries", "5")
                        addOption("--buffer-size", "64K")
                        // Bypass YouTube googlevideo single-stream throttling without breaking non-Range CDNs
                        if (isYt) {
                            addOption("--http-chunk-size", "10M")
                        }
                        addOption("--concurrent-fragments", task.maxConnections.coerceIn(1, 32).toString())
                        addOption("-o", outTemplate)

                        if (extractMp3) {
                            addOption("-f", task.ytdlpFormatSelector ?: "bestaudio/best")
                            addOption("-x")
                            addOption("--audio-format", "mp3")
                            addOption("--audio-quality", "0")
                        } else {
                            task.ytdlpFormatSelector?.let { addOption("-f", it) }
                            if (!task.isAudio) {
                                addOption("--merge-output-format", "mp4")
                            }
                        }

                        val speedKb = _settings.value.speedLimitKbPerSec
                        if (speedKb > 0) {
                            addOption("--limit-rate", "${speedKb}K")
                        }
                        referer?.let { addOption("--referer", it) }
                        origin?.let { addOption("--add-header", "Origin:$it") }
                        if (includeCookiesAndUa) {
                            cleanUa?.let { addOption("--user-agent", it) }
                            cookieFile?.let { addOption("--cookies", it.absolutePath) }
                        }
                    }

                updateTask(task.id) {
                    it.copy(
                        status = DownloadStatus.DOWNLOADING,
                        activeConnections = task.maxConnections.coerceIn(1, 32)
                    )
                }

                fun runYtdlpAttempt(req: YoutubeDLRequest) {
                    var sawCompleteStream = false
                    YoutubeDL.getInstance().execute(req, task.id) { progress, _, line ->
                        val isMerging = line.contains("[Merger]", true) ||
                            line.contains("[ExtractAudio]", true) ||
                            line.contains("[Fixup", true)
                        val parsedSpeed = parseYtdlpSpeed(line)
                        val parsedTotal = parseYtdlpSize(line)
                        val rawPct = progress.coerceIn(0f, 100f) / 100f
                        if (rawPct >= 0.999f) sawCompleteStream = true
                        // When merging split streams (video then audio), avoid jumping back to 0% visually
                        val displayPct = if (sawCompleteStream && rawPct < 0.99f && !isMerging) {
                            0.85f + rawPct * 0.14f
                        } else {
                            rawPct
                        }

                        updateTask(task.id) { cur ->
                            if (cur.status == DownloadStatus.PAUSED) cur
                            else {
                                val effectiveTotal = if (!sawCompleteStream) (parsedTotal ?: cur.totalBytes) else cur.totalBytes
                                val dlBytes = effectiveTotal?.let { (it * displayPct).toLong() } ?: cur.downloadedBytes
                                cur.copy(
                                    status = if (isMerging) DownloadStatus.MERGING else DownloadStatus.DOWNLOADING,
                                    downloadedBytes = dlBytes,
                                    totalBytes = effectiveTotal,
                                    overrideProgress = displayPct,
                                    speedBytesPerSec = if (isMerging) 0L else (parsedSpeed ?: cur.speedBytesPerSec)
                                )
                            }
                        }
                    }
                }

                val useCookiesInitially = !task.withoutCookies && (cookieFile != null || cleanUa != null)
                try {
                    runYtdlpAttempt(buildDownloadRequest(includeCookiesAndUa = useCookiesInitially))
                } catch (firstErr: Exception) {
                    val cur = _tasks.value.firstOrNull { it.id == task.id }
                    if (cur?.status == DownloadStatus.PAUSED) return@launch
                    if (useCookiesInitially) {
                        Log.w(TAG, "yt-dlp task ${task.id} failed with cookies/UA (${firstErr.message}); retrying cleanly")
                        runYtdlpAttempt(buildDownloadRequest(includeCookiesAndUa = false))
                    } else {
                        throw firstErr
                    }
                }

                // Locate final output file in taskDir
                val produced = taskDir.listFiles()
                    ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                    ?.maxByOrNull { it.length() }

                if (produced == null || !produced.exists()) {
                    markFailed(task.id, "Download finished but output file was not found")
                    return@launch
                }

                val finalName = produced.name
                val finalBytes = produced.length().takeIf { it > 0L }
                val published = MediaPublisher.publishToDownloads(appContext, produced, finalName)
                taskDir.deleteRecursively()

                updateTask(task.id) { cur ->
                    val size = finalBytes ?: cur.totalBytes ?: cur.downloadedBytes
                    cur.copy(
                        fileName = finalName,
                        status = DownloadStatus.DONE,
                        downloadedBytes = size,
                        totalBytes = size,
                        overrideProgress = 1f,
                        speedBytesPerSec = 0,
                        activeConnections = 0,
                        publicUri = published.uri,
                        publicPath = published.displayPath,
                        mimeType = published.mimeType,
                        error = null
                    )
                }
                saveHistory()
                DownloadForegroundService.notifyCompleted(appContext, finalName, published.uri, published.mimeType)
            } catch (e: Exception) {
                val cur = _tasks.value.firstOrNull { it.id == task.id }
                if (cur?.status == DownloadStatus.PAUSED) return@launch
                Log.e(TAG, "yt-dlp task ${task.id} failed", e)
                markFailed(task.id, VideoResolver.formatUserError(e.message))
            } finally {
                cookieFile?.delete()
            }
        }
    }

    private fun startNativePoller() {
        scope.launch {
            while (true) {
                delay(350)
                if (!NativeEngine.isLoaded) continue
                val hasNativeTasks = _tasks.value.any {
                    (it.kind == DownloadKind.DIRECT || it.kind == DownloadKind.HLS) &&
                        (it.isActive || it.status == DownloadStatus.PAUSED)
                }
                if (!hasNativeTasks) continue

                val snapshots = EngineJson.parseSnapshots(NativeEngine.getSnapshotsJson())
                if (snapshots.isEmpty()) continue

                val nowMs = System.currentTimeMillis()
                var shouldPersist = false
                for (snap in snapshots) {
                    val existing = _tasks.value.firstOrNull { it.id == snap.id } ?: continue
                    if (existing.status == DownloadStatus.DONE || existing.status == DownloadStatus.MERGING) {
                        continue
                    }

                    val mappedState = when (snap.state) {
                        "probing" -> DownloadStatus.PROBING
                        "downloading", "verifying", "completing" -> DownloadStatus.DOWNLOADING
                        "merging" -> DownloadStatus.MERGING
                        "stopping", "paused" -> DownloadStatus.PAUSED
                        "done" -> DownloadStatus.DONE
                        "failed" -> DownloadStatus.FAILED
                        else -> existing.status
                    }

                    // Automatic fallback to yt-dlp if a direct/HLS stream failed in Rust (403/404/Live/Master/SAMPLE-AES)
                    val fallbackUrl = existing.pageUrl
                        ?.takeIf { it.startsWith("http", true) && !com.mdm.android.browser.VideoSniffer.isBareFeedOrSearchPage(it) }
                        ?: existing.url.takeIf { existing.kind == DownloadKind.HLS }
                    if (mappedState == DownloadStatus.FAILED &&
                        (existing.kind == DownloadKind.DIRECT || existing.kind == DownloadKind.HLS) &&
                        (existing.isVideo || existing.isAudio || existing.kind == DownloadKind.HLS) &&
                        !fallbackUrl.isNullOrBlank() &&
                        ytdlpFallbackAttempted.add(existing.id)
                    ) {
                        Log.w(TAG, "${existing.kind} Rust download failed for ${existing.id}; falling back to yt-dlp ($fallbackUrl)")
                        NativeEngine.removeDownload(existing.id)
                        stallTrackers.remove(existing.id)
                        val defaultSelector = if (existing.isAudio) "bestaudio/best" else "bestvideo+bestaudio/best"
                        val fallbackTask = existing.copy(
                            url = fallbackUrl,
                            ytdlpFormatSelector = if (fallbackUrl == existing.pageUrl) {
                                existing.ytdlpFormatSelector ?: defaultSelector
                            } else {
                                "best"
                            },
                            kind = DownloadKind.YTDLP_DIRECT,
                            status = DownloadStatus.PROBING,
                            error = null
                        )
                        updateTask(existing.id) { fallbackTask }
                        startYtdlpTask(fallbackTask, fallbackTask.fileName.endsWith(".mp3", true))
                        shouldPersist = true
                        continue
                    }

                    if (mappedState == DownloadStatus.DONE) {
                        stallTrackers.remove(snap.id)
                        if (finalizingIds.add(snap.id)) {
                            finalizeNativeTask(existing, snap)
                        }
                    } else {
                        // Watchdog: recover stalled native DIRECT downloads after Wi-Fi/5G drops
                        if (existing.kind == DownloadKind.DIRECT && mappedState == DownloadStatus.DOWNLOADING) {
                            val tracker = stallTrackers.computeIfAbsent(snap.id) {
                                StallTracker(snap.downloaded, nowMs)
                            }
                            if (snap.downloaded > tracker.lastBytes) {
                                tracker.lastBytes = snap.downloaded
                                tracker.lastAdvanceMs = nowMs
                                tracker.recoveries = 0
                            } else if (nowMs - tracker.lastAdvanceMs >= STALL_TIMEOUT_MS &&
                                tracker.recoveries < MAX_STALL_RECOVERIES
                            ) {
                                tracker.recoveries += 1
                                tracker.lastAdvanceMs = nowMs
                                Log.w(TAG, "Watchdog: download ${snap.id} stalled for ${STALL_TIMEOUT_MS}ms; auto-reconnecting (#${tracker.recoveries})")
                                scope.launch {
                                    NativeEngine.pauseDownload(existing.id)
                                    delay(450)
                                    val cur = _tasks.value.firstOrNull { it.id == existing.id }
                                    if (cur != null && cur.status != DownloadStatus.PAUSED && cur.status != DownloadStatus.DONE) {
                                        resumeTask(cur.id)
                                    }
                                }
                            }
                        } else if (mappedState == DownloadStatus.PAUSED || mappedState == DownloadStatus.FAILED) {
                            stallTrackers.remove(snap.id)
                        }

                        val updatedName = snap.file?.let { File(it).name }
                            ?.takeIf { existing.kind == DownloadKind.DIRECT && it.isNotBlank() }
                            ?: existing.fileName
                        if (mappedState != existing.status ||
                            (snap.stateFile != null && snap.stateFile != existing.stateFilePath)
                        ) {
                            shouldPersist = true
                        }
                        updateTask(snap.id) { cur ->
                            cur.copy(
                                fileName = updatedName,
                                status = mappedState,
                                downloadedBytes = snap.downloaded,
                                totalBytes = snap.size ?: cur.totalBytes,
                                speedBytesPerSec = snap.speedBytesPerSec,
                                activeConnections = snap.activeConnections,
                                resumable = snap.resumable ?: cur.resumable,
                                segments = snap.segments,
                                stagingPath = snap.file ?: cur.stagingPath,
                                stagingAudioPath = snap.audioFile ?: cur.stagingAudioPath,
                                stateFilePath = snap.stateFile ?: cur.stateFilePath,
                                error = snap.error
                            )
                        }
                    }
                }
                if (shouldPersist) {
                    saveHistory()
                }
            }
        }
    }

    private fun finalizeNativeTask(task: DownloadTaskItem, snap: NativeSnapshot) {
        scope.launch {
            try {
                val stagingFile = snap.file?.let { File(it) }
                if (stagingFile == null || !stagingFile.exists()) {
                    markFailed(task.id, "Downloaded file missing in staging directory")
                    return@launch
                }

                var fileToPublish = stagingFile
                var finalName = if (task.kind == DownloadKind.DIRECT) stagingFile.name else task.fileName
                if (task.kind == DownloadKind.DIRECT) {
                    finalName = FileNameResolver.finalizeDirectFileName(
                        currentName = finalName,
                        stagedFile = fileToPublish,
                        recheckSniffedContainer = task.fromByteSniff
                    )
                }

                // Remux HLS MPEG-TS (+ optional audio track) into clean faststart MP4 via bundled FFmpeg
                if (task.kind == DownloadKind.HLS) {
                    updateTask(task.id) {
                        it.copy(
                            status = DownloadStatus.MERGING,
                            downloadedBytes = snap.downloaded,
                            totalBytes = snap.size ?: snap.downloaded,
                            speedBytesPerSec = 0,
                            activeConnections = 0
                        )
                    }
                    com.mdm.android.MdmApplication.awaitYtdlpReady(timeoutMs = 15_000L)
                    val audioFile = snap.audioFile?.let { File(it) }?.takeIf { it.exists() }
                    val targetMp4Name = if (finalName.endsWith(".mp4", true)) finalName else "${finalName.substringBeforeLast('.')}.mp4"
                    val stagingRoot = MediaPublisher.stagingDir(appContext)
                    val muxedOut = File(stagingRoot, "${task.id.take(8)}_$targetMp4Name")

                    val remuxed = FfmpegMuxer.remuxToMp4(
                        context = appContext,
                        videoInput = stagingFile,
                        audioInput = audioFile,
                        outputMp4 = muxedOut,
                        isHlsTransportStream = true
                    )
                    if (remuxed) {
                        if (stagingFile.name.equals("playlist.m3u8", ignoreCase = true) &&
                            stagingFile.parentFile?.name?.endsWith(".hls") == true
                        ) {
                            stagingFile.parentFile?.deleteRecursively()
                        } else {
                            stagingFile.delete()
                        }
                        if (audioFile != null &&
                            audioFile.name.equals("playlist.m3u8", ignoreCase = true) &&
                            audioFile.parentFile?.name?.endsWith(".hls") == true
                        ) {
                            audioFile.parentFile?.deleteRecursively()
                        } else {
                            audioFile?.delete()
                        }
                        fileToPublish = muxedOut
                        finalName = targetMp4Name
                    } else {
                        // Still publish playable .ts if FFmpeg wasn't ready
                        finalName = "${finalName.substringBeforeLast('.')}.ts"
                    }
                }

                val published = MediaPublisher.publishToDownloads(appContext, fileToPublish, finalName)
                finalName = published.fileName
                if (NativeEngine.isLoaded) {
                    NativeEngine.removeDownload(task.id)
                }

                val finalSize = snap.size ?: snap.downloaded
                updateTask(task.id) { cur ->
                    cur.copy(
                        fileName = finalName,
                        status = DownloadStatus.DONE,
                        downloadedBytes = finalSize,
                        totalBytes = finalSize,
                        speedBytesPerSec = 0,
                        activeConnections = 0,
                        publicUri = published.uri,
                        publicPath = published.displayPath,
                        mimeType = published.mimeType,
                        error = null
                    )
                }
                saveHistory()
                DownloadForegroundService.notifyCompleted(appContext, finalName, published.uri, published.mimeType)
            } catch (e: Exception) {
                Log.e(TAG, "Finalizing native task ${task.id} failed", e)
                markFailed(task.id, "Could not save to Downloads: ${e.message}")
            } finally {
                finalizingIds.remove(task.id)
            }
        }
    }

    private fun checkActionResult(id: String, rawJson: String) {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull()
        if (obj == null || !obj.optBoolean("ok", false)) {
            markFailed(id, obj?.optString("error")?.ifBlank { null } ?: "Engine refused download")
        }
    }

    private fun markFailed(id: String, message: String) {
        updateTask(id) {
            it.copy(
                status = DownloadStatus.FAILED,
                speedBytesPerSec = 0,
                activeConnections = 0,
                error = message
            )
        }
        saveHistory()
    }

    private fun updateTask(id: String, transform: (DownloadTaskItem) -> DownloadTaskItem) {
        _tasks.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun ensureForegroundService() {
        runCatching {
            val intent = Intent(appContext, DownloadForegroundService::class.java)
            appContext.startForegroundService(intent)
        }.onFailure { Log.w(TAG, "Could not start foreground service", it) }
    }

    private fun parseYtdlpSpeed(line: String): Long? {
        val m = Regex("at\\s+([0-9.]+)\\s*([KMG]i?B)/s", RegexOption.IGNORE_CASE).find(line) ?: return null
        val num = m.groupValues[1].toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2].uppercase().first()) {
            'K' -> 1024.0
            'M' -> 1024.0 * 1024.0
            'G' -> 1024.0 * 1024.0 * 1024.0
            else -> 1.0
        }
        return (num * mult).toLong()
    }

    private fun parseYtdlpSize(line: String): Long? {
        val m = Regex("of\\s+~?([0-9.]+)\\s*([KMG]i?B)", RegexOption.IGNORE_CASE).find(line) ?: return null
        val num = m.groupValues[1].toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2].uppercase().first()) {
            'K' -> 1024.0
            'M' -> 1024.0 * 1024.0
            'G' -> 1024.0 * 1024.0 * 1024.0
            else -> 1.0
        }
        return (num * mult).toLong()
    }

    private fun loadSettings() {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _settings.value = AppSettings(
            defaultConnections = prefs.getInt(KEY_CONNS, 16).coerceIn(1, 32),
            speedLimitKbPerSec = prefs.getLong(KEY_SPEED, 0L).coerceAtLeast(0L),
            adBlockEnabled = prefs.getBoolean(KEY_ADBLOCK, true),
            autoPopupOnVideoPlay = prefs.getBoolean(KEY_AUTOPOPUP, false)
        )
    }

    private fun saveHistory() {
        val snapshot = _tasks.value.take(200)
        scope.launch {
            runCatching {
                val arr = JSONArray()
                for (t in snapshot) {
                    val o = JSONObject().apply {
                        put("id", t.id)
                        put("title", t.title)
                        put("fileName", t.fileName)
                        put("url", t.url)
                        put("audioUrl", t.audioUrl ?: JSONObject.NULL)
                        put("pageUrl", t.pageUrl ?: JSONObject.NULL)
                        put("ytdlpFormatSelector", t.ytdlpFormatSelector ?: JSONObject.NULL)
                        put("headers", JSONObject(t.headers))
                        put("kind", t.kind.name)
                        put("status", t.status.name)
                        put("downloadedBytes", t.downloadedBytes)
                        put("totalBytes", t.totalBytes ?: JSONObject.NULL)
                        put("maxConnections", t.maxConnections)
                        put("stateFilePath", t.stateFilePath ?: JSONObject.NULL)
                        put("publicUri", t.publicUri ?: JSONObject.NULL)
                        put("publicPath", t.publicPath ?: JSONObject.NULL)
                        put("mimeType", t.mimeType)
                        put("qualityLabel", t.qualityLabel ?: JSONObject.NULL)
                        put("fromByteSniff", t.fromByteSniff)
                        put("error", t.error ?: JSONObject.NULL)
                        put("createdAt", t.createdAt)
                    }
                    arr.put(o)
                }
                appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_HISTORY, arr.toString())
                    .apply()
            }
        }
    }

    private fun loadHistory() {
        val raw = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            val restored = buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val storedStatus = runCatching {
                        DownloadStatus.valueOf(o.optString("status"))
                    }.getOrDefault(DownloadStatus.PAUSED)
                    // Any task that was active before process death becomes PAUSED so user can resume
                    val restoredStatus = when (storedStatus) {
                        DownloadStatus.PROBING, DownloadStatus.DOWNLOADING, DownloadStatus.MERGING -> DownloadStatus.PAUSED
                        else -> storedStatus
                    }
                    val headersMap = buildMap<String, String> {
                        val hObj = o.optJSONObject("headers")
                        if (hObj != null) {
                            val keys = hObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                val v = hObj.optString(k)
                                if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                            }
                        }
                    }
                    add(
                        DownloadTaskItem(
                            id = o.optString("id"),
                            title = o.optString("title"),
                            fileName = o.optString("fileName"),
                            url = o.optString("url"),
                            audioUrl = o.optString("audioUrl").takeIf { !o.isNull("audioUrl") && it.isNotBlank() },
                            pageUrl = o.optString("pageUrl").takeIf { !o.isNull("pageUrl") && it.isNotBlank() },
                            ytdlpFormatSelector = o.optString("ytdlpFormatSelector").takeIf { !o.isNull("ytdlpFormatSelector") && it.isNotBlank() },
                            headers = headersMap,
                            kind = runCatching { DownloadKind.valueOf(o.optString("kind")) }.getOrDefault(DownloadKind.DIRECT),
                            status = restoredStatus,
                            downloadedBytes = o.optLong("downloadedBytes"),
                            totalBytes = if (o.isNull("totalBytes")) null else o.optLong("totalBytes"),
                            maxConnections = o.optInt("maxConnections", 8),
                            stateFilePath = o.optString("stateFilePath").takeIf { !o.isNull("stateFilePath") && it.isNotBlank() },
                            publicUri = o.optString("publicUri").takeIf { !o.isNull("publicUri") && it.isNotBlank() },
                            publicPath = o.optString("publicPath").takeIf { !o.isNull("publicPath") && it.isNotBlank() },
                            mimeType = o.optString("mimeType", "application/octet-stream"),
                            qualityLabel = o.optString("qualityLabel").takeIf { !o.isNull("qualityLabel") && it.isNotBlank() },
                            fromByteSniff = o.optBoolean("fromByteSniff", false),
                            error = o.optString("error").takeIf { !o.isNull("error") && it.isNotBlank() },
                            createdAt = o.optLong("createdAt", System.currentTimeMillis())
                        )
                    )
                }
            }
            _tasks.value = restored
        }
    }
}
