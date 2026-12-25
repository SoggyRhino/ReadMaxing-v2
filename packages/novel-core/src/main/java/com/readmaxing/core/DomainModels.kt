package com.readmaxing.core

import com.readmaxing.core.auth.AiProviderConfig
import com.readmaxing.core.auth.AuthState
import com.readmaxing.core.chat.ChatMessageItem
import com.readmaxing.core.chat.ChatSessionSummary
import com.readmaxing.core.chat.ChatTurnProgress
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.InputStream
import java.io.OutputStream

enum class InstanceStatus {
    ACTIVE,
    PENDING,
    STOPPED,
    COMPLETED,
    LOCAL_ONLY,
    RAW;

    companion object {
        fun fromRaw(raw: String?): InstanceStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LOCAL_ONLY
    }
}

enum class ReadingMode {
    TEXT,
    AUDIO;

    companion object {
        fun fromRaw(raw: String?): ReadingMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: TEXT
    }
}

data class NovelSummary(
    val id: String,
    val title: String,
    val author: String?,
    val chapterCount: Int,
    val localCoverPath: String?,
    val createdAt: Long,
)

data class PipelineSummary(
    val id: String,
    val name: String,
    val description: String?,
    val stepCount: Int,
    val createdAt: Long,
    val steps: List<StageSummary> = emptyList(),
)

enum class StageType {
    REGEX,
    AI,
    TTS;

    companion object {
        fun fromRaw(raw: String?): StageType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: REGEX
    }
}

data class StageSummary(
    val id: String,
    val type: StageType,
    val name: String,
    val provider: String? = null,
    val modelName: String? = null,
    val engineId: String? = null,
    val audioFormat: String? = null,
    val systemPrompt: String? = null,
    val userPromptTemplate: String? = null,
    val pattern: String? = null,
    val replacement: String? = null,
    val flags: String? = null,
)

data class AiModelOption(
    val id: String,
    val displayName: String? = null,
) {
    val label: String get() = displayName?.takeIf { it.isNotBlank() } ?: id
}

data class AiProviderOption(
    val id: String,
    val displayName: String,
    val enabled: Boolean = true,
    val models: List<AiModelOption> = emptyList(),
)

data class InstanceSummary(
    val instanceKey: String,
    val novelId: String,
    val novelTitle: String,
    val novelAuthor: String?,
    val totalChapters: Int,
    val localCoverPath: String?,
    val pipelineId: String?,
    val pipelineName: String?,
    val cursorId: String?,
    val status: InstanceStatus,
    val seekChapter: Int,
    val edgeCompletedChapters: Int,
    val edgeInFlightChapters: Int,
    val cachedTextChapters: Int,
    val cachedAudioChapters: Int,
    val lastReadChapter: Int?,
    val lastAudioChapter: Int?,
    val lastMode: ReadingMode,
    val lastOpenedAt: Long?,
    val updatedAt: Long,
) {
    val isRaw: Boolean get() = pipelineId == null
    val displayPipelineName: String get() = pipelineName ?: if (isRaw) "Raw text" else "Archived pipeline"

    val readingProgressFraction: Float
        get() {
            if (totalChapters <= 0) return 0f
            val current = when (lastMode) {
                ReadingMode.AUDIO -> lastAudioChapter ?: lastReadChapter
                ReadingMode.TEXT -> lastReadChapter ?: lastAudioChapter
            } ?: return 0f
            return (current.toFloat() / totalChapters.toFloat()).coerceIn(0f, 1f)
        }

    val processingProgressFraction: Float
        get() {
            if (totalChapters <= 0) return 0f
            val count = if (isRaw) cachedTextChapters else maxOf(edgeCompletedChapters, cachedTextChapters)
            return (count.toFloat() / totalChapters.toFloat()).coerceIn(0f, 1f)
        }
}

data class TransferProgress(
    val message: String,
    val current: Int = 0,
    val total: Int = 0,
) {
    val fraction: Float?
        get() = if (total > 0) (current.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
}

data class ImportResult(
    val novelId: String,
    val instanceKey: String,
    val title: String,
    val chapterCount: Int,
    val coverSaved: Boolean,
)

data class ExportResult(
    val title: String,
    val pipelineName: String?,
    val totalChapters: Int,
    val processedChapters: Int,
    val fallbackChapters: Int,
)

data class ConnectionTestResult(
    val healthy: Boolean,
    val serviceName: String,
    val deviceName: String,
    val role: String,
)

data class ChapterListItem(
    val chapterNumber: Int,
    val title: String?,
    val isCached: Boolean,
    val isProcessed: Boolean,
)

data class ChapterContent(
    val chapterNumber: Int,
    val title: String?,
    val content: String,
    val isProcessed: Boolean,
    val paragraphs: List<String>,
)

data class ChapterAudioItem(
    val chapterNumber: Int,
    val title: String?,
    val hasRemoteAudio: Boolean,
    val isDownloadedLocally: Boolean,
    val localFilePath: String?,
    val audioFormat: String?,
    val sizeBytes: Long,
    val durationMs: Long?,
)

interface ReadMaxingLibrary {
    val authState: Flow<AuthState>
    val activeInstanceKey: Flow<String?>

    fun observeInstances(): Flow<List<InstanceSummary>>
    fun observeInstance(instanceKey: String): Flow<InstanceSummary?>
    fun observeNovels(): Flow<List<NovelSummary>>
    fun observePipelines(): Flow<List<PipelineSummary>>
    fun observeChapterList(instanceKey: String): Flow<List<ChapterListItem>>
    fun observeChapterAudioList(instanceKey: String): Flow<List<ChapterAudioItem>>

    suspend fun redeemPairingCode(
        serverUrl: String,
        pairingCode: String,
        deviceName: String,
    ): AuthState.Paired

    suspend fun testConnection(): ConnectionTestResult

    suspend fun signOut(clearLocalCache: Boolean)

    suspend fun syncFromEdge()

    suspend fun syncChapterList(instanceKey: String)

    suspend fun getChapterContent(
        instanceKey: String,
        chapterNumber: Int,
        forceRefresh: Boolean = false,
    ): ChapterContent

    suspend fun saveReadingProgress(
        instanceKey: String,
        chapterNumber: Int,
        scrollOffset: Int = 0,
        mode: ReadingMode = ReadingMode.TEXT,
    )

    suspend fun syncAudioIndex(instanceKey: String)

    suspend fun ensureChapterAudioCached(
        instanceKey: String,
        chapterNumber: Int,
    ): ChapterAudioItem

    suspend fun saveAudioProgress(
        instanceKey: String,
        chapterNumber: Int,
        positionMs: Long,
    )

    suspend fun importEpub(
        inputStream: InputStream,
        simplifyHtml: Boolean = true,
        pipelineId: String? = null,
        startCursorImmediately: Boolean = true,
        uploadToCloud: Boolean = true,
        onProgress: (TransferProgress) -> Unit = {},
    ): ImportResult

    suspend fun createInstance(
        novelId: String,
        pipelineId: String? = null,
        startImmediately: Boolean = true,
        seekChapter: Int? = null,
    ): String

    suspend fun listStages(): List<StageSummary>

    suspend fun createRegexStage(
        name: String,
        pattern: String,
        replacement: String,
        flags: String = "m",
    ): StageSummary

    suspend fun createAiStage(
        name: String,
        provider: String,
        modelName: String,
        systemPrompt: String?,
        userPromptTemplate: String,
        temperature: Double = 0.2,
    ): StageSummary

    suspend fun createTtsStage(
        name: String,
        engineId: String,
        modelName: String,
        sampleRateHz: Int = 24000,
        bitrateKbps: Int = 32,
        audioFormat: String = "opus",
    ): StageSummary

    suspend fun listAiProviders(includeDisabled: Boolean = false): List<AiProviderOption>

    suspend fun setAiProviderEnabled(
        providerId: String,
        enabled: Boolean,
    ): AiProviderOption

    suspend fun addAiProviderModel(
        providerId: String,
        modelId: String,
        displayName: String? = null,
    ): AiModelOption

    suspend fun deleteAiProviderModel(
        providerId: String,
        modelId: String,
    )

    suspend fun createPipeline(
        name: String,
        description: String?,
        steps: List<StageSummary>,
    ): PipelineSummary

    suspend fun setActiveInstance(instanceKey: String?)

    suspend fun setNovelCover(
        novelId: String,
        inputStream: InputStream,
        mediaType: String?,
    )

    suspend fun clearNovelCover(novelId: String)

    suspend fun startOrResumeCursor(instanceKey: String)

    suspend fun stopCursor(instanceKey: String)

    suspend fun removeInstance(
        instanceKey: String,
        deleteEdgeCursor: Boolean,
    )

    suspend fun deleteNovelFromServer(novelId: String)

    suspend fun exportInstanceAsEpub(
        instanceKey: String,
        outputStream: OutputStream,
        onProgress: (TransferProgress) -> Unit = {},
    ): ExportResult

    val defaultAiConfig: Flow<AiProviderConfig>
    val chatTurnProgress: StateFlow<ChatTurnProgress?>

    suspend fun setDefaultAiConfig(config: AiProviderConfig)

    fun observeChatSessions(novelId: String): Flow<List<ChatSessionSummary>>
    fun observeAllChatSessions(): Flow<List<ChatSessionSummary>>
    fun observeChatMessages(sessionId: String): Flow<List<ChatMessageItem>>

    suspend fun createChatSession(novelId: String, title: String = "New chat"): String
    suspend fun renameChatSession(sessionId: String, title: String)
    suspend fun deleteChatSession(sessionId: String)
    suspend fun sendChatMessage(sessionId: String, text: String)
    suspend fun approveChatProposal(messageId: String, attachToNovelOverride: Boolean? = null)
    suspend fun rejectChatProposal(messageId: String, feedback: String? = null)
    // Cloud operations and telemetry.

    suspend fun pingHealthLatencyMs(): Long = throw UnsupportedOperationException("Not implemented")

    suspend fun getCloudOverview(range: CloudRange = CloudRange.HOURS_24): CloudOverview =
        throw UnsupportedOperationException("Not implemented")

    suspend fun getCloudUsage(range: CloudRange = CloudRange.HOURS_24, refresh: Boolean = false): CloudUsage =
        throw UnsupportedOperationException("Not implemented")

    suspend fun getCloudWorkers(): CloudWorkers =
        throw UnsupportedOperationException("Not implemented")

    suspend fun getCloudAiUsage(range: CloudRange = CloudRange.HOURS_24): AiUsage =
        throw UnsupportedOperationException("Not implemented")

    suspend fun getCloudStorage(): CloudStorage =
        throw UnsupportedOperationException("Not implemented")

    suspend fun getRecentActivity(limit: Int = 20): List<RecentActivityItem> =
        throw UnsupportedOperationException("Not implemented")

    suspend fun listCloudCursors(): CloudCursorsSnapshot =
        throw UnsupportedOperationException("Not implemented")

    suspend fun triggerFeeder(): Unit =
        throw UnsupportedOperationException("Not implemented")

    suspend fun patchCursorStatus(cursorId: String, status: String, trigger: Boolean? = null): Unit =
        throw UnsupportedOperationException("Not implemented")

    suspend fun getPipelineDetail(pipelineId: String): PipelineDetail =
        throw UnsupportedOperationException("Not implemented")

    suspend fun renamePipeline(pipelineId: String, name: String, description: String? = null): PipelineSummary =
        throw UnsupportedOperationException("Not implemented")

    suspend fun deletePipeline(pipelineId: String): Int =
        throw UnsupportedOperationException("Not implemented")

    suspend fun deleteStage(stageType: StageType, stageId: String): Unit =
        throw UnsupportedOperationException("Not implemented")

    suspend fun listFailures(): List<WorkFailure> =
        throw UnsupportedOperationException("Not implemented")

    suspend fun retryFailure(failureId: String): Unit =
        throw UnsupportedOperationException("Not implemented")

    suspend fun retryAllFailures(failures: List<WorkFailure>): Int =
        throw UnsupportedOperationException("Not implemented")

    suspend fun clearAiCache(all: Boolean = true, novelId: String? = null, aiStageId: String? = null): Int =
        throw UnsupportedOperationException("Not implemented")

    suspend fun getLocalStorageStats(): LocalStorageStats =
        throw UnsupportedOperationException("Not implemented")

    suspend fun clearLocalAudioCache(): Unit =
        throw UnsupportedOperationException("Not implemented")

    suspend fun purgeExpiredEdgeStorage(): PurgeExpiredResult =
        throw UnsupportedOperationException("Not implemented")

    suspend fun listTokens(): List<AuthTokenInfo> =
        throw UnsupportedOperationException("Not implemented")

    suspend fun createPairingCode(role: String, label: String? = null): PairingCode =
        throw UnsupportedOperationException("Not implemented")

    suspend fun revokeToken(tokenId: String): Unit =
        throw UnsupportedOperationException("Not implemented")
}
