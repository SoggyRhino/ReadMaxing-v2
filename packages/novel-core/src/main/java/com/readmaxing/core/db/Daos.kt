package com.readmaxing.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface NovelDao {
    @Query("SELECT * FROM novels ORDER BY created_at DESC, id ASC")
    fun observeAll(): Flow<List<NovelEntity>>

    @Query("SELECT * FROM novels WHERE id = :novelId LIMIT 1")
    suspend fun getById(novelId: String): NovelEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(novel: NovelEntity): Long

    @Query(
        """
        UPDATE novels
        SET title = :title,
            author = :author,
            metadata_json = :metadataJson,
            chapter_count = :chapterCount,
            created_at = :createdAt,
            synced_at = :syncedAt
        WHERE id = :id
        """,
    )
    suspend fun updateMetadataPreservingCover(
        id: String,
        title: String,
        author: String?,
        metadataJson: String?,
        chapterCount: Int,
        createdAt: Long,
        syncedAt: Long,
    )

    @Transaction
    suspend fun upsertPreservingCover(novel: NovelEntity) {
        val inserted = insertIgnore(novel)
        if (inserted == -1L) {
            updateMetadataPreservingCover(
                id = novel.id,
                title = novel.title,
                author = novel.author,
                metadataJson = novel.metadataJson,
                chapterCount = novel.chapterCount,
                createdAt = novel.createdAt,
                syncedAt = novel.syncedAt,
            )
        }
    }

    @Query("UPDATE novels SET local_cover_path = :coverPath WHERE id = :novelId")
    suspend fun updateCoverPath(novelId: String, coverPath: String?)

    @Query("DELETE FROM novels WHERE id = :novelId")
    suspend fun deleteById(novelId: String)
}

@Dao
interface PipelineDao {
    @Query("SELECT * FROM pipelines ORDER BY created_at DESC, id ASC")
    fun observeAll(): Flow<List<PipelineEntity>>

    @Query("SELECT * FROM pipelines WHERE id = :pipelineId LIMIT 1")
    suspend fun getById(pipelineId: String): PipelineEntity?

    @Upsert
    suspend fun upsertAll(pipelines: List<PipelineEntity>)

    @Upsert
    suspend fun upsert(pipeline: PipelineEntity)

    @Query("DELETE FROM pipelines WHERE id = :pipelineId")
    suspend fun deleteById(pipelineId: String)
}

@Dao
interface InstanceDao {
    @Query(
        """
        SELECT
            i.instance_key,
            i.novel_id,
            n.title AS novel_title,
            n.author AS novel_author,
            n.chapter_count AS total_chapters,
            n.local_cover_path,
            i.pipeline_id,
            COALESCE(p.name, i.pipeline_name_snapshot) AS pipeline_name,
            i.cursor_id,
            i.cursor_status,
            i.seek_chapter,
            i.edge_completed_chapters,
            i.edge_in_flight_chapters,
            CASE
                WHEN i.pipeline_id IS NULL THEN (
                    SELECT COUNT(*) FROM chapters c
                    WHERE c.novel_id = i.novel_id AND c.raw_content IS NOT NULL
                )
                ELSE (
                    SELECT COUNT(*) FROM chapter_variants cv
                    WHERE cv.instance_key = i.instance_key
                )
            END AS cached_text_chapters,
            (
                SELECT COUNT(*) FROM chapter_audio_cache ca
                WHERE ca.instance_key = i.instance_key AND ca.local_file_path IS NOT NULL
            ) AS cached_audio_chapters,
            i.last_read_chapter,
            i.last_audio_chapter,
            i.last_mode,
            i.last_opened_at,
            i.updated_at
        FROM instances i
        INNER JOIN novels n ON n.id = i.novel_id
        LEFT JOIN pipelines p ON p.id = i.pipeline_id
        ORDER BY
            COALESCE(i.last_opened_at, 0) DESC,
            CASE i.cursor_status
                WHEN 'ACTIVE' THEN 0
                WHEN 'PENDING' THEN 1
                WHEN 'STOPPED' THEN 2
                WHEN 'COMPLETED' THEN 3
                WHEN 'LOCAL_ONLY' THEN 4
                ELSE 5
            END ASC,
            i.updated_at DESC
        """,
    )
    fun observeInstanceCards(): Flow<List<InstanceCardRow>>

    @Query(
        """
        SELECT
            i.instance_key,
            i.novel_id,
            n.title AS novel_title,
            n.author AS novel_author,
            n.chapter_count AS total_chapters,
            n.local_cover_path,
            i.pipeline_id,
            COALESCE(p.name, i.pipeline_name_snapshot) AS pipeline_name,
            i.cursor_id,
            i.cursor_status,
            i.seek_chapter,
            i.edge_completed_chapters,
            i.edge_in_flight_chapters,
            CASE
                WHEN i.pipeline_id IS NULL THEN (
                    SELECT COUNT(*) FROM chapters c
                    WHERE c.novel_id = i.novel_id AND c.raw_content IS NOT NULL
                )
                ELSE (
                    SELECT COUNT(*) FROM chapter_variants cv
                    WHERE cv.instance_key = i.instance_key
                )
            END AS cached_text_chapters,
            (
                SELECT COUNT(*) FROM chapter_audio_cache ca
                WHERE ca.instance_key = i.instance_key AND ca.local_file_path IS NOT NULL
            ) AS cached_audio_chapters,
            i.last_read_chapter,
            i.last_audio_chapter,
            i.last_mode,
            i.last_opened_at,
            i.updated_at
        FROM instances i
        INNER JOIN novels n ON n.id = i.novel_id
        LEFT JOIN pipelines p ON p.id = i.pipeline_id
        WHERE i.instance_key = :instanceKey
        LIMIT 1
        """,
    )
    fun observeInstanceCard(instanceKey: String): Flow<InstanceCardRow?>

    @Query("SELECT * FROM instances WHERE instance_key = :instanceKey LIMIT 1")
    suspend fun getByKey(instanceKey: String): InstanceEntity?

    @Query("SELECT * FROM instances WHERE novel_id = :novelId ORDER BY updated_at DESC")
    suspend fun getByNovelId(novelId: String): List<InstanceEntity>

    @Query("SELECT * FROM instances")
    suspend fun getAll(): List<InstanceEntity>

    @Upsert
    suspend fun upsert(instance: InstanceEntity)

    @Query("UPDATE instances SET last_opened_at = :openedAt, updated_at = :openedAt WHERE instance_key = :instanceKey")
    suspend fun markOpened(instanceKey: String, openedAt: Long)

    @Query(
        """
        UPDATE instances
        SET last_read_chapter = :chapterNumber,
            last_read_scroll_offset = :scrollOffset,
            last_mode = :mode,
            updated_at = :updatedAt
        WHERE instance_key = :instanceKey
        """,
    )
    suspend fun updateReadingProgress(
        instanceKey: String,
        chapterNumber: Int,
        scrollOffset: Int,
        mode: String,
        updatedAt: Long,
    )

    @Query(
        """
        UPDATE instances
        SET last_audio_chapter = :chapterNumber,
            last_audio_position_ms = :positionMs,
            last_mode = 'AUDIO',
            updated_at = :updatedAt
        WHERE instance_key = :instanceKey
        """,
    )
    suspend fun updateAudioProgress(
        instanceKey: String,
        chapterNumber: Int,
        positionMs: Long,
        updatedAt: Long,
    )

    @Query("DELETE FROM instances WHERE instance_key = :instanceKey")
    suspend fun deleteByKey(instanceKey: String)
}

@Dao
interface ChapterDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRawIgnore(chapter: ChapterEntity): Long

    @Query(
        """
        UPDATE chapters
        SET edge_chapter_id = COALESCE(:edgeChapterId, edge_chapter_id),
            chapter_title = COALESCE(:chapterTitle, chapter_title),
            created_at = CASE WHEN :createdAt > 0 THEN :createdAt ELSE created_at END
        WHERE novel_id = :novelId AND chapter_number = :chapterNumber
        """,
    )
    suspend fun updateChapterMetadataPreservingContent(
        novelId: String,
        chapterNumber: Int,
        edgeChapterId: String?,
        chapterTitle: String?,
        createdAt: Long,
    )

    @Transaction
    suspend fun upsertMetadataPreservingContent(chapters: List<ChapterEntity>) {
        for (ch in chapters) {
            val inserted = insertRawIgnore(ch)
            if (inserted == -1L) {
                updateChapterMetadataPreservingContent(
                    novelId = ch.novelId,
                    chapterNumber = ch.chapterNumber,
                    edgeChapterId = ch.edgeChapterId,
                    chapterTitle = ch.chapterTitle,
                    createdAt = ch.createdAt,
                )
            }
        }
    }

    @Upsert
    suspend fun upsertRawChapters(chapters: List<ChapterEntity>)

    @Upsert
    suspend fun upsertRawChapter(chapter: ChapterEntity)

    @Query("SELECT * FROM chapters WHERE novel_id = :novelId ORDER BY chapter_number ASC")
    suspend fun getRawChapters(novelId: String): List<ChapterEntity>

    @Query("SELECT * FROM chapters WHERE novel_id = :novelId AND chapter_number = :chapterNumber LIMIT 1")
    suspend fun getRawChapter(novelId: String, chapterNumber: Int): ChapterEntity?

    @Upsert
    suspend fun upsertVariants(variants: List<ChapterVariantEntity>)

    @Upsert
    suspend fun upsertVariant(variant: ChapterVariantEntity)

    @Query("SELECT * FROM chapter_variants WHERE instance_key = :instanceKey ORDER BY chapter_number ASC")
    suspend fun getVariants(instanceKey: String): List<ChapterVariantEntity>

    @Query("SELECT * FROM chapter_variants WHERE instance_key = :instanceKey AND chapter_number = :chapterNumber LIMIT 1")
    suspend fun getVariant(instanceKey: String, chapterNumber: Int): ChapterVariantEntity?

    @Query("SELECT COUNT(*) FROM chapter_variants WHERE instance_key = :instanceKey AND is_processed = 1")
    suspend fun countProcessedVariants(instanceKey: String): Int

    @Query(
        """
        SELECT
            c.chapter_number,
            COALESCE(cv.chapter_title, c.chapter_title) AS chapter_title,
            CASE
                WHEN :isRaw = 1 THEN (c.raw_content IS NOT NULL)
                ELSE (cv.content IS NOT NULL)
            END AS is_cached,
            CASE
                WHEN :isRaw = 1 THEN (c.raw_content IS NOT NULL)
                ELSE COALESCE(cv.is_processed, 0)
            END AS is_processed
        FROM chapters c
        LEFT JOIN chapter_variants cv
            ON cv.instance_key = :instanceKey AND cv.chapter_number = c.chapter_number
        WHERE c.novel_id = :novelId
        ORDER BY c.chapter_number ASC
        """,
    )
    fun observeChapterList(
        novelId: String,
        instanceKey: String,
        isRaw: Boolean,
    ): Flow<List<ChapterListRow>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAudioCacheIgnore(entity: ChapterAudioCacheEntity): Long

    @Query(
        """
        UPDATE chapter_audio_cache
        SET edge_audio_id = :edgeAudioId,
            sha256_hash = :sha256Hash,
            audio_format = :audioFormat,
            sample_rate_hz = :sampleRateHz,
            bitrate_kbps = :bitrateKbps,
            size_bytes = :sizeBytes,
            edge_expires_at = :edgeExpiresAt
        WHERE instance_key = :instanceKey AND chapter_number = :chapterNumber
        """,
    )
    suspend fun updateAudioMetadataPreservingFile(
        instanceKey: String,
        chapterNumber: Int,
        edgeAudioId: String?,
        sha256Hash: String?,
        audioFormat: String,
        sampleRateHz: Int,
        bitrateKbps: Int,
        sizeBytes: Long,
        edgeExpiresAt: Long?,
    )

    @Transaction
    suspend fun upsertAudioMetadataPreservingFile(items: List<ChapterAudioCacheEntity>) {
        for (item in items) {
            val inserted = insertAudioCacheIgnore(item)
            if (inserted == -1L) {
                updateAudioMetadataPreservingFile(
                    instanceKey = item.instanceKey,
                    chapterNumber = item.chapterNumber,
                    edgeAudioId = item.edgeAudioId,
                    sha256Hash = item.sha256Hash,
                    audioFormat = item.audioFormat,
                    sampleRateHz = item.sampleRateHz,
                    bitrateKbps = item.bitrateKbps,
                    sizeBytes = item.sizeBytes,
                    edgeExpiresAt = item.edgeExpiresAt,
                )
            }
        }
    }

    @Upsert
    suspend fun upsertAudioCache(entity: ChapterAudioCacheEntity)

    @Query("SELECT * FROM chapter_audio_cache WHERE instance_key = :instanceKey AND chapter_number = :chapterNumber LIMIT 1")
    suspend fun getAudioCache(instanceKey: String, chapterNumber: Int): ChapterAudioCacheEntity?

    @Query(
        """
        SELECT
            c.chapter_number,
            c.chapter_title,
            ca.edge_audio_id,
            ca.local_file_path,
            ca.audio_format,
            COALESCE(ca.size_bytes, 0) AS size_bytes,
            ca.duration_ms
        FROM chapters c
        LEFT JOIN chapter_audio_cache ca
            ON ca.instance_key = :instanceKey AND ca.chapter_number = c.chapter_number
        WHERE c.novel_id = :novelId
        ORDER BY c.chapter_number ASC
        """,
    )
    fun observeChapterAudioList(
        novelId: String,
        instanceKey: String,
    ): Flow<List<ChapterAudioListRow>>

    @Query("UPDATE chapter_audio_cache SET local_file_path = NULL, downloaded_at = NULL")
    suspend fun clearLocalAudioPaths()
}

@Dao
interface ChatDao {
    @Query(
        """
        SELECT
            s.id,
            s.novel_id,
            n.title AS novel_title,
            n.local_cover_path,
            s.title,
            (SELECT COUNT(*) FROM chat_messages m WHERE m.session_id = s.id AND m.role IN ('USER', 'ASSISTANT')) AS message_count,
            s.created_at,
            s.updated_at
        FROM chat_sessions s
        INNER JOIN novels n ON n.id = s.novel_id
        WHERE s.novel_id = :novelId
        ORDER BY s.updated_at DESC, s.created_at DESC
        """,
    )
    fun observeSessionsForNovel(novelId: String): Flow<List<ChatSessionRow>>

    @Query(
        """
        SELECT
            s.id,
            s.novel_id,
            n.title AS novel_title,
            n.local_cover_path,
            s.title,
            (SELECT COUNT(*) FROM chat_messages m WHERE m.session_id = s.id AND m.role IN ('USER', 'ASSISTANT')) AS message_count,
            s.created_at,
            s.updated_at
        FROM chat_sessions s
        INNER JOIN novels n ON n.id = s.novel_id
        ORDER BY s.updated_at DESC, s.created_at DESC
        """,
    )
    fun observeAllSessions(): Flow<List<ChatSessionRow>>

    @Query("SELECT * FROM chat_sessions WHERE id = :sessionId LIMIT 1")
    suspend fun getSessionById(sessionId: String): ChatSessionEntity?

    @Upsert
    suspend fun upsertSession(session: ChatSessionEntity)

    @Query("UPDATE chat_sessions SET title = :title, updated_at = :updatedAt WHERE id = :sessionId")
    suspend fun updateSessionTitle(sessionId: String, title: String, updatedAt: Long)

    @Query("UPDATE chat_sessions SET updated_at = :updatedAt WHERE id = :sessionId")
    suspend fun touchSession(sessionId: String, updatedAt: Long)

    @Query("DELETE FROM chat_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: String)

    @Query("SELECT * FROM chat_messages WHERE session_id = :sessionId ORDER BY sequence ASC, created_at ASC")
    fun observeMessages(sessionId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE session_id = :sessionId ORDER BY sequence ASC, created_at ASC")
    suspend fun getMessages(sessionId: String): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE id = :messageId LIMIT 1")
    suspend fun getMessageById(messageId: String): ChatMessageEntity?

    @Query("SELECT COALESCE(MAX(sequence), 0) FROM chat_messages WHERE session_id = :sessionId")
    suspend fun getMaxSequence(sessionId: String): Long

    @Upsert
    suspend fun upsertMessage(message: ChatMessageEntity)

    @Query("UPDATE chat_messages SET ui_card_json = :uiCardJson WHERE id = :messageId")
    suspend fun updateMessageCard(messageId: String, uiCardJson: String?)
}
