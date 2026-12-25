package com.readmaxing.android

import com.readmaxing.android.ui.reader.TextReaderViewModel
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class TextReaderViewModelTest {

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
    fun `selecting a chapter loads content and persists reading progress`() = runTest(testDispatcher) {
        val fake = ReaderFakeLibrary()
        val vm = TextReaderViewModel("n1::p1", fake, autoLoadOnInit = false)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect()
        }

        vm.selectChapter(3)
        advanceUntilIdle()

        assertEquals(3, vm.uiState.value.currentChapterNumber)
        assertEquals("Chapter 3 body", vm.uiState.value.loadedChapters[3]?.content)
        assertEquals(3, fake.lastSavedChapter)

        vm.setInfiniteScroll(true)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.infiniteScroll)
        assertEquals("Chapter 4 body", vm.uiState.value.loadedChapters[4]?.content)

        collector.cancel()
    }
}

private class ReaderFakeLibrary : ReadMaxingLibrary {
    override val authState = MutableStateFlow<AuthState>(AuthState.Unpaired)
    override val activeInstanceKey = MutableStateFlow<String?>("n1::p1")
    var lastSavedChapter: Int? = null

    private val instance = InstanceSummary(
        instanceKey = "n1::p1",
        novelId = "n1",
        novelTitle = "Dune",
        novelAuthor = "Frank Herbert",
        totalChapters = 10,
        localCoverPath = null,
        pipelineId = "p1",
        pipelineName = "Clean",
        cursorId = null,
        status = InstanceStatus.COMPLETED,
        seekChapter = 1,
        edgeCompletedChapters = 10,
        edgeInFlightChapters = 0,
        cachedTextChapters = 10,
        cachedAudioChapters = 0,
        lastReadChapter = 1,
        lastAudioChapter = null,
        lastMode = ReadingMode.TEXT,
        lastOpenedAt = null,
        updatedAt = 0L,
    )

    override fun observeInstances(): Flow<List<InstanceSummary>> = MutableStateFlow(listOf(instance))
    override fun observeInstance(instanceKey: String): Flow<InstanceSummary?> = MutableStateFlow(instance)
    override fun observeNovels(): Flow<List<NovelSummary>> = MutableStateFlow(emptyList())
    override fun observePipelines(): Flow<List<PipelineSummary>> = MutableStateFlow(emptyList())
    override fun observeChapterList(instanceKey: String): Flow<List<ChapterListItem>> =
        MutableStateFlow((1..10).map { ChapterListItem(it, "Title $it", true, true) })

    override fun observeChapterAudioList(instanceKey: String): Flow<List<ChapterAudioItem>> =
        MutableStateFlow(emptyList())

    override suspend fun redeemPairingCode(serverUrl: String, pairingCode: String, deviceName: String) =
        AuthState.Paired(serverUrl, deviceName, "ADMIN", "t1")

    override suspend fun testConnection() = ConnectionTestResult(true, "edge", "dev", "ADMIN")
    override suspend fun signOut(clearLocalCache: Boolean) = Unit
    override suspend fun syncFromEdge() = Unit
    override suspend fun syncChapterList(instanceKey: String) = Unit

    override suspend fun getChapterContent(
        instanceKey: String,
        chapterNumber: Int,
        forceRefresh: Boolean,
    ): ChapterContent = ChapterContent(
        chapterNumber = chapterNumber,
        title = "Title $chapterNumber",
        content = "Chapter $chapterNumber body",
        isProcessed = true,
        paragraphs = listOf("Chapter $chapterNumber body"),
    )

    override suspend fun saveReadingProgress(
        instanceKey: String,
        chapterNumber: Int,
        scrollOffset: Int,
        mode: ReadingMode,
    ) {
        lastSavedChapter = chapterNumber
    }

    override suspend fun syncAudioIndex(instanceKey: String) = Unit

    override suspend fun ensureChapterAudioCached(
        instanceKey: String,
        chapterNumber: Int,
    ): ChapterAudioItem = ChapterAudioItem(chapterNumber, "Title $chapterNumber", true, true, "/tmp/ch.opus", "opus", 100L, 1000L)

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
    ) = ImportResult("n1", "n1::p1", "Dune", 10, false)

    override suspend fun createInstance(
        novelId: String,
        pipelineId: String?,
        startImmediately: Boolean,
        seekChapter: Int?,
    ) = "n1::p1"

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

    override suspend fun listAiProviders(includeDisabled: Boolean) =
        emptyList<com.readmaxing.core.AiProviderOption>()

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
    ) = ExportResult("Dune", "Clean", 10, 10, 0)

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
