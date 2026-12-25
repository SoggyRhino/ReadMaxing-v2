package com.readmaxing.android.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.home.CoverThumbnail
import com.readmaxing.android.ui.theme.PitchBlack
import com.readmaxing.android.ui.theme.ProcessCyan
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.core.ChapterContent
import com.readmaxing.core.ChapterListItem
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.ReadingMode
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val PAGE_COVER = 0
private const val PAGE_TOC = 1
private const val PAGE_CHAPTER = 2

@Composable
fun TextReaderRoute(
    viewModel: TextReaderViewModel,
    onNavigateBack: () -> Unit,
    onSwitchToAudio: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    TextReaderScreen(
        state = state,
        onNavigateBack = onNavigateBack,
        onSwitchToAudio = onSwitchToAudio,
        onSelectChapter = viewModel::selectChapter,
        onLoadChapter = { ch, force -> viewModel.loadChapter(ch, force) },
        onVisibleChapterChanged = viewModel::onVisibleChapterChanged,
        onToggleInfiniteScroll = viewModel::setInfiniteScroll,
        onFontSizeChanged = viewModel::setFontSizeSp,
        onLineHeightChanged = viewModel::setLineHeightMultiplier,
        onConsumeMessage = viewModel::consumeMessage,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextReaderScreen(
    state: TextReaderUiState,
    onNavigateBack: () -> Unit,
    onSwitchToAudio: () -> Unit = {},
    onSelectChapter: (Int) -> Unit,
    onLoadChapter: (chapterNumber: Int, forceRefresh: Boolean) -> Unit,
    onVisibleChapterChanged: (chapterNumber: Int, scrollOffset: Int) -> Unit,
    onToggleInfiniteScroll: (Boolean) -> Unit,
    onFontSizeChanged: (Float) -> Unit,
    onLineHeightChanged: (Float) -> Unit,
    onConsumeMessage: () -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = PAGE_CHAPTER, pageCount = { 3 })
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showChrome by remember { mutableStateOf(true) }
    var expandSettingsShelf by remember { mutableStateOf(false) }
    var scrollToTopSignal by remember { mutableIntStateOf(0) }

    val isChapterPage = pagerState.currentPage == PAGE_CHAPTER
    val totalChapters = state.instance?.totalChapters ?: state.chapters.size

    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != PAGE_CHAPTER) {
            showChrome = true
            expandSettingsShelf = false
        }
    }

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
                PAGE_COVER -> CoverPage(
                    instance = state.instance,
                    currentChapterNumber = state.currentChapterNumber,
                )

                PAGE_TOC -> TableOfContentsPage(
                    chapters = state.chapters,
                    totalChaptersFallback = state.instance?.totalChapters ?: 0,
                    currentChapterNumber = state.currentChapterNumber,
                    onSelectChapter = { ch ->
                        onSelectChapter(ch)
                        scope.launch { pagerState.animateScrollToPage(PAGE_CHAPTER) }
                    },
                )

                else -> {
                    if (state.infiniteScroll) {
                        InfiniteChapterReaderPage(
                            state = state,
                            scrollToTopSignal = scrollToTopSignal,
                            onLoadChapter = { ch -> onLoadChapter(ch, false) },
                            onRetryChapter = { ch -> onLoadChapter(ch, true) },
                            onVisibleChapterChanged = onVisibleChapterChanged,
                            onUserScrollDown = {
                                if (showChrome) {
                                    showChrome = false
                                    expandSettingsShelf = false
                                }
                            },
                            onTapReader = {
                                showChrome = !showChrome
                                if (!showChrome) expandSettingsShelf = false
                            },
                        )
                    } else {
                        SingleChapterReaderPage(
                            state = state,
                            scrollToTopSignal = scrollToTopSignal,
                            onRetryChapter = { ch -> onLoadChapter(ch, true) },
                            onUserScrollDown = {
                                if (showChrome) {
                                    showChrome = false
                                    expandSettingsShelf = false
                                }
                            },
                            onTapReader = {
                                showChrome = !showChrome
                                if (!showChrome) expandSettingsShelf = false
                            },
                        )
                    }
                }
            }
        }

        // Overlay TopAppBar (hides on scroll in chapter page, reappears on tap)
        AnimatedVisibility(
            visible = !isChapterPage || showChrome,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                ),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                title = {
                    Text(
                        text = state.instance?.novelTitle ?: "Reader",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    if (isChapterPage) {
                        IconButton(onClick = { scope.launch { pagerState.animateScrollToPage(PAGE_TOC) } }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.FormatListBulleted,
                                contentDescription = "Table of contents",
                            )
                        }
                    }
                    if (isChapterPage && state.instance?.isRaw != true) {
                        IconButton(onClick = onSwitchToAudio) {
                            Icon(
                                imageVector = Icons.Outlined.Headphones,
                                contentDescription = "Switch to audio view",
                            )
                        }
                    }
                },
            )
        }

        // Expandable Bottom Shelf on Chapter Page (shown on tap)
        AnimatedVisibility(
            visible = isChapterPage && showChrome,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                tonalElevation = 4.dp,
                shadowElevation = 12.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                ) {
                    AnimatedVisibility(visible = expandSettingsShelf) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("Infinite chapter scroll", style = MaterialTheme.typography.bodyMedium)
                                Switch(
                                    checked = state.infiniteScroll,
                                    onCheckedChange = onToggleInfiniteScroll,
                                )
                            }

                            Column {
                                Text(
                                    text = "Font size (${state.fontSizeSp.roundToInt()} sp)",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Slider(
                                    value = state.fontSizeSp,
                                    onValueChange = onFontSizeChanged,
                                    valueRange = 13f..28f,
                                )
                            }

                            Column {
                                Text(
                                    text = "Line spacing (${"%.2f".format(state.lineHeightMultiplier)}x)",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Slider(
                                    value = state.lineHeightMultiplier,
                                    onValueChange = onLineHeightChanged,
                                    valueRange = 1.2f..2.2f,
                                )
                            }
                        }
                    }

                    if (expandSettingsShelf) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ShelfActionButton(
                            label = "Prev",
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            enabled = state.currentChapterNumber > 1,
                            onClick = { onSelectChapter(state.currentChapterNumber - 1) },
                        )
                        ShelfActionButton(
                            label = "Top",
                            icon = Icons.Default.VerticalAlignTop,
                            enabled = true,
                            onClick = { scrollToTopSignal += 1 },
                        )
                        ShelfActionButton(
                            label = "Settings",
                            icon = Icons.Outlined.Tune,
                            selected = expandSettingsShelf,
                            enabled = true,
                            onClick = { expandSettingsShelf = !expandSettingsShelf },
                        )
                        ShelfActionButton(
                            label = "Next",
                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                            enabled = totalChapters == 0 || state.currentChapterNumber < totalChapters,
                            onClick = { onSelectChapter(state.currentChapterNumber + 1) },
                        )
                    }
                }
            }
        }

        val snackbarBottomOffset = if (isChapterPage && showChrome) {
            if (expandSettingsShelf) 300.dp else 88.dp
        } else {
            0.dp
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = snackbarBottomOffset),
        )
    }
}

@Composable
private fun ShelfActionButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
        )
    }
}

@Composable
private fun CoverPage(
    instance: InstanceSummary?,
    currentChapterNumber: Int,
) {
    if (instance == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    var expandPipeline by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = 72.dp, start = 24.dp, end = 24.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CoverThumbnail(
            title = instance.novelTitle,
            localCoverPath = instance.localCoverPath,
            modifier = Modifier
                .width(224.dp)
                .height(332.dp),
        )
        Text(
            text = instance.novelTitle,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        instance.novelAuthor?.takeIf { it.isNotBlank() }?.let { author ->
            Text(
                text = author,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Text(
            text = "Chapter $currentChapterNumber of ${instance.totalChapters} · ${instance.cachedTextChapters} cached locally",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        if (!instance.isRaw) {
            Spacer(modifier = Modifier.height(4.dp))
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandPipeline = !expandPipeline }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = instance.displayPipelineName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            LinearProgressIndicator(
                                progress = { instance.processingProgressFraction.coerceIn(0f, 1f) },
                                color = ProcessCyan,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                strokeCap = StrokeCap.Round,
                                drawStopIndicator = {},
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Icon(
                            imageVector = if (expandPipeline) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (expandPipeline) "Collapse pipeline" else "Expand pipeline",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    AnimatedVisibility(visible = expandPipeline) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val statusLabel = instance.status.name
                                .lowercase()
                                .replace('_', ' ')
                                .replaceFirstChar { it.uppercase() }
                            Text(
                                text = "Status: $statusLabel",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Processed: ${instance.edgeCompletedChapters} / ${instance.totalChapters} chapters",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (instance.edgeInFlightChapters > 0) {
                                Text(
                                    text = "Chapters processing: ${instance.edgeInFlightChapters}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (instance.cachedAudioChapters > 0) {
                                Text(
                                    text = "Audio cached: ${instance.cachedAudioChapters} chapters",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
private fun TableOfContentsPage(
    chapters: List<ChapterListItem>,
    totalChaptersFallback: Int,
    currentChapterNumber: Int,
    onSelectChapter: (Int) -> Unit,
) {
    val displayChapters = remember(chapters, totalChaptersFallback) {
        if (chapters.isNotEmpty()) {
            chapters
        } else if (totalChaptersFallback > 0) {
            (1..totalChaptersFallback).map { num ->
                ChapterListItem(
                    chapterNumber = num,
                    title = null,
                    isCached = false,
                    isProcessed = false,
                )
            }
        } else {
            emptyList()
        }
    }
    val listState = rememberLazyListState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = 64.dp),
    ) {
        Text(
            text = "${displayChapters.size} chapters",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (displayChapters.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No chapters synced yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(end = 10.dp, bottom = 24.dp),
                ) {
                    items(
                        items = displayChapters,
                        key = { it.chapterNumber },
                    ) { ch ->
                        val isCurrent = ch.chapterNumber == currentChapterNumber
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
                                Text("Chapter ${ch.chapterNumber}")
                            },
                            trailingContent = {
                                if (ch.isCached) {
                                    Icon(
                                        imageVector = Icons.Outlined.CheckCircle,
                                        contentDescription = "Cached",
                                        tint = if (ch.isProcessed) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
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

                VerticalListIndicator(
                    listState = listState,
                    totalItems = displayChapters.size,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .padding(vertical = 8.dp, horizontal = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun VerticalListIndicator(
    listState: LazyListState,
    totalItems: Int,
    modifier: Modifier = Modifier,
) {
    if (totalItems <= 1) return

    val scrollFraction by remember(listState, totalItems) {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val visibleCount = layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
            val maxFirst = (totalItems - visibleCount).coerceAtLeast(1)
            (listState.firstVisibleItemIndex.toFloat() / maxFirst.toFloat()).coerceIn(0f, 1f)
        }
    }

    BoxWithConstraints(modifier = modifier.width(4.dp)) {
        val trackHeightPx = constraints.maxHeight.toFloat()
        val thumbHeightDp = 44.dp
        val thumbHeightPx = with(androidx.compose.ui.platform.LocalDensity.current) { thumbHeightDp.toPx() }
        val maxOffset = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(999.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f)),
        )
        Box(
            modifier = Modifier
                .offset { IntOffset(0, (scrollFraction * maxOffset).roundToInt()) }
                .fillMaxWidth()
                .height(thumbHeightDp)
                .clip(RoundedCornerShape(999.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)),
        )
    }
}

@Composable
private fun SingleChapterReaderPage(
    state: TextReaderUiState,
    scrollToTopSignal: Int,
    onRetryChapter: (Int) -> Unit,
    onUserScrollDown: () -> Unit,
    onTapReader: () -> Unit,
) {
    val chapterNum = state.currentChapterNumber
    val content = state.loadedChapters[chapterNum]
    val isLoading = chapterNum in state.loadingChapters
    val error = state.chapterErrors[chapterNum]
    val listState = rememberLazyListState()

    LaunchedEffect(chapterNum) {
        listState.scrollToItem(0)
    }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) {
            listState.animateScrollToItem(0)
        }
    }

    LaunchedEffect(listState) {
        var prevIndex = 0
        var prevOffset = 0
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (index, offset) ->
                val scrolledDown = index > prevIndex || (index == prevIndex && offset > prevOffset + 24)
                if (scrolledDown && (index > 0 || offset > 40)) {
                    onUserScrollDown()
                }
                prevIndex = index
                prevOffset = offset
            }
    }

    val topInset = WindowInsets.statusBars.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding()
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTapReader,
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .widthIn(max = 680.dp)
            .fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = topInset + 64.dp,
            bottom = bottomInset + 80.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        when {
            isLoading && content == null -> {
                item(key = "loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }

            error != null && content == null -> {
                item(key = "error") {
                    ChapterErrorBlock(
                        chapterNumber = chapterNum,
                        errorMessage = error,
                        onRetry = { onRetryChapter(chapterNum) },
                    )
                }
            }

            content != null -> {
                item(key = "header_$chapterNum") {
                    ChapterHeader(content = content, isRaw = state.instance?.isRaw == true)
                }
                items(
                    items = content.paragraphs.withIndex().toList(),
                    key = { (idx, _) -> "p_${chapterNum}_$idx" },
                ) { (_, paragraph) ->
                    Text(
                        text = paragraph,
                        fontSize = state.fontSizeSp.sp,
                        lineHeight = (state.fontSizeSp * state.lineHeightMultiplier).sp,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
    }
    }
}

private val CHAPTER_KEY_REGEX = Regex("^ch_(\\d+)_")

@Composable
private fun InfiniteChapterReaderPage(
    state: TextReaderUiState,
    scrollToTopSignal: Int,
    onLoadChapter: (Int) -> Unit,
    onRetryChapter: (Int) -> Unit,
    onVisibleChapterChanged: (Int, Int) -> Unit,
    onUserScrollDown: () -> Unit,
    onTapReader: () -> Unit,
) {
    val startChapter = remember(state.instance?.instanceKey) { state.currentChapterNumber }
    val totalChapters = maxOf(
        state.instance?.totalChapters ?: 0,
        state.chapters.size,
        state.currentChapterNumber,
        startChapter,
    )
    val chapterNumbers = remember(startChapter, totalChapters) {
        if (totalChapters <= 0) listOf(startChapter) else (startChapter..totalChapters).toList()
    }
    val listState = rememberLazyListState()

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) {
            listState.animateScrollToItem(0)
        }
    }

    LaunchedEffect(listState) {
        var prevIndex = 0
        var prevOffset = 0
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (index, offset) ->
                val scrolledDown = index > prevIndex || (index == prevIndex && offset > prevOffset + 24)
                if (scrolledDown && (index > 0 || offset > 40)) {
                    onUserScrollDown()
                }
                prevIndex = index
                prevOffset = offset
            }
    }

    val firstVisibleKey by remember {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key?.toString() }
    }
    LaunchedEffect(firstVisibleKey) {
        val key = firstVisibleKey ?: return@LaunchedEffect
        val chMatch = CHAPTER_KEY_REGEX.find(key)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (chMatch != null) {
            onVisibleChapterChanged(chMatch, listState.firstVisibleItemScrollOffset)
            if (chMatch + 1 <= totalChapters && chMatch + 1 !in state.loadedChapters) {
                onLoadChapter(chMatch + 1)
            }
        }
    }

    val topInset = WindowInsets.statusBars.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding()
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTapReader,
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .widthIn(max = 680.dp)
            .fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = topInset + 64.dp,
            bottom = bottomInset + 80.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        chapterNumbers.forEach { chNum ->
            val content = state.loadedChapters[chNum]
            val isLoading = chNum in state.loadingChapters
            val error = state.chapterErrors[chNum]

            if (content != null) {
                item(key = "ch_${chNum}_header") {
                    if (chNum > startChapter) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
                    }
                    ChapterHeader(content = content, isRaw = state.instance?.isRaw == true)
                }
                items(
                    items = content.paragraphs.withIndex().toList(),
                    key = { (idx, _) -> "ch_${chNum}_p_$idx" },
                ) { (_, paragraph) ->
                    Text(
                        text = paragraph,
                        fontSize = state.fontSizeSp.sp,
                        lineHeight = (state.fontSizeSp * state.lineHeightMultiplier).sp,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else if (isLoading) {
                item(key = "ch_${chNum}_loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    }
                }
            } else if (error != null) {
                item(key = "ch_${chNum}_error") {
                    ChapterErrorBlock(
                        chapterNumber = chNum,
                        errorMessage = error,
                        onRetry = { onRetryChapter(chNum) },
                    )
                }
            } else {
                item(key = "ch_${chNum}_trigger") {
                    LaunchedEffect(chNum) { onLoadChapter(chNum) }
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }
    }
}

@Composable
private fun ChapterHeader(
    content: ChapterContent,
    isRaw: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val displayTitle = content.title?.takeIf { it.isNotBlank() } ?: "Chapter ${content.chapterNumber}"
        Text(
            text = displayTitle,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        if (!isRaw && !content.isProcessed) {
            Text(
                text = "Showing original text (processed version not ready yet)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ChapterErrorBlock(
    chapterNumber: Int,
    errorMessage: String,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Could not load Chapter $chapterNumber",
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        OutlinedButton(onClick = onRetry) {
            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Retry")
        }
    }
}

@Preview(name = "Text Reader Chapter", showBackground = true)
@Composable
private fun TextReaderScreenPreview() {
    ReadMaxingTheme(dynamicColor = false) {
        TextReaderScreen(
            state = TextReaderUiState(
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
                    cachedAudioChapters = 0,
                    lastReadChapter = 1,
                    lastAudioChapter = null,
                    lastMode = ReadingMode.TEXT,
                    lastOpenedAt = 100L,
                    updatedAt = 200L,
                ),
                currentChapterNumber = 1,
                loadedChapters = mapOf(
                    1 to ChapterContent(
                        chapterNumber = 1,
                        title = "Down the Rabbit-Hole",
                        content = "",
                        isProcessed = true,
                        paragraphs = listOf(
                            "Alice was beginning to get very tired of sitting by her sister on the bank, and of having nothing to do: once or twice she had peeped into the book her sister was reading, but it had no pictures or conversations in it.",
                            "So she was considering in her own mind (as well as she could, for the hot day made her feel very sleepy and stupid), whether the pleasure of making a daisy-chain would be worth the trouble of getting up and picking the daisies.",
                        ),
                    ),
                ),
            ),
            onNavigateBack = {},
            onSelectChapter = {},
            onLoadChapter = { _, _ -> },
            onVisibleChapterChanged = { _, _ -> },
            onToggleInfiniteScroll = {},
            onFontSizeChanged = {},
            onLineHeightChanged = {},
            onConsumeMessage = {},
        )
    }
}
