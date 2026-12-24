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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Settings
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.theme.PitchBlack
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.android.ui.theme.SageGreen
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.PipelineSummary
import com.readmaxing.core.ReadingMode
import com.readmaxing.core.StageSummary
import com.readmaxing.core.StageType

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
        onLoadStages = viewModel::loadStages,
        onCreatePipeline = viewModel::createPipeline,
        onCreateRegexStage = viewModel::createRegexStage,
        onCreateAiStage = viewModel::createAiStage,
        onCreateTtsStage = viewModel::createTtsStage,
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
    onLoadStages: () -> Unit,
    onCreatePipeline: (name: String, description: String?, steps: List<StageSummary>) -> Unit,
    onCreateRegexStage: (name: String, pattern: String, replacement: String, flags: String) -> Unit,
    onCreateAiStage: (name: String, provider: String, modelName: String, systemPrompt: String?, userPromptTemplate: String, temperature: Double) -> Unit,
    onCreateTtsStage: (name: String, engineId: String, modelName: String, audioFormat: String) -> Unit,
    onExportInstance: (InstanceSummary) -> Unit,
    onSetCover: (InstanceSummary) -> Unit,
    onStartOrResumeCursor: (String) -> Unit,
    onStopCursor: (String) -> Unit,
    onRemoveInstance: (instanceKey: String, deleteEdgeCursor: Boolean) -> Unit,
    onDeleteNovelFromServer: (novelId: String) -> Unit,
    onConsumeMessage: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var isSearching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showAddSheet by remember { mutableStateOf(false) }
    var showCloudSheet by remember { mutableStateOf(false) }
    var showAddServerInstanceDialog by remember { mutableStateOf(false) }
    var showCreatePipelineDialog by remember { mutableStateOf(false) }
    var showCreateStageDialog by remember { mutableStateOf(false) }
    var actionSheetTarget by remember { mutableStateOf<InstanceSummary?>(null) }
    var removeTarget by remember { mutableStateOf<InstanceSummary?>(null) }
    var deleteNovelTarget by remember { mutableStateOf<InstanceSummary?>(null) }

    val filteredInstances = remember(state.instances, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            state.instances
        } else {
            state.instances.filter { inst ->
                inst.novelTitle.contains(q, ignoreCase = true) ||
                    (inst.novelAuthor?.contains(q, ignoreCase = true) == true) ||
                    inst.displayPipelineName.contains(q, ignoreCase = true)
            }
        }
    }

    LaunchedEffect(state.userMessage) {
        val msg = state.userMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            onConsumeMessage()
        }
    }

    Scaffold(
        containerColor = PitchBlack,
        topBar = {
            if (isSearching) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = PitchBlack),
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                isSearching = false
                                searchQuery = ""
                            },
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search")
                        }
                    },
                    title = {
                        TextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search novels...") },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                    actions = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                )
            } else {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = PitchBlack),
                    title = {
                        Text(
                            text = "ReadMaxing",
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    actions = {
                        IconButton(onClick = { isSearching = true }) {
                            Icon(Icons.Default.Search, contentDescription = "Search novels")
                        }
                    },
                )
            }
        },
        bottomBar = {
            HomeBottomBar(
                onLibraryClick = {},
                onCloudClick = { showCloudSheet = true },
                onAddClick = { showAddSheet = true },
                onSettingsClick = onOpenSettings,
                onAccountClick = onOpenSettings,
            )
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
            if (filteredInstances.isEmpty() && !state.isRefreshing) {
                EmptyLibraryState(
                    isSearchFiltered = searchQuery.isNotBlank(),
                    hasServerNovels = state.novels.isNotEmpty(),
                    onImportEpub = onRequestImportEpub,
                    onAddFromServer = { showAddServerInstanceDialog = true },
                    onRefresh = onRefresh,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    items(
                        items = filteredInstances,
                        key = { it.instanceKey },
                    ) { instance ->
                        InstanceRow(
                            instance = instance,
                            onClick = { onOpenInstance(instance.instanceKey) },
                            onLongClick = { actionSheetTarget = instance },
                        )
                        HorizontalDivider(
                            color = SubtleDivider,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
            }
        }
    }

    val longPressed = actionSheetTarget
    if (longPressed != null) {
        ModalBottomSheet(onDismissRequest = { actionSheetTarget = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
            ) {
                Text(
                    text = longPressed.novelTitle,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                ListItem(
                    headlineContent = { Text("Export EPUB") },
                    leadingContent = { Icon(Icons.Outlined.Download, contentDescription = null) },
                    modifier = Modifier.clickable {
                        actionSheetTarget = null
                        onExportInstance(longPressed)
                    },
                )
                ListItem(
                    headlineContent = { Text("Set Cover Image") },
                    leadingContent = { Icon(Icons.Outlined.Image, contentDescription = null) },
                    modifier = Modifier.clickable {
                        actionSheetTarget = null
                        onSetCover(longPressed)
                    },
                )
                if (!longPressed.isRaw) {
                    if (longPressed.status == InstanceStatus.ACTIVE) {
                        ListItem(
                            headlineContent = { Text("Stop Processing") },
                            leadingContent = { Icon(Icons.Outlined.PauseCircleOutline, contentDescription = null) },
                            modifier = Modifier.clickable {
                                actionSheetTarget = null
                                onStopCursor(longPressed.instanceKey)
                            },
                        )
                    } else {
                        ListItem(
                            headlineContent = {
                                Text(if (longPressed.cursorId == null) "Re-create Cursor" else "Start Processing")
                            },
                            leadingContent = { Icon(Icons.Outlined.PlayCircleOutline, contentDescription = null) },
                            modifier = Modifier.clickable {
                                actionSheetTarget = null
                                onStartOrResumeCursor(longPressed.instanceKey)
                            },
                        )
                    }
                }
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Remove Instance") },
                    leadingContent = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
                    modifier = Modifier.clickable {
                        actionSheetTarget = null
                        removeTarget = longPressed
                    },
                )
                ListItem(
                    headlineContent = {
                        Text("Delete Novel on Server", color = MaterialTheme.colorScheme.error)
                    },
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Outlined.DeleteForever,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    },
                    modifier = Modifier.clickable {
                        actionSheetTarget = null
                        deleteNovelTarget = longPressed
                    },
                )
            }
        }
    }

    if (showCloudSheet) {
        val activeCount = state.instances.count { it.status == InstanceStatus.ACTIVE }
        val queuedCount = state.instances.count { it.status == InstanceStatus.PENDING }
        val inFlightTotal = state.instances.sumOf { it.edgeInFlightChapters }
        ModalBottomSheet(onDismissRequest = { showCloudSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Cloudflare Edge Status", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "Active cursors: $activeCount · Queued: $queuedCount · In-flight chapters: $inFlightTotal",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Novels: ${state.novels.size} · Pipelines: ${state.pipelines.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = {
                        showCloudSheet = false
                        onRefresh()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Sync from Edge now")
                }
                Spacer(modifier = Modifier.height(16.dp))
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
                ListItem(
                    headlineContent = { Text("Create pipeline") },
                    supportingContent = { Text("Combine existing Regex, AI, and TTS stages") },
                    leadingContent = { Icon(Icons.Outlined.AccountTree, contentDescription = null) },
                    modifier = Modifier.clickable {
                        showAddSheet = false
                        onLoadStages()
                        showCreatePipelineDialog = true
                    },
                )
                ListItem(
                    headlineContent = { Text("Create stage") },
                    supportingContent = { Text("Add a new Regex, AI, or TTS stage on Edge") },
                    leadingContent = { Icon(Icons.Outlined.Layers, contentDescription = null) },
                    modifier = Modifier.clickable {
                        showAddSheet = false
                        showCreateStageDialog = true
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

    if (showCreatePipelineDialog) {
        CreatePipelineDialog(
            availableStages = state.stages,
            isLoadingStages = state.isLoadingStages,
            onDismiss = { showCreatePipelineDialog = false },
            onConfirm = { name, description, steps ->
                showCreatePipelineDialog = false
                onCreatePipeline(name, description, steps)
            },
        )
    }

    if (showCreateStageDialog) {
        CreateStageDialog(
            onDismiss = { showCreateStageDialog = false },
            onCreateRegex = { name, pattern, replacement, flags ->
                showCreateStageDialog = false
                onCreateRegexStage(name, pattern, replacement, flags)
            },
            onCreateAi = { name, provider, modelName, systemPrompt, userPrompt, temp ->
                showCreateStageDialog = false
                onCreateAiStage(name, provider, modelName, systemPrompt, userPrompt, temp)
            },
            onCreateTts = { name, engineId, modelName, audioFormat ->
                showCreateStageDialog = false
                onCreateTtsStage(name, engineId, modelName, audioFormat)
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
private fun HomeBottomBar(
    onLibraryClick: () -> Unit,
    onCloudClick: () -> Unit,
    onAddClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onAccountClick: () -> Unit,
) {
    Surface(
        color = Color(0xFF0A0A0C),
        tonalElevation = 0.dp,
    ) {
        Column {
            HorizontalDivider(color = SubtleDivider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceAround,
            ) {
                BottomNavItem(
                    label = "Library",
                    icon = Icons.AutoMirrored.Outlined.LibraryBooks,
                    selected = true,
                    onClick = onLibraryClick,
                )
                BottomNavItem(
                    label = "Cloud",
                    icon = Icons.Outlined.Cloud,
                    selected = false,
                    onClick = onCloudClick,
                )
                FloatingActionButton(
                    onClick = onAddClick,
                    shape = CircleShape,
                    containerColor = SageGreen,
                    contentColor = Color(0xFF062109),
                    modifier = Modifier.size(52.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add novel, instance, pipeline, or stage")
                }
                BottomNavItem(
                    label = "Settings",
                    icon = Icons.Outlined.Settings,
                    selected = false,
                    onClick = onSettingsClick,
                )
                BottomNavItem(
                    label = "Account",
                    icon = Icons.Outlined.AccountCircle,
                    selected = false,
                    onClick = onAccountClick,
                )
            }
        }
    }
}

@Composable
private fun BottomNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tint = if (selected) SageGreen else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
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
private fun EmptyLibraryState(
    isSearchFiltered: Boolean,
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
                tint = SageGreen,
                modifier = Modifier.size(56.dp),
            )
            Text(
                text = if (isSearchFiltered) "No matching novels" else "No novel instances yet",
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            if (!isSearchFiltered) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreatePipelineDialog(
    availableStages: List<StageSummary>,
    isLoadingStages: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (name: String, description: String?, steps: List<StageSummary>) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var selectedSteps by remember { mutableStateOf<List<StageSummary>>(emptyList()) }
    var stageMenuExpanded by remember { mutableStateOf(false) }

    val hasTts = selectedSteps.any { it.type == StageType.TTS }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Pipeline") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Pipeline Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (selectedSteps.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Steps (${selectedSteps.size})",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        selectedSteps.forEachIndexed { index, step ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${index + 1}. [${step.type.name}] ${step.name}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = {
                                        selectedSteps = selectedSteps.filterIndexed { i, _ -> i != index }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove step",
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                when {
                    isLoadingStages -> {
                        Text(
                            text = "Loading stages from Edge...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    availableStages.isEmpty() -> {
                        Text(
                            text = "No stages found on Edge. Create a Regex, AI, or TTS stage first.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    hasTts -> {
                        Text(
                            text = "TTS must be the final step in a pipeline.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> {
                        ExposedDropdownMenuBox(
                            expanded = stageMenuExpanded,
                            onExpandedChange = { stageMenuExpanded = it },
                        ) {
                            OutlinedTextField(
                                value = "Add a stage...",
                                onValueChange = {},
                                readOnly = true,
                                trailingIcon = {
                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = stageMenuExpanded)
                                },
                                modifier = Modifier
                                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                                    .fillMaxWidth(),
                            )
                            ExposedDropdownMenu(
                                expanded = stageMenuExpanded,
                                onDismissRequest = { stageMenuExpanded = false },
                            ) {
                                availableStages.forEach { stage ->
                                    DropdownMenuItem(
                                        text = { Text("[${stage.type.name}] ${stage.name}") },
                                        onClick = {
                                            selectedSteps = selectedSteps + stage
                                            stageMenuExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && selectedSteps.isNotEmpty(),
                onClick = { onConfirm(name.trim(), description.trim().ifEmpty { null }, selectedSteps) },
            ) {
                Text("Create")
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
private fun CreateStageDialog(
    onDismiss: () -> Unit,
    onCreateRegex: (name: String, pattern: String, replacement: String, flags: String) -> Unit,
    onCreateAi: (name: String, provider: String, modelName: String, systemPrompt: String?, userPromptTemplate: String, temperature: Double) -> Unit,
    onCreateTts: (name: String, engineId: String, modelName: String, audioFormat: String) -> Unit,
) {
    var stageType by remember { mutableStateOf(StageType.REGEX) }
    var name by remember { mutableStateOf("") }

    var pattern by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var flags by remember { mutableStateOf("m") }

    var provider by remember { mutableStateOf("gemini") }
    var aiModelName by remember { mutableStateOf("gemini-2.5-flash") }
    var systemPrompt by remember { mutableStateOf("") }
    var userPromptTemplate by remember { mutableStateOf("{{text}}") }

    var engineId by remember { mutableStateOf("kokoro") }
    var ttsModelName by remember { mutableStateOf("kokoro-v1.0") }
    var audioFormat by remember { mutableStateOf("opus") }

    val canSubmit = name.isNotBlank() && when (stageType) {
        StageType.REGEX -> pattern.isNotBlank()
        StageType.AI -> provider.isNotBlank() && aiModelName.isNotBlank() && userPromptTemplate.isNotBlank()
        StageType.TTS -> engineId.isNotBlank() && ttsModelName.isNotBlank()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Stage") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    StageType.entries.forEachIndexed { index, type ->
                        SegmentedButton(
                            selected = stageType == type,
                            onClick = { stageType = type },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = StageType.entries.size,
                            ),
                        ) {
                            Text(type.name)
                        }
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Stage Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                when (stageType) {
                    StageType.REGEX -> {
                        OutlinedTextField(
                            value = pattern,
                            onValueChange = { pattern = it },
                            label = { Text("Regex Pattern") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = replacement,
                            onValueChange = { replacement = it },
                            label = { Text("Replacement") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = flags,
                            onValueChange = { flags = it },
                            label = { Text("Flags (i, m, s)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    StageType.AI -> {
                        OutlinedTextField(
                            value = provider,
                            onValueChange = { provider = it },
                            label = { Text("Provider (gemini / workers-ai)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = aiModelName,
                            onValueChange = { aiModelName = it },
                            label = { Text("Model Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = systemPrompt,
                            onValueChange = { systemPrompt = it },
                            label = { Text("System Prompt (optional)") },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = userPromptTemplate,
                            onValueChange = { userPromptTemplate = it },
                            label = { Text("User Prompt Template") },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    StageType.TTS -> {
                        OutlinedTextField(
                            value = engineId,
                            onValueChange = { engineId = it },
                            label = { Text("Engine ID (e.g. kokoro)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = ttsModelName,
                            onValueChange = { ttsModelName = it },
                            label = { Text("Model Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = audioFormat,
                            onValueChange = { audioFormat = it },
                            label = { Text("Audio Format (opus, mp3, ...)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSubmit,
                onClick = {
                    when (stageType) {
                        StageType.REGEX -> onCreateRegex(name, pattern, replacement, flags)
                        StageType.AI -> onCreateAi(
                            name,
                            provider,
                            aiModelName,
                            systemPrompt.trim().ifEmpty { null },
                            userPromptTemplate,
                            0.2,
                        )
                        StageType.TTS -> onCreateTts(name, engineId, ttsModelName, audioFormat)
                    }
                },
            ) {
                Text("Create")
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

@Preview(name = "Home Screen Pitch Black", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun HomeScreenPreview() {
    ReadMaxingTheme {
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
                    InstanceSummary(
                        instanceKey = "n3::p2",
                        novelId = "n3",
                        novelTitle = "The Count of Monte Cristo",
                        novelAuthor = "Alexandre Dumas",
                        totalChapters = 117,
                        localCoverPath = null,
                        pipelineId = "p2",
                        pipelineName = "Clean + Kokoro Narrator",
                        cursorId = null,
                        status = InstanceStatus.COMPLETED,
                        seekChapter = 1,
                        edgeCompletedChapters = 117,
                        edgeInFlightChapters = 0,
                        cachedTextChapters = 117,
                        cachedAudioChapters = 117,
                        lastReadChapter = 32,
                        lastAudioChapter = null,
                        lastMode = ReadingMode.TEXT,
                        lastOpenedAt = 90L,
                        updatedAt = 180L,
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
                        lastReadChapter = 12,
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
            onLoadStages = {},
            onCreatePipeline = { _, _, _ -> },
            onCreateRegexStage = { _, _, _, _ -> },
            onCreateAiStage = { _, _, _, _, _, _ -> },
            onCreateTtsStage = { _, _, _, _ -> },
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
