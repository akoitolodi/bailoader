package com.mdm.android.ui.downloads

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mdm.android.engine.DownloadRepository
import com.mdm.android.engine.DownloadStatus
import com.mdm.android.engine.DownloadTaskItem
import com.mdm.android.engine.FormatUtils
import com.mdm.android.engine.ResolvedMedia
import com.mdm.android.engine.VideoResolver
import com.mdm.android.ui.components.QualityPickerSheet
import com.mdm.android.ui.components.SegmentProgressBar
import com.mdm.android.ui.theme.MdmAmber
import com.mdm.android.ui.theme.MdmEmerald
import com.mdm.android.ui.theme.MdmRed
import kotlinx.coroutines.launch

@Composable
fun DownloadsScreen() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    val tasks by DownloadRepository.tasks.collectAsState()
    val settings by DownloadRepository.settings.collectAsState()
    var filterTab by remember { mutableIntStateOf(0) } // 0=All, 1=Active, 2=Videos, 3=Done, 4=Paused

    // Add URL dialog & Quality picker state
    var showAddDialog by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    var activeLookupUrl by remember { mutableStateOf<String?>(null) }
    var pickerLoading by remember { mutableStateOf(false) }
    var pickerResolved by remember { mutableStateOf<ResolvedMedia?>(null) }
    var pickerError by remember { mutableStateOf<String?>(null) }

    fun resolveUrl(raw: String, forceYtdlp: Boolean = false, bypassCache: Boolean = false) {
        activeLookupUrl = raw
        pickerLoading = true
        pickerResolved = null
        pickerError = null
        scope.launch {
            val res = if (forceYtdlp) {
                VideoResolver.resolveWithYtdlp(raw, context = context)
            } else {
                VideoResolver.resolveAnyUrl(context, raw, bypassCache = bypassCache)
            }
            pickerLoading = false
            res.onSuccess { pickerResolved = it }
                .onFailure { pickerError = VideoResolver.formatUserError(it.message) }
        }
    }

    val totalSpeed = tasks.filter { it.isActive }.sumOf { it.speedBytesPerSec }
    val filtered = remember(tasks, filterTab) {
        when (filterTab) {
            1 -> tasks.filter { it.isActive }
            2 -> tasks.filter { it.isVideo }
            3 -> tasks.filter { !it.isVideo && !it.isAudio }
            4 -> tasks.filter { it.isAudio }
            5 -> tasks.filter { it.status == DownloadStatus.DONE }
            6 -> tasks.filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED }
            else -> tasks
        }
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    val clip = clipboard.getText()?.text.orEmpty()
                    urlInput = VideoResolver.extractFirstUrl(clip) ?: ""
                    showAddDialog = true
                },
                containerColor = MaterialTheme.colorScheme.primary
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Add URL")
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Header
            var showBatchMenu by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Bailoader Downloads",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${tasks.size} total · Saved to Downloads/Bailoader",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (totalSpeed > 0) {
                        Surface(
                            color = MdmEmerald.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.Bolt,
                                    contentDescription = null,
                                    tint = MdmEmerald,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = FormatUtils.speed(totalSpeed),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MdmEmerald
                                )
                            }
                        }
                    }
                    if (tasks.isNotEmpty()) {
                        Box {
                            IconButton(onClick = { showBatchMenu = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Batch actions")
                            }
                            DropdownMenu(
                                expanded = showBatchMenu,
                                onDismissRequest = { showBatchMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Pause All") },
                                    leadingIcon = { Icon(Icons.Rounded.Pause, contentDescription = null) },
                                    enabled = tasks.any { it.isActive },
                                    onClick = {
                                        showBatchMenu = false
                                        DownloadRepository.pauseAll()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Resume All") },
                                    leadingIcon = { Icon(Icons.Rounded.PlayArrow, contentDescription = null) },
                                    enabled = tasks.any { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED },
                                    onClick = {
                                        showBatchMenu = false
                                        DownloadRepository.resumeAll()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Clear Completed") },
                                    leadingIcon = { Icon(Icons.Rounded.DeleteSweep, contentDescription = null) },
                                    enabled = tasks.any { it.status == DownloadStatus.DONE },
                                    onClick = {
                                        showBatchMenu = false
                                        val cleared = DownloadRepository.clearCompleted()
                                        Toast.makeText(context, "Cleared $cleared completed item(s)", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Filter Chips
            val labels = listOf("All", "Active", "Videos", "Files", "Audio", "Completed", "Paused")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                labels.forEachIndexed { index, label ->
                    FilterChip(
                        selected = filterTab == index,
                        onClick = { filterTab = index },
                        label = { Text(label) }
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DownloadDone,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(56.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "Download anything",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Tap + to paste any ZIP, APK, PDF, ISO, audio, or video link — or browse privately with Bailoader Browser.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filtered, key = { it.id }) { item ->
                        DownloadCard(
                            item = item,
                            onPause = { DownloadRepository.pauseTask(item.id) },
                            onResume = { DownloadRepository.resumeTask(item.id) },
                            onDelete = { DownloadRepository.deleteTask(item.id) },
                            onOpen = {
                                val uriStr = item.publicUri ?: return@DownloadCard
                                runCatching {
                                    val openIntent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(Uri.parse(uriStr), item.mimeType)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    if (item.mimeType == "application/vnd.android.package-archive") {
                                        context.startActivity(openIntent)
                                    } else {
                                        context.startActivity(Intent.createChooser(openIntent, "Open with"))
                                    }
                                }.onFailure {
                                    Toast.makeText(context, "No app found to open this file", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onShare = {
                                val uriStr = item.publicUri ?: return@DownloadCard
                                runCatching {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = item.mimeType
                                        putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "Share file"))
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Add Download URL") },
            text = {
                Column {
                    Text(
                        text = "Paste ANY link: ZIP, APK, PDF, ISO, MP3, HLS .m3u8, or video page (YouTube, TikTok, Facebook, Instagram, Vimeo, etc.).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        placeholder = { Text("https://...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cleaned = urlInput.trim()
                        if (cleaned.isNotEmpty()) {
                            showAddDialog = false
                            resolveUrl(cleaned)
                        }
                    }
                ) {
                    Text("Inspect")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (activeLookupUrl != null) {
        val lookupUrl = activeLookupUrl!!
        QualityPickerSheet(
            isLoading = pickerLoading,
            loadingMessage = "Probing URL and reading available resolutions...",
            resolved = pickerResolved,
            errorMessage = pickerError,
            defaultConnections = settings.defaultConnections,
            onDismiss = { activeLookupUrl = null },
            onRetry = { resolveUrl(lookupUrl, forceYtdlp = false, bypassCache = true) },
            onDeepLookup = { resolveUrl(lookupUrl, forceYtdlp = true, bypassCache = true) },
            onStartDownload = { choice, customFileName, conns ->
                DownloadRepository.enqueueChoice(
                    title = pickerResolved?.title ?: customFileName,
                    choice = choice,
                    customFileName = customFileName,
                    maxConnections = conns,
                    pageUrl = pickerResolved?.pageUrl
                )
                activeLookupUrl = null
                Toast.makeText(context, "Download started", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun DownloadCard(
    item: DownloadTaskItem,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit
) {
    val statusColor = when (item.status) {
        DownloadStatus.DONE -> MdmEmerald
        DownloadStatus.MERGING, DownloadStatus.PROBING -> MdmAmber
        DownloadStatus.FAILED -> MdmRed
        DownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.primary
        DownloadStatus.PAUSED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = when {
                        item.isVideo -> Icons.Rounded.VideoFile
                        item.isAudio -> Icons.Rounded.Audiotrack
                        else -> Icons.AutoMirrored.Rounded.InsertDriveFile
                    },
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(26.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = when (item.status) {
                                DownloadStatus.PROBING -> "Connecting..."
                                DownloadStatus.DOWNLOADING -> "Downloading"
                                DownloadStatus.MERGING -> "Merging (FFmpeg)..."
                                DownloadStatus.PAUSED -> "Paused"
                                DownloadStatus.DONE -> "Completed"
                                DownloadStatus.FAILED -> "Failed"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColor,
                            fontWeight = FontWeight.SemiBold
                        )
                        item.qualityLabel?.let { q ->
                            Text(
                                text = "· $q",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            SegmentProgressBar(
                segments = item.segments,
                totalBytes = item.totalBytes,
                progressFraction = item.progressFraction,
                status = item.status
            )

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val stats = buildString {
                    if (item.totalBytes == null && item.downloadedBytes == 0L && item.progressFraction > 0f) {
                        append("${(item.progressFraction * 100f).toInt()}%")
                    } else {
                        append(FormatUtils.bytes(item.downloadedBytes))
                        item.totalBytes?.let { append(" / ${FormatUtils.bytes(it)}") }
                    }
                    if (item.status == DownloadStatus.DOWNLOADING && item.speedBytesPerSec > 0) {
                        append(" · ${FormatUtils.speed(item.speedBytesPerSec)}")
                    }
                    if (item.status == DownloadStatus.DOWNLOADING && item.activeConnections > 0) {
                        append(" · ${item.activeConnections} conn")
                    }
                    val eta = FormatUtils.eta(item.downloadedBytes, item.totalBytes, item.speedBytesPerSec)
                    if (item.status == DownloadStatus.DOWNLOADING && eta.isNotEmpty()) {
                        append(" · $eta")
                    }
                }
                Text(
                    text = stats,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    when (item.status) {
                        DownloadStatus.DOWNLOADING, DownloadStatus.PROBING -> {
                            IconButton(onClick = onPause, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.Pause, contentDescription = "Pause", modifier = Modifier.size(20.dp))
                            }
                        }
                        DownloadStatus.PAUSED -> {
                            IconButton(onClick = onResume, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume", modifier = Modifier.size(20.dp))
                            }
                        }
                        DownloadStatus.FAILED -> {
                            IconButton(onClick = onResume, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Retry", modifier = Modifier.size(20.dp))
                            }
                        }
                        DownloadStatus.DONE -> {
                            IconButton(onClick = onOpen, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Open", tint = MdmEmerald, modifier = Modifier.size(22.dp))
                            }
                            IconButton(onClick = onShare, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.Share, contentDescription = "Share", modifier = Modifier.size(18.dp))
                            }
                        }
                        DownloadStatus.MERGING -> Unit
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = "Delete",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (!item.error.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.error,
                    style = MaterialTheme.typography.labelSmall,
                    color = MdmRed,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
