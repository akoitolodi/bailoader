package com.mdm.android.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mdm.android.MdmApplication
import com.mdm.android.engine.DownloadRepository
import com.mdm.android.engine.NativeEngine
import com.mdm.android.overlay.FloatingBubbleService
import com.mdm.android.overlay.OverlayBridge
import com.mdm.android.ui.theme.MdmEmerald
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by DownloadRepository.settings.collectAsState()
    val ytdlpReady by MdmApplication.ytdlpReady.collectAsState()
    val ytdlpAutoUpdating by MdmApplication.ytdlpUpdating.collectAsState()
    val ytdlpVersion by MdmApplication.ytdlpVersion.collectAsState()
    val bubbleRunning by OverlayBridge.bubbleRunning.collectAsState()
    val chromeWatcherRunning by OverlayBridge.accessibilityRunning.collectAsState()

    var updatingYtdlp by remember { mutableStateOf(false) }

    fun triggerYtdlpUpdate(channel: YoutubeDL.UpdateChannel, label: String) {
        updatingYtdlp = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val status = YoutubeDL.getInstance().updateYoutubeDL(context, channel)
                    val ver = YoutubeDL.getInstance().version(context) ?: "Updated"
                    status to ver
                }
            }
            updatingYtdlp = false
            result.onSuccess { (status, ver) ->
                MdmApplication.refreshYtdlpVersion(ver)
                Toast.makeText(context, "yt-dlp ($label): $status ($ver)", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Update failed: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        // Floating Button Over Other Apps Card (TikTok, YouTube, Facebook, Chrome)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Floating Download Button (Over Apps)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Show Floating MDM Bubble", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Floats over TikTok, YouTube, Facebook & Chrome. Copy a link (or auto-detect in Chrome) and tap the bubble to pick resolution.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = bubbleRunning,
                        onCheckedChange = { enable ->
                            if (enable) {
                                if (!Settings.canDrawOverlays(context)) {
                                    Toast.makeText(
                                        context,
                                        "Allow 'Display over other apps' for MDM Mobile, then toggle ON again",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    context.startActivity(intent)
                                } else {
                                    FloatingBubbleService.start(context)
                                }
                            } else {
                                FloatingBubbleService.stop(context)
                            }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = if (chromeWatcherRunning) MdmEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (chromeWatcherRunning) "Chrome Auto-Detect: Active" else "Auto-Detect Videos in Chrome",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (chromeWatcherRunning) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                        Text(
                            "Optional Accessibility helper (browsers only): turns the floating bubble green automatically on Chrome, Brave, Edge, Firefox & Samsung Internet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        Toast.makeText(
                            context,
                            "Enable 'MDM Browser URL Detector' under Installed Apps",
                            Toast.LENGTH_LONG
                        ).show()
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                ) {
                    Text(if (chromeWatcherRunning) "Manage Chrome Auto-Detect" else "Enable Chrome Auto-Detect")
                }
            }
        }

        // Engine Status & Auto-Updater Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Core Engines",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = if (NativeEngine.isLoaded) MdmEmerald else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (NativeEngine.isLoaded) "MDM Rust Engine (mdm-engine) Active" else "Rust Engine Not Loaded",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = if (ytdlpReady) MdmEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (ytdlpAutoUpdating) "yt-dlp: Auto-updating to latest..." else "yt-dlp + FFmpeg: $ytdlpVersion",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { triggerYtdlpUpdate(YoutubeDL.UpdateChannel._STABLE, "Stable") },
                        enabled = !updatingYtdlp && !ytdlpAutoUpdating && ytdlpReady
                    ) {
                        if (updatingYtdlp || ytdlpAutoUpdating) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Updating...")
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Update Stable")
                        }
                    }
                    OutlinedButton(
                        onClick = { triggerYtdlpUpdate(YoutubeDL.UpdateChannel._NIGHTLY, "Nightly") },
                        enabled = !updatingYtdlp && !ytdlpAutoUpdating && ytdlpReady
                    ) {
                        Text("Nightly")
                    }
                }
            }
        }

        // Parallel Connections Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Default Parallel Connections: ${settings.defaultConnections}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = "MDM dynamically splits each file across this many simultaneous HTTP connections (IDM default: 8).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.defaultConnections.toFloat(),
                    onValueChange = { v ->
                        DownloadRepository.updateSettings { it.copy(defaultConnections = v.roundToInt()) }
                    },
                    valueRange = 1f..32f,
                    steps = 30
                )
            }
        }

        // Global Speed Limiter Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Speed, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Global Speed Limit",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                val presets = listOf(
                    0L to "Unlimited",
                    512L to "512 KB/s",
                    1024L to "1 MB/s",
                    2048L to "2 MB/s",
                    5120L to "5 MB/s",
                    10240L to "10 MB/s"
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    presets.chunked(3).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rowItems.forEach { (kbps, label) ->
                                FilterChip(
                                    selected = settings.speedLimitKbPerSec == kbps,
                                    onClick = {
                                        DownloadRepository.updateSettings { it.copy(speedLimitKbPerSec = kbps) }
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Browser Sniffer Preferences
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Built-in Video Sniffer Browser",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Built-in Ad Blocker", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Blocks common ad/tracker hosts in the built-in browser",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.adBlockEnabled,
                        onCheckedChange = { checked ->
                            DownloadRepository.updateSettings { it.copy(adBlockEnabled = checked) }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-open Quality Picker on Play", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Automatically pop up the resolution menu as soon as a video starts playing",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.autoPopupOnVideoPlay,
                        onCheckedChange = { checked ->
                            DownloadRepository.updateSettings { it.copy(autoPopupOnVideoPlay = checked) }
                        }
                    )
                }
            }
        }
    }
}
