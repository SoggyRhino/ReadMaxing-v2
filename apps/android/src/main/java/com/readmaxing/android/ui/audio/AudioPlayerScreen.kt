package com.readmaxing.android.ui.audio

import android.net.Uri
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.readmaxing.android.ui.home.CoverThumbnail
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.core.ChapterAudioItem
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.ReadingMode
import com.readmaxing.core.audio.TextBlockSpan
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

@Composable
fun AudioPlayerRoute(
    viewModel: AudioPlayerViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context).build()
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                viewModel.onPlaybackStateChanged(
                    isPlaying = exoPlayer.isPlaying,
                    positionMs = exoPlayer.currentPosition,
                    durationMs = exoPlayer.duration.coerceAtLeast(0L),
                )
                if (playbackState == Player.STATE_ENDED) {
                    val total = state.instance?.totalChapters ?: state.chapters.size
                    val next = state.currentChapterNumber + 1
                    if (total == 0 || next <= total) {
                        viewModel.selectChapter(next)
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                viewModel.onPlaybackStateChanged(
                    isPlaying = isPlaying,
                    positionMs = exoPlayer.currentPosition,
                    durationMs = exoPlayer.duration.coerceAtLeast(0L),
                )
                if (!isPlaying) {
                    viewModel.saveProgress(exoPlayer.currentPosition)
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            viewModel.saveProgress(exoPlayer.currentPosition)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(state.currentFilePath) {
        val path = state.currentFilePath
        if (!path.isNullOrBlank() && File(path).isFile) {
            exoPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
            exoPlayer.playbackParameters = PlaybackParameters(state.playbackSpeed)
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        } else {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
        }
    }

    LaunchedEffect(state.isPlaying) {
        while (state.isPlaying) {
            viewModel.onPlaybackStateChanged(
                isPlaying = exoPlayer.isPlaying,
                positionMs = exoPlayer.currentPosition,
                durationMs = exoPlayer.duration.coerceAtLeast(0L),
            )
            delay(300L)
        }
    }

    AudioPlayerScreen(
        state = state,
        onNavigateBack = onNavigateBack,
        onSyncAudio = { viewModel.syncAudioIndex(showError = true) },
        onSelectChapter = viewModel::selectChapter,
        onTogglePlayPause = {
            if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
        },
        onSeekTo = { targetMs ->
            exoPlayer.seekTo(targetMs)
            viewModel.onPlaybackStateChanged(
                isPlaying = exoPlayer.isPlaying,
                positionMs = targetMs,
                durationMs = exoPlayer.duration.coerceAtLeast(0L),
            )
        },
        onSkipBack = {
            val target = viewModel.computeSkipTargetMs(forward = false)
            exoPlayer.seekTo(target)
            viewModel.onPlaybackStateChanged(
                isPlaying = exoPlayer.isPlaying,
                positionMs = target,
                durationMs = exoPlayer.duration.coerceAtLeast(0L),
            )
        },
        onSkipForward = {
            val target = viewModel.computeSkipTargetMs(forward = true)
            exoPlayer.seekTo(target)
            viewModel.onPlaybackStateChanged(
                isPlaying = exoPlayer.isPlaying,
                positionMs = target,
                durationMs = exoPlayer.duration.coerceAtLeast(0L),
            )
        },
        onPrevChapter = {
            if (state.currentChapterNumber > 1) {
                viewModel.selectChapter(state.currentChapterNumber - 1)
            }
        },
        onNextChapter = {
            val total = state.instance?.totalChapters ?: state.chapters.size
            if (total == 0 || state.currentChapterNumber < total) {
                viewModel.selectChapter(state.currentChapterNumber + 1)
            }
        },
        onSeekModeChanged = viewModel::setSeekMode,
        onCycleSpeed = {
            val nextSpeed = viewModel.cyclePlaybackSpeed()
            exoPlayer.playbackParameters = PlaybackParameters(nextSpeed)
        },
        onConsumeMessage = viewModel::consumeMessage,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioPlayerScreen(
    state: AudioPlayerUiState,
    onNavigateBack: () -> Unit,
    onSyncAudio: () -> Unit,
    onSelectChapter: (Int) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onSeekModeChanged: (AudioSeekMode) -> Unit,
    onCycleSpeed: () -> Unit,
    onConsumeMessage: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showChapterSheet by remember { mutableStateOf(false) }

    LaunchedEffect(state.userMessage) {
        val msg = state.userMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            onConsumeMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.instance?.novelTitle ?: "Audiobook",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showChapterSheet = true }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.QueueMusic,
                            contentDescription = "Chapters",
                        )
                    }
                    IconButton(onClick = onSyncAudio, enabled = !state.isSyncingIndex) {
                        Icon(Icons.Outlined.Sync, contentDescription = "Sync audio list")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "player_header") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CoverThumbnail(
                        title = state.instance?.novelTitle ?: "Novel",
                        localCoverPath = state.instance?.localCoverPath,
                        modifier = Modifier
                            .width(160.dp)
                            .height(240.dp),
                    )

                    Text(
                        text = state.currentChapterTitle?.takeIf { it.isNotBlank() }
                            ?: "Chapter ${state.currentChapterNumber}",
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Text(
                        text = "Chapter ${state.currentChapterNumber} · ${state.instance?.displayPipelineName.orEmpty()}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    val sliderMax = state.durationMs.coerceAtLeast(1L).toFloat()
                    Slider(
                        value = state.positionMs.coerceIn(0L, state.durationMs.coerceAtLeast(0L)).toFloat(),
                        onValueChange = { onSeekTo(it.toLong()) },
                        valueRange = 0f..sliderMax,
                        enabled = state.durationMs > 0L,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = formatDurationMs(state.positionMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = formatDurationMs(state.durationMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onPrevChapter, enabled = state.currentChapterNumber > 1) {
                            Icon(Icons.Default.SkipPrevious, contentDescription = "Previous chapter")
                        }
                        IconButton(onClick = onSkipBack, enabled = state.currentFilePath != null) {
                            Icon(Icons.Default.Replay10, contentDescription = "Skip back")
                        }
                        FilledIconButton(
                            onClick = onTogglePlayPause,
                            enabled = state.currentFilePath != null && !state.isLoadingAudio,
                            modifier = Modifier.size(60.dp),
                        ) {
                            if (state.isLoadingAudio) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (state.isPlaying) "Pause" else "Play",
                                    modifier = Modifier.size(32.dp),
                                )
                            }
                        }
                        IconButton(onClick = onSkipForward, enabled = state.currentFilePath != null) {
                            Icon(Icons.Default.Forward10, contentDescription = "Skip forward")
                        }
                        IconButton(onClick = onNextChapter) {
                            Icon(Icons.Default.SkipNext, contentDescription = "Next chapter")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SingleChoiceSegmentedButtonRow {
                            SegmentedButton(
                                selected = state.seekMode == AudioSeekMode.TIME,
                                onClick = { onSeekModeChanged(AudioSeekMode.TIME) },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            ) {
                                Text("Time (15s)")
                            }
                            SegmentedButton(
                                selected = state.seekMode == AudioSeekMode.BLOCK,
                                onClick = { onSeekModeChanged(AudioSeekMode.BLOCK) },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            ) {
                                Text("Block")
                            }
                        }

                        FilledTonalButton(onClick = onCycleSpeed) {
                            Text("${state.playbackSpeed}x")
                        }
                    }
                }
            }

            item(key = "lyrics_divider") {
                HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Chapter Text (tap a block to seek)",
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            if (state.textSpans.isEmpty()) {
                item(key = "lyrics_empty") {
                    Text(
                        text = "Chapter text will appear here once synced.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(
                    items = state.textSpans,
                    key = { "block_${it.index}" },
                ) { span ->
                    val isActive = span.index == state.activeBlockIndex
                    Surface(
                        color = if (isActive) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = state.durationMs > 0L) {
                                onSeekTo(span.startMs)
                            },
                    ) {
                        Text(
                            text = span.text,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isActive) FontWeight.Medium else FontWeight.Normal,
                            color = if (isActive) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }

    if (showChapterSheet) {
        ModalBottomSheet(onDismissRequest = { showChapterSheet = false }) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Chapters",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                HorizontalDivider()
                val itemsList = if (state.chapters.isNotEmpty()) {
                    state.chapters
                } else {
                    val count = state.instance?.totalChapters ?: 0
                    (1..count).map { num ->
                        ChapterAudioItem(num, null, false, false, null, null, 0L, null)
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(380.dp),
                ) {
                    items(itemsList, key = { it.chapterNumber }) { ch ->
                        val isCurrent = ch.chapterNumber == state.currentChapterNumber
                        ListItem(
                            headlineContent = {
                                Text(
                                    text = ch.title?.takeIf { it.isNotBlank() } ?: "Chapter ${ch.chapterNumber}",
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = {
                                Text(
                                    when {
                                        ch.isDownloadedLocally -> "Chapter ${ch.chapterNumber} · Cached locally"
                                        ch.hasRemoteAudio -> "Chapter ${ch.chapterNumber} · Ready on Edge"
                                        else -> "Chapter ${ch.chapterNumber}"
                                    },
                                )
                            },
                            trailingContent = {
                                if (ch.isDownloadedLocally) {
                                    Icon(
                                        imageVector = Icons.Outlined.CheckCircle,
                                        contentDescription = "Downloaded",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else if (ch.hasRemoteAudio) {
                                    Icon(
                                        imageVector = Icons.Outlined.CloudDownload,
                                        contentDescription = "Available on Edge",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            },
                            colors = if (isCurrent) {
                                ListItemDefaults.colors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                                )
                            } else {
                                ListItemDefaults.colors()
                            },
                            modifier = Modifier.clickable {
                                showChapterSheet = false
                                onSelectChapter(ch.chapterNumber)
                            },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

private fun formatDurationMs(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}

@Preview(name = "Audio Player", showBackground = true)
@Composable
private fun AudioPlayerScreenPreview() {
    ReadMaxingTheme(dynamicColor = false) {
        AudioPlayerScreen(
            state = AudioPlayerUiState(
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
                    edgeInFlightChapters = 0,
                    cachedTextChapters = 7,
                    cachedAudioChapters = 4,
                    lastReadChapter = 1,
                    lastAudioChapter = 1,
                    lastMode = ReadingMode.AUDIO,
                    lastOpenedAt = 100L,
                    updatedAt = 200L,
                ),
                currentChapterNumber = 1,
                currentChapterTitle = "Down the Rabbit-Hole",
                currentFilePath = "/tmp/ch_1.opus",
                isPlaying = true,
                positionMs = 45_000L,
                durationMs = 180_000L,
                seekMode = AudioSeekMode.BLOCK,
                textSpans = listOf(
                    TextBlockSpan(0, "Alice was beginning to get very tired of sitting by her sister on the bank.", 0L, 60_000L),
                    TextBlockSpan(1, "So she was considering in her own mind whether the pleasure of making a daisy-chain would be worth the trouble.", 60_000L, 180_000L),
                ),
                activeBlockIndex = 0,
            ),
            onNavigateBack = {},
            onSyncAudio = {},
            onSelectChapter = {},
            onTogglePlayPause = {},
            onSeekTo = {},
            onSkipBack = {},
            onSkipForward = {},
            onPrevChapter = {},
            onNextChapter = {},
            onSeekModeChanged = {},
            onCycleSpeed = {},
            onConsumeMessage = {},
        )
    }
}
