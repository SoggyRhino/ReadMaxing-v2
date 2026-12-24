package com.readmaxing.android.ui.home

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.ReadingMode
import java.io.File
import kotlin.math.abs

@Composable
fun InstanceCard(
    instance: InstanceSummary,
    onClick: () -> Unit,
    onExportEpub: () -> Unit,
    onSetCover: () -> Unit,
    onStartOrResumeCursor: () -> Unit,
    onStopCursor: () -> Unit,
    onRemoveInstance: () -> Unit,
    onDeleteNovelFromServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    ElevatedCard(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverThumbnail(
                title = instance.novelTitle,
                localCoverPath = instance.localCoverPath,
                modifier = Modifier
                    .width(56.dp)
                    .height(84.dp),
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = instance.novelTitle,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                Text(
                    text = instance.displayPipelineName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = buildReadingSummary(instance),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    StatusBadge(instance = instance)
                }

                val progress = if (instance.readingProgressFraction > 0f) {
                    instance.readingProgressFraction
                } else {
                    instance.processingProgressFraction
                }

                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                )
            }

            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Instance actions",
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Export EPUB") },
                        leadingIcon = { Icon(Icons.Outlined.Download, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onExportEpub()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Set Cover Image") },
                        leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onSetCover()
                        },
                    )
                    if (!instance.isRaw) {
                        if (instance.status == InstanceStatus.ACTIVE) {
                            DropdownMenuItem(
                                text = { Text("Stop Processing") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.PauseCircleOutline, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    onStopCursor()
                                },
                            )
                        } else {
                            DropdownMenuItem(
                                text = {
                                    Text(if (instance.cursorId == null) "Re-create Cursor" else "Start Processing")
                                },
                                leadingIcon = {
                                    Icon(Icons.Outlined.PlayCircleOutline, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    onStartOrResumeCursor()
                                },
                            )
                        }
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Remove Instance") },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onRemoveInstance()
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Delete Novel on Server",
                                color = MaterialTheme.colorScheme.error,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.DeleteForever,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDeleteNovelFromServer()
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun CoverThumbnail(
    title: String,
    localCoverPath: String?,
    modifier: Modifier = Modifier,
) {
    val coverFile = remember(localCoverPath) {
        localCoverPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
    }
    val shape = RoundedCornerShape(8.dp)

    if (coverFile != null) {
        AsyncImage(
            model = coverFile,
            contentDescription = "$title cover",
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(shape),
        )
    } else {
        val initials = remember(title) { buildMonogram(title) }
        val paletteIndex = remember(title) { abs(title.hashCode()) % 3 }
        val containerColor = when (paletteIndex) {
            0 -> MaterialTheme.colorScheme.primaryContainer
            1 -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.tertiaryContainer
        }
        val contentColor = when (paletteIndex) {
            0 -> MaterialTheme.colorScheme.onPrimaryContainer
            1 -> MaterialTheme.colorScheme.onSecondaryContainer
            else -> MaterialTheme.colorScheme.onTertiaryContainer
        }

        Box(
            modifier = modifier
                .clip(shape)
                .background(containerColor),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
            )
        }
    }
}

@Composable
private fun StatusBadge(instance: InstanceSummary) {
    val (label, containerColor, contentColor) = when (instance.status) {
        InstanceStatus.ACTIVE -> Triple(
            "Active · ${instance.edgeCompletedChapters}/${instance.totalChapters}",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        InstanceStatus.PENDING -> Triple(
            "Queued · ${instance.edgeCompletedChapters}/${instance.totalChapters}",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        InstanceStatus.STOPPED -> Triple(
            "Stopped · ${instance.edgeCompletedChapters}/${instance.totalChapters}",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        InstanceStatus.COMPLETED -> Triple(
            "Completed",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        InstanceStatus.LOCAL_ONLY -> Triple(
            if (instance.cachedTextChapters > 0) "Cached (${instance.cachedTextChapters})" else "Local",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        InstanceStatus.RAW -> Triple(
            "Raw",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

private fun buildReadingSummary(instance: InstanceSummary): String {
    val current = when (instance.lastMode) {
        ReadingMode.AUDIO -> instance.lastAudioChapter ?: instance.lastReadChapter
        ReadingMode.TEXT -> instance.lastReadChapter ?: instance.lastAudioChapter
    }
    return if (current != null && instance.totalChapters > 0) {
        "Ch. $current / ${instance.totalChapters}"
    } else if (instance.totalChapters > 0) {
        "${instance.totalChapters} ch"
    } else {
        "No chapters"
    }
}

private fun buildMonogram(title: String): String {
    val words = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(2).uppercase()
        else -> "${words[0].first()}${words[1].first()}".uppercase()
    }
}

@Preview(name = "Instance Card Active", showBackground = true)
@Composable
private fun InstanceCardPreview() {
    ReadMaxingTheme(dynamicColor = false) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            InstanceCard(
                instance = InstanceSummary(
                    instanceKey = "n1::p1",
                    novelId = "n1",
                    novelTitle = "Alice's Adventures in Wonderland",
                    novelAuthor = "Lewis Carroll",
                    totalChapters = 12,
                    localCoverPath = null,
                    pipelineId = "p1",
                    pipelineName = "Clean + Kokoro Narrator",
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
                onExportEpub = {},
                onSetCover = {},
                onStartOrResumeCursor = {},
                onStopCursor = {},
                onRemoveInstance = {},
                onDeleteNovelFromServer = {},
            )
        }
    }
}
