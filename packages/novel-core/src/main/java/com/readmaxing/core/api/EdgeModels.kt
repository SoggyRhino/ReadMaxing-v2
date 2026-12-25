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
