package com.readmaxing.core

enum class CloudRange(val apiValue: String, val label: String) {
    HOURS_24("24h", "24h"),
    DAYS_7("7d", "7d"),
    DAYS_30("30d", "30d"),
}

data class CronFeederStatus(
    val cron: String,
    val ranAt: Long,
    val activeCursorId: String?,
    val activeCursorStatus: String?,
    val dispatchedCount: Int,
    val inFlight: Int,
    val windowSize: Int,
    val expiredAudioPurged: Int,
    val expiredPairingCodesPurged: Int,
    val aiEventsPruned: Int,
)

data class CloudOverview(
    val serverTime: Long,
    val cronFeeder: CronFeederStatus?,
    val workersOnline: Int,
    val workersProcessing: Int,
    val workersTotal: Int,
    val avgChapterMs: Long?,
    val activeCursors: Int,
    val pendingCursors: Int,
    val inFlight: Int,
    val windowSize: Int,
    val failuresCount: Int,
    val novelsCount: Int,
    val chaptersCount: Int,
    val pipelinesCount: Int,
    val stagesCount: Int,
    val tokensCount: Int,
)

data class UsageDataPoint(
    val ts: Long,
    val value: Long,
    val secondary: Long? = null,
)

data class UsageMetricSeries(
    val total: Long,
    val unit: String,
    val secondaryLabel: String?,
    val secondaryValue: String?,
    val points: List<UsageDataPoint>,
)

data class CloudUsage(
    val range: CloudRange,
    val bucketInterval: String,
    val source: String,
    val analyticsConfigured: Boolean,
    val warning: String?,
    val workers: UsageMetricSeries,
    val d1Writes: UsageMetricSeries,
    val d1Reads: UsageMetricSeries,
    val queues: UsageMetricSeries,
    val r2Ops: UsageMetricSeries,
) {
    val isFallback: Boolean get() = source != "cloudflare_graphql"
}

data class WorkerCurrentJob(
    val novelId: String,
    val novelTitle: String?,
    val pipelineId: String,
    val pipelineName: String?,
    val chapterNumber: Int,
    val stageType: String?,
    val startedAt: Long?,
)

data class WorkerNode(
    val tokenId: String,
    val name: String,
    val online: Boolean,
    val state: String,
    val uptimeSeconds: Long,
    val chaptersCompleted: Int,
    val chaptersFailed: Int,
    val chaptersLast24h: Int,
    val avgChapterMs: Long?,
    val recentAvgChapterMs: Long?,
    val lastChapterDurationMs: Long?,
    val chaptersPerHour: Double,
    val cpuCores: Int?,
    val cpuPercent: Double?,
    val memoryUsedMb: Int?,
    val memoryTotalMb: Int?,
    val loadedModels: List<String>,
    val hostname: String?,
    val platform: String?,
    val arch: String?,
    val pythonVersion: String?,
    val workerVersion: String?,
    val startedAt: Long,
    val lastHeartbeatAt: Long,
    val lastCompletedAt: Long?,
    val currentJob: WorkerCurrentJob?,
)

data class CloudWorkers(
    val workers: List<WorkerNode>,
    val onlineThresholdSeconds: Int,
    val serverTime: Long,
)

data class AiModelBreakdown(
    val provider: String,
    val model: String,
    val requests: Int,
    val cachedRequests: Int,
    val errorCount: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val totalTokens: Long,
    val avgLatencyMs: Long?,
    val estimatedCostUsd: Double?,
)

data class AiCacheNovelEntry(
    val novelId: String,
    val novelTitle: String,
    val entryCount: Int,
    val totalBytes: Long,
)

data class AiUsage(
    val range: CloudRange,
    val totalRequests: Int,
    val cachedRequests: Int,
    val uncachedRequests: Int,
    val errorCount: Int,
    val cacheHitRate: Double,
    val inputTokens: Long,
    val outputTokens: Long,
    val totalTokens: Long,
    val avgLatencyMs: Long?,
    val estimatedCostUsd: Double?,
    val byModel: List<AiModelBreakdown>,
    val cacheEntryCount: Int,
    val cacheTotalBytes: Long,
    val cacheTopNovels: List<AiCacheNovelEntry>,
)

data class R2FormatBreakdown(
    val audioFormat: String,
    val objectCount: Int,
    val totalBytes: Long,
)

data class R2NovelBreakdown(
    val novelId: String,
    val novelTitle: String,
    val objectCount: Int,
    val totalBytes: Long,
)

data class D1RowCounts(
    val novels: Int,
    val chapters: Int,
    val chapterAudio: Int,
    val chapterReceipts: Int,
    val chapterFailures: Int,
    val aiArtifactCache: Int,
    val aiUsageEvents: Int,
    val pipelines: Int,
    val cursors: Int,
    val authTokens: Int,
)

data class CloudStorage(
    val r2TotalBytes: Long,
    val r2ObjectCount: Int,
    val r2Expiring7dCount: Int,
    val r2Expiring7dBytes: Long,
    val r2ExpiredPendingCount: Int,
    val r2ByFormat: List<R2FormatBreakdown>,
    val r2TopNovels: List<R2NovelBreakdown>,
    val d1FileSizeBytes: Long?,
    val d1ChaptersTextBytes: Long,
    val d1AiCacheBytes: Long,
    val d1RowCounts: D1RowCounts,
)

data class LocalStorageStats(
    val audioBytes: Long,
    val audioFileCount: Int,
    val coverBytes: Long,
    val coverFileCount: Int,
) {
    val totalBytes: Long get() = audioBytes + coverBytes
}

data class PurgeExpiredResult(
    val expiredAudioPurged: Int,
    val expiredPairingCodesPurged: Int,
    val aiEventsPruned: Int,
)

data class RecentActivityItem(
    val novelId: String,
    val novelTitle: String,
    val pipelineId: String,
    val pipelineName: String,
    val chapterNumber: Int,
    val chapterTitle: String?,
    val workerName: String?,
    val durationMs: Long?,
    val audioSizeBytes: Long?,
    val failed: Boolean,
    val completedAt: Long,
)

data class CloudCursor(
    val id: String,
    val novelId: String,
    val novelTitle: String,
    val novelAuthor: String?,
    val pipelineId: String,
    val pipelineName: String,
    val status: InstanceStatus,
    val priority: Int,
    val seekChapter: Int,
    val windowSize: Int?,
    val totalChapters: Int,
    val completedChapters: Int,
    val inFlightChapters: Int,
    val updatedAt: Long,
)

data class CloudCursorsSnapshot(
    val cursors: List<CloudCursor>,
    val maxCursors: Int,
    val defaultWindowSize: Int,
    val inFlight: Int,
)

data class WorkFailure(
    val id: String,
    val novelId: String,
    val novelTitle: String,
    val pipelineId: String,
    val pipelineName: String,
    val chapterNumber: Int,
    val chapterTitle: String?,
    val failedStageType: String?,
    val failedStepOrder: Int?,
    val errorMessage: String,
    val attemptCount: Int,
    val createdAt: Long,
)

data class AuthTokenInfo(
    val id: String,
    val name: String,
    val role: String,
    val createdAt: Long,
    val lastUsedAt: Long?,
    val revokedAt: Long?,
) {
    val isRevoked: Boolean get() = revokedAt != null
}

data class PairingCode(
    val code: String,
    val role: String,
    val label: String?,
    val expiresAt: Long,
    val expiresIn: Int,
)

data class PipelineStepDetail(
    val stepOrder: Int,
    val stageType: StageType,
    val stageId: String,
    val stageName: String,
    val summary: String?,
)

data class PipelineDetail(
    val id: String,
    val name: String,
    val description: String?,
    val steps: List<PipelineStepDetail>,
    val createdAt: Long,
)
