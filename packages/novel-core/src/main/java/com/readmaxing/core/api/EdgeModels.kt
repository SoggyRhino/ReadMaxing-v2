package com.readmaxing.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class EdgeErrorBody(
    val error: String? = null,
)

@Serializable
data class HealthResponse(
    val ok: Boolean,
    val service: String = "readmaxing-edge",
)

@Serializable
data class PaginationMeta(
    val page: Int = 1,
    val limit: Int = 20,
    val total: Int = 0,
    @SerialName("total_pages") val totalPages: Int = 0,
    @SerialName("has_next") val hasNext: Boolean = false,
    @SerialName("has_prev") val hasPrev: Boolean = false,
)

@Serializable
data class RedeemRequest(
    val code: String,
    @SerialName("device_name") val deviceName: String,
)

@Serializable
data class RedeemResponse(
    val id: String,
    val name: String,
    val role: String,
    val token: String,
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class AuthMeResponse(
    val id: String? = null,
    val name: String,
    val role: String,
    @SerialName("is_bootstrap") val isBootstrap: Boolean = false,
)

@Serializable
data class NovelDto(
    val id: String,
    val title: String,
    val author: String? = null,
    val metadata: JsonObject? = null,
    @SerialName("chapter_count") val chapterCount: Int = 0,
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class NovelsPageResponse(
    val novels: List<NovelDto> = emptyList(),
    val pagination: PaginationMeta = PaginationMeta(),
)

@Serializable
data class ChapterInputDto(
    @SerialName("chapter_number") val chapterNumber: Int? = null,
    @SerialName("chapter_title") val chapterTitle: String? = null,
    @SerialName("raw_content") val rawContent: String,
)

@Serializable
data class CreateNovelRequest(
    val title: String,
    val author: String? = null,
    val metadata: JsonObject? = null,
    val chapters: List<ChapterInputDto>,
)

@Serializable
data class DeleteNovelResponse(
    val deleted: Boolean,
    val id: String,
    @SerialName("deleted_audio_objects") val deletedAudioObjects: Int = 0,
)

@Serializable
data class ChapterSummaryDto(
    val id: String,
    @SerialName("novel_id") val novelId: String,
    @SerialName("chapter_number") val chapterNumber: Int,
    @SerialName("chapter_title") val chapterTitle: String? = null,
    @SerialName("raw_content") val rawContent: String? = null,
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class ChaptersPageResponse(
    @SerialName("novel_id") val novelId: String,
    val chapters: List<ChapterSummaryDto> = emptyList(),
    val pagination: PaginationMeta = PaginationMeta(),
)

@Serializable
data class ResolvedChapterDto(
    val id: String,
    @SerialName("chapter_number") val chapterNumber: Int,
    @SerialName("chapter_title") val chapterTitle: String? = null,
    val content: String,
    val processed: Boolean = false,
    @SerialName("missing_ai_stage_id") val missingAiStageId: String? = null,
    @SerialName("created_at") val createdAt: Long = 0L,
)

@Serializable
data class DownloadPipelineMetaDto(
    val id: String,
    val name: String,
    @SerialName("text_step_count") val textStepCount: Int = 0,
)

@Serializable
data class DownloadStatsDto(
    @SerialName("total_chapters") val totalChapters: Int = 0,
    @SerialName("processed_chapters") val processedChapters: Int = 0,
    @SerialName("uncached_chapters") val uncachedChapters: Int = 0,
)

@Serializable
data class DownloadNovelResponse(
    val novel: NovelDto,
    val pipeline: DownloadPipelineMetaDto? = null,
    val chapters: List<ResolvedChapterDto> = emptyList(),
    val stats: DownloadStatsDto = DownloadStatsDto(),
    val pagination: PaginationMeta = PaginationMeta(),
)

@Serializable
data class DownloadChapterResponse(
    @SerialName("novel_id") val novelId: String,
    val pipeline: DownloadPipelineMetaDto? = null,
    val chapter: ResolvedChapterDto,
)

@Serializable
data class PipelineSummaryDto(
    val id: String,
    val name: String,
    val description: String? = null,
    @SerialName("step_count") val stepCount: Int = 0,
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class PipelinesPageResponse(
    val pipelines: List<PipelineSummaryDto> = emptyList(),
    val pagination: PaginationMeta = PaginationMeta(),
)

@Serializable
data class PipelineStepDto(
    @SerialName("step_order") val stepOrder: Int,
    @SerialName("stage_type") val stageType: String,
    @SerialName("stage_id") val stageId: String,
    @SerialName("stage_name") val stageName: String? = null,
    val config: JsonObject? = null,
)

@Serializable
data class PipelineDetailDto(
    val id: String,
    val name: String,
    val description: String? = null,
    val steps: List<PipelineStepDto> = emptyList(),
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class PipelineStepInputDto(
    @SerialName("stage_type") val stageType: String,
    @SerialName("stage_id") val stageId: String,
)

@Serializable
data class CreatePipelineRequest(
    val name: String,
    val description: String? = null,
    val steps: List<PipelineStepInputDto>,
)

@Serializable
data class StageSummaryDto(
    val id: String,
    val type: String,
    val name: String,
    val rules: List<RegexRuleDto>? = null,
    val provider: String? = null,
    @SerialName("model_name") val modelName: String? = null,
    @SerialName("system_prompt") val systemPrompt: String? = null,
    @SerialName("user_prompt_template") val userPromptTemplate: String? = null,
    val temperature: Double? = null,
    @SerialName("engine_id") val engineId: String? = null,
    @SerialName("sample_rate_hz") val sampleRateHz: Int? = null,
    @SerialName("bitrate_kbps") val bitrateKbps: Int? = null,
    @SerialName("audio_format") val audioFormat: String? = null,
    val config: JsonObject? = null,
    @SerialName("created_at") val createdAt: Long = 0L,
)

@Serializable
data class StagesPageResponse(
    val stages: List<StageSummaryDto> = emptyList(),
    val pagination: PaginationMeta = PaginationMeta(),
)

@Serializable
data class TtsEngineDto(
    val id: String,
    val name: String,
    val description: String? = null,
    @SerialName("param_schema") val paramSchema: JsonObject? = null,
    @SerialName("created_at") val createdAt: Long = 0L,
)

@Serializable
data class TtsEnginesPageResponse(
    val engines: List<TtsEngineDto> = emptyList(),
    val pagination: PaginationMeta = PaginationMeta(),
)

@Serializable
data class AiGenerateRequest(
    val provider: String,
    val model: String,
    val prompt: String,
    @SerialName("system_prompt") val systemPrompt: String? = null,
    val temperature: Double? = null,
)

@Serializable
data class AiUsageDto(
    @SerialName("input_tokens") val inputTokens: Int? = null,
    @SerialName("output_tokens") val outputTokens: Int? = null,
)

@Serializable
data class AiGenerateResponse(
    val text: String,
    val provider: String,
    val model: String,
    val usage: AiUsageDto = AiUsageDto(),
)

@Serializable
data class RegexRuleDto(
    val pattern: String,
    val replacement: String = "",
    val flags: String = "m",
)

@Serializable
data class CreateRegexStageRequest(
    val name: String,
    val rules: List<RegexRuleDto>,
)

@Serializable
data class CreateAiStageRequest(
    val name: String,
    val provider: String,
    @SerialName("model_name") val modelName: String,
    @SerialName("system_prompt") val systemPrompt: String? = null,
    @SerialName("user_prompt_template") val userPromptTemplate: String,
    val temperature: Double? = 0.2,
)

@Serializable
data class CreateTtsStageRequest(
    val name: String,
    @SerialName("engine_id") val engineId: String,
    @SerialName("model_name") val modelName: String,
    @SerialName("sample_rate_hz") val sampleRateHz: Int = 24000,
    @SerialName("bitrate_kbps") val bitrateKbps: Int = 32,
    @SerialName("audio_format") val audioFormat: String = "opus",
    val config: JsonObject? = null,
)

@Serializable
data class CreatedStageResponse(
    val id: String,
    val name: String,
    @SerialName("created_at") val createdAt: Long = 0L,
)

@Serializable
data class AiModelOptionDto(
    val id: String,
    @SerialName("display_name") val displayName: String? = null,
)

@Serializable
data class AiProviderDto(
    val id: String,
    @SerialName("display_name") val displayName: String,
    val enabled: Boolean = true,
    val models: List<AiModelOptionDto> = emptyList(),
)

@Serializable
data class AiProvidersResponse(
    val providers: List<AiProviderDto> = emptyList(),
)

@Serializable
data class PatchAiProviderRequest(
    val enabled: Boolean? = null,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("sort_order") val sortOrder: Int? = null,
)

@Serializable
data class AddAiProviderModelRequest(
    @SerialName("model_id") val modelId: String,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("sort_order") val sortOrder: Int? = null,
)

@Serializable
data class AddedAiProviderModelResponse(
    @SerialName("provider_id") val providerId: String,
    val id: String,
    @SerialName("display_name") val displayName: String? = null,
)

@Serializable
data class DeleteAiProviderModelResponse(
    val deleted: Boolean,
    @SerialName("provider_id") val providerId: String,
    @SerialName("model_id") val modelId: String,
)

@Serializable
data class CursorDto(
    val id: String,
    @SerialName("novel_id") val novelId: String,
    @SerialName("novel_title") val novelTitle: String,
    @SerialName("novel_author") val novelAuthor: String? = null,
    @SerialName("pipeline_id") val pipelineId: String,
    @SerialName("pipeline_name") val pipelineName: String,
    val status: String,
    val priority: Int = 0,
    @SerialName("seek_chapter") val seekChapter: Int = 1,
    @SerialName("loop_to_start") val loopToStart: Boolean = false,
    @SerialName("auto_advance") val autoAdvance: Boolean = true,
    @SerialName("window_size") val windowSize: Int? = null,
    @SerialName("total_chapters") val totalChapters: Int = 0,
    @SerialName("min_chapter") val minChapter: Int? = null,
    @SerialName("max_chapter") val maxChapter: Int? = null,
    @SerialName("completed_chapters") val completedChapters: Int = 0,
    @SerialName("in_flight_chapters") val inFlightChapters: Int = 0,
    @SerialName("created_at") val createdAt: Long = 0L,
    @SerialName("updated_at") val updatedAt: Long = 0L,
)

@Serializable
data class CursorsListResponse(
    val cursors: List<CursorDto> = emptyList(),
    @SerialName("max_cursors") val maxCursors: Int = 0,
    @SerialName("default_window_size") val defaultWindowSize: Int = 0,
    @SerialName("in_flight") val inFlight: Int = 0,
)

@Serializable
data class CreateCursorRequest(
    @SerialName("novel_id") val novelId: String,
    @SerialName("pipeline_id") val pipelineId: String,
    val status: String = "PENDING",
    val priority: Int = 0,
    @SerialName("seek_chapter") val seekChapter: Int? = null,
    @SerialName("loop_to_start") val loopToStart: Boolean = false,
    @SerialName("auto_advance") val autoAdvance: Boolean = true,
    @SerialName("window_size") val windowSize: Int? = null,
    val trigger: Boolean? = null,
)

@Serializable
data class PatchCursorRequest(
    val status: String? = null,
    val priority: Int? = null,
    @SerialName("seek_chapter") val seekChapter: Int? = null,
    @SerialName("loop_to_start") val loopToStart: Boolean? = null,
    @SerialName("auto_advance") val autoAdvance: Boolean? = null,
    @SerialName("window_size") val windowSize: Int? = null,
    val trigger: Boolean? = null,
)

@Serializable
data class CursorMutationResponse(
    val cursor: CursorDto? = null,
    val feed: JsonObject? = null,
)

@Serializable
data class DeleteCursorResponse(
    val deleted: Boolean,
    val id: String,
)

@Serializable
data class ChapterAudioMetaDto(
    val id: String,
    @SerialName("novel_id") val novelId: String,
    @SerialName("chapter_number") val chapterNumber: Int,
    @SerialName("pipeline_id") val pipelineId: String,
    @SerialName("tts_stage_id") val ttsStageId: String,
    @SerialName("r2_key") val r2Key: String,
    @SerialName("sha256_hash") val sha256Hash: String,
    @SerialName("size_bytes") val sizeBytes: Long,
    @SerialName("audio_format") val audioFormat: String,
    @SerialName("sample_rate_hz") val sampleRateHz: Int,
    @SerialName("bitrate_kbps") val bitrateKbps: Int,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class NovelAudioPageResponse(
    @SerialName("novel_id") val novelId: String,
    val audio: List<ChapterAudioMetaDto> = emptyList(),
    val pagination: PaginationMeta = PaginationMeta(),
)

// â”€â”€ Cloud Telemetry & Operations DTOs â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€

@Serializable
data class CronFeederStatusDto(
    val cron: String = "",
    @SerialName("ran_at") val ranAt: Long = 0L,
    @SerialName("active_cursor_id") val activeCursorId: String? = null,
    @SerialName("active_cursor_status") val activeCursorStatus: String? = null,
    @SerialName("dispatched_count") val dispatchedCount: Int = 0,
    @SerialName("in_flight") val inFlight: Int = 0,
    @SerialName("window_size") val windowSize: Int = 0,
    @SerialName("expired_audio_purged") val expiredAudioPurged: Int = 0,
    @SerialName("expired_pairing_codes_purged") val expiredPairingCodesPurged: Int = 0,
    @SerialName("ai_events_pruned") val aiEventsPruned: Int = 0,
)

@Serializable
data class CloudWorkersSummaryDto(
    val online: Int = 0,
    val processing: Int = 0,
    val total: Int = 0,
    @SerialName("avg_chapter_ms") val avgChapterMs: Long? = null,
)

@Serializable
data class CloudQueueSummaryDto(
    @SerialName("active_cursors") val activeCursors: Int = 0,
    @SerialName("pending_cursors") val pendingCursors: Int = 0,
    @SerialName("in_flight") val inFlight: Int = 0,
    @SerialName("window_size") val windowSize: Int = 0,
    @SerialName("failures_count") val failuresCount: Int = 0,
)

@Serializable
data class CloudCountsDto(
    val novels: Int = 0,
    val chapters: Int = 0,
    val pipelines: Int = 0,
    val stages: Int = 0,
    val tokens: Int = 0,
)

@Serializable
data class CloudOverviewResponse(
    @SerialName("server_time") val serverTime: Long = 0L,
    @SerialName("cron_feeder") val cronFeeder: CronFeederStatusDto? = null,
    @SerialName("workers_summary") val workersSummary: CloudWorkersSummaryDto = CloudWorkersSummaryDto(),
    @SerialName("queue_summary") val queueSummary: CloudQueueSummaryDto = CloudQueueSummaryDto(),
    val counts: CloudCountsDto = CloudCountsDto(),
)

@Serializable
data class UsageDataPointDto(
    val ts: Long,
    val value: Long,
    val secondary: Long? = null,
)

@Serializable
data class UsageMetricSeriesDto(
    val total: Long = 0L,
    val unit: String = "",
    @SerialName("secondary_label") val secondaryLabel: String? = null,
    @SerialName("secondary_value") val secondaryValue: String? = null,
    val points: List<UsageDataPointDto> = emptyList(),
)

@Serializable
data class CloudUsageSeriesMapDto(
    val workers: UsageMetricSeriesDto = UsageMetricSeriesDto(),
    @SerialName("d1_writes") val d1Writes: UsageMetricSeriesDto = UsageMetricSeriesDto(),
    @SerialName("d1_reads") val d1Reads: UsageMetricSeriesDto = UsageMetricSeriesDto(),
    val queues: UsageMetricSeriesDto = UsageMetricSeriesDto(),
    @SerialName("r2_ops") val r2Ops: UsageMetricSeriesDto = UsageMetricSeriesDto(),
)

@Serializable
data class CloudUsageResponse(
    val range: String = "24h",
    @SerialName("bucket_interval") val bucketInterval: String = "hour",
    val source: String = "d1_fallback",
    @SerialName("analytics_configured") val analyticsConfigured: Boolean = false,
    val warning: String? = null,
    val series: CloudUsageSeriesMapDto = CloudUsageSeriesMapDto(),
)

@Serializable
data class WorkerCurrentJobDto(
    @SerialName("novel_id") val novelId: String,
    @SerialName("novel_title") val novelTitle: String? = null,
    @SerialName("pipeline_id") val pipelineId: String,
    @SerialName("pipeline_name") val pipelineName: String? = null,
    @SerialName("chapter_number") val chapterNumber: Int,
    @SerialName("stage_type") val stageType: String? = null,
    @SerialName("started_at") val startedAt: Long? = null,
)

@Serializable
data class WorkerNodeDto(
    @SerialName("token_id") val tokenId: String,
    val name: String,
    val online: Boolean = false,
    val state: String = "IDLE",
    @SerialName("uptime_seconds") val uptimeSeconds: Long = 0L,
    @SerialName("chapters_completed") val chaptersCompleted: Int = 0,
    @SerialName("chapters_failed") val chaptersFailed: Int = 0,
    @SerialName("chapters_last_24h") val chaptersLast24h: Int = 0,
    @SerialName("avg_chapter_ms") val avgChapterMs: Long? = null,
    @SerialName("recent_avg_chapter_ms") val recentAvgChapterMs: Long? = null,
    @SerialName("last_chapter_duration_ms") val lastChapterDurationMs: Long? = null,
    @SerialName("chapters_per_hour") val chaptersPerHour: Double = 0.0,
    @SerialName("cpu_cores") val cpuCores: Int? = null,
    @SerialName("cpu_percent") val cpuPercent: Double? = null,
    @SerialName("memory_used_mb") val memoryUsedMb: Int? = null,
    @SerialName("memory_total_mb") val memoryTotalMb: Int? = null,
    @SerialName("loaded_models") val loadedModels: List<String> = emptyList(),
    val hostname: String? = null,
    val platform: String? = null,
    val arch: String? = null,
    @SerialName("python_version") val pythonVersion: String? = null,
    @SerialName("worker_version") val workerVersion: String? = null,
    @SerialName("started_at") val startedAt: Long = 0L,
    @SerialName("last_heartbeat_at") val lastHeartbeatAt: Long = 0L,
    @SerialName("last_completed_at") val lastCompletedAt: Long? = null,
    @SerialName("current_job") val currentJob: WorkerCurrentJobDto? = null,
)

@Serializable
data class CloudWorkersResponse(
    val workers: List<WorkerNodeDto> = emptyList(),
    @SerialName("online_threshold_seconds") val onlineThresholdSeconds: Int = 90,
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class AiUsageSummaryDto(
    @SerialName("total_requests") val totalRequests: Int = 0,
    @SerialName("cached_requests") val cachedRequests: Int = 0,
    @SerialName("uncached_requests") val uncachedRequests: Int = 0,
    @SerialName("error_count") val errorCount: Int = 0,
    @SerialName("cache_hit_rate") val cacheHitRate: Double = 0.0,
    @SerialName("input_tokens") val inputTokens: Long = 0L,
    @SerialName("output_tokens") val outputTokens: Long = 0L,
    @SerialName("total_tokens") val totalTokens: Long = 0L,
    @SerialName("avg_latency_ms") val avgLatencyMs: Long? = null,
    @SerialName("estimated_cost_usd") val estimatedCostUsd: Double? = null,
)

@Serializable
data class AiModelBreakdownDto(
    val provider: String,
    val model: String,
    val requests: Int = 0,
    @SerialName("cached_requests") val cachedRequests: Int = 0,
    @SerialName("error_count") val errorCount: Int = 0,
    @SerialName("input_tokens") val inputTokens: Long = 0L,
    @SerialName("output_tokens") val outputTokens: Long = 0L,
    @SerialName("total_tokens") val totalTokens: Long = 0L,
    @SerialName("avg_latency_ms") val avgLatencyMs: Long? = null,
    @SerialName("estimated_cost_usd") val estimatedCostUsd: Double? = null,
)

@Serializable
data class AiCacheNovelDto(
    @SerialName("novel_id") val novelId: String,
    @SerialName("novel_title") val novelTitle: String,
    @SerialName("entry_count") val entryCount: Int = 0,
    @SerialName("total_bytes") val totalBytes: Long = 0L,
)

@Serializable
data class AiCacheStatsDto(
    @SerialName("entry_count") val entryCount: Int = 0,
    @SerialName("total_bytes") val totalBytes: Long = 0L,
    @SerialName("top_novels") val topNovels: List<AiCacheNovelDto> = emptyList(),
)

@Serializable
data class CloudAiUsageResponse(
    val range: String = "24h",
    val summary: AiUsageSummaryDto = AiUsageSummaryDto(),
    @SerialName("by_model") val byModel: List<AiModelBreakdownDto> = emptyList(),
    val cache: AiCacheStatsDto = AiCacheStatsDto(),
)

@Serializable
data class R2FormatBreakdownDto(
    @SerialName("audio_format") val audioFormat: String,
    @SerialName("object_count") val objectCount: Int = 0,
    @SerialName("total_bytes") val totalBytes: Long = 0L,
)

@Serializable
data class R2NovelBreakdownDto(
    @SerialName("novel_id") val novelId: String,
    @SerialName("novel_title") val novelTitle: String,
    @SerialName("object_count") val objectCount: Int = 0,
    @SerialName("total_bytes") val totalBytes: Long = 0L,
)

@Serializable
data class R2StorageStatsDto(
    @SerialName("total_bytes") val totalBytes: Long = 0L,
    @SerialName("object_count") val objectCount: Int = 0,
    @SerialName("expiring_7d_count") val expiring7dCount: Int = 0,
    @SerialName("expiring_7d_bytes") val expiring7dBytes: Long = 0L,
    @SerialName("expired_pending_count") val expiredPendingCount: Int = 0,
    @SerialName("by_format") val byFormat: List<R2FormatBreakdownDto> = emptyList(),
    @SerialName("top_novels") val topNovels: List<R2NovelBreakdownDto> = emptyList(),
)

@Serializable
data class D1RowCountsDto(
    val novels: Int = 0,
    val chapters: Int = 0,
    @SerialName("chapter_audio") val chapterAudio: Int = 0,
    @SerialName("chapter_receipts") val chapterReceipts: Int = 0,
    @SerialName("chapter_failures") val chapterFailures: Int = 0,
    @SerialName("ai_artifact_cache") val aiArtifactCache: Int = 0,
    @SerialName("ai_usage_events") val aiUsageEvents: Int = 0,
    val pipelines: Int = 0,
    val cursors: Int = 0,
    @SerialName("auth_tokens") val authTokens: Int = 0,
)

@Serializable
data class D1StorageStatsDto(
    @SerialName("file_size_bytes") val fileSizeBytes: Long? = null,
    @SerialName("chapters_text_bytes") val chaptersTextBytes: Long = 0L,
    @SerialName("ai_cache_bytes") val aiCacheBytes: Long = 0L,
    @SerialName("row_counts") val rowCounts: D1RowCountsDto = D1RowCountsDto(),
)

@Serializable
data class CloudStorageResponse(
    val r2: R2StorageStatsDto = R2StorageStatsDto(),
    val d1: D1StorageStatsDto = D1StorageStatsDto(),
)

@Serializable
data class PurgeExpiredResponse(
    @SerialName("expired_audio_purged") val expiredAudioPurged: Int = 0,
    @SerialName("expired_pairing_codes_purged") val expiredPairingCodesPurged: Int = 0,
    @SerialName("ai_events_pruned") val aiEventsPruned: Int = 0,
)

@Serializable
data class ActivityItemDto(
    @SerialName("novel_id") val novelId: String,
    @SerialName("novel_title") val novelTitle: String,
    @SerialName("pipeline_id") val pipelineId: String,
    @SerialName("pipeline_name") val pipelineName: String,
    @SerialName("chapter_number") val chapterNumber: Int,
    @SerialName("chapter_title") val chapterTitle: String? = null,
    @SerialName("worker_name") val workerName: String? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    @SerialName("audio_size_bytes") val audioSizeBytes: Long? = null,
    val failed: Boolean = false,
    @SerialName("completed_at") val completedAt: Long = 0L,
)

@Serializable
data class CloudActivityResponse(
    val items: List<ActivityItemDto> = emptyList(),
)

@Serializable
data class WorkFailureDto(
    val id: String,
    @SerialName("novel_id") val novelId: String,
    @SerialName("novel_title") val novelTitle: String,
    @SerialName("pipeline_id") val pipelineId: String,
    @SerialName("pipeline_name") val pipelineName: String,
    @SerialName("chapter_number") val chapterNumber: Int,
    @SerialName("chapter_title") val chapterTitle: String? = null,
    @SerialName("failed_stage_type") val failedStageType: String? = null,
    @SerialName("failed_step_order") val failedStepOrder: Int? = null,
    @SerialName("error_message") val errorMessage: String,
    @SerialName("attempt_count") val attemptCount: Int = 1,
    @SerialName("created_at") val createdAt: Long = 0L,
)

@Serializable
data class WorkFailuresPageResponse(
    val failures: List<WorkFailureDto> = emptyList(),
    val pagination: PaginationMeta = PaginationMeta(),
)

@Serializable
data class DeleteFailureResponse(
    val deleted: Boolean = false,
    val id: String? = null,
    @SerialName("novel_id") val novelId: String? = null,
    @SerialName("pipeline_id") val pipelineId: String? = null,
    @SerialName("chapter_number") val chapterNumber: Int? = null,
)

@Serializable
data class DeleteFailuresBulkResponse(
    val deleted: Int = 0,
    @SerialName("novel_id") val novelId: String? = null,
    @SerialName("pipeline_id") val pipelineId: String? = null,
    @SerialName("chapter_number") val chapterNumber: Int? = null,
)

@Serializable
data class AuthTokenDto(
    val id: String,
    val name: String,
    val role: String,
    @SerialName("created_at") val createdAt: Long = 0L,
    @SerialName("last_used_at") val lastUsedAt: Long? = null,
    @SerialName("revoked_at") val revokedAt: Long? = null,
)

@Serializable
data class AuthTokensPageResponse(
    val tokens: List<AuthTokenDto> = emptyList(),
    val pagination: PaginationMeta = PaginationMeta(),
)

@Serializable
data class CreatePairingCodeRequest(
    val role: String,
    val label: String? = null,
)

@Serializable
data class PairingCodeResponse(
    val code: String,
    val role: String,
    val label: String? = null,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("expires_in") val expiresIn: Int = 300,
)

@Serializable
data class RevokeTokenRequest(
    val id: String,
)

@Serializable
data class RevokeTokenResponse(
    val id: String,
    val name: String,
    val role: String,
    val revoked: Boolean = true,
    @SerialName("already_revoked") val alreadyRevoked: Boolean = false,
    @SerialName("revoked_at") val revokedAt: Long? = null,
)

@Serializable
data class PatchPipelineRequest(
    val name: String? = null,
    val description: String? = null,
)

@Serializable
data class DeletePipelineResponse(
    val deleted: Boolean = true,
    val id: String,
    @SerialName("deleted_audio_objects") val deletedAudioObjects: Int = 0,
)

@Serializable
data class DeleteStageResponse(
    val deleted: Boolean = true,
    val id: String,
)

@Serializable
data class ClearAiCacheResponse(
    val deleted: Int = 0,
    @SerialName("novel_id") val novelId: String? = null,
    @SerialName("ai_stage_id") val aiStageId: String? = null,
)
