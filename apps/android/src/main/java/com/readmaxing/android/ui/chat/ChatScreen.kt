package com.readmaxing.android.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import android.content.ClipData
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mikepenz.markdown.m3.Markdown
import com.readmaxing.android.ui.components.PipelineDisplayCardView
import com.readmaxing.android.ui.components.PipelineReviewCard
import com.readmaxing.android.ui.components.StageReviewCard
import com.readmaxing.android.ui.components.ToolCallAccordion
import com.readmaxing.android.ui.home.CoverThumbnail
import com.readmaxing.android.ui.theme.PitchBlack
import com.readmaxing.android.ui.theme.ProcessCyan
import com.readmaxing.android.ui.theme.SageGreen
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.chat.ChatMessageItem
import com.readmaxing.core.chat.ChatRole
import com.readmaxing.core.chat.ChatSessionSummary
import com.readmaxing.core.chat.ChatUiCard
import kotlinx.coroutines.launch

@Composable
fun ChatRoute(
    viewModel: ChatViewModel,
    onNavigateBack: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    includeNavigationBarPadding: Boolean = true,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ChatScreen(
        state = state,
        onSelectNovel = viewModel::selectNovel,
        onSelectSession = viewModel::selectSession,
        onStartNewChat = viewModel::startNewChat,
        onRenameSession = viewModel::renameSession,
        onDeleteSession = viewModel::deleteSession,
        onSendMessage = viewModel::sendMessage,
        onCancelTurn = viewModel::cancelActiveTurn,
        onApproveProposal = viewModel::approveProposal,
        onRejectProposal = viewModel::rejectProposal,
        onConsumeError = viewModel::consumeError,
        onNavigateBack = onNavigateBack,
        onOpenSettings = onOpenSettings,
        includeNavigationBarPadding = includeNavigationBarPadding,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: ChatUiState,
    onSelectNovel: (String) -> Unit,
    onSelectSession: (String) -> Unit,
    onStartNewChat: () -> Unit,
    onRenameSession: (sessionId: String, newTitle: String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onSendMessage: (String) -> Unit,
    onCancelTurn: () -> Unit,
    onApproveProposal: (messageId: String, attachToNovelOverride: Boolean?) -> Unit,
    onRejectProposal: (messageId: String, feedback: String?) -> Unit,
    onConsumeError: () -> Unit,
    onNavigateBack: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    includeNavigationBarPadding: Boolean = true,
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    var draftText by rememberSaveable { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<ChatSessionSummary?>(null) }

    LaunchedEffect(state.errorMessage) {
        val err = state.errorMessage
        if (err != null) {
            snackbarHostState.showSnackbar(err)
            onConsumeError()
        }
    }

    val visibleMessages = remember(state.messages) {
        state.messages.filter { msg ->
            when (msg.role) {
                ChatRole.USER -> true
                ChatRole.ASSISTANT -> msg.content.isNotBlank() || msg.toolCalls.isNotEmpty()
                ChatRole.TOOL -> msg.uiCard != null
            }
        }
    }

    LaunchedEffect(visibleMessages.size, state.isSending, state.turnProgress?.streamingText) {
        val totalItems = visibleMessages.size + if (state.isSending) 1 else 0
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ChatHistoryDrawerSheet(
                novels = state.novels,
                selectedNovel = state.selectedNovel,
                sessions = state.sessionsForNovel,
                activeSessionId = state.activeSessionId,
                onSelectNovel = { novelId ->
                    onSelectNovel(novelId)
                },
                onSelectSession = { sessionId ->
                    onSelectSession(sessionId)
                    scope.launch { drawerState.close() }
                },
                onStartNewChat = {
                    onStartNewChat()
                    scope.launch { drawerState.close() }
                },
                onRequestRename = { session -> renameTarget = session },
                onDeleteSession = onDeleteSession,
            )
        },
    ) {
        Scaffold(
            containerColor = PitchBlack,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = PitchBlack),
                    navigationIcon = {
                        if (onNavigateBack != null) {
                            IconButton(onClick = onNavigateBack) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                )
                            }
                        } else {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(
                                    imageVector = Icons.Default.Menu,
                                    contentDescription = "Open chat history",
                                )
                            }
                        }
                    },
                    title = {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = onOpenSettings != null) {
                                    onOpenSettings?.invoke()
                                },
                        ) {
                            Text(
                                text = state.selectedNovel?.title ?: "Novel Chat",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${state.aiConfig.provider} · ${state.aiConfig.model}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        if (onNavigateBack != null) {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(
                                    imageVector = Icons.Outlined.History,
                                    contentDescription = "Chat history",
                                )
                            }
                        }
                        if (state.selectedNovel != null) {
                            IconButton(onClick = onStartNewChat) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "New chat",
                                )
                            }
                        }
                        if (onOpenSettings != null && onNavigateBack != null) {
                            IconButton(onClick = onOpenSettings) {
                                Icon(
                                    imageVector = Icons.Outlined.Settings,
                                    contentDescription = "AI Settings",
                                )
                            }
                        }
                    },
                )
            },
            bottomBar = {
                if (state.selectedNovel != null) {
                    ChatComposerBar(
                        text = draftText,
                        onTextChange = { draftText = it },
                        novelTitle = state.selectedNovel.title,
                        isSending = state.isSending,
                        includeNavigationBarPadding = includeNavigationBarPadding,
                        onSend = {
                            val toSend = draftText.trim()
                            if (toSend.isNotEmpty()) {
                                draftText = ""
                                onSendMessage(toSend)
                            }
                        },
                        onStop = onCancelTurn,
                    )
                }
            },
        ) { innerPadding ->
            val selectedNovel = state.selectedNovel
            if (selectedNovel == null) {
                NoNovelsChatPlaceholder(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                )
            } else if (visibleMessages.isEmpty() && !state.isSending) {
                EmptyNovelChatState(
                    novel = selectedNovel,
                    onPickPrompt = { prompt -> onSendMessage(prompt) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        items = visibleMessages,
                        key = { it.id },
                    ) { msg ->
                        ChatMessageRow(
                            message = msg,
                            novelTitle = selectedNovel.title,
                            isAdmin = state.isAdmin,
                            onApprovePipeline = { attach -> onApproveProposal(msg.id, attach) },
                            onApproveStage = { onApproveProposal(msg.id, null) },
                            onRejectProposal = { feedback -> onRejectProposal(msg.id, feedback) },
                            onCopied = {
                                scope.launch { snackbarHostState.showSnackbar("Copied response") }
                            },
                        )
                    }

                    if (state.isSending) {
                        item(key = "live-progress") {
                            LiveTurnProgressItem(
                                statusLabel = state.turnProgress?.statusLabel ?: "Thinking…",
                                streamingText = state.turnProgress?.streamingText.orEmpty(),
                            )
                        }
                    }
                }
            }
        }
    }

    val targetToRename = renameTarget
    if (targetToRename != null) {
        RenameSessionDialog(
            initialTitle = targetToRename.title,
            onDismiss = { renameTarget = null },
            onConfirm = { newTitle ->
                renameTarget = null
                onRenameSession(targetToRename.id, newTitle)
            },
        )
    }
}

@Composable
private fun ChatHistoryDrawerSheet(
    novels: List<NovelSummary>,
    selectedNovel: NovelSummary?,
    sessions: List<ChatSessionSummary>,
    activeSessionId: String?,
    onSelectNovel: (String) -> Unit,
    onSelectSession: (String) -> Unit,
    onStartNewChat: () -> Unit,
    onRequestRename: (ChatSessionSummary) -> Unit,
    onDeleteSession: (String) -> Unit,
) {
    var novelPickerExpanded by remember { mutableStateOf(false) }

    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.widthIn(max = 310.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Chat History",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (selectedNovel != null) {
                    FilledTonalButton(
                        onClick = onStartNewChat,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("New", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            // Novel scope selector
            if (novels.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, SubtleDivider),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { novelPickerExpanded = !novelPickerExpanded }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CoverThumbnail(
                                title = selectedNovel?.title.orEmpty(),
                                localCoverPath = selectedNovel?.localCoverPath,
                                modifier = Modifier.width(32.dp).height(44.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Scoped novel",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = selectedNovel?.title ?: "Select novel",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = if (novelPickerExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "Switch novel",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        if (novelPickerExpanded) {
                            HorizontalDivider(color = SubtleDivider)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                            ) {
                                novels.forEach { novel ->
                                    val isCurrent = novel.id == selectedNovel?.id
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                novelPickerExpanded = false
                                                onSelectNovel(novel.id)
                                            }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        CoverThumbnail(
                                            title = novel.title,
                                            localCoverPath = novel.localCoverPath,
                                            modifier = Modifier.width(24.dp).height(34.dp),
                                        )
                                        Text(
                                            text = novel.title,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isCurrent) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = SubtleDivider)

            if (sessions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No conversations for this novel yet.\nStart chatting to save history here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                val nowSec = remember(sessions) { System.currentTimeMillis() / 1000L }
                val grouped = remember(sessions, nowSec) { groupSessionsByRecency(sessions, nowSec) }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    grouped.forEach { (sectionLabel, itemsInGroup) ->
                        item(key = "header-$sectionLabel") {
                            Text(
                                text = sectionLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 4.dp),
                            )
                        }
                        items(
                            items = itemsInGroup,
                            key = { it.id },
                        ) { session ->
                            SessionDrawerRow(
                                session = session,
                                selected = session.id == activeSessionId,
                                onClick = { onSelectSession(session.id) },
                                onRename = { onRequestRename(session) },
                                onDelete = { onDeleteSession(session.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionDrawerRow(
    session: ChatSessionSummary,
    selected: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    NavigationDrawerItem(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = session.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        badge = {
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Session options",
                        modifier = Modifier.size(16.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        },
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
            unselectedContainerColor = Color.Transparent,
        ),
        shape = RoundedCornerShape(12.dp),
    )
}

@Composable
private fun ChatMessageRow(
    message: ChatMessageItem,
    novelTitle: String,
    isAdmin: Boolean,
    onApprovePipeline: (attachToNovel: Boolean) -> Unit,
    onApproveStage: () -> Unit,
    onRejectProposal: (feedback: String?) -> Unit,
    onCopied: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    when (message.role) {
        ChatRole.USER -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    shape = RoundedCornerShape(
                        topStart = 18.dp,
                        topEnd = 18.dp,
                        bottomStart = 18.dp,
                        bottomEnd = 4.dp,
                    ),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.widthIn(max = 310.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }

        ChatRole.ASSISTANT -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (message.toolCalls.isNotEmpty()) {
                    ToolCallAccordion(toolCalls = message.toolCalls)
                }
                if (message.content.isNotBlank()) {
                    SelectionContainer {
                        Markdown(
                            content = message.content,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Start,
                    ) {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipEntry(ClipData.newPlainText("ReadMaxing AI response", message.content)),
                                    )
                                    onCopied()
                                }
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = "Copy response",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
            }
        }

        ChatRole.TOOL -> {
            when (val card = message.uiCard) {
                is ChatUiCard.PipelineProposalCard -> PipelineReviewCard(
                    card = card,
                    novelTitle = novelTitle,
                    isAdmin = isAdmin,
                    onApprove = onApprovePipeline,
                    onReject = onRejectProposal,
                )

                is ChatUiCard.StageProposalCard -> StageReviewCard(
                    card = card,
                    isAdmin = isAdmin,
                    onApprove = onApproveStage,
                    onReject = onRejectProposal,
                )

                is ChatUiCard.PipelineDisplayCard -> PipelineDisplayCardView(card = card)

                null -> Unit
            }
        }
    }
}

@Composable
private fun LiveTurnProgressItem(
    statusLabel: String,
    streamingText: String,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (streamingText.isNotBlank()) {
            Markdown(
                content = streamingText,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, SubtleDivider),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = ProcessCyan,
                )
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyNovelChatState(
    novel: NovelSummary,
    onPickPrompt: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val suggestions = remember(novel.id) {
        listOf(
            "Summarize Chapter 1",
            "Inspect Chapter 1 for formatting quirks and test a cleanup regex",
            "Design a cleanup + narration pipeline for this novel",
            "Show my existing pipelines",
        )
    }

    Box(
        modifier = modifier.padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CoverThumbnail(
                title = novel.title,
                localCoverPath = novel.localCoverPath,
                modifier = Modifier.width(64.dp).height(92.dp),
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = novel.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Ask questions, read chapters, test regex rules, or build & review pipelines for this novel.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                suggestions.forEach { prompt ->
                    AssistChip(
                        onClick = { onPickPrompt(prompt) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                tint = SageGreen,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = {
                            Text(
                                text = prompt,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun NoNovelsChatPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.padding(32.dp),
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
                modifier = Modifier.size(48.dp),
            )
            Text(
                text = "No novels in your library yet",
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Import an EPUB or sync from Edge to start a novel-scoped AI chat.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ChatComposerBar(
    text: String,
    onTextChange: (String) -> Unit,
    novelTitle: String,
    isSending: Boolean,
    includeNavigationBarPadding: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(color = PitchBlack) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (includeNavigationBarPadding) Modifier.navigationBarsPadding() else Modifier)
                .imePadding(),
        ) {
            HorizontalDivider(color = SubtleDivider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextField(
                    value = text,
                    onValueChange = onTextChange,
                    placeholder = {
                        Text(
                            text = "Ask about $novelTitle…",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    maxLines = 5,
                    shape = RoundedCornerShape(22.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.weight(1f),
                )

                if (isSending) {
                    FilledIconButton(
                        onClick = onStop,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop generating")
                    }
                } else {
                    FilledIconButton(
                        onClick = onSend,
                        enabled = text.isNotBlank(),
                        shape = CircleShape,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send message")
                    }
                }
            }
        }
    }
}

@Composable
private fun RenameSessionDialog(
    initialTitle: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember(initialTitle) { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename chat") },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                label = { Text("Title") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = value.isNotBlank(),
                onClick = { onConfirm(value.trim()) },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

private fun groupSessionsByRecency(
    sessions: List<ChatSessionSummary>,
    nowSec: Long,
): List<Pair<String, List<ChatSessionSummary>>> {
    val oneDaySec = 24L * 60L * 60L
    val sevenDaysSec = 7L * oneDaySec
    val today = mutableListOf<ChatSessionSummary>()
    val recent = mutableListOf<ChatSessionSummary>()
    val older = mutableListOf<ChatSessionSummary>()
    for (s in sessions) {
        val age = (nowSec - s.updatedAt).coerceAtLeast(0L)
        when {
            age < oneDaySec -> today.add(s)
            age < sevenDaysSec -> recent.add(s)
            else -> older.add(s)
        }
    }
    return buildList {
        if (today.isNotEmpty()) add("Today" to today)
        if (recent.isNotEmpty()) add("Previous 7 days" to recent)
        if (older.isNotEmpty()) add("Older" to older)
    }
}
