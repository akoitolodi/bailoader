package com.mdm.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mdm.android.engine.FormatUtils
import com.mdm.android.engine.QualityChoice
import com.mdm.android.engine.ResolvedMedia
import com.mdm.android.ui.theme.MdmAmber
import com.mdm.android.ui.theme.MdmEmerald
import kotlin.math.roundToInt

/**
 * Resolution & quality picker bottom sheet used by BOTH the built-in Sniffer Browser
 * and the transparent Android Share Receiver (YouTube, TikTok, Instagram, Chrome).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QualityPickerSheet(
    isLoading: Boolean,
    loadingMessage: String = "Looking up video qualities...",
    resolved: ResolvedMedia?,
    errorMessage: String?,
    defaultConnections: Int,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onDeepLookup: (() -> Unit)? = null,
    onStartDownload: (choice: QualityChoice, customFileName: String, connections: Int) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        QualityPickerContent(
            isLoading = isLoading,
            loadingMessage = loadingMessage,
            resolved = resolved,
            errorMessage = errorMessage,
            defaultConnections = defaultConnections,
            onDismiss = onDismiss,
            onRetry = onRetry,
            onDeepLookup = onDeepLookup,
            onStartDownload = onStartDownload
        )
    }
}

@Composable
fun QualityPickerContent(
    isLoading: Boolean,
    loadingMessage: String,
    resolved: ResolvedMedia?,
    errorMessage: String?,
    defaultConnections: Int,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onDeepLookup: (() -> Unit)? = null,
    onStartDownload: (choice: QualityChoice, customFileName: String, connections: Int) -> Unit
) {
    var selectedChoiceId by remember(resolved) {
        mutableStateOf(resolved?.choices?.firstOrNull()?.id)
    }
    var filterMode by remember(resolved) { mutableIntStateOf(0) } // 0=All, 1=Video, 2=Audio
    var customName by remember(resolved) { mutableStateOf(resolved?.title ?: "") }
    var connections by remember(defaultConnections) {
        mutableFloatStateOf(defaultConnections.coerceIn(1, 32).toFloat())
    }

    LaunchedEffect(resolved) {
        if (resolved != null) {
            selectedChoiceId = resolved.choices.firstOrNull()?.id
            customName = resolved.title
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 18.dp)
            .padding(bottom = 18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                val sheetTitle = when {
                    isLoading -> "Inspecting Link"
                    resolved != null && resolved.choices.size == 1 &&
                        resolved.choices.first().height == null &&
                        !resolved.choices.first().isAudioOnly -> "Download File"
                    resolved != null && resolved.choices.all { it.isAudioOnly } -> "Download Audio"
                    else -> "Choose Quality"
                }
                Text(
                    text = sheetTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = "Close")
            }
        }

        if (isLoading) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(strokeWidth = 3.dp)
                Spacer(Modifier.height(14.dp))
                Text(
                    text = loadingMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            return
        }

        if (errorMessage != null || resolved == null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(40.dp)
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = errorMessage ?: "Could not extract downloadable streams from this link.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onRetry) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Retry")
                    }
                    if (onDeepLookup != null) {
                        Button(onClick = onDeepLookup) {
                            Text("Deep Lookup (yt-dlp)")
                        }
                    }
                }
            }
            return
        }

        // Video metadata header
        Text(
            text = resolved.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState())
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = resolved.sourceKindLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            resolved.durationSecs?.let { dur ->
                val formatted = FormatUtils.duration(dur)
                if (formatted.isNotEmpty()) {
                    Text(
                        text = formatted,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (resolved.isLive) {
                Surface(color = MdmAmber.copy(alpha = 0.2f), shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = "LIVE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MdmAmber,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            if (resolved.isDrm) {
                Surface(
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "DRM Protected",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Video / Audio filter chips + optional deep lookup button
        val hasVideo = resolved.choices.any { !it.isAudioOnly }
        val hasAudio = resolved.choices.any { it.isAudioOnly }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasVideo && hasAudio) {
                    FilterChip(
                        selected = filterMode == 0,
                        onClick = { filterMode = 0 },
                        label = { Text("All") }
                    )
                    FilterChip(
                        selected = filterMode == 1,
                        onClick = { filterMode = 1 },
                        label = { Text("Video") }
                    )
                    FilterChip(
                        selected = filterMode == 2,
                        onClick = { filterMode = 2 },
                        label = { Text("Audio") }
                    )
                }
            }
            if (resolved.canDeepLookupWithYtdlp && onDeepLookup != null) {
                OutlinedButton(onClick = onDeepLookup) {
                    Text("More via yt-dlp", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        val filtered = remember(resolved, filterMode) {
            when (filterMode) {
                1 -> resolved.choices.filter { !it.isAudioOnly }
                2 -> resolved.choices.filter { it.isAudioOnly }
                else -> resolved.choices
            }
        }

        Spacer(Modifier.height(8.dp))

        // Resolution list (plain Column inside outer verticalScroll prevents touch conflicts inside ModalBottomSheet)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            filtered.forEach { choice ->
                val isSelected = choice.id == selectedChoiceId
                ChoiceRow(
                    choice = choice,
                    selected = isSelected,
                    onClick = { selectedChoiceId = choice.id }
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Editable filename
        OutlinedTextField(
            value = customName,
            onValueChange = { customName = it },
            label = { Text("File name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(10.dp))

        // Multi-connection control (IDM-style): +/- steppers + instant preset chips + smooth slider
        val currentConns = connections.roundToInt().coerceIn(1, 32)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = null,
                    tint = MdmEmerald,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Parallel Connections: $currentConns",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { connections = (currentConns - 1).coerceAtLeast(1).toFloat() },
                    enabled = currentConns > 1,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Rounded.Remove, contentDescription = "Decrease connections")
                }
                IconButton(
                    onClick = { connections = (currentConns + 1).coerceAtMost(32).toFloat() },
                    enabled = currentConns < 32,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Increase connections")
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(4, 8, 16, 24, 32).forEach { preset ->
                FilterChip(
                    selected = currentConns == preset,
                    onClick = { connections = preset.toFloat() },
                    label = { Text("$preset") }
                )
            }
        }
        Slider(
            value = connections,
            onValueChange = { connections = it },
            valueRange = 1f..32f
        )

        Spacer(Modifier.height(8.dp))

        val picked = filtered.firstOrNull { it.id == selectedChoiceId }
            ?: resolved.choices.firstOrNull()

        Button(
            onClick = {
                if (picked != null) {
                    onStartDownload(picked, customName, currentConns)
                }
            },
            enabled = picked != null,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Icon(Icons.Rounded.Download, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (picked != null) {
                    val sz = picked.estimatedBytes?.let { " · ${if (picked.approxSize) "~" else ""}${FormatUtils.bytes(it)}" } ?: ""
                    "Download ${picked.height?.let { "${it}p" } ?: picked.ext.takeIf { it.isNotBlank() }?.uppercase() ?: "File"}$sz"
                } else {
                    "Download Now"
                },
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ChoiceRow(
    choice: QualityChoice,
    selected: Boolean,
    onClick: () -> Unit
) {
    val border = if (selected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    }
    val container = if (selected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        border = border,
        colors = CardDefaults.cardColors(containerColor = container)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (choice.isAudioOnly) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.primaryContainer
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        choice.isAudioOnly -> Icons.Rounded.Audiotrack
                        (choice.height ?: 0) >= 720 -> Icons.Rounded.Hd
                        else -> Icons.Rounded.VideoFile
                    },
                    contentDescription = null,
                    tint = if (choice.isAudioOnly) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = choice.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = choice.badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    choice.estimatedBytes?.let { bytes ->
                        val prefix = if (choice.approxSize) "~" else ""
                        Text(
                            text = "$prefix${FormatUtils.bytes(bytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
