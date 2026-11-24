package com.mdm.android.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import com.mdm.android.browser.BrowserStore
import com.mdm.android.browser.CookieBlockMode
import com.mdm.android.browser.SearchEngine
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
    val shieldConfig by BrowserStore.shieldConfig.collectAsState()
    val totalBlocked by BrowserStore.totalBlocked.collectAsState()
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
            text = "Bailoader Settings",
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
                        Text("Show Floating Bailoader Bubble", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Floats over TikTok, YouTube, Facebook & Chrome. Copy any file/video link (or auto-detect in Chrome) and tap to download.",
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
                                        "Allow 'Display over other apps' for Bailoader, then toggle ON again",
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

                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = if (chromeWatcherRunning) MdmEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (chromeWatcherRunning) "Chrome Auto-Detect: Active" else "Auto-Detect in Chrome & Browsers",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (chromeWatcherRunning) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                    Text(
                        "Optional Accessibility helper (browsers only): turns the floating bubble green automatically on Chrome, Brave, Edge, Firefox & Samsung Internet for videos, ZIP, APK, and PDF links.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedButton(
                    onClick = {
                        Toast.makeText(
                            context,
                            "Enable 'Bailoader Browser URL Detector' under Installed Apps",
                            Toast.LENGTH_LONG
                        ).show()
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                ) {
                    Text(if (chromeWatcherRunning) "Manage Chrome Auto-Detect" else "Enable Chrome Auto-Detect")
                }
            }
        }

        // Brave-Style Bailoader Shields Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Shield, contentDescription = null, tint = MdmEmerald)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Bailoader Shields (Brave-Style)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "$totalBlocked ads & trackers blocked so far",
                                style = MaterialTheme.typography.labelSmall,
                                color = MdmEmerald
                            )
                        }
                    }
                    Switch(
                        checked = shieldConfig.shieldsEnabled,
                        onCheckedChange = { v -> BrowserStore.updateShields { it.copy(shieldsEnabled = v) } }
                    )
                }

                Text(
                    text = "Cookie Blocking",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CookieBlockMode.entries.forEach { mode ->
                        FilterChip(
                            selected = shieldConfig.cookieMode == mode,
                            onClick = { BrowserStore.updateShields { it.copy(cookieMode = mode) } },
                            label = { Text(mode.label) }
                        )
                    }
                }

                Text(
                    text = "Default Search Engine",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SearchEngine.entries.forEach { engine ->
                        FilterChip(
                            selected = shieldConfig.searchEngine == engine,
                            onClick = { BrowserStore.updateShields { it.copy(searchEngine = engine) } },
                            label = { Text(engine.label) }
                        )
                    }
                }

                SettingsToggleRow(
                    title = "Block Ads & Trackers",
                    subtitle = "Blocks 200+ ad networks, trackers, popunders & crypto-miners",
                    checked = shieldConfig.blockAdsAndTrackers,
                    onCheckedChange = { v -> BrowserStore.updateShields { it.copy(blockAdsAndTrackers = v) } }
                )
                SettingsToggleRow(
                    title = "Hide Cookie Banners & Ad Elements",
                    subtitle = "Cosmetic CSS hiding removes cookie walls & blank ad boxes",
                    checked = shieldConfig.hideCookieBanners,
                    onCheckedChange = { v -> BrowserStore.updateShields { it.copy(hideCookieBanners = v) } }
                )
                SettingsToggleRow(
                    title = "Auto-Upgrade HTTP to HTTPS",
                    subtitle = "Always prefers encrypted HTTPS connections",
                    checked = shieldConfig.upgradeHttps,
                    onCheckedChange = { v -> BrowserStore.updateShields { it.copy(upgradeHttps = v) } }
                )
                SettingsToggleRow(
                    title = "Strip Tracking Query Params",
                    subtitle = "Cleans utm_*, fbclid, gclid, igshid from visited URLs",
                    checked = shieldConfig.stripTrackingParams,
                    onCheckedChange = { v -> BrowserStore.updateShields { it.copy(stripTrackingParams = v) } }
                )
                SettingsToggleRow(
                    title = "Auto-open Quality Picker on Play",
                    subtitle = "Automatically pop up download sheet when a browser video plays",
                    checked = settings.autoPopupOnVideoPlay,
                    onCheckedChange = { checked ->
                        DownloadRepository.updateSettings { it.copy(autoPopupOnVideoPlay = checked) }
                    }
                )

                OutlinedButton(
                    onClick = {
                        BrowserStore.clearCookiesAndSiteStorage()
                        BrowserStore.clearHistory()
                        Toast.makeText(context, "Cleared cookies, site storage & history", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Clear Cookies, Storage & History")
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
                    text = "Core Download Engines",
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
                        text = if (NativeEngine.isLoaded) "Bailoader Rust Engine (All Files & HLS) Active" else "Rust Engine Not Loaded",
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
            var sliderConns by remember(settings.defaultConnections) {
                mutableFloatStateOf(settings.defaultConnections.coerceIn(1, 32).toFloat())
            }
            val currentConns = sliderConns.roundToInt().coerceIn(1, 32)
            fun commitConnections(n: Int) {
                val clamped = n.coerceIn(1, 32)
                sliderConns = clamped.toFloat()
                DownloadRepository.updateSettings { it.copy(defaultConnections = clamped) }
            }

            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Bolt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Parallel Connections: $currentConns",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { commitConnections(currentConns - 1) },
                            enabled = currentConns > 1,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Rounded.Remove, contentDescription = "Decrease connections")
                        }
                        IconButton(
                            onClick = { commitConnections(currentConns + 1) },
                            enabled = currentConns < 32,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "Increase connections")
                        }
                    }
                }
                Text(
                    text = "Bailoader splits every file (ZIP, APK, video, ISO, HLS) across simultaneous connections for maximum speed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(4, 8, 16, 24, 32).forEach { preset ->
                        FilterChip(
                            selected = currentConns == preset,
                            onClick = { commitConnections(preset) },
                            label = { Text("$preset") }
                        )
                    }
                }
                Slider(
                    value = sliderConns,
                    onValueChange = { sliderConns = it },
                    onValueChangeFinished = { commitConnections(sliderConns.roundToInt()) },
                    valueRange = 1f..32f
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
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
