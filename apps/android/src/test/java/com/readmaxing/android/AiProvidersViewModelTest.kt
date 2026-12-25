package com.readmaxing.android

import com.readmaxing.android.ui.settings.AiProvidersViewModel
import com.readmaxing.core.AiModelOption
import com.readmaxing.core.AiProviderOption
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
import com.readmaxing.core.auth.AuthState
import com.readmaxing.core.auth.AiProviderConfig
import com.readmaxing.core.chat.ChatMessageItem
import com.readmaxing.core.chat.ChatSessionSummary
import com.readmaxing.core.chat.ChatTurnProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
class AiProvidersViewModelTest {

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
    fun `loads providers, toggles enabled, and adds or removes models`() = runTest(testDispatcher) {
        val fakeLibrary = AdminFakeLibrary(
            initialProviders = mutableListOf(
                AiProviderOption(
                    id = "gemini",
                    displayName = "Google Gemini",
                    enabled = true,
                    models = listOf(AiModelOption("gemini-2.5-flash", "Gemini 2.5 Flash")),
                ),
                AiProviderOption(
                    id = "openrouter",
                    displayName = "OpenRouter",
                    enabled = false,
                    models = listOf(AiModelOption("openai/gpt-4.1-mini", "GPT-4.1 Mini")),
                ),
            ),
        )
        val vm = AiProvidersViewModel(fakeLibrary)

        vm.loadProviders()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.providers.size)
        assertFalse(vm.uiState.value.providers[1].enabled)

        vm.setProviderEnabled("openrouter", true)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.providers[1].enabled)

        vm.addModel("openrouter", "deepseek/deepseek-chat", "DeepSeek Chat")
        advanceUntilIdle()
        assertEquals(
            listOf("openai/gpt-4.1-mini", "deepseek/deepseek-chat"),
            vm.uiState.value.providers[1].models.map { it.id },
        )

        vm.deleteModel("openrouter", "openai/gpt-4.1-mini")
        advanceUntilIdle()
        assertEquals(
            listOf("deepseek/deepseek-chat"),
            vm.uiState.value.providers[1].models.map { it.id },
        )
    }
}

private class AdminFakeLibrary(
    private val initialProviders: MutableList<AiProviderOption>,
) : ReadMaxingLibrary {
    override val authState = MutableStateFlow<AuthState>(
        AuthState.Paired("https://example.workers.dev", "Admin", "ADMIN", "tok-1"),
    )
    override val activeInstanceKey = MutableStateFlow<String?>(null)
    override val defaultAiConfig = MutableStateFlow(AiProviderConfig())
    override val chatTurnProgress = MutableStateFlow<ChatTurnProgress?>(null)

    override suspend fun setDefaultAiConfig(config: AiProviderConfig) { defaultAiConfig.value = config }
    override fun observeChatSessions(novelId: String): Flow<List<ChatSessionSummary>> = MutableStateFlow(emptyList())
    override fun observeAllChatSessions(): Flow<List<ChatSessionSummary>> = MutableStateFlow(emptyList())
    override fun observeChatMessages(sessionId: String): Flow<List<ChatMessageItem>> = MutableStateFlow(emptyList())
    override suspend fun createChatSession(novelId: String, title: String) = "session"
    override suspend fun renameChatSession(sessionId: String, title: String) = Unit
    override suspend fun deleteChatSession(sessionId: String) = Unit
    override suspend fun sendChatMessage(sessionId: String, text: String) = Unit
    override suspend fun approveChatProposal(messageId: String, attachToNovelOverride: Boolean?) = Unit
    override suspend fun rejectChatProposal(messageId: String, feedback: String?) = Unit

    override fun observeInstances(): Flow<List<InstanceSummary>> = MutableStateFlow(emptyList())
    override fun observeInstance(instanceKey: String): Flow<InstanceSummary?> = MutableStateFlow(null)
    override fun observeNovels(): Flow<List<NovelSummary>> = MutableStateFlow(emptyList())
    override fun observePipelines(): Flow<List<PipelineSummary>> = MutableStateFlow(emptyList())
    override fun observeChapterList(instanceKey: String): Flow<List<ChapterListItem>> = MutableStateFlow(emptyList())
    override fun observeChapterAudioList(instanceKey: String): Flow<List<ChapterAudioItem>> = MutableStateFlow(emptyList())

    override suspend fun redeemPairingCode(serverUrl: String, pairingCode: String, deviceName: String) =
        AuthState.Paired(serverUrl, deviceName, "ADMIN", "tok-1")

    override suspend fun testConnection() = ConnectionTestResult(true, "readmaxing-edge", "Admin", "ADMIN")
    override suspend fun signOut(clearLocalCache: Boolean) = Unit
    override suspend fun syncFromEdge() = Unit
    override suspend fun syncChapterList(instanceKey: String) = Unit
    override suspend fun getChapterContent(instanceKey: String, chapterNumber: Int, forceRefresh: Boolean) =
        ChapterContent(chapterNumber, null, "", false, emptyList())

    override suspend fun saveReadingProgress(instanceKey: String, chapterNumber: Int, scrollOffset: Int, mode: ReadingMode) = Unit
    override suspend fun syncAudioIndex(instanceKey: String) = Unit
    override suspend fun ensureChapterAudioCached(instanceKey: String, chapterNumber: Int) =
        ChapterAudioItem(chapterNumber, null, false, false, null, null, 0L, null)

    override suspend fun saveAudioProgress(instanceKey: String, chapterNumber: Int, positionMs: Long) = Unit
    override suspend fun importEpub(
        inputStream: InputStream,
        simplifyHtml: Boolean,
        pipelineId: String?,
        startCursorImmediately: Boolean,
        uploadToCloud: Boolean,
        onProgress: (TransferProgress) -> Unit,
    ) = ImportResult("n1", "n1::RAW", "Book", 1, false)

    override suspend fun createInstance(
        novelId: String,
        pipelineId: String?,
        startImmediately: Boolean,
        seekChapter: Int?,
    ) = "$novelId::RAW"

    override suspend fun listStages(): List<StageSummary> = emptyList()
    override suspend fun createRegexStage(name: String, pattern: String, replacement: String, flags: String) =
        StageSummary("s1", StageType.REGEX, name)

    override suspend fun createAiStage(
        name: String,
        provider: String,
        modelName: String,
        systemPrompt: String?,
        userPromptTemplate: String,
        temperature: Double,
    ) = StageSummary("s2", StageType.AI, name)

    override suspend fun createTtsStage(
        name: String,
        engineId: String,
        modelName: String,
        sampleRateHz: Int,
        bitrateKbps: Int,
        audioFormat: String,
    ) = StageSummary("s3", StageType.TTS, name)

    override suspend fun listAiProviders(includeDisabled: Boolean): List<AiProviderOption> =
        if (includeDisabled) initialProviders.toList() else initialProviders.filter { it.enabled }

    override suspend fun setAiProviderEnabled(providerId: String, enabled: Boolean): AiProviderOption {
        val idx = initialProviders.indexOfFirst { it.id == providerId }
        val updated = initialProviders[idx].copy(enabled = enabled)
        initialProviders[idx] = updated
        return updated
    }

    override suspend fun addAiProviderModel(
        providerId: String,
        modelId: String,
        displayName: String?,
    ): AiModelOption {
        val option = AiModelOption(modelId, displayName)
        val idx = initialProviders.indexOfFirst { it.id == providerId }
        initialProviders[idx] = initialProviders[idx].copy(models = initialProviders[idx].models + option)
        return option
    }

    override suspend fun deleteAiProviderModel(providerId: String, modelId: String) {
        val idx = initialProviders.indexOfFirst { it.id == providerId }
        initialProviders[idx] = initialProviders[idx].copy(
            models = initialProviders[idx].models.filterNot { it.id == modelId },
        )
    }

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
    ) = ExportResult("Book", null, 0, 0, 0)
}
