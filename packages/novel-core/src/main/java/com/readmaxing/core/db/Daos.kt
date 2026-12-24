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

    @Query("SELECT * FROM instances")
    suspend fun getAll(): List<InstanceEntity>

    @Upsert
    suspend fun upsert(instance: InstanceEntity)

    @Query("UPDATE instances SET last_opened_at = :openedAt, updated_at = :openedAt WHERE instance_key = :instanceKey")
    suspend fun markOpened(instanceKey: String, openedAt: Long)

    @Query("DELETE FROM instances WHERE instance_key = :instanceKey")
    suspend fun deleteByKey(instanceKey: String)
}

@Dao
interface ChapterDao {
    @Upsert
    suspend fun upsertRawChapters(chapters: List<ChapterEntity>)

    @Query("SELECT * FROM chapters WHERE novel_id = :novelId ORDER BY chapter_number ASC")
    suspend fun getRawChapters(novelId: String): List<ChapterEntity>

    @Upsert
    suspend fun upsertVariants(variants: List<ChapterVariantEntity>)

    @Query("SELECT * FROM chapter_variants WHERE instance_key = :instanceKey ORDER BY chapter_number ASC")
    suspend fun getVariants(instanceKey: String): List<ChapterVariantEntity>

    @Query("SELECT COUNT(*) FROM chapter_variants WHERE instance_key = :instanceKey AND is_processed = 1")
    suspend fun countProcessedVariants(instanceKey: String): Int
}
