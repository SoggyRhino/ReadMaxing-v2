package com.readmaxing.android.ui.instance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.home.CoverThumbnail
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.ReadingMode
import kotlinx.coroutines.launch

@Composable
fun OpenInstanceRoute(
    instanceKey: String,
    library: ReadMaxingLibrary,
    onNavigateBackToHome: () -> Unit,
    onOpenTextReader: (String) -> Unit,
    onOpenAudioPlayer: (String) -> Unit,
) {
    val instanceFlow = remember(instanceKey) { library.observeInstance(instanceKey) }
    val instance by instanceFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var isWorking by remember { mutableStateOf(false) }

    OpenInstanceScreen(
        instance = instance,
        isWorking = isWorking,
        snackbarHostState = snackbarHostState,
        onNavigateBack = {
            scope.launch {
                runCatching { library.setActiveInstance(null) }
                onNavigateBackToHome()
            }
        },
        onOpenTextReader = { onOpenTextReader(instanceKey) },
        onOpenAudioPlayer = {
            if (instance?.isRaw == true) {
                scope.launch {
                    snackbarHostState.showSnackbar("Raw text instances do not have TTS audio")
                }
            } else {
                onOpenAudioPlayer(instanceKey)
            }
        },
        onSyncChapters = {
            if (!isWorking) {
                isWorking = true
                scope.launch {
                    runCatching {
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
                    runCatching { library.startOrResumeCursor(instanceKey) }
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
                    runCatching { library.stopCursor(instanceKey) }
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
    isWorking: Boolean,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onOpenTextReader: () -> Unit,
    onOpenAudioPlayer: () -> Unit,
    onSyncChapters: () -> Unit,
    onStartOrResumeCursor: () -> Unit,
    onStopCursor: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(instance?.novelTitle ?: "Instance") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to library",
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onSyncChapters, enabled = !isWorking) {
                        Icon(Icons.Outlined.Sync, contentDescription = "Sync chapters")
                    }
                },
            )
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

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverThumbnail(
                    title = instance.novelTitle,
                    localCoverPath = instance.localCoverPath,
                    modifier = Modifier
                        .width(84.dp)
                        .height(126.dp),
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = instance.novelTitle,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    instance.novelAuthor?.takeIf { it.isNotBlank() }?.let { author ->
                        Text(
                            text = author,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "Pipeline: ${instance.displayPipelineName}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "${instance.totalChapters} chapters · ${instance.cachedTextChapters} text cached · ${instance.cachedAudioChapters} audio cached",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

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

            Text(
                text = "Open as",
                style = MaterialTheme.typography.titleMedium,
            )

            OutlinedCard(
                onClick = onOpenTextReader,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Read as Text", style = MaterialTheme.typography.titleMedium)
                        val subtitle = if (instance.lastReadChapter != null) {
                            "Continue at Chapter ${instance.lastReadChapter} · Cover, TOC & infinite scroll"
                        } else {
                            "Cover, table of contents, and vertical or infinite chapter scroll"
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            OutlinedCard(
                onClick = onOpenAudioPlayer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Headphones,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Listen as Audiobook", style = MaterialTheme.typography.titleMedium)
                        val audioSubtitle = if (instance.isRaw) {
                            "Requires a pipeline with a TTS stage"
                        } else if (instance.lastAudioChapter != null) {
                            "Continue at Chapter ${instance.lastAudioChapter} · Block/time seek & lyrics"
                        } else {
                            "Chapter audio playback, block/time seek, and scrollable lyrics view"
                        }
                        Text(
                            text = audioSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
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
                edgeInFlightChapters = 2,
                cachedTextChapters = 7,
                cachedAudioChapters = 4,
                lastReadChapter = 4,
                lastAudioChapter = null,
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
