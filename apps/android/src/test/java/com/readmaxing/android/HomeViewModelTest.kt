package com.readmaxing.android

import com.readmaxing.android.ui.home.HomeViewModel
import com.readmaxing.core.ChapterAudioItem
import com.readmaxing.core.ChapterContent
import com.readmaxing.core.ChapterListItem
import com.readmaxing.core.ConnectionTestResult
import com.readmaxing.core.ExportResult
import com.readmaxing.core.ImportResult
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.PipelineSummary
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.ReadingMode
import com.readmaxing.core.StageSummary
import com.readmaxing.core.TransferProgress
import com.readmaxing.core.auth.AuthState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {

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
    fun `observes instances and sets active instance on open`() = runTest(testDispatcher) {
        val fakeLibrary = FakeReadMaxingLibrary()
        val sample = sampleInstance("n1::p1", "Dune")
        fakeLibrary.instancesFlow.value = listOf(sample)

        val vm = HomeViewModel(fakeLibrary, autoSyncOnInit = false)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect()
        }

        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.instances.size)
        assertEquals("Dune", vm.uiState.value.instances.first().novelTitle)

        var openedKey: String? = null
        vm.openInstance("n1::p1") { openedKey = it }
        advanceUntilIdle()

        assertEquals("n1::p1", openedKey)
        assertEquals("n1::p1", fakeLibrary.activeInstanceKey.value)

        collector.cancel()
    }

    @Test
    fun `refresh surfaces error message when showError is true`() = runTest(testDispatcher) {
        val fakeLibrary = FakeReadMaxingLibrary().apply {
            syncError = IllegalStateException("Network unreachable")
        }
        val vm = HomeViewModel(fakeLibrary, autoSyncOnInit = false)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect()
        }

        vm.refresh(showError = true)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isRefreshing)
        assertEquals("Network unreachable", vm.uiState.value.userMessage)

        vm.consumeMessage()
        advanceUntilIdle()
        assertEquals(null, vm.uiState.value.userMessage)

        collector.cancel()
    }

    @Test
    fun `loadAiProviders loads catalog and surfaces failures`() = runTest(testDispatcher) {
        val fakeLibrary = FakeReadMaxingLibrary().apply {
            aiProviders = listOf(
                com.readmaxing.core.AiProviderOption(
                    id = "openai",
                    displayName = "OpenAI",
                    enabled = true,
                    models = listOf(com.readmaxing.core.AiModelOption("gpt-4.1-mini", "GPT-4.1 Mini")),
                ),
            )
        }
        val vm = HomeViewModel(fakeLibrary, autoSyncOnInit = false)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect()
        }

        vm.loadAiProviders(forceRefresh = true)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoadingAiProviders)
        assertEquals(1, vm.uiState.value.aiProviders.size)
        assertEquals("openai", vm.uiState.value.aiProviders.first().id)
        assertEquals(null, vm.uiState.value.aiProvidersError)

        fakeLibrary.aiProvidersError = IllegalStateException("Server offline")
        vm.loadAiProviders(forceRefresh = true)
        advanceUntilIdle()
        assertEquals("Server offline", vm.uiState.value.aiProvidersError)

        collector.cancel()
    }

    private fun sampleInstance(key: String, title: String) = InstanceSummary(
        instanceKey = key,
        novelId = "n1",
        novelTitle = title,
        novelAuthor = "Author",
        totalChapters = 20,
        localCoverPath = null,
        pipelineId = "p1",
        pipelineName = "Kokoro",
        cursorId = "c1",
        status = InstanceStatus.ACTIVE,
        seekChapter = 1,
        edgeCompletedChapters = 10,
        edgeInFlightChapters = 2,
        cachedTextChapters = 10,
        cachedAudioChapters = 0,
        lastReadChapter = 3,
        lastAudioChapter = null,
        lastMode = ReadingMode.TEXT,
        lastOpenedAt = null,
        updatedAt = 100L,
    )
}

private class FakeReadMaxingLibrary : ReadMaxingLibrary {
    override val authState = MutableStateFlow<AuthState>(
        AuthState.Paired("https://example.workers.dev", "Test", "ADMIN", "tok-1"),
    )
    override val activeInstanceKey = MutableStateFlow<String?>(null)
    val instancesFlow = MutableStateFlow<List<InstanceSummary>>(emptyList())
    val novelsFlow = MutableStateFlow<List<NovelSummary>>(emptyList())
    val pipelinesFlow = MutableStateFlow<List<PipelineSummary>>(emptyList())

    var syncError: Throwable? = null
    var aiProviders: List<com.readmaxing.core.AiProviderOption> = emptyList()
    var aiProvidersError: Throwable? = null

    override fun observeInstances(): Flow<List<InstanceSummary>> = instancesFlow
    override fun observeInstance(instanceKey: String): Flow<InstanceSummary?> =
        instancesFlow.map { list -> list.firstOrNull { it.instanceKey == instanceKey } }

    override fun observeNovels(): Flow<List<NovelSummary>> = novelsFlow
    override fun observePipelines(): Flow<List<PipelineSummary>> = pipelinesFlow
    override fun observeChapterList(instanceKey: String): Flow<List<ChapterListItem>> =
        MutableStateFlow(emptyList())

    override fun observeChapterAudioList(instanceKey: String): Flow<List<ChapterAudioItem>> =
        MutableStateFlow(emptyList())

    override suspend fun redeemPairingCode(
        serverUrl: String,
        pairingCode: String,
        deviceName: String,
    ): AuthState.Paired = AuthState.Paired(serverUrl, deviceName, "ADMIN", "tok-1")

    override suspend fun testConnection(): ConnectionTestResult =
        ConnectionTestResult(true, "readmaxing-edge", "Test", "ADMIN")

    override suspend fun signOut(clearLocalCache: Boolean) {
        authState.value = AuthState.Unpaired
    }

    override suspend fun syncFromEdge() {
        syncError?.let { throw it }
    }

    override suspend fun syncChapterList(instanceKey: String) = Unit

    override suspend fun getChapterContent(
        instanceKey: String,
        chapterNumber: Int,
        forceRefresh: Boolean,
    ): ChapterContent = ChapterContent(chapterNumber, "Ch $chapterNumber", "Body", true, listOf("Body"))

    override suspend fun saveReadingProgress(
        instanceKey: String,
        chapterNumber: Int,
        scrollOffset: Int,
        mode: ReadingMode,
    ) = Unit

    override suspend fun syncAudioIndex(instanceKey: String) = Unit

    override suspend fun ensureChapterAudioCached(
        instanceKey: String,
        chapterNumber: Int,
    ): ChapterAudioItem = ChapterAudioItem(chapterNumber, "Ch $chapterNumber", true, true, "/tmp/ch.opus", "opus", 100L, 1000L)

    override suspend fun saveAudioProgress(
        instanceKey: String,
        chapterNumber: Int,
        positionMs: Long,
    ) = Unit

    override suspend fun importEpub(
        inputStream: InputStream,
        simplifyHtml: Boolean,
        pipelineId: String?,
        startCursorImmediately: Boolean,
        uploadToCloud: Boolean,
        onProgress: (TransferProgress) -> Unit,
    ): ImportResult = ImportResult("n1", "n1::RAW", "Book", 1, false)

    override suspend fun createInstance(
        novelId: String,
        pipelineId: String?,
        startImmediately: Boolean,
        seekChapter: Int?,
    ): String = "$novelId::${pipelineId ?: "RAW"}"

    override suspend fun listStages(): List<StageSummary> = emptyList()

    override suspend fun createRegexStage(
        name: String,
        pattern: String,
        replacement: String,
        flags: String,
    ): StageSummary = StageSummary("s-re", com.readmaxing.core.StageType.REGEX, name)

    override suspend fun createAiStage(
        name: String,
        provider: String,
        modelName: String,
        systemPrompt: String?,
        userPromptTemplate: String,
        temperature: Double,
    ): StageSummary = StageSummary("s-ai", com.readmaxing.core.StageType.AI, name)

    override suspend fun createTtsStage(
        name: String,
        engineId: String,
        modelName: String,
        sampleRateHz: Int,
        bitrateKbps: Int,
        audioFormat: String,
    ): StageSummary = StageSummary("s-tts", com.readmaxing.core.StageType.TTS, name)

    override suspend fun listAiProviders(includeDisabled: Boolean): List<com.readmaxing.core.AiProviderOption> {
        aiProvidersError?.let { throw it }
        return aiProviders
    }

    override suspend fun setAiProviderEnabled(providerId: String, enabled: Boolean) =
        com.readmaxing.core.AiProviderOption(providerId, providerId, enabled)

    override suspend fun addAiProviderModel(
        providerId: String,
        modelId: String,
        displayName: String?,
    ) = com.readmaxing.core.AiModelOption(modelId, displayName)

    override suspend fun deleteAiProviderModel(providerId: String, modelId: String) = Unit

    override suspend fun createPipeline(
        name: String,
        description: String?,
        steps: List<StageSummary>,
    ): PipelineSummary = PipelineSummary("p-new", name, description, steps.size, 0L)

    override suspend fun setActiveInstance(instanceKey: String?) {
        activeInstanceKey.value = instanceKey
    }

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
    ): ExportResult = ExportResult("Book", "Kokoro", 1, 1, 0)

    override val defaultAiConfig = MutableStateFlow(com.readmaxing.core.auth.AiProviderConfig())
    override val chatTurnProgress = MutableStateFlow<com.readmaxing.core.chat.ChatTurnProgress?>(null)
    override suspend fun setDefaultAiConfig(config: com.readmaxing.core.auth.AiProviderConfig) {
        defaultAiConfig.value = config
    }
    override fun observeChatSessions(novelId: String) = MutableStateFlow(emptyList<com.readmaxing.core.chat.ChatSessionSummary>())
    override fun observeAllChatSessions() = MutableStateFlow(emptyList<com.readmaxing.core.chat.ChatSessionSummary>())
    override fun observeChatMessages(sessionId: String) = MutableStateFlow(emptyList<com.readmaxing.core.chat.ChatMessageItem>())
    override suspend fun createChatSession(novelId: String, title: String) = "sess-1"
    override suspend fun renameChatSession(sessionId: String, title: String) = Unit
    override suspend fun deleteChatSession(sessionId: String) = Unit
    override suspend fun sendChatMessage(sessionId: String, text: String) = Unit
    override suspend fun approveChatProposal(messageId: String, attachToNovelOverride: Boolean?) = Unit
    override suspend fun rejectChatProposal(messageId: String, feedback: String?) = Unit
}
