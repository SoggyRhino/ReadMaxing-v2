package com.readmaxing.android.ui.home

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.cloud.CloudTabContent
import com.readmaxing.android.ui.cloud.CloudTopBarActions
import com.readmaxing.android.ui.cloud.CloudUiState
import com.readmaxing.android.ui.cloud.CloudViewModel
import com.readmaxing.android.ui.theme.PitchBlack
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.android.ui.theme.SageGreen
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.ReadingMode
import kotlinx.coroutines.launch

private enum class HomeTab {
    LIBRARY,
    CLOUD,
    CHAT,
}

@Composable
fun HomeRoute(
    viewModel: HomeViewModel,
    cloudViewModel: CloudViewModel,
    onOpenSettings: () -> Unit,
    onOpenInstance: (instanceKey: String, lastMode: ReadingMode) -> Unit,
    onOpenNovel: (String) -> Unit,
    onOpenImportEpub: () -> Unit,
    onOpenCreateInstance: (novelId: String?) -> Unit,
    onOpenCreatePipeline: () -> Unit,
    chatContent: @Composable () -> Unit = { ChatTabPage() },
    onOpenCreateStage: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val cloudState by cloudViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var pendingExportInstance by remember { mutableStateOf<InstanceSummary?>(null) }
    var pendingCoverNovelId by remember { mutableStateOf<String?>(null) }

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
        cloudState = cloudState,
        cloudViewModel = cloudViewModel,
        onRefresh = { viewModel.refresh(showError = true) },
        onOpenSettings = onOpenSettings,
        onOpenInstance = { key ->
            val lastMode = state.instances.firstOrNull { it.instanceKey == key }?.lastMode ?: ReadingMode.TEXT
            viewModel.openInstance(key) { onOpenInstance(it, lastMode) }
        },
        onOpenNovel = onOpenNovel,
        onOpenImportEpub = onOpenImportEpub,
        onOpenCreateInstance = onOpenCreateInstance,
        onOpenCreatePipeline = onOpenCreatePipeline,
        onOpenCreateStage = onOpenCreateStage,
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
        onCancelTransfer = viewModel::cancelTransfer,
        onConsumeMessage = viewModel::consumeMessage,
        chatContent = chatContent,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    cloudState: CloudUiState = CloudUiState(),
    cloudViewModel: CloudViewModel? = null,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenInstance: (String) -> Unit,
    onOpenNovel: (String) -> Unit = {},
    onOpenImportEpub: () -> Unit,
    onOpenCreateInstance: (novelId: String?) -> Unit,
    onOpenCreatePipeline: () -> Unit,
    onOpenCreateStage: () -> Unit = {},
    onExportInstance: (InstanceSummary) -> Unit,
    onSetCover: (InstanceSummary) -> Unit,
    onStartOrResumeCursor: (String) -> Unit,
    onStopCursor: (String) -> Unit,
    onRemoveInstance: (instanceKey: String, deleteEdgeCursor: Boolean) -> Unit,
    onDeleteNovelFromServer: (novelId: String) -> Unit,
    onCancelTransfer: () -> Unit = {},
    onConsumeMessage: () -> Unit,
    chatContent: @Composable () -> Unit = { ChatTabPage() },
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val searchFocusRequester = remember { FocusRequester() }

    var activeTab by rememberSaveable { mutableStateOf(HomeTab.LIBRARY) }
    var isSearching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showAddMenu by remember { mutableStateOf(false) }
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

    val filteredNovels = remember(state.novels, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            state.novels
        } else {
            state.novels.filter { novel ->
                novel.title.contains(q, ignoreCase = true) ||
                    (novel.author?.contains(q, ignoreCase = true) == true)
            }
        }
    }

    val libraryPagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })

    BackHandler(enabled = showAddMenu) {
        showAddMenu = false
    }

    BackHandler(enabled = !showAddMenu && isSearching) {
        isSearching = false
        searchQuery = ""
    }

    LaunchedEffect(isSearching) {
        if (isSearching) {
            searchFocusRequester.requestFocus()
        }
    }

    LaunchedEffect(state.userMessage) {
        val msg = state.userMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            onConsumeMessage()
        }
    }

    val useNavRail = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                when (activeTab) {
                    HomeTab.LIBRARY -> {
                        if (isSearching) {
                            TopAppBar(
                                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                                navigationIcon = {
                                    IconButton(
                                        onClick = {
                                            isSearching = false
                                            searchQuery = ""
                                        },
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = "Close search",
                                        )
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
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .focusRequester(searchFocusRequester),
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
                                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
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
                                    IconButton(onClick = onOpenSettings) {
                                        Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                                    }
                                },
                            )
                        }
                    }

                    HomeTab.CLOUD -> {
                        TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                            title = { Text("Cloud", fontWeight = FontWeight.Bold) },
                            actions = {
                                if (cloudViewModel != null) {
                                    CloudTopBarActions(
                                        state = cloudState,
                                        onToggleAutoRefresh = cloudViewModel::toggleAutoRefresh,
                                        onOpenTokens = { cloudViewModel.openTokensSheet(prefillWorkerPair = false) },
                                        onRefresh = { cloudViewModel.refresh(forceUsageRefresh = true) },
                                    )
                                }
                                IconButton(onClick = onOpenSettings) {
                                    Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                                }
                            },
                        )
                    }

                    HomeTab.CHAT -> {
                        // ChatScreen owns its own TopAppBar and ModalNavigationDrawer header.
                    }
                }
            },
            bottomBar = {
                if (!useNavRail) {
                    HomeBottomBar(
                        activeTab = activeTab,
                        onLibraryClick = {
                            showAddMenu = false
                            if (activeTab == HomeTab.LIBRARY) {
                                if (isSearching) {
                                    isSearching = false
                                    searchQuery = ""
                                }
                                coroutineScope.launch { listState.animateScrollToItem(0) }
                            } else {
                                activeTab = HomeTab.LIBRARY
                            }
                        },
                        onCloudClick = {
                            showAddMenu = false
                            isSearching = false
                            activeTab = HomeTab.CLOUD
                        },
                        onChatClick = {
                            showAddMenu = false
                            isSearching = false
                            activeTab = HomeTab.CHAT
                        },
                    )
                }
            },
            floatingActionButton = {
                if (activeTab == HomeTab.LIBRARY) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AnimatedVisibility(
                            visible = showAddMenu,
                            enter = fadeIn() + slideInVertically { it / 2 },
                            exit = fadeOut() + slideOutVertically { it / 2 },
                        ) {
                            Column(
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                FabMenuPill(
                                    label = "Create pipeline",
                                    icon = Icons.Outlined.AccountTree,
                                    onClick = {
                                        showAddMenu = false
                                        onOpenCreatePipeline()
                                    },
                                )
                                FabMenuPill(
                                    label = "Create instance",
                                    icon = Icons.Outlined.CloudDownload,
                                    onClick = {
                                        showAddMenu = false
                                        onOpenCreateInstance(null)
                                    },
                                )
                                FabMenuPill(
                                    label = "Import EPUB",
                                    icon = Icons.Outlined.UploadFile,
                                    onClick = {
                                        showAddMenu = false
                                        onOpenImportEpub()
                                    },
                                )
                            }
                        }

                        FloatingActionButton(
                            onClick = { showAddMenu = !showAddMenu },
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ) {
                            Icon(
                                imageVector = if (showAddMenu) Icons.Default.Close else Icons.Default.Add,
                                contentDescription = if (showAddMenu) "Close add menu" else "Add to library",
                            )
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        NavigationRailItem(
                            selected = activeTab == HomeTab.LIBRARY,
                            onClick = {
                                showAddMenu = false
                                if (activeTab == HomeTab.LIBRARY) {
                                    if (isSearching) {
                                        isSearching = false
                                        searchQuery = ""
                                    }
                                    coroutineScope.launch { listState.animateScrollToItem(0) }
                                } else {
                                    activeTab = HomeTab.LIBRARY
                                }
                            },
                            icon = {
                                Icon(Icons.AutoMirrored.Outlined.LibraryBooks, contentDescription = null)
                            },
                            label = { Text("Library") },
                        )
                        NavigationRailItem(
                            selected = activeTab == HomeTab.CLOUD,
                            onClick = {
                                showAddMenu = false
                                isSearching = false
                                activeTab = HomeTab.CLOUD
                            },
                            icon = {
                                Icon(Icons.Outlined.Cloud, contentDescription = null)
                            },
                            label = { Text("Cloud") },
                        )
                        NavigationRailItem(
                            selected = activeTab == HomeTab.CHAT,
                            onClick = {
                                showAddMenu = false
                                isSearching = false
                                activeTab = HomeTab.CHAT
                            },
                            icon = {
                                Icon(Icons.AutoMirrored.Outlined.Chat, contentDescription = null)
                            },
                            label = { Text("Chat") },
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    when (activeTab) {
                        HomeTab.LIBRARY -> {
                            Column(modifier = Modifier.fillMaxSize()) {
                                PrimaryTabRow(
                                    selectedTabIndex = libraryPagerState.currentPage,
                                    containerColor = MaterialTheme.colorScheme.background,
                                    divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) },
                                ) {
                                    Tab(
                                        selected = libraryPagerState.currentPage == 0,
                                        onClick = {
                                            coroutineScope.launch { libraryPagerState.animateScrollToPage(0) }
                                        },
                                        text = { Text("Novels") },
                                    )
                                    Tab(
                                        selected = libraryPagerState.currentPage == 1,
                                        onClick = {
                                            coroutineScope.launch { libraryPagerState.animateScrollToPage(1) }
                                        },
                                        text = { Text("Instances") },
                                    )
                                }

                                HorizontalPager(
                                    state = libraryPagerState,
                                    modifier = Modifier.fillMaxSize(),
                                ) { page ->
                                    if (page == 0) {
                                        PullToRefreshBox(
                                            isRefreshing = state.isRefreshing,
                                            onRefresh = onRefresh,
                                            modifier = Modifier.fillMaxSize(),
                                        ) {
                                            if (filteredNovels.isEmpty() && !state.isRefreshing) {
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
                                                            text = if (searchQuery.isNotBlank()) "No matching novels" else "No novels yet",
                                                            style = MaterialTheme.typography.titleLarge,
                                                            textAlign = TextAlign.Center,
                                                        )
                                                        if (searchQuery.isBlank()) {
                                                            Button(onClick = onOpenImportEpub) {
                                                                Text("Import EPUB")
                                                            }
                                                        }
                                                    }
                                                }
                                            } else {
                                                LazyColumn(
                                                    modifier = Modifier.fillMaxSize(),
                                                    contentPadding = PaddingValues(bottom = 88.dp),
                                                ) {
                                                    items(
                                                        items = filteredNovels,
                                                        key = { it.id },
                                                    ) { novel: NovelSummary ->
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .clickable { onOpenNovel(novel.id) }
                                                                .padding(horizontal = 16.dp, vertical = 14.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                        ) {
                                                            CoverThumbnail(
                                                                title = novel.title,
                                                                localCoverPath = novel.localCoverPath,
                                                                modifier = Modifier
                                                                    .width(64.dp)
                                                                    .height(96.dp),
                                                            )
                                                            Spacer(modifier = Modifier.width(16.dp))
                                                            Column(
                                                                modifier = Modifier.weight(1f),
                                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                                            ) {
                                                                Text(
                                                                    text = novel.title,
                                                                    style = MaterialTheme.typography.titleMedium,
                                                                    fontWeight = FontWeight.Bold,
                                                                    maxLines = 2,
                                                                    overflow = TextOverflow.Ellipsis,
                                                                )
                                                                if (!novel.author.isNullOrBlank()) {
                                                                    Text(
                                                                        text = novel.author.orEmpty(),
                                                                        style = MaterialTheme.typography.bodyMedium,
                                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                        maxLines = 1,
                                                                        overflow = TextOverflow.Ellipsis,
                                                                    )
                                                                }
                                                                Text(
                                                                    text = "${novel.chapterCount} chapters",
                                                                    style = MaterialTheme.typography.labelMedium,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                )
                                                            }
                                                        }
                                                        HorizontalDivider(
                                                            color = MaterialTheme.colorScheme.outlineVariant,
                                                            modifier = Modifier.padding(horizontal = 16.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        PullToRefreshBox(
                                            isRefreshing = state.isRefreshing,
                                            onRefresh = onRefresh,
                                            modifier = Modifier.fillMaxSize(),
                                        ) {
                                            if (filteredInstances.isEmpty() && !state.isRefreshing) {
                                                EmptyLibraryState(
                                                    isSearchFiltered = searchQuery.isNotBlank(),
                                                    hasServerNovels = state.novels.isNotEmpty(),
                                                    onImportEpub = onOpenImportEpub,
                                                    onAddFromServer = { onOpenCreateInstance(null) },
                                                    onRefresh = onRefresh,
                                                )
                                            } else {
                                                LazyColumn(
                                                    state = listState,
                                                    modifier = Modifier.fillMaxSize(),
                                                    contentPadding = PaddingValues(bottom = 88.dp),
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
                                                            color = MaterialTheme.colorScheme.outlineVariant,
                                                            modifier = Modifier.padding(horizontal = 16.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        HomeTab.CLOUD -> {
                            if (cloudViewModel != null) {
                                CloudTabContent(
                                    viewModel = cloudViewModel,
                                    onOpenCreatePipeline = onOpenCreatePipeline,
                                    onOpenCreateStage = onOpenCreateStage,
                                    onShowSnackbar = { msg ->
                                        coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                                    },
                                )
                            }
                        }
                        HomeTab.CHAT -> {
                            chatContent()
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showAddMenu,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.65f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { showAddMenu = false },
                            ),
                    )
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
                            headlineContent = { Text("Pause processing") },
                            leadingContent = { Icon(Icons.Outlined.PauseCircleOutline, contentDescription = null) },
                            modifier = Modifier.clickable {
                                actionSheetTarget = null
                                onStopCursor(longPressed.instanceKey)
                            },
                        )
                    } else {
                        ListItem(
                            headlineContent = {
                                Text(if (longPressed.cursorId == null) "Resume processing" else "Start processing")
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
                    headlineContent = { Text("Remove from library") },
                    leadingContent = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
                    modifier = Modifier.clickable {
                        actionSheetTarget = null
                        removeTarget = longPressed
                    },
                )
                ListItem(
                    headlineContent = {
                        Text("Delete novel permanently", color = MaterialTheme.colorScheme.error)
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
            title = { Text("Delete novel permanently?") },
            text = {
                Text(
                    "This permanently deletes \"${pendingDeleteNovel.novelTitle}\", all its chapters, and generated audio from your cloud library and this device.",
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
            dismissButton = {
                TextButton(onClick = onCancelTransfer) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun FabMenuPill(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun ChatTabPage() {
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
                imageVector = Icons.AutoMirrored.Outlined.Chat,
                contentDescription = null,
                tint = SageGreen,
                modifier = Modifier.size(56.dp),
            )
            Text(
                text = "Chat",
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Ask questions and discuss your library here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun HomeBottomBar(
    activeTab: HomeTab,
    onLibraryClick: () -> Unit,
    onCloudClick: () -> Unit,
    onChatClick: () -> Unit,
) {
    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.primary,
        selectedTextColor = MaterialTheme.colorScheme.primary,
        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 0.dp,
        ) {
            NavigationBarItem(
                selected = activeTab == HomeTab.LIBRARY,
                onClick = onLibraryClick,
                icon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.LibraryBooks,
                        contentDescription = null,
                    )
                },
                label = { Text("Library") },
                colors = itemColors,
            )
            NavigationBarItem(
                selected = activeTab == HomeTab.CLOUD,
                onClick = onCloudClick,
                icon = {
                    Icon(
                        imageVector = Icons.Outlined.Cloud,
                        contentDescription = null,
                    )
                },
                label = { Text("Cloud") },
                colors = itemColors,
            )
            NavigationBarItem(
                selected = activeTab == HomeTab.CHAT,
                onClick = onChatClick,
                icon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Chat,
                        contentDescription = null,
                    )
                },
                label = { Text("Chat") },
                colors = itemColors,
            )
        }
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
                    text = "Import an EPUB from your device or add a novel from your cloud library to a pipeline.",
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
                        Text("Create Instance")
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = deleteEdgeCursor,
                                role = Role.Checkbox,
                                onValueChange = { deleteEdgeCursor = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = deleteEdgeCursor,
                            onCheckedChange = null,
                        )
                        Text(
                            text = "Also cancel processing job in the cloud",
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
            onOpenImportEpub = {},
            onOpenCreateInstance = {},
            onOpenCreatePipeline = {},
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
