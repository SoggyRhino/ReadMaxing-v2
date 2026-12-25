package com.readmaxing.android.ui.chat

import com.readmaxing.core.runCatchingCancellable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.auth.AiProviderConfig
import com.readmaxing.core.auth.AuthState
import com.readmaxing.core.chat.ChatMessageItem
import com.readmaxing.core.chat.ChatSessionSummary
import com.readmaxing.core.chat.ChatTurnProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatUiState(
    val novels: List<NovelSummary> = emptyList(),
    val selectedNovel: NovelSummary? = null,
    val sessionsForNovel: List<ChatSessionSummary> = emptyList(),
    val activeSessionId: String? = null,
    val messages: List<ChatMessageItem> = emptyList(),
    val aiConfig: AiProviderConfig = AiProviderConfig(),
    val isAdmin: Boolean = false,
    val isSending: Boolean = false,
    val turnProgress: ChatTurnProgress? = null,
    val errorMessage: String? = null,
) {
    val activeSession: ChatSessionSummary?
        get() = sessionsForNovel.firstOrNull { it.id == activeSessionId }
}

private data class ChatLocalState(
    val isSending: Boolean = false,
    val errorMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val library: ReadMaxingLibrary,
    initialNovelId: String? = null,
) : ViewModel() {

    private val selectedNovelIdFlow = MutableStateFlow(initialNovelId)
    private val activeSessionIdFlow = MutableStateFlow<String?>(null)
    private val localState = MutableStateFlow(ChatLocalState())
    private var activeSendJob: Job? = null

    private val resolvedNovelFlow: StateFlow<NovelSummary?> = combine(
        library.observeNovels(),
        selectedNovelIdFlow,
    ) { novels, requestedId ->
        if (requestedId != null) {
            novels.firstOrNull { it.id == requestedId } ?: novels.firstOrNull()
        } else {
            novels.firstOrNull()
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = null,
    )

    private val sessionsForNovelFlow: StateFlow<List<ChatSessionSummary>> =
        resolvedNovelFlow.flatMapLatest { novel ->
            if (novel == null) flowOf(emptyList()) else library.observeChatSessions(novel.id)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

    private val resolvedSessionIdFlow: StateFlow<String?> = combine(
        sessionsForNovelFlow,
        activeSessionIdFlow,
    ) { sessions, requestedSessionId ->
        if (requestedSessionId != null && sessions.any { it.id == requestedSessionId }) {
            requestedSessionId
        } else {
            sessions.firstOrNull()?.id
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = null,
    )

    private val messagesFlow: StateFlow<List<ChatMessageItem>> =
        resolvedSessionIdFlow.flatMapLatest { sessionId ->
            if (sessionId == null) flowOf(emptyList()) else library.observeChatMessages(sessionId)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

    private data class CoreChatSnapshot(
        val novels: List<NovelSummary>,
        val selectedNovel: NovelSummary?,
        val sessions: List<ChatSessionSummary>,
        val activeSessionId: String?,
        val messages: List<ChatMessageItem>,
    )

    private val coreSnapshotFlow = combine(
        library.observeNovels(),
        resolvedNovelFlow,
        sessionsForNovelFlow,
        resolvedSessionIdFlow,
        messagesFlow,
    ) { novels, selectedNovel, sessions, activeSessionId, messages ->
        CoreChatSnapshot(
            novels = novels,
            selectedNovel = selectedNovel,
            sessions = sessions,
            activeSessionId = activeSessionId,
            messages = messages,
        )
    }

    val uiState: StateFlow<ChatUiState> = combine(
        coreSnapshotFlow,
        library.defaultAiConfig,
        library.authState,
        library.chatTurnProgress,
        localState,
    ) { core, aiConfig, auth, progress, local ->
        val scopedProgress = progress?.takeIf { it.sessionId == core.activeSessionId }
        ChatUiState(
            novels = core.novels,
            selectedNovel = core.selectedNovel,
            sessionsForNovel = core.sessions,
            activeSessionId = core.activeSessionId,
            messages = core.messages,
            aiConfig = aiConfig,
            isAdmin = (auth as? AuthState.Paired)?.role.equals("ADMIN", ignoreCase = true),
            isSending = local.isSending || scopedProgress != null,
            turnProgress = scopedProgress,
            errorMessage = local.errorMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ChatUiState(),
    )

    fun selectNovel(novelId: String) {
        if (selectedNovelIdFlow.value == novelId) return
        cancelActiveTurn()
        selectedNovelIdFlow.value = novelId
        activeSessionIdFlow.value = null
        localState.update { it.copy(errorMessage = null) }
    }

    fun selectSession(sessionId: String) {
        if (activeSessionIdFlow.value == sessionId) return
        activeSessionIdFlow.value = sessionId
        localState.update { it.copy(errorMessage = null) }
    }

    fun startNewChat() {
        val novelId = uiState.value.selectedNovel?.id ?: return
        cancelActiveTurn()
        viewModelScope.launch {
            runCatchingCancellable { library.createChatSession(novelId = novelId) }
                .onSuccess { newId ->
                    activeSessionIdFlow.value = newId
                    localState.update { it.copy(errorMessage = null) }
                }
                .onFailure { err ->
                    localState.update { it.copy(errorMessage = err.message ?: "Could not start new chat") }
                }
        }
    }

    fun renameSession(sessionId: String, newTitle: String) {
        viewModelScope.launch {
            runCatchingCancellable { library.renameChatSession(sessionId, newTitle) }
                .onFailure { err ->
                    localState.update { it.copy(errorMessage = err.message ?: "Failed to rename chat") }
                }
        }
    }

    fun deleteSession(sessionId: String) {
        if (activeSessionIdFlow.value == sessionId) {
            cancelActiveTurn()
            activeSessionIdFlow.value = null
        }
        viewModelScope.launch {
            runCatchingCancellable { library.deleteChatSession(sessionId) }
                .onFailure { err ->
                    localState.update { it.copy(errorMessage = err.message ?: "Failed to delete chat") }
                }
        }
    }

    fun sendMessage(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || localState.value.isSending) return
        val novelId = uiState.value.selectedNovel?.id ?: return

        activeSendJob = viewModelScope.launch {
            localState.update { it.copy(isSending = true, errorMessage = null) }
            try {
                val sessionId = uiState.value.activeSessionId
                    ?: library.createChatSession(novelId = novelId).also { createdId ->
                        activeSessionIdFlow.value = createdId
                    }
                library.sendChatMessage(sessionId = sessionId, text = clean)
            } catch (_: CancellationException) {
                // User cancelled turn cleanly.
            } catch (err: Exception) {
                localState.update {
                    it.copy(errorMessage = err.message ?: "Failed to get response from AI")
                }
            } finally {
                localState.update { it.copy(isSending = false) }
            }
        }
    }

    fun cancelActiveTurn() {
        activeSendJob?.cancel()
        activeSendJob = null
        localState.update { it.copy(isSending = false) }
    }

    fun approveProposal(messageId: String, attachToNovelOverride: Boolean? = null) {
        viewModelScope.launch {
            runCatchingCancellable {
                library.approveChatProposal(
                    messageId = messageId,
                    attachToNovelOverride = attachToNovelOverride,
                )
            }.onFailure { err ->
                localState.update {
                    it.copy(errorMessage = err.message ?: "Approval failed")
                }
            }
        }
    }

    fun rejectProposal(messageId: String, feedback: String? = null) {
        viewModelScope.launch {
            if (!feedback.isNullOrBlank()) {
                localState.update { it.copy(isSending = true, errorMessage = null) }
            }
            try {
                library.rejectChatProposal(messageId = messageId, feedback = feedback)
            } catch (_: CancellationException) {
                // Cancelled cleanly.
            } catch (err: Exception) {
                localState.update {
                    it.copy(errorMessage = err.message ?: "Failed to reject proposal")
                }
            } finally {
                localState.update { it.copy(isSending = false) }
            }
        }
    }

    fun consumeError() {
        localState.update { it.copy(errorMessage = null) }
    }

    companion object {
        fun factory(
            library: ReadMaxingLibrary,
            initialNovelId: String? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                ChatViewModel(library = library, initialNovelId = initialNovelId) as T
        }
    }
}
