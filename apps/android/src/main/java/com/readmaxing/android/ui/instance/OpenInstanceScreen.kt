package com.readmaxing.android.ui.instance

import com.readmaxing.core.runCatchingCancellable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.home.NovelOverviewHeader
import com.readmaxing.android.ui.theme.PitchBlack
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.core.ChapterListItem
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.ReadingMode
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

@Composable
fun NovelOverviewRoute(
    novelId: String,
    library: ReadMaxingLibrary,
    onNavigateBack: () -> Unit,
    onOpenCreateInstance: (novelId: String) -> Unit,
    onOpenTextReader: (instanceKey: String) -> Unit,
) {
    val novels by library.observeNovels().collectAsStateWithLifecycle(initialValue = emptyList())
    val instances by library.observeInstances().collectAsStateWithLifecycle(initialValue = emptyList())
    val novel = remember(novels, novelId) { novels.firstOrNull { it.id == novelId } }
    val matchingInstance = remember(instances, novelId) {
        instances.firstOrNull { it.novelId == novelId && it.isRaw }
            ?: instances.firstOrNull { it.novelId == novelId }
    }
    val chaptersFlow = remember(matchingInstance?.instanceKey) {
        val key = matchingInstance?.instanceKey
        if (key != null) library.observeChapterList(key) else flowOf(emptyList())
    }
    val chapters by chaptersFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var isWorking by remember { mutableStateOf(false) }

    val displayChapters = remember(chapters, novel?.chapterCount) {
        if (chapters.isNotEmpty()) {
            chapters
        } else {
            val count = novel?.chapterCount ?: 0
            (1..count).map { num ->
                ChapterListItem(
                    chapterNumber = num,
                    title = null,
                    isCached = false,
                    isProcessed = false,
                )
            }
        }
    }

    fun openRawAtChapter(chapterNumber: Int?) {
        if (isWorking || novel == null) return
        isWorking = true
        scope.launch {
            runCatchingCancellable {
                val rawKey = library.createInstance(
                    novelId = novel.id,
                    pipelineId = null,
                    startImmediately = false,
                )
                if (chapterNumber != null) {
                    library.saveReadingProgress(
                        instanceKey = rawKey,
                        chapterNumber = chapterNumber,
                        scrollOffset = 0,
                        mode = ReadingMode.TEXT,
                    )
                }
                library.setActiveInstance(rawKey)
                rawKey
            }.onSuccess { rawKey ->
                isWorking = false
                onOpenTextReader(rawKey)
            }.onFailure { err ->
                isWorking = false
                snackbarHostState.showSnackbar(err.message ?: "Failed to open novel")
            }
        }
    }

    Scaffold(
        containerColor = PitchBlack,
        topBar = {
            if (novel == null) {
                @OptIn(ExperimentalMaterial3Api::class)
                TopAppBar(
                    title = { Text("Novel") },
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        if (novel == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Novel not found",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding()),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item(key = "header") {
                NovelOverviewHeader(
                    title = novel.title,
                    author = novel.author,
                    subtitle = "${novel.chapterCount} chapters",
                    localCoverPath = novel.localCoverPath,
                    onNavigateBack = onNavigateBack,
                )
            }

            item(key = "actions") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        enabled = !isWorking,
                        shape = RoundedCornerShape(999.dp),
                        onClick = { openRawAtChapter(null) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Read")
                    }
                    OutlinedButton(
                        enabled = !isWorking,
                        shape = RoundedCornerShape(999.dp),
                        onClick = { onOpenCreateInstance(novel.id) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Create Instance")
                    }
                }
            }

            item(key = "chapters_header") {
                HorizontalDivider(color = SubtleDivider)
                Text(
                    text = "${displayChapters.size} chapters",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }

            items(
                items = displayChapters,
                key = { it.chapterNumber },
            ) { ch ->
                ChapterOverviewRow(
                    chapter = ch,
                    isCurrent = false,
                    onClick = { openRawAtChapter(ch.chapterNumber) },
                )
                HorizontalDivider(color = SubtleDivider)
            }
        }
    }
}

@Composable
fun OpenInstanceRoute(
    instanceKey: String,
    library: ReadMaxingLibrary,
    onNavigateBackToHome: () -> Unit,
    onOpenTextReader: (String) -> Unit,
    onOpenAudioPlayer: (String) -> Unit,
    onOpenChat: (novelId: String) -> Unit = {},
) {
    val instanceFlow = remember(instanceKey) { library.observeInstance(instanceKey) }
    val instance by instanceFlow.collectAsStateWithLifecycle(initialValue = null)
    val chaptersFlow = remember(instanceKey) { library.observeChapterList(instanceKey) }
    val chapters by chaptersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var isWorking by remember { mutableStateOf(false) }

    LaunchedEffect(instanceKey) {
        runCatchingCancellable { library.syncChapterList(instanceKey) }
    }

    OpenInstanceScreen(
        instance = instance,
        chapters = chapters,
        isWorking = isWorking,
        snackbarHostState = snackbarHostState,
        onNavigateBack = {
            scope.launch {
                runCatchingCancellable { library.setActiveInstance(null) }
                onNavigateBackToHome()
            }
        },
        onOpenTextReader = { onOpenTextReader(instanceKey) },
        onOpenChapterInReader = { chapterNumber ->
            scope.launch {
                runCatchingCancellable {
                    library.saveReadingProgress(
                        instanceKey = instanceKey,
                        chapterNumber = chapterNumber,
                        scrollOffset = 0,
                        mode = ReadingMode.TEXT,
                    )
                }
                onOpenTextReader(instanceKey)
            }
        },
        onOpenAudioPlayer = {
            if (instance?.isRaw == true) {
                scope.launch {
                    snackbarHostState.showSnackbar("Raw text instances do not have TTS audio")
                }
            } else {
                onOpenAudioPlayer(instanceKey)
            }
        },
        onOpenChat = {
            instance?.novelId?.let(onOpenChat)
        },
        onSyncChapters = {
            if (!isWorking) {
                isWorking = true
                scope.launch {
                    runCatchingCancellable {
                        library.syncFromEdge()
                        library.syncChapterList(instanceKey)
                    }.onSuccess {
                        snackbarHostState.showSnackbar("Synced chapters & status")
                    }.onFailure { err ->
                        snackbarHostState.showSnackbar(err.message ?: "Sync failed")
                    }
                    isWorking = false
                }
            }
        },
        onStartOrResumeCursor = {
            if (!isWorking) {
                isWorking = true
                scope.launch {
                    runCatchingCancellable { library.startOrResumeCursor(instanceKey) }
                        .onSuccess { snackbarHostState.showSnackbar("Processing started") }
                        .onFailure { err -> snackbarHostState.showSnackbar(err.message ?: "Failed") }
                    isWorking = false
                }
            }
        },
        onStopCursor = {
            if (!isWorking) {
                isWorking = true
                scope.launch {
                    runCatchingCancellable { library.stopCursor(instanceKey) }
                        .onSuccess { snackbarHostState.showSnackbar("Processing stopped") }
                        .onFailure { err -> snackbarHostState.showSnackbar(err.message ?: "Failed") }
                    isWorking = false
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenInstanceScreen(
    instance: InstanceSummary?,
    chapters: List<ChapterListItem> = emptyList(),
    isWorking: Boolean,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onOpenTextReader: () -> Unit,
    onOpenChapterInReader: (Int) -> Unit = { onOpenTextReader() },
    onOpenAudioPlayer: () -> Unit,
    onOpenChat: () -> Unit = {},
    onSyncChapters: () -> Unit,
    onStartOrResumeCursor: () -> Unit,
    onStopCursor: () -> Unit,
) {
    val displayChapters = remember(chapters, instance?.totalChapters) {
        if (chapters.isNotEmpty()) {
            chapters
        } else {
            val count = instance?.totalChapters ?: 0
            (1..count).map { num ->
                ChapterListItem(
                    chapterNumber = num,
                    title = null,
                    isCached = false,
                    isProcessed = false,
                )
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (instance == null) {
                TopAppBar(
                    title = { Text("Instance") },
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to library",
                            )
                        }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        if (instance == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Loading instance...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding()),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item(key = "header") {
                NovelOverviewHeader(
                    title = instance.novelTitle,
                    author = instance.novelAuthor,
                    subtitle = "${instance.displayPipelineName} · ${instance.totalChapters} chapters",
                    localCoverPath = instance.localCoverPath,
                    onNavigateBack = onNavigateBack,
                    topBarActions = {
                        IconButton(onClick = onSyncChapters, enabled = !isWorking) {
                            Icon(Icons.Outlined.Sync, contentDescription = "Sync chapters")
                        }
                    },
                )
            }

            item(key = "controls") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        text = "${instance.cachedTextChapters} text cached · ${instance.cachedAudioChapters} audio cached",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (!instance.isRaw) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (instance.status == InstanceStatus.ACTIVE) {
                                OutlinedButton(
                                    onClick = onStopCursor,
                                    enabled = !isWorking,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PauseCircleOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Stop Cursor")
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = onStartOrResumeCursor,
                                    enabled = !isWorking,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PlayCircleOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (instance.cursorId == null) "Re-create Cursor" else "Start Cursor")
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // TODO: Support local TTS engine so raw instances can also use Listen.
                        if (!instance.isRaw) {
                            OutlinedButton(
                                onClick = onOpenAudioPlayer,
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Headphones,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Listen")
                            }
                        }
                        Button(
                            onClick = onOpenTextReader,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (instance.lastReadChapter != null) {
                                    "Continue Reading"
                                } else {
                                    "Start Reading"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            item(key = "chapters_header") {
                HorizontalDivider(color = SubtleDivider)
                Text(
                    text = "${displayChapters.size} chapters",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }

            items(
                items = displayChapters,
                key = { it.chapterNumber },
            ) { ch ->
                ChapterOverviewRow(
                    chapter = ch,
                    isCurrent = ch.chapterNumber == instance.lastReadChapter,
                    onClick = { onOpenChapterInReader(ch.chapterNumber) },
                )
                HorizontalDivider(color = SubtleDivider)
            }

            item(key = "chat_card") {
                OutlinedCard(
                    onClick = onOpenChat,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Chat,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Chat about this novel", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Ask AI about chapters, test regex rules, or build & review pipelines",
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

@Composable
private fun ChapterOverviewRow(
    chapter: ChapterListItem,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(
                text = chapter.title?.takeIf { it.isNotBlank() } ?: "Chapter ${chapter.chapterNumber}",
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Text("Chapter ${chapter.chapterNumber}")
        },
        trailingContent = {
            if (chapter.isCached) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = "Cached",
                    tint = if (chapter.isProcessed) {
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
            ListItemDefaults.colors(containerColor = PitchBlack)
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Preview(name = "Open Instance Hub", showBackground = true)
@Composable
private fun OpenInstanceScreenPreview() {
    ReadMaxingTheme(dynamicColor = false) {
        OpenInstanceScreen(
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
                lastReadChapter = 3,
                lastAudioChapter = 2,
                lastMode = ReadingMode.TEXT,
                lastOpenedAt = 100L,
                updatedAt = 200L,
            ),
            isWorking = false,
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onOpenTextReader = {},
            onOpenAudioPlayer = {},
            onSyncChapters = {},
            onStartOrResumeCursor = {},
            onStopCursor = {},
        )
    }
}
