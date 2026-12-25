package com.readmaxing.core.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object InstanceKeys {
    const val RAW_SENTINEL = "RAW"

    fun of(novelId: String, pipelineId: String?): String =
        "$novelId::${pipelineId?.takeIf { it.isNotBlank() } ?: RAW_SENTINEL}"
}

@Entity(tableName = "novels")
data class NovelEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "author")
    val author: String? = null,
    @ColumnInfo(name = "metadata_json")
    val metadataJson: String? = null,
    @ColumnInfo(name = "chapter_count")
    val chapterCount: Int = 0,
    @ColumnInfo(name = "local_cover_path")
    val localCoverPath: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = 0L,
    @ColumnInfo(name = "synced_at")
    val syncedAt: Long = 0L,
)

@Entity(tableName = "pipelines")
data class PipelineEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "description")
    val description: String? = null,
    @ColumnInfo(name = "step_count")
    val stepCount: Int = 0,
    @ColumnInfo(name = "has_tts")
    val hasTts: Boolean = false,
    @ColumnInfo(name = "steps_json")
    val stepsJson: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = 0L,
    @ColumnInfo(name = "synced_at")
    val syncedAt: Long = 0L,
)

@Entity(
    tableName = "instances",
    foreignKeys = [
        ForeignKey(
            entity = NovelEntity::class,
            parentColumns = ["id"],
            childColumns = ["novel_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["novel_id"]),
        Index(value = ["pipeline_id"]),
        Index(value = ["cursor_id"]),
    ],
)
data class InstanceEntity(
    @PrimaryKey
    @ColumnInfo(name = "instance_key")
    val instanceKey: String,
    @ColumnInfo(name = "novel_id")
    val novelId: String,
    @ColumnInfo(name = "pipeline_id")
    val pipelineId: String? = null,
    @ColumnInfo(name = "pipeline_name_snapshot")
    val pipelineNameSnapshot: String? = null,
    @ColumnInfo(name = "cursor_id")
    val cursorId: String? = null,
    @ColumnInfo(name = "cursor_status")
    val cursorStatus: String = "LOCAL_ONLY",
    @ColumnInfo(name = "cursor_priority")
    val cursorPriority: Int = 0,
    @ColumnInfo(name = "seek_chapter")
    val seekChapter: Int = 1,
    @ColumnInfo(name = "loop_to_start")
    val loopToStart: Boolean = false,
    @ColumnInfo(name = "auto_advance")
    val autoAdvance: Boolean = true,
    @ColumnInfo(name = "window_size")
    val windowSize: Int? = null,
    @ColumnInfo(name = "edge_completed_chapters")
    val edgeCompletedChapters: Int = 0,
    @ColumnInfo(name = "edge_in_flight_chapters")
    val edgeInFlightChapters: Int = 0,
    @ColumnInfo(name = "last_read_chapter")
    val lastReadChapter: Int? = null,
    @ColumnInfo(name = "last_read_scroll_offset")
    val lastReadScrollOffset: Int = 0,
    @ColumnInfo(name = "last_audio_chapter")
    val lastAudioChapter: Int? = null,
    @ColumnInfo(name = "last_audio_position_ms")
    val lastAudioPositionMs: Long = 0L,
    @ColumnInfo(name = "last_mode")
    val lastMode: String = "TEXT",
    @ColumnInfo(name = "last_opened_at")
    val lastOpenedAt: Long? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = 0L,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = 0L,
)

@Entity(
    tableName = "chapters",
    primaryKeys = ["novel_id", "chapter_number"],
    foreignKeys = [
        ForeignKey(
            entity = NovelEntity::class,
            parentColumns = ["id"],
            childColumns = ["novel_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["novel_id"])],
)
data class ChapterEntity(
    @ColumnInfo(name = "novel_id")
    val novelId: String,
    @ColumnInfo(name = "chapter_number")
    val chapterNumber: Int,
    @ColumnInfo(name = "edge_chapter_id")
    val edgeChapterId: String? = null,
    @ColumnInfo(name = "chapter_title")
    val chapterTitle: String? = null,
    @ColumnInfo(name = "raw_content")
    val rawContent: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = 0L,
)

@Entity(
    tableName = "chapter_variants",
    primaryKeys = ["instance_key", "chapter_number"],
    foreignKeys = [
        ForeignKey(
            entity = InstanceEntity::class,
            parentColumns = ["instance_key"],
            childColumns = ["instance_key"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["instance_key"])],
)
data class ChapterVariantEntity(
    @ColumnInfo(name = "instance_key")
    val instanceKey: String,
    @ColumnInfo(name = "chapter_number")
    val chapterNumber: Int,
    @ColumnInfo(name = "chapter_title")
    val chapterTitle: String? = null,
    @ColumnInfo(name = "content")
    val content: String,
    @ColumnInfo(name = "is_processed")
    val isProcessed: Boolean = false,
    @ColumnInfo(name = "missing_ai_stage_id")
    val missingAiStageId: String? = null,
    @ColumnInfo(name = "cached_at")
    val cachedAt: Long = 0L,
)

@Entity(
    tableName = "chapter_audio_cache",
    primaryKeys = ["instance_key", "chapter_number"],
    foreignKeys = [
        ForeignKey(
            entity = InstanceEntity::class,
            parentColumns = ["instance_key"],
            childColumns = ["instance_key"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["instance_key"])],
)
data class ChapterAudioCacheEntity(
    @ColumnInfo(name = "instance_key")
    val instanceKey: String,
    @ColumnInfo(name = "chapter_number")
    val chapterNumber: Int,
    @ColumnInfo(name = "edge_audio_id")
    val edgeAudioId: String? = null,
    @ColumnInfo(name = "sha256_hash")
    val sha256Hash: String? = null,
    @ColumnInfo(name = "audio_format")
    val audioFormat: String = "opus",
    @ColumnInfo(name = "sample_rate_hz")
    val sampleRateHz: Int = 24000,
    @ColumnInfo(name = "bitrate_kbps")
    val bitrateKbps: Int = 32,
    @ColumnInfo(name = "size_bytes")
    val sizeBytes: Long = 0L,
    @ColumnInfo(name = "edge_expires_at")
    val edgeExpiresAt: Long? = null,
    @ColumnInfo(name = "local_file_path")
    val localFilePath: String? = null,
    @ColumnInfo(name = "duration_ms")
    val durationMs: Long? = null,
    @ColumnInfo(name = "alignment_json")
    val alignmentJson: String? = null,
    @ColumnInfo(name = "downloaded_at")
    val downloadedAt: Long? = null,
)

data class InstanceCardRow(
    @ColumnInfo(name = "instance_key")
    val instanceKey: String,
    @ColumnInfo(name = "novel_id")
    val novelId: String,
    @ColumnInfo(name = "novel_title")
    val novelTitle: String,
    @ColumnInfo(name = "novel_author")
    val novelAuthor: String?,
    @ColumnInfo(name = "total_chapters")
    val totalChapters: Int,
    @ColumnInfo(name = "local_cover_path")
    val localCoverPath: String?,
    @ColumnInfo(name = "pipeline_id")
    val pipelineId: String?,
    @ColumnInfo(name = "pipeline_name")
    val pipelineName: String?,
    @ColumnInfo(name = "cursor_id")
    val cursorId: String?,
    @ColumnInfo(name = "cursor_status")
    val cursorStatus: String,
    @ColumnInfo(name = "seek_chapter")
    val seekChapter: Int,
    @ColumnInfo(name = "edge_completed_chapters")
    val edgeCompletedChapters: Int,
    @ColumnInfo(name = "edge_in_flight_chapters")
    val edgeInFlightChapters: Int,
    @ColumnInfo(name = "cached_text_chapters")
    val cachedTextChapters: Int,
    @ColumnInfo(name = "cached_audio_chapters")
    val cachedAudioChapters: Int,
    @ColumnInfo(name = "last_read_chapter")
    val lastReadChapter: Int?,
    @ColumnInfo(name = "last_audio_chapter")
    val lastAudioChapter: Int?,
    @ColumnInfo(name = "last_mode")
    val lastMode: String,
    @ColumnInfo(name = "last_opened_at")
    val lastOpenedAt: Long?,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
)

data class ChapterListRow(
    @ColumnInfo(name = "chapter_number")
    val chapterNumber: Int,
    @ColumnInfo(name = "chapter_title")
    val chapterTitle: String?,
    @ColumnInfo(name = "is_cached")
    val isCached: Boolean,
    @ColumnInfo(name = "is_processed")
    val isProcessed: Boolean,
)

data class ChapterAudioListRow(
    @ColumnInfo(name = "chapter_number")
    val chapterNumber: Int,
    @ColumnInfo(name = "chapter_title")
    val chapterTitle: String?,
    @ColumnInfo(name = "edge_audio_id")
    val edgeAudioId: String?,
    @ColumnInfo(name = "local_file_path")
    val localFilePath: String?,
    @ColumnInfo(name = "audio_format")
    val audioFormat: String?,
    @ColumnInfo(name = "size_bytes")
    val sizeBytes: Long,
    @ColumnInfo(name = "duration_ms")
    val durationMs: Long?,
)

@Entity(
    tableName = "chat_sessions",
    foreignKeys = [
        ForeignKey(
            entity = NovelEntity::class,
            parentColumns = ["id"],
            childColumns = ["novel_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["novel_id"]),
        Index(value = ["updated_at"]),
    ],
)
data class ChatSessionEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "novel_id")
    val novelId: String,
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
)

@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["session_id"]),
    ],
)
data class ChatMessageEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "session_id")
    val sessionId: String,
    @ColumnInfo(name = "role")
    val role: String,
    @ColumnInfo(name = "content")
    val content: String,
    @ColumnInfo(name = "tool_calls_json")
    val toolCallsJson: String? = null,
    @ColumnInfo(name = "tool_call_id")
    val toolCallId: String? = null,
    @ColumnInfo(name = "tool_name")
    val toolName: String? = null,
    @ColumnInfo(name = "ui_card_json")
    val uiCardJson: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "sequence")
    val sequence: Long,
)

data class ChatSessionRow(
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "novel_id")
    val novelId: String,
    @ColumnInfo(name = "novel_title")
    val novelTitle: String,
    @ColumnInfo(name = "local_cover_path")
    val localCoverPath: String?,
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "message_count")
    val messageCount: Int,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
)
