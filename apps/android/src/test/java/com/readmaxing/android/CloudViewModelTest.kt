package com.readmaxing.android

import com.readmaxing.android.ui.cloud.CloudViewModel
import com.readmaxing.android.ui.cloud.UsageMetricKind
import com.readmaxing.core.AiUsage
import com.readmaxing.core.AuthTokenInfo
import com.readmaxing.core.ChapterAudioItem
import com.readmaxing.core.ChapterContent
import com.readmaxing.core.ChapterListItem
import com.readmaxing.core.CloudCursorsSnapshot
import com.readmaxing.core.CloudOverview
import com.readmaxing.core.CloudRange
import com.readmaxing.core.CloudStorage
import com.readmaxing.core.CloudUsage
import com.readmaxing.core.CloudWorkers
import com.readmaxing.core.ConnectionTestResult
import com.readmaxing.core.D1RowCounts
import com.readmaxing.core.ExportResult
import com.readmaxing.core.ImportResult
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.LocalStorageStats
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.PairingCode
import com.readmaxing.core.PipelineSummary
import com.readmaxing.core.PurgeExpiredResult
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.ReadingMode
import com.readmaxing.core.RecentActivityItem
import com.readmaxing.core.StageSummary
import com.readmaxing.core.StageType
import com.readmaxing.core.TransferProgress
import com.readmaxing.core.UsageDataPoint
import com.readmaxing.core.UsageMetricSeries
import com.readmaxing.core.WorkFailure
import com.readmaxing.core.WorkerNode
import com.readmaxing.core.auth.AuthState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class CloudViewModelTest {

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
    fun `switches time range and metric selector cleanly`() = runTest(testDispatcher) {
        val fake = FakeCloudLibrary()
        val vm = CloudViewModel(fake, autoLoadOnInit = false)

        vm.refresh()
        advanceUntilIdle()

        assertEquals(CloudRange.HOURS_24, vm.uiState.value.selectedRange)
        assertEquals(120L, vm.uiState.value.activeUsageSeries?.total)

        vm.selectUsageMetric(UsageMetricKind.D1_WRITES)
        assertEquals(UsageMetricKind.D1_WRITES, vm.uiState.value.selectedUsageMetric)
        assertEquals(450L, vm.uiState.value.activeUsageSeries?.total)

        vm.selectRange(CloudRange.DAYS_7)
        advanceUntilIdle()

        assertEquals(CloudRange.DAYS_7, vm.uiState.value.selectedRange)
        assertEquals(CloudRange.DAYS_7, fake.lastUsageRange)
        assertEquals(CloudRange.DAYS_7, fake.lastAiRange)
        assertEquals(900L, vm.uiState.value.activeUsageSeries?.total)
    }

    @Test
    fun `partial failure in usage endpoint still renders workers, storage, and local cache`() = runTest(testDispatcher) {
        val fake = FakeCloudLibrary().apply {
            usageError = IllegalStateException("Cloudflare GraphQL timeout")
        }
        val vm = CloudViewModel(fake, autoLoadOnInit = false)

        vm.refresh()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("Cloudflare GraphQL timeout", state.usageError)
        assertNull(state.usage)
        assertNotNull(state.workers)
        assertEquals(1, state.workers?.workers?.size)
        assertNotNull(state.storage)
        assertNotNull(state.localStorage)
        assertEquals(42L, state.healthLatencyMs)
    }

    @Test
    fun `retries failed chapters individually and clears AI cache`() = runTest(testDispatcher) {
        val fake = FakeCloudLibrary()
        val vm = CloudViewModel(fake, autoLoadOnInit = false)

        vm.refresh()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.overview?.failuresCount)

        vm.openFailuresSheet()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.showFailuresSheet)
        assertEquals(2, vm.uiState.value.failures.size)

        vm.retryFailure("fail-1")
        advanceUntilIdle()
        assertEquals(listOf("fail-1"), fake.retriedFailureIds)
        assertEquals(1, vm.uiState.value.failures.size)
        assertEquals(1, vm.uiState.value.overview?.failuresCount)

        vm.retryAllFailures()
        advanceUntilIdle()
        assertEquals(0, vm.uiState.value.failures.size)
        assertEquals(0, vm.uiState.value.overview?.failuresCount)

        vm.clearAiCache()
        advanceUntilIdle()
        assertEquals(1, fake.clearAiCacheCalls)
        assertEquals(0, vm.uiState.value.aiUsage?.cacheEntryCount)
    }
}

private class FakeCloudLibrary : ReadMaxingLibrary {
    override val authState = MutableStateFlow<AuthState>(
        AuthState.Paired("https://edge.example", "Pixel", "ADMIN", "tok-admin"),
    )
    override val activeInstanceKey = MutableStateFlow<String?>(null)
    override val defaultAiConfig = MutableStateFlow(com.readmaxing.core.auth.AiProviderConfig())
    override val chatTurnProgress = MutableStateFlow<com.readmaxing.core.chat.ChatTurnProgress?>(null)
    override suspend fun setDefaultAiConfig(config: com.readmaxing.core.auth.AiProviderConfig) { defaultAiConfig.value = config }
    override fun observeChatSessions(novelId: String) = MutableStateFlow(emptyList<com.readmaxing.core.chat.ChatSessionSummary>())
    override fun observeAllChatSessions() = MutableStateFlow(emptyList<com.readmaxing.core.chat.ChatSessionSummary>())
    override fun observeChatMessages(sessionId: String) = MutableStateFlow(emptyList<com.readmaxing.core.chat.ChatMessageItem>())
    override suspend fun createChatSession(novelId: String, title: String) = "session"
    override suspend fun renameChatSession(sessionId: String, title: String) = Unit
    override suspend fun deleteChatSession(sessionId: String) = Unit
    override suspend fun sendChatMessage(sessionId: String, text: String) = Unit
    override suspend fun approveChatProposal(messageId: String, attachToNovelOverride: Boolean?) = Unit
    override suspend fun rejectChatProposal(messageId: String, feedback: String?) = Unit
    override suspend fun listAiProviders(includeDisabled: Boolean) = emptyList<com.readmaxing.core.AiProviderOption>()
    override suspend fun setAiProviderEnabled(providerId: String, enabled: Boolean) = com.readmaxing.core.AiProviderOption(providerId, providerId, enabled)
    override suspend fun addAiProviderModel(providerId: String, modelId: String, displayName: String?) = com.readmaxing.core.AiModelOption(modelId, displayName)
    override suspend fun deleteAiProviderModel(providerId: String, modelId: String) = Unit

    var usageError: Throwable? = null
    var lastUsageRange: CloudRange? = null
    var lastAiRange: CloudRange? = null
    var clearAiCacheCalls: Int = 0
    var aiCacheEntries: Int = 25
    val retriedFailureIds = mutableListOf<String>()
    private val mutableFailures = mutableListOf(
        WorkFailure("fail-1", "n1", "Dune", "p1", "Main", 3, "Ch 3", "TTS", 2, "Crash", 3, 1700000000L),
        WorkFailure("fail-2", "n1", "Dune", "p1", "Main", 4, "Ch 4", "AI", 1, "Timeout", 3, 1700000010L),
    )

    override suspend fun pingHealthLatencyMs(): Long = 42L

    override suspend fun getCloudOverview(range: CloudRange): CloudOverview = CloudOverview(
        serverTime = 1700000100L,
        cronFeeder = null,
        workersOnline = 1,
        workersProcessing = 0,
        workersTotal = 1,
        avgChapterMs = 15_000L,
        activeCursors = 1,
        pendingCursors = 0,
        inFlight = 4,
        windowSize = 25,
        failuresCount = mutableFailures.size,
        novelsCount = 3,
        chaptersCount = 120,
        pipelinesCount = 1,
        stagesCount = 3,
        tokensCount = 2,
    )

    override suspend fun getCloudUsage(range: CloudRange, refresh: Boolean): CloudUsage {
        lastUsageRange = range
        usageError?.let { throw it }
        val multiplier = if (range == CloudRange.DAYS_7) 2L else 1L
        return CloudUsage(
            range = range,
            bucketInterval = if (range == CloudRange.HOURS_24) "hour" else "day",
            source = "cloudflare_graphql",
            analyticsConfigured = true,
            warning = null,
            workers = UsageMetricSeries(120L * multiplier, "requests", "errors", "0 errors", listOf(UsageDataPoint(1700000000L, 120L * multiplier, 0L))),
            d1Writes = UsageMetricSeries(450L * multiplier, "rows written", null, null, listOf(UsageDataPoint(1700000000L, 450L * multiplier))),
            d1Reads = UsageMetricSeries(1200L * multiplier, "rows read", null, null, emptyList()),
            queues = UsageMetricSeries(30L * multiplier, "ops", null, null, emptyList()),
            r2Ops = UsageMetricSeries(80L * multiplier, "ops", null, null, emptyList()),
        )
    }

    override suspend fun getCloudWorkers(): CloudWorkers = CloudWorkers(
        workers = listOf(
            WorkerNode(
                tokenId = "tok-w1",
                name = "oracle-arm-1",
                online = true,
                state = "IDLE",
                uptimeSeconds = 3600L,
                chaptersCompleted = 10,
                chaptersFailed = 0,
                chaptersLast24h = 10,
                avgChapterMs = 15_000L,
                recentAvgChapterMs = 14_500L,
                lastChapterDurationMs = 14_000L,
                chaptersPerHour = 10.0,
                cpuCores = 4,
                cpuPercent = 12.5,
                memoryUsedMb = 1024,
                memoryTotalMb = 24000,
                loadedModels = listOf("kokoro:kokoro-v1.0"),
                hostname = "oracle-vm",
                platform = "Linux",
                arch = "aarch64",
                pythonVersion = "3.12.8",
                workerVersion = "0.1.0",
                startedAt = 1699996500L,
                lastHeartbeatAt = 1700000090L,
                lastCompletedAt = 1700000050L,
                currentJob = null,
            ),
        ),
        onlineThresholdSeconds = 90,
        serverTime = 1700000100L,
    )

    override suspend fun getCloudAiUsage(range: CloudRange): AiUsage {
        lastAiRange = range
        return AiUsage(
            range = range,
            totalRequests = 10,
            cachedRequests = 6,
            uncachedRequests = 4,
            errorCount = 0,
            cacheHitRate = 0.6,
            inputTokens = 10_000L,
            outputTokens = 2_000L,
            totalTokens = 12_000L,
            avgLatencyMs = 800L,
            estimatedCostUsd = 0.01,
            byModel = emptyList(),
            cacheEntryCount = aiCacheEntries,
            cacheTotalBytes = aiCacheEntries * 1024L,
            cacheTopNovels = emptyList(),
        )
    }

    override suspend fun getCloudStorage(): CloudStorage = CloudStorage(
        r2TotalBytes = 5_000_000L,
        r2ObjectCount = 20,
        r2Expiring7dCount = 0,
        r2Expiring7dBytes = 0L,
        r2ExpiredPendingCount = 0,
        r2ByFormat = emptyList(),
        r2TopNovels = emptyList(),
        d1FileSizeBytes = 2_000_000L,
        d1ChaptersTextBytes = 500_000L,
        d1AiCacheBytes = 25_000L,
        d1RowCounts = D1RowCounts(3, 120, 20, 20, 2, aiCacheEntries, 10, 1, 1, 2),
    )

    override suspend fun getLocalStorageStats(): LocalStorageStats =
        LocalStorageStats(audioBytes = 1_000_000L, audioFileCount = 4, coverBytes = 120_000L, coverFileCount = 3)

    override suspend fun getRecentActivity(limit: Int): List<RecentActivityItem> = emptyList()

    override suspend fun listCloudCursors(): CloudCursorsSnapshot =
        CloudCursorsSnapshot(emptyList(), 10, 25, 4)

    override suspend fun listStages(): List<StageSummary> = emptyList()

    override suspend fun listFailures(): List<WorkFailure> = mutableFailures.toList()

    override suspend fun retryFailure(failureId: String) {
        retriedFailureIds.add(failureId)
        mutableFailures.removeAll { it.id == failureId }
    }

    override suspend fun retryAllFailures(failures: List<WorkFailure>): Int {
        val count = mutableFailures.size
        mutableFailures.clear()
        return count
    }

    override suspend fun clearAiCache(all: Boolean, novelId: String?, aiStageId: String?): Int {
        clearAiCacheCalls++
        val prev = aiCacheEntries
        aiCacheEntries = 0
        return prev
    }

    override suspend fun purgeExpiredEdgeStorage(): PurgeExpiredResult = PurgeExpiredResult(0, 0, 0)
    override suspend fun listTokens(): List<AuthTokenInfo> = emptyList()
    override suspend fun createPairingCode(role: String, label: String?): PairingCode =
        PairingCode("ABCD-EFGH", role, label, 1700000400L, 300)

    override fun observeInstances(): Flow<List<InstanceSummary>> = MutableStateFlow(emptyList())
    override fun observeInstance(instanceKey: String): Flow<InstanceSummary?> = MutableStateFlow(null)
    override fun observeNovels(): Flow<List<NovelSummary>> = MutableStateFlow(emptyList())
    override fun observePipelines(): Flow<List<PipelineSummary>> = MutableStateFlow(emptyList())
    override fun observeChapterList(instanceKey: String): Flow<List<ChapterListItem>> = MutableStateFlow(emptyList())
    override fun observeChapterAudioList(instanceKey: String): Flow<List<ChapterAudioItem>> = MutableStateFlow(emptyList())
    override suspend fun redeemPairingCode(serverUrl: String, pairingCode: String, deviceName: String) =
        AuthState.Paired(serverUrl, deviceName, "ADMIN", "t1")
    override suspend fun testConnection() = ConnectionTestResult(true, "edge", "dev", "ADMIN")
    override suspend fun signOut(clearLocalCache: Boolean) = Unit
    override suspend fun syncFromEdge() = Unit
    override suspend fun syncChapterList(instanceKey: String) = Unit
    override suspend fun getChapterContent(instanceKey: String, chapterNumber: Int, forceRefresh: Boolean) =
        ChapterContent(chapterNumber, null, "", true, emptyList())
    override suspend fun saveReadingProgress(instanceKey: String, chapterNumber: Int, scrollOffset: Int, mode: ReadingMode) = Unit
    override suspend fun syncAudioIndex(instanceKey: String) = Unit
    override suspend fun ensureChapterAudioCached(instanceKey: String, chapterNumber: Int) =
        ChapterAudioItem(chapterNumber, null, false, false, null, null, 0L, null)
    override suspend fun saveAudioProgress(instanceKey: String, chapterNumber: Int, positionMs: Long) = Unit
    override suspend fun importEpub(inputStream: InputStream, simplifyHtml: Boolean, pipelineId: String?, startCursorImmediately: Boolean, uploadToCloud: Boolean, onProgress: (TransferProgress) -> Unit) =
        ImportResult("n1", "n1::RAW", "Book", 1, false)
    override suspend fun createInstance(novelId: String, pipelineId: String?, startImmediately: Boolean, seekChapter: Int?) = "n1::RAW"
    override suspend fun createRegexStage(name: String, pattern: String, replacement: String, flags: String) = StageSummary("s1", StageType.REGEX, name)
    override suspend fun createAiStage(name: String, provider: String, modelName: String, systemPrompt: String?, userPromptTemplate: String, temperature: Double) = StageSummary("s2", StageType.AI, name)
    override suspend fun createTtsStage(name: String, engineId: String, modelName: String, sampleRateHz: Int, bitrateKbps: Int, audioFormat: String) = StageSummary("s3", StageType.TTS, name)
    override suspend fun createPipeline(name: String, description: String?, steps: List<StageSummary>) = PipelineSummary("p1", name, description, steps.size, 0L)
    override suspend fun setActiveInstance(instanceKey: String?) = Unit
    override suspend fun setNovelCover(novelId: String, inputStream: InputStream, mediaType: String?) = Unit
    override suspend fun clearNovelCover(novelId: String) = Unit
    override suspend fun startOrResumeCursor(instanceKey: String) = Unit
    override suspend fun stopCursor(instanceKey: String) = Unit
    override suspend fun removeInstance(instanceKey: String, deleteEdgeCursor: Boolean) = Unit
    override suspend fun deleteNovelFromServer(novelId: String) = Unit
    override suspend fun exportInstanceAsEpub(instanceKey: String, outputStream: OutputStream, onProgress: (TransferProgress) -> Unit) =
        ExportResult("Book", null, 1, 1, 0)
}
