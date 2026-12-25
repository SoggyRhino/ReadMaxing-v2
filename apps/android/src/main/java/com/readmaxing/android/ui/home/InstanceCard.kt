package com.readmaxing.android.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.readmaxing.android.ui.theme.ProcessCyan
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.android.ui.theme.SageGreen
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.ReadingMode
import java.io.File
import kotlin.math.abs

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun InstanceRow(
    instance: InstanceSummary,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasActiveCursor = !instance.isRaw && instance.cursorId != null

    Row(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = "Open book options",
            )
            .padding(start = 16.dp, end = 4.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .width(104.dp)
                .height(154.dp)
                .clip(RoundedCornerShape(12.dp)),
        ) {
            CoverThumbnail(
                title = instance.novelTitle,
                localCoverPath = instance.localCoverPath,
                modifier = Modifier
                    .width(104.dp)
                    .height(154.dp),
            )

            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 6.dp, bottom = 10.dp),
            ) {
                Text(
                    text = formatPercent(instance.readingProgressFraction),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }

            LinearProgressIndicator(
                progress = { visualProgress(instance.readingProgressFraction) },
                color = SageGreen,
                trackColor = Color.White.copy(alpha = 0.25f),
                strokeCap = StrokeCap.Butt,
                drawStopIndicator = {},
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(4.dp),
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Box(
            modifier = Modifier.weight(1f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 154.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = instance.novelTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 44.dp),
                    )

                if (!instance.isRaw) {
                    Text(
                        text = instance.displayPipelineName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    val tags = remember(instance) { buildPipelineTags(instance) }
                    if (tags.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(top = 2.dp),
                        ) {
                            tags.forEach { tag ->
                                PipelineTagPill(label = tag.label, icon = tag.icon)
                            }
                        }
                    }
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(end = 12.dp, top = 8.dp),
            ) {
                Text(
                    text = buildReadingLabel(instance),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (hasActiveCursor) {
                    AlignedProgressRow(
                        label = "Process",
                        valueText = "${instance.edgeCompletedChapters} / ${instance.totalChapters}",
                        progress = instance.processingProgressFraction,
                        indicatorColor = ProcessCyan,
                    )
                }
            }
            }

            IconButton(
                onClick = onLongClick,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "More options for ${instance.novelTitle}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AlignedProgressRow(
    label: String,
    valueText: String,
    progress: Float,
    indicatorColor: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinearProgressIndicator(
                progress = { visualProgress(progress) },
                color = indicatorColor,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                strokeCap = StrokeCap.Round,
                drawStopIndicator = {},
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private data class PipelineTag(
    val label: String,
    val icon: ImageVector? = null,
)

private fun buildPipelineTags(instance: InstanceSummary): List<PipelineTag> {
    val tags = mutableListOf<PipelineTag>()
    if (instance.cachedAudioChapters > 0) {
        tags.add(PipelineTag("Audio (${instance.cachedAudioChapters})", Icons.Outlined.Headphones))
    }
    when (instance.status) {
        InstanceStatus.ACTIVE -> tags.add(PipelineTag("Active"))
        InstanceStatus.PENDING -> tags.add(PipelineTag("Queued"))
        InstanceStatus.STOPPED -> tags.add(PipelineTag("Stopped"))
        InstanceStatus.LOCAL_ONLY -> tags.add(PipelineTag("Local Only"))
        InstanceStatus.COMPLETED -> if (instance.cachedTextChapters > 0) {
            tags.add(PipelineTag("Cached"))
        }
        InstanceStatus.RAW -> Unit
    }
    return tags
}

@Composable
private fun PipelineTagPill(
    label: String,
    icon: ImageVector? = null,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(999.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun CoverThumbnail(
    title: String,
    localCoverPath: String?,
    modifier: Modifier = Modifier,
) {
    val cleanPath = localCoverPath?.takeIf { it.isNotBlank() }
    var loadFailed by remember(cleanPath) { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)

    if (cleanPath != null && !loadFailed) {
        AsyncImage(
            model = File(cleanPath),
            contentDescription = "$title cover",
            contentScale = ContentScale.Crop,
            onError = { loadFailed = true },
            modifier = modifier.clip(shape),
        )
    } else {
        val initials = remember(title) { buildMonogram(title) }
        val paletteIndex = remember(title) { abs(title.hashCode()) % 3 }
        val containerColor = when (paletteIndex) {
            0 -> Color(0xFF1A241C)
            1 -> Color(0xFF17222B)
            else -> Color(0xFF231D29)
        }
        val contentColor = when (paletteIndex) {
            0 -> Color(0xFFA5D6A7)
            1 -> Color(0xFF81D4FA)
            else -> Color(0xFFCE93D8)
        }

        Box(
            modifier = modifier
                .clip(shape)
                .background(containerColor),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
            )
        }
    }
}

private fun buildReadingLabel(instance: InstanceSummary): String {
    val current = when (instance.lastMode) {
        ReadingMode.AUDIO -> instance.lastAudioChapter ?: instance.lastReadChapter
        ReadingMode.TEXT -> instance.lastReadChapter ?: instance.lastAudioChapter
    } ?: 0
    return if (instance.totalChapters > 0) {
        "$current / ${instance.totalChapters}"
    } else {
        "—"
    }
}

private fun formatPercent(fraction: Float): String {
    val pct = (fraction.coerceIn(0f, 1f) * 100f)
    return when {
        pct <= 0f -> "0%"
        pct < 1f -> "${"%.1f".format(pct)}%"
        else -> "${pct.toInt()}%"
    }
}

private fun visualProgress(fraction: Float): Float = when {
    fraction <= 0f -> 0f
    fraction >= 1f -> 1f
    else -> 0.10f + fraction * 0.80f
}

private fun buildMonogram(title: String): String {
    val words = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(2).uppercase()
        else -> "${words[0].first()}${words[1].first()}".uppercase()
    }
}

@Preview(name = "Instance Rows Dark", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun InstanceRowPreview() {
    ReadMaxingTheme {
        Column(modifier = Modifier.background(Color.Black)) {
            InstanceRow(
                instance = InstanceSummary(
                    instanceKey = "n1::p1",
                    novelId = "n1",
                    novelTitle = "Alice's Adventures in Wonderland",
                    novelAuthor = "Lewis Carroll",
                    totalChapters = 12,
                    localCoverPath = null,
                    pipelineId = "p1",
                    pipelineName = "Alice Audiobook",
                    cursorId = "c1",
                    status = InstanceStatus.ACTIVE,
                    seekChapter = 1,
                    edgeCompletedChapters = 7,
                    edgeInFlightChapters = 2,
                    cachedTextChapters = 7,
                    cachedAudioChapters = 4,
                    lastReadChapter = 4,
                    lastAudioChapter = null,
                    lastMode = ReadingMode.TEXT,
                    lastOpenedAt = 100L,
                    updatedAt = 200L,
                ),
                onClick = {},
                onLongClick = {},
            )
            InstanceRow(
                instance = InstanceSummary(
                    instanceKey = "n2::RAW",
                    novelId = "n2",
                    novelTitle = "Dune",
                    novelAuthor = "Frank Herbert",
                    totalChapters = 48,
                    localCoverPath = null,
                    pipelineId = null,
                    pipelineName = null,
                    cursorId = null,
                    status = InstanceStatus.RAW,
                    seekChapter = 1,
                    edgeCompletedChapters = 0,
                    edgeInFlightChapters = 0,
                    cachedTextChapters = 48,
                    cachedAudioChapters = 0,
                    lastReadChapter = 12,
                    lastAudioChapter = null,
                    lastMode = ReadingMode.TEXT,
                    lastOpenedAt = null,
                    updatedAt = 150L,
                ),
                onClick = {},
                onLongClick = {},
            )
        }
    }
}
