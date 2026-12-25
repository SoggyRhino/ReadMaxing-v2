package com.readmaxing.android.ui.audio

import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage
import com.readmaxing.android.ui.home.CoverThumbnail
import com.readmaxing.android.ui.theme.PitchBlack
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.core.ChapterAudioItem
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.ReadingMode
import com.readmaxing.core.audio.TextBlockSpan
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.abs

private const val PAGE_TOC = 0
private const val PAGE_PLAYER = 1

@Composable
fun AudioPlayerRoute(
    viewModel: AudioPlayerViewModel,
    onNavigateBack: () -> Unit,
    onSwitchToText: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context).build()
    }

    val latestState by rememberUpdatedState(state)

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                viewModel.onPlaybackStateChanged(
                    isPlaying = exoPlayer.isPlaying,
                    positionMs = exoPlayer.currentPosition,
                    durationMs = exoPlayer.duration.coerceAtLeast(0L),
                )
                if (playbackState == Player.STATE_ENDED) {
                    val total = latestState.instance?.totalChapters ?: latestState.chapters.size
                    val next = latestState.currentChapterNumber + 1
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
        onSwitchToText = onSwitchToText,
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
    onSwitchToText: () -> Unit = {},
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
    val pagerState = rememberPagerState(initialPage = PAGE_PLAYER, pageCount = { 2 })
    val scope = rememberCoroutineScope()
    var showSettingsSheet by remember { mutableStateOf(false) }

    LaunchedEffect(state.userMessage) {
        val msg = state.userMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            onConsumeMessage()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            when (page) {
                PAGE_TOC -> AudioTocPage(
                    chapters = state.chapters,
                    currentChapterNumber = state.currentChapterNumber,
                    onNavigateBack = onNavigateBack,
                    onSelectChapter = { ch ->
                        onSelectChapter(ch)
                        scope.launch { pagerState.animateScrollToPage(PAGE_PLAYER) }
                    },
                )

                else -> AudioNowPlayingPage(
                    state = state,
                    onNavigateBack = onNavigateBack,
                    onOpenToc = { scope.launch { pagerState.animateScrollToPage(PAGE_TOC) } },
                    onSwitchToText = onSwitchToText,
                    onTogglePlayPause = onTogglePlayPause,
                    onSeekTo = onSeekTo,
                    onSkipBack = onSkipBack,
                    onSkipForward = onSkipForward,
                    onPrevChapter = onPrevChapter,
                    onNextChapter = onNextChapter,
                    onCycleSpeed = onCycleSpeed,
                    onOpenSettings = { showSettingsSheet = true },
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
        )
    }

    if (showSettingsSheet) {
        ModalBottomSheet(onDismissRequest = { showSettingsSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = "Audio Settings",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Skip button mode",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = state.seekMode == AudioSeekMode.TIME,
                            onClick = { onSeekModeChanged(AudioSeekMode.TIME) },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        ) {
                            Text("Time (10s)")
                        }
                        SegmentedButton(
                            selected = state.seekMode == AudioSeekMode.BLOCK,
                            onClick = { onSeekModeChanged(AudioSeekMode.BLOCK) },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        ) {
                            Text("Block")
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Playback speed", style = MaterialTheme.typography.bodyMedium)
                    Surface(
                        onClick = onCycleSpeed,
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Text(
                            text = "${"%.2f".format(Locale.US, state.playbackSpeed)}x",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioTocPage(
    chapters: List<ChapterAudioItem>,
    currentChapterNumber: Int,
    onNavigateBack: () -> Unit,
    onSelectChapter: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            navigationIcon = {
                IconButton(onClick = onNavigateBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            },
            title = { Text("Chapters", fontWeight = FontWeight.SemiBold) },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (chapters.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No audio chapters available yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(
                    items = chapters,
                    key = { it.chapterNumber },
                ) { ch ->
                    val isCurrent = ch.chapterNumber == currentChapterNumber
                    ListItem(
                        headlineContent = {
                            Text(
                                text = "Chapter ${ch.chapterNumber}",
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        supportingContent = {
                            Text(if (ch.isDownloadedLocally) "Downloaded" else "On server")
                        },
                        trailingContent = {
                            if (ch.isDownloadedLocally) {
                                Icon(
                                    imageVector = Icons.Outlined.CheckCircle,
                                    contentDescription = "Downloaded",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.CloudDownload,
                                    contentDescription = "On server",
                                    tint = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                        colors = if (isCurrent) {
                            ListItemDefaults.colors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                            )
                        } else {
                            ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background)
                        },
                        modifier = Modifier.clickable { onSelectChapter(ch.chapterNumber) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioNowPlayingPage(
    state: AudioPlayerUiState,
    onNavigateBack: () -> Unit,
    onOpenToc: () -> Unit,
    onSwitchToText: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onCycleSpeed: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val title = state.instance?.novelTitle ?: "Audiobook"
    val author = state.instance?.novelAuthor
    val cleanCoverPath = state.instance?.localCoverPath?.takeIf { it.isNotBlank() }
    var coverFailed by remember(cleanCoverPath) { mutableStateOf(false) }
    val accentCardColor = remember(title) {
        when (abs(title.hashCode()) % 3) {
            0 -> Color(0xFF1A3323)
            1 -> Color(0xFF172C3D)
            else -> Color(0xFF3A161A)
        }
    }
    val durationMs = state.durationMs.coerceAtLeast(1L)
    val sliderFraction = (state.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    var isTextExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        item(key = "hero_player") {
            Box(modifier = Modifier.fillMaxWidth()) {
                if (cleanCoverPath != null && !coverFailed) {
                    AsyncImage(
                        model = File(cleanCoverPath),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        onError = { coverFailed = true },
                        modifier = Modifier
                            .matchParentSize()
                            .alpha(0.45f)
                            .then(
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    Modifier.blur(4.dp)
                                } else {
                                    Modifier
                                },
                            ),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(accentCardColor.copy(alpha = 0.55f)),
                    )
                }

                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color.Black.copy(alpha = 0.25f),
                                0.65f to Color.Black.copy(alpha = 0.78f),
                                1.0f to MaterialTheme.colorScheme.background,
                            ),
                        ),
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding(),
                ) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                        navigationIcon = {
                            IconButton(onClick = onNavigateBack) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        },
                        title = {},
                        actions = {
                            IconButton(onClick = onOpenToc) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.FormatListBulleted,
                                    contentDescription = "Table of contents",
                                )
                            }
                            IconButton(onClick = onSwitchToText) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                                    contentDescription = "Switch to text reader",
                                )
                            }
                        },
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        CoverThumbnail(
                            title = title,
                            localCoverPath = state.instance?.localCoverPath,
                            modifier = Modifier
                                .width(180.dp)
                                .height(266.dp),
                        )

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append("Chapter ${state.currentChapterNumber}")
                                    if (!author.isNullOrBlank()) {
                                        append(" · ")
                                        append(author)
                                    }
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (state.isLoadingAudio) {
                            CircularProgressIndicator(modifier = Modifier.size(32.dp))
                        }

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Slider(
                                value = sliderFraction,
                                onValueChange = { frac -> onSeekTo((frac * durationMs).toLong()) },
                                enabled = state.currentFilePath != null && state.durationMs > 0L,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = formatTimeMs(state.positionMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = formatTimeMs(state.durationMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onPrevChapter) {
                                Icon(Icons.Default.SkipPrevious, contentDescription = "Previous chapter")
                            }
                            IconButton(onClick = onSkipBack) {
                                val isBlock = state.seekMode == AudioSeekMode.BLOCK
                                Icon(
                                    imageVector = if (isBlock) Icons.Default.FastRewind else Icons.Default.Replay10,
                                    contentDescription = if (isBlock) "Previous block" else "Skip back 10 seconds",
                                )
                            }
                            FilledIconButton(
                                onClick = onTogglePlayPause,
                                enabled = state.currentFilePath != null,
                                shape = CircleShape,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.onSurface,
                                    contentColor = MaterialTheme.colorScheme.surface,
                                ),
                                modifier = Modifier.size(60.dp),
                            ) {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (state.isPlaying) "Pause" else "Play",
                                    modifier = Modifier.size(32.dp),
                                )
                            }
                            IconButton(onClick = onSkipForward) {
                                val isBlock = state.seekMode == AudioSeekMode.BLOCK
                                Icon(
                                    imageVector = if (isBlock) Icons.Default.FastForward else Icons.Default.Forward10,
                                    contentDescription = if (isBlock) "Next block" else "Skip forward 10 seconds",
                                )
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
                            Surface(
                                onClick = onCycleSpeed,
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.minimumInteractiveComponentSize(),
                            ) {
                                Text(
                                    text = "${"%.2f".format(Locale.US, state.playbackSpeed)}x",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                )
                            }

                            IconButton(onClick = onOpenSettings) {
                                Icon(
                                    imageVector = Icons.Outlined.Tune,
                                    contentDescription = "Audio settings",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (state.textSpans.isNotEmpty()) {
            val visibleSpans = if (isTextExpanded) {
                state.textSpans.withIndex().toList()
            } else {
                val center = state.activeBlockIndex.coerceAtLeast(0)
                val start = (center - 1).coerceAtLeast(0)
                val end = (start + 5).coerceAtMost(state.textSpans.size)
                state.textSpans.withIndex().toList().subList(start, end)
            }

            item(key = "chapter_text_header") {
                Surface(
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    color = accentCardColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                        .then(
                            if (!isTextExpanded) {
                                Modifier.clickable { isTextExpanded = true }
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Chapter Text",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        IconButton(
                            onClick = { isTextExpanded = !isTextExpanded },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = if (isTextExpanded) {
                                    Icons.Default.CloseFullscreen
                                } else {
                                    Icons.Default.OpenInFull
                                },
                                contentDescription = if (isTextExpanded) "Shrink chapter text" else "Expand chapter text",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            items(
                items = visibleSpans,
                key = { (idx, _) -> "lyric_$idx" },
            ) { (idx, span) ->
                val isActive = idx == state.activeBlockIndex
                val isLast = idx == visibleSpans.last().index
                Surface(
                    shape = if (isLast) {
                        RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)
                    } else {
                        RoundedCornerShape(0.dp)
                    },
                    color = accentCardColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = if (isLast) 12.dp else 0.dp)
                        .then(
                            if (isTextExpanded) {
                                Modifier.clickable { onSeekTo(span.startMs) }
                            } else {
                                Modifier.clickable { isTextExpanded = true }
                            },
                        ),
                ) {
                    Text(
                        text = span.text,
                        style = if (isActive) {
                            MaterialTheme.typography.titleMedium
                        } else {
                            MaterialTheme.typography.bodyLarge
                        },
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                        color = if (isActive) {
                            Color.White
                        } else {
                            Color.White.copy(alpha = 0.55f)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = 18.dp,
                                end = 18.dp,
                                top = 6.dp,
                                bottom = if (isLast) 18.dp else 6.dp,
                            ),
                    )
                }
            }
        }
    }
}

private fun formatTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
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
                    pipelineName = "Alice Audiobook",
                    cursorId = null,
                    status = InstanceStatus.COMPLETED,
                    seekChapter = 1,
                    edgeCompletedChapters = 12,
                    edgeInFlightChapters = 0,
                    cachedTextChapters = 12,
                    cachedAudioChapters = 12,
                    lastReadChapter = 1,
                    lastAudioChapter = 1,
                    lastMode = ReadingMode.AUDIO,
                    lastOpenedAt = 100L,
                    updatedAt = 200L,
                ),
                currentChapterNumber = 1,
                positionMs = 58_000L,
                durationMs = 203_000L,
                textSpans = listOf(
                    TextBlockSpan(0, "Alice was beginning to get very tired of sitting by her sister on the bank.", 0L, 45_000L),
                    TextBlockSpan(1, "Once or twice she had peeped into the book her sister was reading.", 45_000L, 90_000L),
                    TextBlockSpan(2, "What is the use of a book, thought Alice, without pictures or conversations?", 90_000L, 140_000L),
                ),
                activeBlockIndex = 1,
            ),
            onNavigateBack = {},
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
