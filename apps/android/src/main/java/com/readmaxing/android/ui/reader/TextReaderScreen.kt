package com.readmaxing.android.ui.reader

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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.home.CoverThumbnail
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.core.ChapterContent
import com.readmaxing.core.ChapterListItem
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.ReadingMode
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val PAGE_COVER = 0
private const val PAGE_TOC = 1
private const val PAGE_CHAPTER = 2

@Composable
fun TextReaderRoute(
    viewModel: TextReaderViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    TextReaderScreen(
        state = state,
        onNavigateBack = onNavigateBack,
        onSelectChapter = viewModel::selectChapter,
        onLoadChapter = { ch, force -> viewModel.loadChapter(ch, force) },
        onVisibleChapterChanged = viewModel::onVisibleChapterChanged,
        onSyncToc = { viewModel.syncToc(showError = true) },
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
    onSelectChapter: (Int) -> Unit,
    onLoadChapter: (chapterNumber: Int, forceRefresh: Boolean) -> Unit,
    onVisibleChapterChanged: (chapterNumber: Int, scrollOffset: Int) -> Unit,
    onSyncToc: () -> Unit,
    onToggleInfiniteScroll: (Boolean) -> Unit,
    onFontSizeChanged: (Float) -> Unit,
    onLineHeightChanged: (Float) -> Unit,
    onConsumeMessage: () -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = PAGE_CHAPTER, pageCount = { 3 })
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var showSettingsSheet by remember { mutableStateOf(false) }

    LaunchedEffect(state.userMessage) {
        val msg = state.userMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            onConsumeMessage()
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            text = state.instance?.novelTitle ?: "Reader",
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
                        IconButton(onClick = { showSettingsSheet = true }) {
                            Icon(Icons.Outlined.Tune, contentDescription = "Reader settings")
                        }
                    },
                )
                PrimaryTabRow(selectedTabIndex = pagerState.currentPage) {
                    Tab(
                        selected = pagerState.currentPage == PAGE_COVER,
                        onClick = { scope.launch { pagerState.animateScrollToPage(PAGE_COVER) } },
                        text = { Text("Cover") },
                    )
                    Tab(
                        selected = pagerState.currentPage == PAGE_TOC,
                        onClick = { scope.launch { pagerState.animateScrollToPage(PAGE_TOC) } },
                        text = { Text("Contents") },
                    )
                    Tab(
                        selected = pagerState.currentPage == PAGE_CHAPTER,
                        onClick = { scope.launch { pagerState.animateScrollToPage(PAGE_CHAPTER) } },
                        text = { Text("Ch. ${state.currentChapterNumber}") },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) { page ->
            when (page) {
                PAGE_COVER -> CoverPage(
                    instance = state.instance,
                    currentChapterNumber = state.currentChapterNumber,
                    onContinueReading = {
                        scope.launch { pagerState.animateScrollToPage(PAGE_CHAPTER) }
                    },
                    onOpenToc = {
                        scope.launch { pagerState.animateScrollToPage(PAGE_TOC) }
                    },
                )

                PAGE_TOC -> TableOfContentsPage(
                    chapters = state.chapters,
                    totalChaptersFallback = state.instance?.totalChapters ?: 0,
                    currentChapterNumber = state.currentChapterNumber,
                    isSyncing = state.isSyncingToc,
                    onSyncToc = onSyncToc,
                    onSelectChapter = { ch ->
                        onSelectChapter(ch)
                        scope.launch { pagerState.animateScrollToPage(PAGE_CHAPTER) }
                    },
                )

                PAGE_CHAPTER -> {
                    if (state.infiniteScroll) {
                        InfiniteChapterReaderPage(
                            state = state,
                            onLoadChapter = { ch -> onLoadChapter(ch, false) },
                            onRetryChapter = { ch -> onLoadChapter(ch, true) },
                            onVisibleChapterChanged = onVisibleChapterChanged,
                        )
                    } else {
                        SingleChapterReaderPage(
                            state = state,
                            onSelectChapter = onSelectChapter,
                            onRetryChapter = { ch -> onLoadChapter(ch, true) },
                        )
                    }
                }
            }
        }
    }

    if (showSettingsSheet) {
        ModalBottomSheet(onDismissRequest = { showSettingsSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("Reader Settings", style = MaterialTheme.typography.titleMedium)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Infinite vertical scroll", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Continuously load subsequent chapters as you scroll",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.infiniteScroll,
                        onCheckedChange = onToggleInfiniteScroll,
                    )
                }

                Column {
                    Text(
                        text = "Font size: ${state.fontSizeSp.roundToInt()} sp",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Slider(
                        value = state.fontSizeSp,
                        onValueChange = onFontSizeChanged,
                        valueRange = 13f..26f,
                    )
                }

                Column {
                    Text(
                        text = "Line spacing: ${"%.1f".format(state.lineHeightMultiplier)}x",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Slider(
                        value = state.lineHeightMultiplier,
                        onValueChange = onLineHeightChanged,
                        valueRange = 1.3f..2.2f,
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun CoverPage(
    instance: InstanceSummary?,
    currentChapterNumber: Int,
    onContinueReading: () -> Unit,
    onOpenToc: () -> Unit,
) {
    if (instance == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        CoverThumbnail(
            title = instance.novelTitle,
            localCoverPath = instance.localCoverPath,
            modifier = Modifier
                .width(180.dp)
                .height(270.dp),
        )
        Text(
            text = instance.novelTitle,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        instance.novelAuthor?.takeIf { it.isNotBlank() }?.let { author ->
            Text(
                text = author,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Text(
            text = instance.displayPipelineName,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = "Chapter $currentChapterNumber of ${instance.totalChapters} · ${instance.cachedTextChapters} cached locally",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Button(
            onClick = onContinueReading,
            modifier = Modifier.fillMaxWidth(0.75f),
        ) {
            Text(if (instance.lastReadChapter != null) "Continue Reading (Ch. $currentChapterNumber)" else "Start Reading")
        }
        OutlinedButton(
            onClick = onOpenToc,
            modifier = Modifier.fillMaxWidth(0.75f),
        ) {
            Text("Table of Contents")
        }
    }
}

@Composable
private fun TableOfContentsPage(
    chapters: List<ChapterListItem>,
    totalChaptersFallback: Int,
    currentChapterNumber: Int,
    isSyncing: Boolean,
    onSyncToc: () -> Unit,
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

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${displayChapters.size} chapters",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onSyncToc, enabled = !isSyncing) {
                Icon(
                    imageVector = Icons.Outlined.Sync,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isSyncing) "Syncing..." else "Refresh TOC")
            }
        }
        HorizontalDivider()

        if (displayChapters.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No chapters synced yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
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
                            ListItemDefaults.colors()
                        },
                        modifier = Modifier.clickable { onSelectChapter(ch.chapterNumber) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun SingleChapterReaderPage(
    state: TextReaderUiState,
    onSelectChapter: (Int) -> Unit,
    onRetryChapter: (Int) -> Unit,
) {
    val chapterNum = state.currentChapterNumber
    val totalChapters = state.instance?.totalChapters ?: state.chapters.size
    val content = state.loadedChapters[chapterNum]
    val isLoading = chapterNum in state.loadingChapters
    val error = state.chapterErrors[chapterNum]
    val listState = rememberLazyListState()

    LaunchedEffect(chapterNum) {
        listState.scrollToItem(0)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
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

        item(key = "nav_footer") {
            HorizontalDivider(modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                OutlinedButton(
                    onClick = { onSelectChapter(chapterNum - 1) },
                    enabled = chapterNum > 1,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Previous")
                }

                Button(
                    onClick = { onSelectChapter(chapterNum + 1) },
                    enabled = totalChapters == 0 || chapterNum < totalChapters,
                ) {
                    Text("Next")
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun InfiniteChapterReaderPage(
    state: TextReaderUiState,
    onLoadChapter: (Int) -> Unit,
    onRetryChapter: (Int) -> Unit,
    onVisibleChapterChanged: (Int, Int) -> Unit,
) {
    val totalChapters = maxOf(state.instance?.totalChapters ?: 0, state.chapters.size, state.currentChapterNumber)
    val startChapter = state.currentChapterNumber
    val loadedRange = remember(state.loadedChapters, startChapter, totalChapters) {
        val maxLoaded = state.loadedChapters.keys.maxOrNull() ?: startChapter
        val end = minOf(maxOf(startChapter, maxLoaded) + 1, totalChapters)
        (startChapter..end).toList()
    }
    val listState = rememberLazyListState()

    val lastVisibleChapter by remember(listState, loadedRange) {
        derivedStateOf {
            val lastKey = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.key as? String
            lastKey?.substringAfter('_')?.substringBefore('_')?.toIntOrNull()
        }
    }

    val firstVisibleChapter by remember(listState) {
        derivedStateOf {
            val firstKey = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String
            firstKey?.substringAfter('_')?.substringBefore('_')?.toIntOrNull()
        }
    }

    LaunchedEffect(lastVisibleChapter, totalChapters) {
        val visible = lastVisibleChapter ?: return@LaunchedEffect
        val next = visible + 1
        if (next <= totalChapters) {
            onLoadChapter(next)
        }
    }

    LaunchedEffect(firstVisibleChapter) {
        val visible = firstVisibleChapter ?: return@LaunchedEffect
        onVisibleChapterChanged(visible, listState.firstVisibleItemScrollOffset)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        for (chNum in loadedRange) {
            val content = state.loadedChapters[chNum]
            val isLoading = chNum in state.loadingChapters
            val error = state.chapterErrors[chNum]

            if (content != null) {
                item(key = "ch_${chNum}_header") {
                    if (chNum > startChapter) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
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

@Composable
private fun ChapterHeader(
    content: ChapterContent,
    isRaw: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "Chapter ${content.chapterNumber}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        content.title?.takeIf { it.isNotBlank() }?.let { title ->
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
            )
        }
        if (!isRaw && !content.isProcessed) {
            Text(
                text = "Showing raw fallback (pipeline processing not yet cached on Edge)",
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
            onSyncToc = {},
            onToggleInfiniteScroll = {},
            onFontSizeChanged = {},
            onLineHeightChanged = {},
            onConsumeMessage = {},
        )
    }
}
