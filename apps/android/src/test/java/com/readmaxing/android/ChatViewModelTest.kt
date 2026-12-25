package com.readmaxing.android

import com.readmaxing.android.ui.chat.ChatViewModel
import com.readmaxing.core.ChapterAudioItem
import com.readmaxing.core.ChapterContent
import com.readmaxing.core.ChapterListItem
import com.readmaxing.core.ConnectionTestResult
import com.readmaxing.core.ExportResult
import com.readmaxing.core.ImportResult
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.PipelineSummary
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.ReadingMode
import com.readmaxing.core.StageSummary
import com.readmaxing.core.StageType
import com.readmaxing.core.TransferProgress
import com.readmaxing.core.auth.AiProviderConfig
import com.readmaxing.core.auth.AuthState
import com.readmaxing.core.chat.ChatMessageItem
import com.readmaxing.core.chat.ChatRole
import com.readmaxing.core.chat.ChatSessionSummary
import com.readmaxing.core.chat.ChatTurnProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `scopes chat to selected novel and auto-creates session on first send`() = runTest {
        val fake = FakeChatLibrary()
        val vm = ChatViewModel(library = fake, initialNovelId = "n2")
        val collector = launch { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals("n2", vm.uiState.value.selectedNovel?.id)
        assertTrue(vm.uiState.value.isAdmin)

        vm.sendMessage("Summarize chapter 1")
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.sessionsForNovel.size)
        val sessionId = vm.uiState.value.activeSessionId!!
        assertEquals("n2", fake.sessionsById[sessionId]?.novelId)
        assertEquals(listOf(sessionId to "Summarize chapter 1"), fake.sentMessages)

        // Switching novels clears active session and shows that novel's history.
        vm.selectNovel("n1")
        advanceUntilIdle()
        assertEquals("n1", vm.uiState.value.selectedNovel?.id)
        assertTrue(vm.uiState.value.sessionsForNovel.isEmpty())

        collector.cancel()
    }

    @Test
    fun `reflects non-admin role and forwards approve and reject actions`() = runTest {
        val fake = FakeChatLibrary().apply {
            authState.value = AuthState.Paired("https://edge.test", "Reader", "USER", "tok-2")
        }
        val vm = ChatViewModel(library = fake, initialNovelId = "n1")
        val collector = launch { vm.uiState.collect {} }
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isAdmin)

        vm.approveProposal(messageId = "msg-prop-1", attachToNovelOverride = true)
        vm.rejectProposal(messageId = "msg-prop-2", feedback = "Skip TTS")
        advanceUntilIdle()

        assertEquals(listOf("msg-prop-1" to true), fake.approvedProposals)
        assertEquals(listOf("msg-prop-2" to "Skip TTS"), fake.rejectedProposals)

        collector.cancel()
    }
}

private class FakeChatLibrary : ReadMaxingLibrary {
    override val authState = MutableStateFlow<AuthState>(
        AuthState.Paired("https://edge.test", "Pixel", "ADMIN", "tok-1"),
    )
    override val activeInstanceKey = MutableStateFlow<String?>(null)
    override val defaultAiConfig = MutableStateFlow(AiProviderConfig())
    override val chatTurnProgress = MutableStateFlow<ChatTurnProgress?>(null)
    override suspend fun listAiProviders(includeDisabled: Boolean) = emptyList<com.readmaxing.core.AiProviderOption>()
    override suspend fun setAiProviderEnabled(providerId: String, enabled: Boolean) = com.readmaxing.core.AiProviderOption(providerId, providerId, enabled)
    override suspend fun addAiProviderModel(providerId: String, modelId: String, displayName: String?) = com.readmaxing.core.AiModelOption(modelId, displayName)
    override suspend fun deleteAiProviderModel(providerId: String, modelId: String) = Unit

    private val novels = MutableStateFlow(
        listOf(
            NovelSummary("n1", "Alice in Wonderland", "Lewis Carroll", 12, null, 100L),
            NovelSummary("n2", "Dune", "Frank Herbert", 48, null, 200L),
        ),
    )

    val sessionsById = linkedMapOf<String, ChatSessionSummary>()
    private val sessionsFlow = MutableStateFlow<List<ChatSessionSummary>>(emptyList())
    private val messagesFlow = MutableStateFlow<Map<String, List<ChatMessageItem>>>(emptyMap())

    val sentMessages = mutableListOf<Pair<String, String>>()
    val approvedProposals = mutableListOf<Pair<String, Boolean?>>()
    val rejectedProposals = mutableListOf<Pair<String, String?>>()

    override fun observeNovels(): Flow<List<NovelSummary>> = novels
    override fun observeInstances(): Flow<List<InstanceSummary>> = MutableStateFlow(emptyList())
    override fun observeInstance(instanceKey: String): Flow<InstanceSummary?> = MutableStateFlow(null)
    override fun observePipelines(): Flow<List<PipelineSummary>> = MutableStateFlow(emptyList())
    override fun observeChapterList(instanceKey: String): Flow<List<ChapterListItem>> = MutableStateFlow(emptyList())
    override fun observeChapterAudioList(instanceKey: String): Flow<List<ChapterAudioItem>> = MutableStateFlow(emptyList())

    override fun observeChatSessions(novelId: String): Flow<List<ChatSessionSummary>> =
        sessionsFlow.map { list -> list.filter { it.novelId == novelId } }

    override fun observeAllChatSessions(): Flow<List<ChatSessionSummary>> = sessionsFlow

    override fun observeChatMessages(sessionId: String): Flow<List<ChatMessageItem>> =
        messagesFlow.map { it[sessionId].orEmpty() }

    override suspend fun createChatSession(novelId: String, title: String): String {
        val id = "sess-${sessionsById.size + 1}"
        val novel = novels.value.first { it.id == novelId }
        val summary = ChatSessionSummary(
            id = id,
            novelId = novelId,
            novelTitle = novel.title,
            localCoverPath = novel.localCoverPath,
            title = title,
            messageCount = 0,
            createdAt = 1000L,
            updatedAt = 1000L,
        )
        sessionsById[id] = summary
        sessionsFlow.value = sessionsById.values.toList()
        return id
    }

    override suspend fun renameChatSession(sessionId: String, title: String) {
        val existing = sessionsById[sessionId] ?: return
        sessionsById[sessionId] = existing.copy(title = title)
        sessionsFlow.value = sessionsById.values.toList()
    }

    override suspend fun deleteChatSession(sessionId: String) {
        sessionsById.remove(sessionId)
        sessionsFlow.value = sessionsById.values.toList()
    }

    override suspend fun sendChatMessage(sessionId: String, text: String) {
        sentMessages.add(sessionId to text)
        val current = messagesFlow.value[sessionId].orEmpty()
        messagesFlow.value = messagesFlow.value + (
            sessionId to (current + ChatMessageItem("m-${current.size + 1}", sessionId, ChatRole.USER, text))
        )
    }

    override suspend fun approveChatProposal(messageId: String, attachToNovelOverride: Boolean?) {
        approvedProposals.add(messageId to attachToNovelOverride)
    }

    override suspend fun rejectChatProposal(messageId: String, feedback: String?) {
        rejectedProposals.add(messageId to feedback)
    }

    override suspend fun setDefaultAiConfig(config: AiProviderConfig) {
        defaultAiConfig.value = config
    }

    override suspend fun redeemPairingCode(serverUrl: String, pairingCode: String, deviceName: String) =
        AuthState.Paired(serverUrl, deviceName, "ADMIN", "tok-1")
    override suspend fun testConnection() = ConnectionTestResult(true, "readmaxing-edge", "Pixel", "ADMIN")
    override suspend fun signOut(clearLocalCache: Boolean) = Unit
    override suspend fun syncFromEdge() = Unit
    override suspend fun syncChapterList(instanceKey: String) = Unit
    override suspend fun getChapterContent(instanceKey: String, chapterNumber: Int, forceRefresh: Boolean) =
        ChapterContent(chapterNumber, "Ch $chapterNumber", "Text", true, listOf("Text"))
    override suspend fun saveReadingProgress(instanceKey: String, chapterNumber: Int, scrollOffset: Int, mode: ReadingMode) = Unit
    override suspend fun syncAudioIndex(instanceKey: String) = Unit
    override suspend fun ensureChapterAudioCached(instanceKey: String, chapterNumber: Int) =
        ChapterAudioItem(chapterNumber, "Ch $chapterNumber", false, false, null, null, 0L, null)
    override suspend fun saveAudioProgress(instanceKey: String, chapterNumber: Int, positionMs: Long) = Unit
    override suspend fun importEpub(
        inputStream: InputStream,
        simplifyHtml: Boolean,
        pipelineId: String?,
        startCursorImmediately: Boolean,
        uploadToCloud: Boolean,
        onProgress: (TransferProgress) -> Unit,
    ) = ImportResult("n1", "n1::RAW", "Book", 1, false)
    override suspend fun createInstance(novelId: String, pipelineId: String?, startImmediately: Boolean, seekChapter: Int?) =
        "$novelId::RAW"
    override suspend fun listStages(): List<StageSummary> = emptyList()
    override suspend fun createRegexStage(name: String, pattern: String, replacement: String, flags: String) =
        StageSummary("s-re", StageType.REGEX, name)
    override suspend fun createAiStage(
        name: String,
        provider: String,
        modelName: String,
        systemPrompt: String?,
        userPromptTemplate: String,
        temperature: Double,
    ) = StageSummary("s-ai", StageType.AI, name)
    override suspend fun createTtsStage(
        name: String,
        engineId: String,
        modelName: String,
        sampleRateHz: Int,
        bitrateKbps: Int,
        audioFormat: String,
    ) = StageSummary("s-tts", StageType.TTS, name)
    override suspend fun createPipeline(name: String, description: String?, steps: List<StageSummary>) =
        PipelineSummary("p1", name, description, steps.size, 0L)
    override suspend fun setActiveInstance(instanceKey: String?) = Unit
    override suspend fun setNovelCover(novelId: String, inputStream: InputStream, mediaType: String?) = Unit
    override suspend fun clearNovelCover(novelId: String) = Unit
    override suspend fun startOrResumeCursor(instanceKey: String) = Unit
    override suspend fun stopCursor(instanceKey: String) = Unit
    override suspend fun removeInstance(instanceKey: String, deleteEdgeCursor: Boolean) = Unit
    override suspend fun deleteNovelFromServer(novelId: String) = Unit
    override suspend fun exportInstanceAsEpub(
        instanceKey: String,
        outputStream: OutputStream,
        onProgress: (TransferProgress) -> Unit,
    ) = ExportResult("Book", null, 1, 1, 0)
}
