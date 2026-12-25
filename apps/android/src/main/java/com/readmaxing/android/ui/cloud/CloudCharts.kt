package com.readmaxing.android.ui.cloud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.readmaxing.android.ui.theme.ProcessCyan
import com.readmaxing.android.ui.theme.SageGreen
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.android.ui.theme.SurfaceElevatedHigh
import com.readmaxing.core.UsageDataPoint
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

val AmberWarning = Color(0xFFFFB74D)
val AmberWarningContainer = Color(0xFF2B200F)
val SoftError = Color(0xFFEF9A9A)

private val HOUR_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val DAY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private val FULL_HOUR_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.US)

fun formatCompactCount(value: Long): String {
    return when {
        value >= 1_000_000_000L -> String.format(Locale.US, "%.1fB", value / 1_000_000_000.0)
        value >= 1_000_000L -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
        value >= 10_000L -> String.format(Locale.US, "%.1fk", value / 1_000.0)
        value >= 1_000L -> String.format(Locale.US, "%.2fk", value / 1_000.0)
        else -> value.toString()
    }
}

fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", safe / 1_073_741_824.0)
        safe >= 1_048_576L -> String.format(Locale.US, "%.1f MB", safe / 1_048_576.0)
        safe >= 1_024L -> String.format(Locale.US, "%.1f KB", safe / 1_024.0)
        else -> "$safe B"
    }
}

fun formatDurationMs(ms: Long?): String {
    if (ms == null) return "—"
    if (ms < 1_000L) return "${ms}ms"
    val secs = ms / 1000.0
    if (secs < 60.0) return String.format(Locale.US, "%.1fs", secs)
    val mins = (ms / 60_000L)
    val remSec = ((ms % 60_000L) / 1000L)
    return "${mins}m ${remSec}s"
}

fun formatUptimeSeconds(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val days = safe / 86_400L
    val hours = (safe % 86_400L) / 3_600L
    val mins = (safe % 3_600L) / 60L
    return when {
        days > 0L -> "${days}d ${hours}h"
        hours > 0L -> "${hours}h ${mins}m"
        mins > 0L -> "${mins}m"
        else -> "${safe}s"
    }
}

fun formatRelativeTime(epochSec: Long?, nowSec: Long = System.currentTimeMillis() / 1000L): String {
    if (epochSec == null || epochSec <= 0L) return "never"
    val diff = (nowSec - epochSec).coerceAtLeast(0L)
    return when {
        diff < 10L -> "just now"
        diff < 60L -> "${diff}s ago"
        diff < 3_600L -> "${diff / 60L}m ago"
        diff < 86_400L -> "${diff / 3_600L}h ago"
        else -> "${diff / 86_400L}d ago"
    }
}

fun formatUsd(usd: Double?): String {
    if (usd == null) return "—"
    return when {
        usd == 0.0 -> "$0.00"
        usd < 0.01 -> String.format(Locale.US, "$%.4f", usd)
        else -> String.format(Locale.US, "$%.2f", usd)
    }
}

private fun formatBucketLabel(ts: Long, isHourly: Boolean): String {
    val dt = Instant.ofEpochSecond(ts).atZone(ZoneId.systemDefault())
    return if (isHourly) HOUR_FORMATTER.format(dt) else DAY_FORMATTER.format(dt)
}

private fun formatTooltipTimestamp(ts: Long, isHourly: Boolean): String {
    val dt = Instant.ofEpochSecond(ts).atZone(ZoneId.systemDefault())
    return if (isHourly) FULL_HOUR_FORMATTER.format(dt) else DAY_FORMATTER.format(dt)
}

@Composable
fun UsageTimeSeriesChart(
    points: List<UsageDataPoint>,
    isHourly: Boolean,
    accentColor: Color,
    unitLabel: String,
    secondaryLabel: String?,
    modifier: Modifier = Modifier,
) {
    val maxVal = remember(points) { points.maxOfOrNull { it.value } ?: 0L }
    var selectedIndex by remember(points) { mutableStateOf<Int?>(null) }

    if (points.isEmpty() || maxVal == 0L) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(152.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(SurfaceElevatedHigh.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "No activity recorded in this window",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    val yTop = remember(maxVal) { niceCeiling(maxVal) }
    val yMid = yTop / 2L
    val useBars = points.size <= 7

    Column(modifier = modifier.fillMaxWidth()) {
        // Floating scrub tooltip slot (keeps stable height when scrubbing)
        val scrubbedPoint = selectedIndex?.let { idx -> points.getOrNull(idx) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (scrubbedPoint != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = SurfaceElevatedHigh,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = formatTooltipTimestamp(scrubbedPoint.ts, isHourly),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "${formatCompactCount(scrubbedPoint.value)} $unitLabel",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                            color = accentColor,
                        )
                        if (scrubbedPoint.secondary != null && scrubbedPoint.secondary!! > 0L && !secondaryLabel.isNullOrBlank()) {
                            Text(
                                text = "${formatCompactCount(scrubbedPoint.secondary!!)} $secondaryLabel",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = AmberWarning,
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = "Drag across chart to inspect",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                )
            }
            Text(
                text = formatCompactCount(yTop),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp),
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp)
                    .pointerInput(points) {
                        detectTapGestures(
                            onTap = { offset ->
                                val idx = indexForX(offset.x, size.width.toFloat(), points.size)
                                selectedIndex = if (selectedIndex == idx) null else idx
                            },
                        )
                    }
                    .pointerInput(points) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                selectedIndex = indexForX(offset.x, size.width.toFloat(), points.size)
                            },
                            onHorizontalDrag = { change, _ ->
                                selectedIndex = indexForX(change.position.x, size.width.toFloat(), points.size)
                            },
                            onDragEnd = { selectedIndex = null },
                            onDragCancel = { selectedIndex = null },
                        )
                    },
            ) {
                val padTop = 8.dp.toPx()
                val padBottom = 10.dp.toPx()
                val padHorizontal = 6.dp.toPx()
                val chartW = (size.width - padHorizontal * 2).coerceAtLeast(1f)
                val chartH = (size.height - padTop - padBottom).coerceAtLeast(1f)
                val bottomY = padTop + chartH

                // 3 subtle dashed horizontal gridlines
                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                for (frac in listOf(0f, 0.5f, 1f)) {
                    val y = padTop + chartH * frac
                    drawLine(
                        color = SubtleDivider,
                        start = Offset(padHorizontal, y),
                        end = Offset(size.width - padHorizontal, y),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = dashEffect,
                    )
                }

                if (useBars) {
                    val slotW = chartW / points.size.coerceAtLeast(1)
                    val barW = (slotW * 0.52f).coerceIn(8.dp.toPx(), 28.dp.toPx())
                    points.forEachIndexed { idx, pt ->
                        val frac = (pt.value.toFloat() / yTop.toFloat()).coerceIn(0f, 1f)
                        val barH = max(frac * chartH, if (pt.value > 0L) 3.dp.toPx() else 0f)
                        val cx = padHorizontal + slotW * (idx + 0.5f)
                        val isSelected = selectedIndex == idx
                        drawRoundRect(
                            color = if (isSelected) accentColor else accentColor.copy(alpha = 0.72f),
                            topLeft = Offset(cx - barW / 2f, bottomY - barH),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        )
                    }
                } else {
                    val stepX = if (points.size > 1) chartW / (points.size - 1) else 0f
                    val coords = points.mapIndexed { idx, pt ->
                        val x = padHorizontal + idx * stepX
                        val frac = (pt.value.toFloat() / yTop.toFloat()).coerceIn(0f, 1f)
                        val y = bottomY - frac * chartH
                        Offset(x, y)
                    }

                    val linePath = Path().apply {
                        coords.forEachIndexed { idx, pt ->
                            if (idx == 0) {
                                moveTo(pt.x, pt.y)
                            } else {
                                val prev = coords[idx - 1]
                                val midX = (prev.x + pt.x) / 2f
                                cubicTo(midX, prev.y, midX, pt.y, pt.x, pt.y)
                            }
                        }
                    }

                    val fillPath = Path().apply {
                        addPath(linePath)
                        lineTo(coords.last().x, bottomY)
                        lineTo(coords.first().x, bottomY)
                        close()
                    }

                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.28f),
                                accentColor.copy(alpha = 0.02f),
                            ),
                            startY = padTop,
                            endY = bottomY,
                        ),
                    )

                    drawPath(
                        path = linePath,
                        color = accentColor,
                        style = Stroke(
                            width = 2.2.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )

                    val selIdx = selectedIndex
                    if (selIdx != null && selIdx in coords.indices) {
                        val pt = coords[selIdx]
                        drawLine(
                            color = accentColor.copy(alpha = 0.55f),
                            start = Offset(pt.x, padTop),
                            end = Offset(pt.x, bottomY),
                            strokeWidth = 1.dp.toPx(),
                        )
                        drawCircle(
                            color = accentColor.copy(alpha = 0.28f),
                            radius = 9.dp.toPx(),
                            center = pt,
                        )
                        drawCircle(
                            color = accentColor,
                            radius = 4.dp.toPx(),
                            center = pt,
                        )
                    }
                }
            }

            // Mid Y-axis label subtle overlay on right edge
            Text(
                text = formatCompactCount(yMid),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 2.dp),
            )
        }

        // X-axis tick labels
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val first = points.first()
            val mid = points[points.size / 2]
            val last = points.last()
            Text(
                text = formatBucketLabel(first.ts, isHourly),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (points.size > 2) {
                Text(
                    text = formatBucketLabel(mid.ts, isHourly),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = formatBucketLabel(last.ts, isHourly),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun indexForX(x: Float, width: Float, count: Int): Int {
    if (count <= 1 || width <= 0f) return 0
    val frac = (x / width).coerceIn(0f, 1f)
    return (frac * (count - 1)).roundToInt().coerceIn(0, count - 1)
}

private fun niceCeiling(maxVal: Long): Long {
    if (maxVal <= 4L) return max(4L, maxVal)
    var magnitude = 1L
    while (magnitude * 10L < maxVal) {
        magnitude *= 10L
    }
    val scaled = maxVal.toDouble() / magnitude.toDouble()
    val nice = when {
        scaled <= 1.2 -> 1.2
        scaled <= 1.5 -> 1.5
        scaled <= 2.0 -> 2.0
        scaled <= 2.5 -> 2.5
        scaled <= 5.0 -> 5.0
        else -> 10.0
    }
    return (nice * magnitude).toLong().coerceAtLeast(maxVal)
}

data class StorageSegment(
    val label: String,
    val bytes: Long,
    val color: Color,
)

@Composable
fun SegmentedStorageBar(
    segments: List<StorageSegment>,
    modifier: Modifier = Modifier,
) {
    val total = segments.sumOf { it.bytes.coerceAtLeast(0L) }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(SurfaceElevatedHigh),
        ) {
            if (total > 0L) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    segments.filter { it.bytes > 0L }.forEach { seg ->
                        val weight = (seg.bytes.toFloat() / total.toFloat()).coerceAtLeast(0.02f)
                        Box(
                            modifier = Modifier
                                .weight(weight)
                                .height(10.dp)
                                .background(seg.color),
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            segments.forEach { seg ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(seg.color),
                    )
                    Text(
                        text = "${seg.label} ${formatBytes(seg.bytes)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

fun accentForMetric(metric: UsageMetricKind): Color = when (metric) {
    UsageMetricKind.WORKERS -> SageGreen
    UsageMetricKind.D1_WRITES -> ProcessCyan
    UsageMetricKind.D1_READS -> SageGreen
    UsageMetricKind.QUEUES -> ProcessCyan
    UsageMetricKind.R2_OPS -> Color(0xFFB39DDB)
}
