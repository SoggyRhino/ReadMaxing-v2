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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
fun OpenInstancePlaceholderRoute(
    instanceKey: String,
    library: ReadMaxingLibrary,
    onNavigateBackToHome: () -> Unit,
) {
    val instanceFlow = remember(instanceKey) { library.observeInstance(instanceKey) }
    val instance by instanceFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()

    OpenInstancePlaceholderScreen(
        instance = instance,
        onNavigateBack = {
            scope.launch {
                runCatching { library.setActiveInstance(null) }
                onNavigateBackToHome()
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenInstancePlaceholderScreen(
    instance: InstanceSummary?,
    onNavigateBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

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

            Text(
                text = "Choose reading mode",
                style = MaterialTheme.typography.titleMedium,
            )

            OutlinedCard(
                onClick = {
                    scope.launch {
                        snackbarHostState.showSnackbar("Text reader is scheduled for Iteration 2")
                    }
                },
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
                        Text(
                            "Cover, table of contents, and vertical/infinite chapter reader (Iteration 2)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            OutlinedCard(
                onClick = {
                    scope.launch {
                        snackbarHostState.showSnackbar("Audiobook player is scheduled for Iteration 3")
                    }
                },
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
                        Text(
                            "Chapter audio playback, block/time seek, and lyrics text view (Iteration 3)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Preview(name = "Open Instance Placeholder", showBackground = true)
@Composable
private fun OpenInstancePlaceholderPreview() {
    ReadMaxingTheme(dynamicColor = false) {
        OpenInstancePlaceholderScreen(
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
            onNavigateBack = {},
        )
    }
}
