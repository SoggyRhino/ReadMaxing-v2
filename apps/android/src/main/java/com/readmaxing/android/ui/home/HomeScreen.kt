package com.readmaxing.android.ui.home

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.PipelineSummary
import com.readmaxing.core.ReadingMode

@Composable
fun HomeRoute(
    viewModel: HomeViewModel,
    onOpenSettings: () -> Unit,
    onOpenInstance: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingExportInstance by remember { mutableStateOf<InstanceSummary?>(null) }
    var pendingCoverNovelId by remember { mutableStateOf<String?>(null) }

    val openEpubLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pendingImportUri = uri
        }
    }

    val createEpubLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/epub+zip"),
    ) { uri ->
        val target = pendingExportInstance
        pendingExportInstance = null
        if (uri != null && target != null) {
            viewModel.exportInstance(
                instanceKey = target.instanceKey,
                openOutputStream = { context.contentResolver.openOutputStream(uri) },
            )
        }
    }

    val pickCoverLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        val novelId = pendingCoverNovelId
        pendingCoverNovelId = null
        if (uri != null && novelId != null) {
            val mimeType = context.contentResolver.getType(uri)
            viewModel.setNovelCover(
                novelId = novelId,
                openInputStream = { context.contentResolver.openInputStream(uri) },
                mediaType = mimeType,
            )
        }
    }

    HomeScreen(
        state = state,
        onRefresh = { viewModel.refresh(showError = true) },
        onOpenSettings = onOpenSettings,
        onOpenInstance = { key -> viewModel.openInstance(key, onOpenInstance) },
        onRequestImportEpub = {
            openEpubLauncher.launch(arrayOf("application/epub+zip", "application/octet-stream"))
        },
        onCreateInstance = { novelId, pipelineId, startImmediately ->
            viewModel.createInstance(
                novelId = novelId,
                pipelineId = pipelineId,
                startImmediately = startImmediately,
            )
        },
        onExportInstance = { instance ->
            pendingExportInstance = instance
            val fileName = buildExportFileName(instance)
            createEpubLauncher.launch(fileName)
        },
        onSetCover = { instance ->
            pendingCoverNovelId = instance.novelId
            pickCoverLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        onStartOrResumeCursor = viewModel::startOrResumeCursor,
        onStopCursor = viewModel::stopCursor,
        onRemoveInstance = viewModel::removeInstance,
        onDeleteNovelFromServer = viewModel::deleteNovelFromServer,
        onConsumeMessage = viewModel::consumeMessage,
    )

    val importUri = pendingImportUri
    if (importUri != null) {
        ImportEpubDialog(
            pipelines = state.pipelines,
            onDismiss = { pendingImportUri = null },
            onConfirm = { simplifyHtml, pipelineId, startImmediately ->
                pendingImportUri = null
                viewModel.importEpub(
                    openInputStream = { context.contentResolver.openInputStream(importUri) },
                    simplifyHtml = simplifyHtml,
                    pipelineId = pipelineId,
                    startCursorImmediately = startImmediately,
                )
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenInstance: (String) -> Unit,
    onRequestImportEpub: () -> Unit,
    onCreateInstance: (novelId: String, pipelineId: String?, startImmediately: Boolean) -> Unit,
    onExportInstance: (InstanceSummary) -> Unit,
    onSetCover: (InstanceSummary) -> Unit,
    onStartOrResumeCursor: (String) -> Unit,
    onStopCursor: (String) -> Unit,
    onRemoveInstance: (instanceKey: String, deleteEdgeCursor: Boolean) -> Unit,
    onDeleteNovelFromServer: (novelId: String) -> Unit,
    onConsumeMessage: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showAddSheet by remember { mutableStateOf(false) }
    var showAddServerInstanceDialog by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<InstanceSummary?>(null) }
    var deleteNovelTarget by remember { mutableStateOf<InstanceSummary?>(null) }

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
                title = { Text("ReadMaxing") },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !state.isRefreshing) {
                        Icon(Icons.Outlined.Sync, contentDescription = "Sync from Edge")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddSheet = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add novel or instance")
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (state.instances.isEmpty() && !state.isRefreshing) {
                EmptyLibraryState(
                    hasServerNovels = state.novels.isNotEmpty(),
                    onImportEpub = onRequestImportEpub,
                    onAddFromServer = { showAddServerInstanceDialog = true },
                    onRefresh = onRefresh,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = 88.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        items = state.instances,
                        key = { it.instanceKey },
                    ) { instance ->
                        InstanceCard(
                            instance = instance,
                            onClick = { onOpenInstance(instance.instanceKey) },
                            onExportEpub = { onExportInstance(instance) },
                            onSetCover = { onSetCover(instance) },
                            onStartOrResumeCursor = { onStartOrResumeCursor(instance.instanceKey) },
                            onStopCursor = { onStopCursor(instance.instanceKey) },
                            onRemoveInstance = { removeTarget = instance },
                            onDeleteNovelFromServer = { deleteNovelTarget = instance },
                        )
                    }
                }
            }
        }
    }

    if (showAddSheet) {
        ModalBottomSheet(onDismissRequest = { showAddSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
            ) {
                Text(
                    text = "Add to Library",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                ListItem(
                    headlineContent = { Text("Import EPUB file") },
                    supportingContent = { Text("Parse on device, upload to Edge, and extract cover") },
                    leadingContent = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                    modifier = Modifier.clickable {
                        showAddSheet = false
                        onRequestImportEpub()
                    },
                )
                ListItem(
                    headlineContent = { Text("Add instance from server") },
                    supportingContent = { Text("Attach an existing novel to a pipeline or read raw") },
                    leadingContent = { Icon(Icons.Outlined.CloudDownload, contentDescription = null) },
                    modifier = Modifier.clickable {
                        showAddSheet = false
                        showAddServerInstanceDialog = true
                    },
                )
            }
        }
    }

    if (showAddServerInstanceDialog) {
        AddServerInstanceDialog(
            novels = state.novels,
            pipelines = state.pipelines,
            onDismiss = { showAddServerInstanceDialog = false },
            onConfirm = { novelId, pipelineId, startImmediately ->
                showAddServerInstanceDialog = false
                onCreateInstance(novelId, pipelineId, startImmediately)
            },
        )
    }

    val pendingRemove = removeTarget
    if (pendingRemove != null) {
        RemoveInstanceDialog(
            instance = pendingRemove,
            onDismiss = { removeTarget = null },
            onConfirm = { deleteCursor ->
                removeTarget = null
                onRemoveInstance(pendingRemove.instanceKey, deleteCursor)
            },
        )
    }

    val pendingDeleteNovel = deleteNovelTarget
    if (pendingDeleteNovel != null) {
        AlertDialog(
            onDismissRequest = { deleteNovelTarget = null },
            title = { Text("Delete novel on server?") },
            text = {
                Text(
                    "This permanently deletes \"${pendingDeleteNovel.novelTitle}\", all its chapters, cursors, and R2 audio from Cloudflare Edge and this device.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteNovelTarget = null
                        onDeleteNovelFromServer(pendingDeleteNovel.novelId)
                    },
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteNovelTarget = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    state.activeTransfer?.let { transfer ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Working...") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(transfer.message, style = MaterialTheme.typography.bodyMedium)
                    val fraction = transfer.fraction
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {},
        )
    }
}

@Composable
private fun EmptyLibraryState(
    hasServerNovels: Boolean,
    onImportEpub: () -> Unit,
    onAddFromServer: () -> Unit,
    onRefresh: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.AutoStories,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp),
            )
            Text(
                text = "No novel instances yet",
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Import an EPUB from your device or attach an existing Cloudflare Edge novel to a pipeline.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Button(onClick = onImportEpub) {
                Text("Import EPUB")
            }
            if (hasServerNovels) {
                OutlinedButton(onClick = onAddFromServer) {
                    Text("Add Instance from Server")
                }
            } else {
                TextButton(onClick = onRefresh) {
                    Text("Sync from Edge")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportEpubDialog(
    pipelines: List<PipelineSummary>,
    onDismiss: () -> Unit,
    onConfirm: (simplifyHtml: Boolean, pipelineId: String?, startImmediately: Boolean) -> Unit,
) {
    var simplifyHtml by remember { mutableStateOf(true) }
    var selectedPipeline by remember { mutableStateOf<PipelineSummary?>(null) }
    var startImmediately by remember { mutableStateOf(true) }
    var dropdownExpanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import EPUB") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ExposedDropdownMenuBox(
                    expanded = dropdownExpanded,
                    onExpandedChange = { dropdownExpanded = it },
                ) {
                    OutlinedTextField(
                        value = selectedPipeline?.name ?: "Raw text (no pipeline)",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Pipeline") },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = dropdownExpanded)
                        },
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = dropdownExpanded,
                        onDismissRequest = { dropdownExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Raw text (no pipeline)") },
                            onClick = {
                                selectedPipeline = null
                                dropdownExpanded = false
                            },
                        )
                        pipelines.forEach { pipeline ->
                            DropdownMenuItem(
                                text = { Text(pipeline.name) },
                                onClick = {
                                    selectedPipeline = pipeline
                                    dropdownExpanded = false
                                },
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Simplify chapter HTML", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = simplifyHtml, onCheckedChange = { simplifyHtml = it })
                }

                if (selectedPipeline != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Start processing cursor now", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = startImmediately,
                            onCheckedChange = { startImmediately = it },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(simplifyHtml, selectedPipeline?.id, startImmediately)
                },
            ) {
                Text("Upload & Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddServerInstanceDialog(
    novels: List<NovelSummary>,
    pipelines: List<PipelineSummary>,
    onDismiss: () -> Unit,
    onConfirm: (novelId: String, pipelineId: String?, startImmediately: Boolean) -> Unit,
) {
    var selectedNovel by remember(novels) { mutableStateOf(novels.firstOrNull()) }
    var selectedPipeline by remember { mutableStateOf<PipelineSummary?>(null) }
    var startImmediately by remember { mutableStateOf(true) }
    var novelMenuExpanded by remember { mutableStateOf(false) }
    var pipelineMenuExpanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Instance from Server") },
        text = {
            if (novels.isEmpty()) {
                Text(
                    "No novels found on your Edge server yet. Import an EPUB first or pull to refresh.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ExposedDropdownMenuBox(
                        expanded = novelMenuExpanded,
                        onExpandedChange = { novelMenuExpanded = it },
                    ) {
                        OutlinedTextField(
                            value = selectedNovel?.title.orEmpty(),
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Novel") },
                            trailingIcon = {
                                ExposedDropdownMenuDefaults.TrailingIcon(expanded = novelMenuExpanded)
                            },
                            modifier = Modifier
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = novelMenuExpanded,
                            onDismissRequest = { novelMenuExpanded = false },
                        ) {
                            novels.forEach { novel ->
                                DropdownMenuItem(
                                    text = { Text("${novel.title} (${novel.chapterCount} ch)") },
                                    onClick = {
                                        selectedNovel = novel
                                        novelMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }

                    ExposedDropdownMenuBox(
                        expanded = pipelineMenuExpanded,
                        onExpandedChange = { pipelineMenuExpanded = it },
                    ) {
                        OutlinedTextField(
                            value = selectedPipeline?.name ?: "Raw text (no pipeline)",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Pipeline") },
                            trailingIcon = {
                                ExposedDropdownMenuDefaults.TrailingIcon(expanded = pipelineMenuExpanded)
                            },
                            modifier = Modifier
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = pipelineMenuExpanded,
                            onDismissRequest = { pipelineMenuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Raw text (no pipeline)") },
                                onClick = {
                                    selectedPipeline = null
                                    pipelineMenuExpanded = false
                                },
                            )
                            pipelines.forEach { pipeline ->
                                DropdownMenuItem(
                                    text = { Text(pipeline.name) },
                                    onClick = {
                                        selectedPipeline = pipeline
                                        pipelineMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }

                    if (selectedPipeline != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Start processing cursor now", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = startImmediately,
                                onCheckedChange = { startImmediately = it },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selectedNovel != null,
                onClick = {
                    val novel = selectedNovel ?: return@TextButton
                    onConfirm(novel.id, selectedPipeline?.id, startImmediately)
                },
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun RemoveInstanceDialog(
    instance: InstanceSummary,
    onDismiss: () -> Unit,
    onConfirm: (deleteEdgeCursor: Boolean) -> Unit,
) {
    var deleteEdgeCursor by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove instance?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Remove \"${instance.novelTitle}\" (${instance.displayPipelineName}) and its locally cached chapters from this device?",
                )
                if (instance.cursorId != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = deleteEdgeCursor,
                            onCheckedChange = { deleteEdgeCursor = it },
                        )
                        Text(
                            text = "Also delete processing cursor on Cloudflare Edge",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(deleteEdgeCursor) }) {
                Text("Remove", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

private fun buildExportFileName(instance: InstanceSummary): String {
    val safeTitle = instance.novelTitle.replace(Regex("[^A-Za-z0-9._ -]"), "").trim().ifEmpty { "novel" }
    val safePipe = instance.displayPipelineName.replace(Regex("[^A-Za-z0-9._ -]"), "").trim()
    return "$safeTitle - $safePipe.epub"
}

@Preview(name = "Home Screen Populated", showBackground = true)
@Composable
private fun HomeScreenPreview() {
    ReadMaxingTheme(dynamicColor = false) {
        HomeScreen(
            state = HomeUiState(
                instances = listOf(
                    InstanceSummary(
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
                    InstanceSummary(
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
                        lastReadChapter = null,
                        lastAudioChapter = null,
                        lastMode = ReadingMode.TEXT,
                        lastOpenedAt = null,
                        updatedAt = 150L,
                    ),
                ),
            ),
            onRefresh = {},
            onOpenSettings = {},
            onOpenInstance = {},
            onRequestImportEpub = {},
            onCreateInstance = { _, _, _ -> },
            onExportInstance = {},
            onSetCover = {},
            onStartOrResumeCursor = {},
            onStopCursor = {},
            onRemoveInstance = { _, _ -> },
            onDeleteNovelFromServer = {},
            onConsumeMessage = {},
        )
    }
}
