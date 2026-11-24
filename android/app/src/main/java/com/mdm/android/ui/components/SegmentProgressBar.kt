package com.mdm.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.mdm.android.engine.DownloadStatus
import com.mdm.android.engine.SegmentProgress
import com.mdm.android.ui.theme.MdmAmber
import com.mdm.android.ui.theme.MdmCyan
import com.mdm.android.ui.theme.MdmEmerald
import com.mdm.android.ui.theme.MdmRed

/**
 * Signature IDM / MDM multi-segment progress bar: renders every active byte range
 * `[start..cursor]` from Rust `mdm-engine` so parallel connections are visibly live.
 */
@Composable
fun SegmentProgressBar(
    segments: List<SegmentProgress>,
    totalBytes: Long?,
    progressFraction: Float,
    status: DownloadStatus,
    modifier: Modifier = Modifier
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val primaryColor = when (status) {
        DownloadStatus.DONE -> MdmEmerald
        DownloadStatus.MERGING -> MdmAmber
        DownloadStatus.FAILED -> MdmRed
        DownloadStatus.PAUSED -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.primary
    }

    if (status == DownloadStatus.PROBING || status == DownloadStatus.MERGING ||
        (status == DownloadStatus.DOWNLOADING && (totalBytes == null || totalBytes <= 0L) && progressFraction <= 0f)
    ) {
        LinearProgressIndicator(
            modifier = modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp)),
            color = primaryColor,
            trackColor = trackColor
        )
        return
    }

    if (segments.isEmpty() || totalBytes == null || totalBytes <= 0L || status == DownloadStatus.DONE) {
        LinearProgressIndicator(
            progress = { if (status == DownloadStatus.DONE) 1f else progressFraction },
            modifier = modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp)),
            color = primaryColor,
            trackColor = trackColor
        )
        return
    }

    val segPalette = listOf(
        primaryColor,
        MdmCyan,
        Color(0xFF60A5FA),
        Color(0xFF34D399)
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(9.dp)
            .clip(RoundedCornerShape(4.5.dp))
    ) {
        drawRoundRect(
            color = trackColor,
            size = size,
            cornerRadius = CornerRadius(4.5.dp.toPx(), 4.5.dp.toPx())
        )
        val total = totalBytes.toFloat().coerceAtLeast(1f)
        segments.forEachIndexed { idx, seg ->
            val startX = ((seg.start.toFloat() / total) * size.width).coerceIn(0f, size.width)
            val curX = ((seg.cursor.toFloat() / total) * size.width).coerceIn(startX, size.width)
            val width = (curX - startX).coerceAtLeast(if (seg.cursor > seg.start) 2f else 0f)
            if (width > 0f) {
                drawRect(
                    color = segPalette[idx % segPalette.size],
                    topLeft = Offset(startX, 0f),
                    size = Size(width, size.height)
                )
            }
        }
    }
}
