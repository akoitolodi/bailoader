package com.mdm.android.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.mdm.android.MainActivity
import com.mdm.android.R
import com.mdm.android.engine.DownloadRepository
import com.mdm.android.engine.DownloadStatus
import com.mdm.android.engine.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps multi-connection Rust downloads and FFmpeg muxing alive in the background with
 * a live speed & progress notification (Android 14+ `dataSync` foreground service),
 * plus CPU WakeLock + high-performance WifiLock so screen-off Doze never freezes transfers.
 */
class DownloadForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Bailoader::DownloadWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(6L * 60L * 60L * 1000L) // 6h safety cap
            }
        }
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "Bailoader::DownloadWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE_ALL) {
            DownloadRepository.tasks.value
                .filter { it.isActive }
                .forEach { DownloadRepository.pauseTask(it.id) }
            releaseLocks()
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildProgressNotification("Starting download...", "", 0, indeterminate = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID_PROGRESS,
                notif.build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID_PROGRESS, notif.build())
        }

        acquireLocks()
        startMonitoring()
        return START_STICKY
    }

    private fun startMonitoring() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            val nm = getSystemService(NotificationManager::class.java)
            var idleTicks = 0
            while (true) {
                val active = DownloadRepository.tasks.value.filter { it.isActive }
                if (active.isEmpty()) {
                    idleTicks++
                    if (idleTicks >= 3) {
                        releaseLocks()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        break
                    }
                } else {
                    idleTicks = 0
                    acquireLocks()
                    val primary = active.first()
                    val totalSpeed = active.sumOf { it.speedBytesPerSec }
                    val title = if (active.size == 1) {
                        primary.fileName
                    } else {
                        "${active.size} active downloads · ${primary.fileName}"
                    }
                    val pct = (primary.progressFraction * 100f).toInt().coerceIn(0, 100)
                    val statusText = when (primary.status) {
                        DownloadStatus.MERGING -> "Merging video & audio with FFmpeg..."
                        DownloadStatus.PROBING -> "Connecting..."
                        else -> buildString {
                            if (primary.totalBytes == null && primary.downloadedBytes == 0L && pct > 0) {
                                append("$pct%")
                            } else {
                                append(FormatUtils.bytes(primary.downloadedBytes))
                                primary.totalBytes?.let { append(" / ${FormatUtils.bytes(it)}") }
                            }
                            if (totalSpeed > 0) append(" · ${FormatUtils.speed(totalSpeed)}")
                            if (primary.activeConnections > 0) append(" · ${primary.activeConnections} conn")
                        }
                    }
                    val indeterminate = (primary.totalBytes == null && primary.overrideProgress == null) ||
                        primary.status != DownloadStatus.DOWNLOADING
                    nm.notify(
                        NOTIFICATION_ID_PROGRESS,
                        buildProgressNotification(title, statusText, pct, indeterminate).build()
                    )
                }
                delay(700)
            }
        }
    }

    private fun buildProgressNotification(
        title: String,
        subtitle: String,
        progressPct: Int,
        indeterminate: Boolean
    ): NotificationCompat.Builder {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("tab", "downloads")
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadForegroundService::class.java).apply { action = ACTION_PAUSE_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ACTIVE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progressPct, indeterminate)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Pause All", pauseIntent)
    }

    override fun onDestroy() {
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ACTIVE = "mdm_active_downloads"
        const val CHANNEL_COMPLETED = "mdm_completed_downloads"
        private const val NOTIFICATION_ID_PROGRESS = 1001
        private const val ACTION_PAUSE_ALL = "com.mdm.android.PAUSE_ALL"

        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val active = NotificationChannel(
                CHANNEL_ACTIVE,
                context.getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            val completed = NotificationChannel(
                CHANNEL_COMPLETED,
                context.getString(R.string.notification_channel_completed),
                NotificationManager.IMPORTANCE_DEFAULT
            )
            nm.createNotificationChannel(active)
            nm.createNotificationChannel(completed)
        }

        fun notifyCompleted(context: Context, fileName: String, uriStr: String, mimeType: String) {
            ensureChannels(context)
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val openFileIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(uriStr), mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val pi = PendingIntent.getActivity(
                context,
                fileName.hashCode(),
                openFileIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(context, CHANNEL_COMPLETED)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Download Complete")
                .setContentText(fileName)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(fileName.hashCode(), notif)
        }
    }
}
