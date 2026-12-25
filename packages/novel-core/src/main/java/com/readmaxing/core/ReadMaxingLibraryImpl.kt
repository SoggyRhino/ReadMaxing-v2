package com.readmaxing.core

import android.content.Context
import androidx.room.withTransaction
import com.readmaxing.core.api.AddAiProviderModelRequest
import com.readmaxing.core.api.AiProviderDto
import com.readmaxing.core.api.CreateAiStageRequest
import com.readmaxing.core.api.CreateCursorRequest
import com.readmaxing.core.api.CreatePipelineRequest
import com.readmaxing.core.api.CreateRegexStageRequest
import com.readmaxing.core.api.CreateTtsStageRequest
import com.readmaxing.core.api.CursorDto
import com.readmaxing.core.api.EdgeApiClient
import com.readmaxing.core.api.EdgeApiException
import com.readmaxing.core.api.NovelDto
import com.readmaxing.core.api.PatchAiProviderRequest
import com.readmaxing.core.api.PatchCursorRequest
import com.readmaxing.core.api.PipelineStepInputDto
import com.readmaxing.core.api.PipelineSummaryDto
import com.readmaxing.core.api.RegexRuleDto
import com.readmaxing.core.auth.AiProviderConfig
import com.readmaxing.core.auth.AuthState
import com.readmaxing.core.auth.AuthStore
import com.readmaxing.core.auth.PairingDeepLink
import com.readmaxing.core.chat.ChatCompletionClient
import com.readmaxing.core.chat.ChatMessageItem
import com.readmaxing.core.chat.ChatMutationCallbacks
import com.readmaxing.core.chat.ChatOrchestrator
import com.readmaxing.core.chat.ChatSessionSummary
import com.readmaxing.core.chat.ChatToolExecutor
import com.readmaxing.core.chat.ChatTurnProgress
import com.readmaxing.core.chat.EdgeGenerateChatClient
import com.readmaxing.core.db.ChapterAudioCacheEntity
import com.readmaxing.core.db.ChapterEntity
import com.readmaxing.core.db.ChapterVariantEntity
import com.readmaxing.core.db.InstanceCardRow
import com.readmaxing.core.db.InstanceEntity
import com.readmaxing.core.db.InstanceKeys
import com.readmaxing.core.db.NovelEntity
import com.readmaxing.core.db.PipelineEntity
import com.readmaxing.core.db.ReadMaxingDatabase
import com.readmaxing.core.epub.EpubTransferService
import com.readmaxing.core.epub.ExportChapterData
import com.readmaxing.core.storage.AudioStore
import com.readmaxing.core.storage.CoverStore
import com.readmaxing.core.text.HtmlTextExtractor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class ReadMaxingLibraryImpl(
    private val database: ReadMaxingDatabase,
    private val authStore: AuthStore,
    private val apiClient: EdgeApiClient,
    private val coverStore: CoverStore,
    private val audioStore: AudioStore,
    private val epubTransferService: EpubTransferService,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    chatCompletionClient: ChatCompletionClient = EdgeGenerateChatClient(apiClient),
) : ReadMaxingLibrary {

    private val json = Json { ignoreUnknownKeys = true }

    private val chatToolExecutor = ChatToolExecutor(
        database = database,
        apiClient = apiClient,
        listStagesFn = { listStages() },
        syncChapterListFn = { instanceKey -> syncChapterList(instanceKey) },
        clockSeconds = clockSeconds,
    )

    private val chatOrchestrator = ChatOrchestrator(
        database = database,
        defaultAiConfigFlow = authStore.defaultAiConfig,
        completionClient = chatCompletionClient,
        toolExecutor = chatToolExecutor,
        mutations = object : ChatMutationCallbacks {
            override suspend fun createRegexStage(
                name: String,
                pattern: String,
                replacement: String,
                flags: String,
            ): StageSummary = this@ReadMaxingLibraryImpl.createRegexStage(name, pattern, replacement, flags)

            override suspend fun createAiStage(
                name: String,
                provider: String,
                modelName: String,
                systemPrompt: String?,
                userPromptTemplate: String,
                temperature: Double,
            ): StageSummary = this@ReadMaxingLibraryImpl.createAiStage(
                name = name,
                provider = provider,
                modelName = modelName,
                systemPrompt = systemPrompt,
                userPromptTemplate = userPromptTemplate,
                temperature = temperature,
            )

            override suspend fun createTtsStage(
                name: String,
                engineId: String,
                modelName: String,
                sampleRateHz: Int,
                bitrateKbps: Int,
                audioFormat: String,
            ): StageSummary = this@ReadMaxingLibraryImpl.createTtsStage(
                name = name,
                engineId = engineId,
                modelName = modelName,
                sampleRateHz = sampleRateHz,
                bitrateKbps = bitrateKbps,
                audioFormat = audioFormat,
            )

            override suspend fun createPipeline(
                name: String,
                description: String?,
                steps: List<StageSummary>,
            ): PipelineSummary = this@ReadMaxingLibraryImpl.createPipeline(name, description, steps)

            override suspend fun createInstance(
                novelId: String,
                pipelineId: String?,
                startImmediately: Boolean,
            ): String = this@ReadMaxingLibraryImpl.createInstance(
                novelId = novelId,
                pipelineId = pipelineId,
                startImmediately = startImmediately,
            )

            override suspend fun syncFromEdge() = this@ReadMaxingLibraryImpl.syncFromEdge()
        },
        clockSeconds = clockSeconds,
    )

    override val authState: Flow<AuthState> = authStore.authState

    override val activeInstanceKey: Flow<String?> = authStore.activeInstanceKey

    override val defaultAiConfig: Flow<AiProviderConfig> = authStore.defaultAiConfig

    override val chatTurnProgress: StateFlow<ChatTurnProgress?> = chatOrchestrator.turnProgress

    override fun observeInstances(): Flow<List<InstanceSummary>> =
        database.instanceDao().observeInstanceCards().map { rows -> rows.map { it.toSummary() } }

    override fun observeInstance(instanceKey: String): Flow<InstanceSummary?> =
        database.instanceDao().observeInstanceCard(instanceKey).map { it?.toSummary() }

    override fun observeNovels(): Flow<List<NovelSummary>> =
        database.novelDao().observeAll().map { list -> list.map { it.toSummary() } }

    override fun observePipelines(): Flow<List<PipelineSummary>> =
        database.pipelineDao().observeAll().map { list -> list.map { it.toSummary() } }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeChapterList(instanceKey: String): Flow<List<ChapterListItem>> =
        database.instanceDao().observeInstanceCard(instanceKey).flatMapLatest { card ->
            if (card == null) {
                flowOf(emptyList())
            } else {
                database.chapterDao().observeChapterList(
                    novelId = card.novelId,
                    instanceKey = instanceKey,
                    isRaw = card.pipelineId == null,
                ).map { rows ->
                    rows.map { row ->
                        ChapterListItem(
                            chapterNumber = row.chapterNumber,
                            title = row.chapterTitle,
                            isCached = row.isCached,
                            isProcessed = row.isProcessed,
                        )
                    }
                }
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeChapterAudioList(instanceKey: String): Flow<List<ChapterAudioItem>> =
        database.instanceDao().observeInstanceCard(instanceKey).flatMapLatest { card ->
            if (card == null) {
                flowOf(emptyList())
            } else {
                database.chapterDao().observeChapterAudioList(
                    novelId = card.novelId,
                    instanceKey = instanceKey,
                ).map { rows ->
                    rows.map { row ->
                        val localFile = row.localFilePath?.takeIf { File(it).isFile }
                        ChapterAudioItem(
                            chapterNumber = row.chapterNumber,
                            title = row.chapterTitle,
                            hasRemoteAudio = !row.edgeAudioId.isNullOrBlank(),
                            isDownloadedLocally = localFile != null,
                            localFilePath = localFile,
                            audioFormat = row.audioFormat,
                            sizeBytes = row.sizeBytes,
                            durationMs = row.durationMs,
                        )
                    }
                }
            }
        }

    override suspend fun redeemPairingCode(
        serverUrl: String,
        pairingCode: String,
        deviceName: String,
    ): AuthState.Paired {
        val cleanUrl = PairingDeepLink.normalizeServerUrl(serverUrl)
            ?: throw IllegalArgumentException("Server URL must start with http:// or https://")
        val cleanCode = PairingDeepLink.normalizePairingCode(pairingCode)
            ?: throw IllegalArgumentException("Pairing code must be 8 characters (e.g. ABCD-EFGH)")
        val cleanDevice = deviceName.trim().ifEmpty {
            throw IllegalArgumentException("Device name is required")
        }

        val response = apiClient.redeemPairingCode(
            baseUrl = cleanUrl,
            code = cleanCode,
            deviceName = cleanDevice,
        )
        authStore.saveCredentials(
            serverUrl = cleanUrl,
            token = response.token,
            tokenId = response.id,
            deviceName = response.name,
            role = response.role,
        )
        return AuthState.Paired(
            serverUrl = cleanUrl,
            deviceName = response.name,
            role = response.role,
            tokenId = response.id,
        )
    }

    override suspend fun testConnection(): ConnectionTestResult = coroutineScope {
        val healthDeferred = async { apiClient.health() }
        val meDeferred = async { apiClient.getMe() }
        val health = healthDeferred.await()
        val me = meDeferred.await()
        ConnectionTestResult(
            healthy = health.ok,
            serviceName = health.service,
            deviceName = me.name,
            role = me.role,
        )
    }

    override suspend fun signOut(clearLocalCache: Boolean) {
        authStore.clearCredentials()
        if (clearLocalCache) {
            withContext(ioDispatcher) {
                database.clearAllTables()
                coverStore.clearAll()
                audioStore.clearAll()
            }
        }
    }

    override suspend fun syncFromEdge() {
        val (novels, pipelines, cursorsResp) = coroutineScope {
            val novelsDeferred = async { apiClient.listAllNovels() }
            val pipelinesDeferred = async { apiClient.listAllPipelines() }
            val cursorsDeferred = async { apiClient.listCursors() }
            Triple(novelsDeferred.await(), pipelinesDeferred.await(), cursorsDeferred.await())
        }
        val now = clockSeconds()
        reconcileSync(
            remoteNovels = novels,
            remotePipelines = pipelines,
            remoteCursors = cursorsResp.cursors,
            syncedAt = now,
        )
    }

    override suspend fun syncChapterList(instanceKey: String) {
        val instance = database.instanceDao().getByKey(instanceKey)
            ?: throw IllegalArgumentException("Instance not found")
        val allChapters = mutableListOf<ChapterEntity>()
        var page = 1
        while (true) {
            val resp = apiClient.listChapters(
                novelId = instance.novelId,
                page = page,
                limit = 100,
                includeContent = false,
            )
            allChapters.addAll(
                resp.chapters.map { ch ->
                    ChapterEntity(
                        novelId = instance.novelId,
                        chapterNumber = ch.chapterNumber,
                        edgeChapterId = ch.id,
                        chapterTitle = ch.chapterTitle,
                        rawContent = null,
                        createdAt = ch.createdAt,
                    )
                },
            )
            if (!resp.pagination.hasNext) break
            page++
        }
        if (allChapters.isNotEmpty()) {
            database.chapterDao().upsertMetadataPreservingContent(allChapters)
        }
    }

    override suspend fun getChapterContent(
        instanceKey: String,
        chapterNumber: Int,
        forceRefresh: Boolean,
    ): ChapterContent {
        val instance = database.instanceDao().getByKey(instanceKey)
            ?: throw IllegalArgumentException("Instance not found")
        val now = clockSeconds()

        if (instance.pipelineId == null) {
            if (!forceRefresh) {
                val cached = database.chapterDao().getRawChapter(instance.novelId, chapterNumber)
                if (cached?.rawContent != null) {
                    return ChapterContent(
                        chapterNumber = cached.chapterNumber,
                        title = cached.chapterTitle,
                        content = cached.rawContent,
                        isProcessed = true,
                        paragraphs = HtmlTextExtractor.extractParagraphs(cached.rawContent),
                    )
                }
            }
            val downloaded = apiClient.downloadChapter(
                novelId = instance.novelId,
                chapterNumber = chapterNumber,
                pipelineId = null,
            ).chapter
            database.chapterDao().upsertRawChapter(
                ChapterEntity(
                    novelId = instance.novelId,
                    chapterNumber = downloaded.chapterNumber,
                    edgeChapterId = downloaded.id,
                    chapterTitle = downloaded.chapterTitle,
                    rawContent = downloaded.content,
                    createdAt = downloaded.createdAt,
                ),
            )
            return ChapterContent(
                chapterNumber = downloaded.chapterNumber,
                title = downloaded.chapterTitle,
                content = downloaded.content,
                isProcessed = true,
                paragraphs = HtmlTextExtractor.extractParagraphs(downloaded.content),
            )
        }

        val cachedVariant = if (!forceRefresh) {
            database.chapterDao().getVariant(instanceKey, chapterNumber)
        } else {
            null
        }
        if (cachedVariant != null && cachedVariant.isProcessed) {
            return ChapterContent(
                chapterNumber = cachedVariant.chapterNumber,
                title = cachedVariant.chapterTitle,
                content = cachedVariant.content,
                isProcessed = true,
                paragraphs = HtmlTextExtractor.extractParagraphs(cachedVariant.content),
            )
        }

        val remoteResult = runCatchingCancellable {
            apiClient.downloadChapter(
                novelId = instance.novelId,
                chapterNumber = chapterNumber,
                pipelineId = instance.pipelineId,
            ).chapter
        }

        if (remoteResult.isSuccess) {
            val ch = remoteResult.getOrThrow()
            database.chapterDao().upsertVariant(
                ChapterVariantEntity(
                    instanceKey = instanceKey,
                    chapterNumber = ch.chapterNumber,
                    chapterTitle = ch.chapterTitle,
                    content = ch.content,
                    isProcessed = ch.processed,
                    missingAiStageId = ch.missingAiStageId,
                    cachedAt = now,
                ),
            )
            return ChapterContent(
                chapterNumber = ch.chapterNumber,
                title = ch.chapterTitle,
                content = ch.content,
                isProcessed = ch.processed,
                paragraphs = HtmlTextExtractor.extractParagraphs(ch.content),
            )
        }

        if (cachedVariant != null) {
            return ChapterContent(
                chapterNumber = cachedVariant.chapterNumber,
                title = cachedVariant.chapterTitle,
                content = cachedVariant.content,
                isProcessed = cachedVariant.isProcessed,
                paragraphs = HtmlTextExtractor.extractParagraphs(cachedVariant.content),
            )
        }

        throw remoteResult.exceptionOrNull()
            ?: IllegalStateException("Chapter $chapterNumber not available")
    }

    override suspend fun saveReadingProgress(
        instanceKey: String,
        chapterNumber: Int,
        scrollOffset: Int,
        mode: ReadingMode,
    ) {
        database.instanceDao().updateReadingProgress(
            instanceKey = instanceKey,
            chapterNumber = chapterNumber,
            scrollOffset = scrollOffset,
            mode = mode.name,
            updatedAt = clockSeconds(),
        )
    }

    override suspend fun syncAudioIndex(instanceKey: String) {
        val instance = database.instanceDao().getByKey(instanceKey)
            ?: throw IllegalArgumentException("Instance not found")
        val pipelineId = instance.pipelineId ?: return

        val items = mutableListOf<ChapterAudioCacheEntity>()
        var page = 1
        while (true) {
            val resp = apiClient.listAudio(
                novelId = instance.novelId,
                pipelineId = pipelineId,
                page = page,
                limit = 100,
            )
            items.addAll(
                resp.audio.map { meta ->
                    ChapterAudioCacheEntity(
                        instanceKey = instanceKey,
                        chapterNumber = meta.chapterNumber,
                        edgeAudioId = meta.id,
                        sha256Hash = meta.sha256Hash,
                        audioFormat = meta.audioFormat,
                        sampleRateHz = meta.sampleRateHz,
                        bitrateKbps = meta.bitrateKbps,
                        sizeBytes = meta.sizeBytes,
                        edgeExpiresAt = meta.expiresAt,
                    )
                },
            )
            if (!resp.pagination.hasNext) break
            page++
        }
        if (items.isNotEmpty()) {
            database.chapterDao().upsertAudioMetadataPreservingFile(items)
        }
    }

    override suspend fun ensureChapterAudioCached(
        instanceKey: String,
        chapterNumber: Int,
    ): ChapterAudioItem {
        val instance = database.instanceDao().getByKey(instanceKey)
            ?: throw IllegalArgumentException("Instance not found")
        val pipelineId = instance.pipelineId
            ?: throw IllegalStateException("Raw instances do not have TTS audio")

        val existing = database.chapterDao().getAudioCache(instanceKey, chapterNumber)
        val existingPath = existing?.localFilePath?.takeIf { File(it).isFile && File(it).length() > 0L }
        val chapterTitle = database.chapterDao().getRawChapter(instance.novelId, chapterNumber)?.chapterTitle

        if (existingPath != null) {
            return ChapterAudioItem(
                chapterNumber = chapterNumber,
                title = chapterTitle,
                hasRemoteAudio = !existing.edgeAudioId.isNullOrBlank(),
                isDownloadedLocally = true,
                localFilePath = existingPath,
                audioFormat = existing.audioFormat,
                sizeBytes = File(existingPath).length(),
                durationMs = existing.durationMs,
            )
        }

        val format = existing?.audioFormat ?: "opus"
        val savedFile = apiClient.openChapterAudioStream(
            novelId = instance.novelId,
            chapterNumber = chapterNumber,
            pipelineId = pipelineId,
        ).use { streamResp ->
            audioStore.saveAudioStream(
                instanceKey = instanceKey,
                chapterNumber = chapterNumber,
                audioFormat = format,
                inputStream = streamResp.inputStream,
            )
        }

        val now = clockSeconds()
        val updated = (existing ?: ChapterAudioCacheEntity(
            instanceKey = instanceKey,
            chapterNumber = chapterNumber,
            audioFormat = format,
        )).copy(
            localFilePath = savedFile.absolutePath,
            sizeBytes = savedFile.length(),
            downloadedAt = now,
        )
        database.chapterDao().upsertAudioCache(updated)

        return ChapterAudioItem(
            chapterNumber = chapterNumber,
            title = chapterTitle,
            hasRemoteAudio = !updated.edgeAudioId.isNullOrBlank(),
            isDownloadedLocally = true,
            localFilePath = savedFile.absolutePath,
            audioFormat = updated.audioFormat,
            sizeBytes = savedFile.length(),
            durationMs = updated.durationMs,
        )
    }

    override suspend fun saveAudioProgress(
        instanceKey: String,
        chapterNumber: Int,
        positionMs: Long,
    ) {
        database.instanceDao().updateAudioProgress(
            instanceKey = instanceKey,
            chapterNumber = chapterNumber,
            positionMs = positionMs.coerceAtLeast(0L),
            updatedAt = clockSeconds(),
        )
    }

    override suspend fun importEpub(
        inputStream: InputStream,
        simplifyHtml: Boolean,
        pipelineId: String?,
        startCursorImmediately: Boolean,
        uploadToCloud: Boolean,
        onProgress: (TransferProgress) -> Unit,
    ): ImportResult {
        onProgress(TransferProgress(message = "Parsing EPUB...", current = 0, total = if (uploadToCloud) 3 else 2))
        val parsed = epubTransferService.parseEpubForUpload(inputStream, simplifyHtml)

        val now = clockSeconds()
        if (!uploadToCloud) {
            val localId = "local-${UUID.randomUUID()}"
            val coverPath = if (parsed.coverBytes != null) {
                coverStore.saveCoverBytes(
                    novelId = localId,
                    bytes = parsed.coverBytes,
                    mediaType = parsed.coverMediaType,
                )
            } else {
                null
            }
            val instanceKey = InstanceKeys.of(localId, null)
            onProgress(TransferProgress(message = "Saving locally...", current = 1, total = 2))
            database.withTransaction {
                database.novelDao().upsertPreservingCover(
                    NovelEntity(
                        id = localId,
                        title = parsed.request.title,
                        author = parsed.request.author,
                        metadataJson = parsed.request.metadata?.toString(),
                        chapterCount = parsed.request.chapters.size,
                        localCoverPath = coverPath,
                        createdAt = now,
                        syncedAt = now,
                    ),
                )
                if (coverPath != null) {
                    database.novelDao().updateCoverPath(localId, coverPath)
                }
                val rawEntities = parsed.request.chapters.mapIndexed { idx, ch ->
                    ChapterEntity(
                        novelId = localId,
                        chapterNumber = ch.chapterNumber ?: (idx + 1),
                        chapterTitle = ch.chapterTitle,
                        rawContent = ch.rawContent,
                        createdAt = now,
                    )
                }
                database.chapterDao().upsertRawChapters(rawEntities)
                database.instanceDao().upsert(
                    InstanceEntity(
                        instanceKey = instanceKey,
                        novelId = localId,
                        pipelineId = null,
                        pipelineNameSnapshot = null,
                        cursorId = null,
                        cursorStatus = InstanceStatus.LOCAL_ONLY.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            }
            onProgress(TransferProgress(message = "Done", current = 2, total = 2))
            return ImportResult(
                novelId = localId,
                instanceKey = instanceKey,
                title = parsed.request.title,
                chapterCount = parsed.request.chapters.size,
                coverSaved = coverPath != null,
            )
        }

        val (createdNovel, coverPath) = epubTransferService.uploadParsedEpub(parsed) { progress ->
            onProgress(progress.copy(total = 3))
        }

        database.withTransaction {
            database.novelDao().upsertPreservingCover(createdNovel.toEntity(syncedAt = now, coverPath = coverPath))
            if (coverPath != null) {
                database.novelDao().updateCoverPath(createdNovel.id, coverPath)
            }
            val rawEntities = parsed.request.chapters.mapIndexed { idx, ch ->
                ChapterEntity(
                    novelId = createdNovel.id,
                    chapterNumber = ch.chapterNumber ?: (idx + 1),
                    chapterTitle = ch.chapterTitle,
                    rawContent = ch.rawContent,
                    createdAt = createdNovel.createdAt,
                )
            }
            database.chapterDao().upsertRawChapters(rawEntities)
        }

        onProgress(TransferProgress(message = "Creating instance...", current = 2, total = 3))
        val instanceKey = createInstance(
            novelId = createdNovel.id,
            pipelineId = pipelineId,
            startImmediately = startCursorImmediately,
            seekChapter = 1,
        )
        onProgress(TransferProgress(message = "Done", current = 3, total = 3))

        return ImportResult(
            novelId = createdNovel.id,
            instanceKey = instanceKey,
            title = createdNovel.title,
            chapterCount = createdNovel.chapterCount,
            coverSaved = coverPath != null,
        )
    }

    override suspend fun createInstance(
        novelId: String,
        pipelineId: String?,
        startImmediately: Boolean,
        seekChapter: Int?,
    ): String {
        val cleanPipelineId = pipelineId?.takeIf { it.isNotBlank() }
        val instanceKey = InstanceKeys.of(novelId, cleanPipelineId)
        val now = clockSeconds()

        // Ensure novel exists locally if created straight from Edge list.
        if (database.novelDao().getById(novelId) == null) {
            val remoteNovel = apiClient.getNovel(novelId)
            database.novelDao().upsertPreservingCover(remoteNovel.toEntity(syncedAt = now))
        }

        if (cleanPipelineId == null) {
            val existing = database.instanceDao().getByKey(instanceKey)
            if (existing == null) {
                database.instanceDao().upsert(
                    InstanceEntity(
                        instanceKey = instanceKey,
                        novelId = novelId,
                        pipelineId = null,
                        pipelineNameSnapshot = null,
                        cursorId = null,
                        cursorStatus = InstanceStatus.RAW.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            }
            return instanceKey
        }

        val pipelineName = database.pipelineDao().getById(cleanPipelineId)?.name
        val existing = database.instanceDao().getByKey(instanceKey)

        val cursor: CursorDto? = try {
            val resp = apiClient.createCursor(
                CreateCursorRequest(
                    novelId = novelId,
                    pipelineId = cleanPipelineId,
                    status = if (startImmediately) "ACTIVE" else "PENDING",
                    seekChapter = seekChapter,
                    trigger = startImmediately,
                ),
            )
            resp.cursor
        } catch (err: EdgeApiException) {
            if (err.statusCode == 409) {
                // Cursor already exists for this (novel, pipeline) on Edge â€” fetch & adopt it.
                apiClient.listCursors().cursors.firstOrNull {
                    it.novelId == novelId && it.pipelineId == cleanPipelineId
                }
            } else {
                throw err
            }
        }

        if (cursor != null) {
            upsertInstanceFromCursor(cursor, now)
        } else if (existing == null) {
            database.instanceDao().upsert(
                InstanceEntity(
                    instanceKey = instanceKey,
                    novelId = novelId,
                    pipelineId = cleanPipelineId,
                    pipelineNameSnapshot = pipelineName,
                    cursorId = null,
                    cursorStatus = InstanceStatus.LOCAL_ONLY.name,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        return instanceKey
    }

    override suspend fun listStages(): List<StageSummary> =
        apiClient.listAllStages().map { dto ->
            val firstRule = dto.rules?.firstOrNull()
            StageSummary(
                id = dto.id,
                type = StageType.fromRaw(dto.type),
                name = dto.name,
                provider = dto.provider,
                modelName = dto.modelName,
                engineId = dto.engineId,
                audioFormat = dto.audioFormat,
                systemPrompt = dto.systemPrompt,
                userPromptTemplate = dto.userPromptTemplate,
                pattern = firstRule?.pattern,
                replacement = firstRule?.replacement,
                flags = firstRule?.flags,
            )
        }

    override suspend fun createRegexStage(
        name: String,
        pattern: String,
        replacement: String,
        flags: String,
    ): StageSummary {
        val created = apiClient.createRegexStage(
            CreateRegexStageRequest(
                name = name.trim(),
                rules = listOf(
                    RegexRuleDto(
                        pattern = pattern,
                        replacement = replacement,
                        flags = flags.trim().ifEmpty { "m" },
                    ),
                ),
            ),
        )
        return StageSummary(
            id = created.id,
            type = StageType.REGEX,
            name = created.name,
            pattern = pattern,
            replacement = replacement,
            flags = flags.trim().ifEmpty { "m" },
        )
    }

    override suspend fun createAiStage(
        name: String,
        provider: String,
        modelName: String,
        systemPrompt: String?,
        userPromptTemplate: String,
        temperature: Double,
    ): StageSummary {
        val created = apiClient.createAiStage(
            CreateAiStageRequest(
                name = name.trim(),
                provider = provider.trim(),
                modelName = modelName.trim(),
                systemPrompt = systemPrompt?.trim()?.takeIf { it.isNotEmpty() },
                userPromptTemplate = userPromptTemplate,
                temperature = temperature,
            ),
        )
        return StageSummary(
            id = created.id,
            type = StageType.AI,
            name = created.name,
            provider = provider.trim(),
            modelName = modelName.trim(),
            systemPrompt = systemPrompt?.trim()?.takeIf { it.isNotEmpty() },
            userPromptTemplate = userPromptTemplate,
        )
    }

    override suspend fun createTtsStage(
        name: String,
        engineId: String,
        modelName: String,
        sampleRateHz: Int,
        bitrateKbps: Int,
        audioFormat: String,
    ): StageSummary {
        val created = apiClient.createTtsStage(
            CreateTtsStageRequest(
                name = name.trim(),
                engineId = engineId.trim().lowercase(),
                modelName = modelName.trim(),
                sampleRateHz = sampleRateHz,
                bitrateKbps = bitrateKbps,
                audioFormat = audioFormat.trim().lowercase().ifEmpty { "opus" },
            ),
        )
        return StageSummary(
            id = created.id,
            type = StageType.TTS,
            name = created.name,
            engineId = engineId.trim().lowercase(),
            modelName = modelName.trim(),
            audioFormat = audioFormat.trim().lowercase().ifEmpty { "opus" },
        )
    }

    override suspend fun listAiProviders(includeDisabled: Boolean): List<AiProviderOption> =
        apiClient.listAiProviders(includeDisabled = includeDisabled).providers.map { it.toDomain() }

    override suspend fun setAiProviderEnabled(
        providerId: String,
        enabled: Boolean,
    ): AiProviderOption =
        apiClient.patchAiProvider(
            providerId = providerId.trim().lowercase(),
            request = PatchAiProviderRequest(enabled = enabled),
        ).toDomain()

    override suspend fun addAiProviderModel(
        providerId: String,
        modelId: String,
        displayName: String?,
    ): AiModelOption {
        val cleanModelId = modelId.trim()
        require(cleanModelId.isNotEmpty()) { "Model ID is required" }
        val cleanDisplayName = displayName?.trim()?.takeIf { it.isNotEmpty() }
        val added = apiClient.addAiProviderModel(
            providerId = providerId.trim().lowercase(),
            request = AddAiProviderModelRequest(
                modelId = cleanModelId,
                displayName = cleanDisplayName,
            ),
        )
        return AiModelOption(
            id = added.id,
            displayName = added.displayName,
        )
    }

    override suspend fun deleteAiProviderModel(
        providerId: String,
        modelId: String,
    ) {
        apiClient.deleteAiProviderModel(
            providerId = providerId.trim().lowercase(),
            modelId = modelId.trim(),
        )
    }

    private fun AiProviderDto.toDomain(): AiProviderOption =
        AiProviderOption(
            id = id,
            displayName = displayName,
            enabled = enabled,
            models = models.map { m ->
                AiModelOption(
                    id = m.id,
                    displayName = m.displayName,
                )
            },
        )

    override suspend fun createPipeline(
        name: String,
        description: String?,
        steps: List<StageSummary>,
    ): PipelineSummary {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Pipeline name is required" }
        require(steps.isNotEmpty()) { "Add at least one stage" }

        val created = apiClient.createPipeline(
            CreatePipelineRequest(
                name = cleanName,
                description = description?.trim()?.takeIf { it.isNotEmpty() },
                steps = steps.map { step ->
                    PipelineStepInputDto(
                        stageType = step.type.name,
                        stageId = step.id,
                    )
                },
            ),
        )
        val now = clockSeconds()
        val entity = PipelineEntity(
            id = created.id,
            name = created.name,
            description = created.description,
            stepCount = created.steps.size,
            hasTts = steps.any { it.type == StageType.TTS },
            createdAt = created.createdAt,
            syncedAt = now,
        )
        database.pipelineDao().upsert(entity)
        return entity.toSummary().copy(steps = steps)
    }

    override suspend fun setActiveInstance(instanceKey: String?) {
        authStore.setActiveInstanceKey(instanceKey)
        if (!instanceKey.isNullOrBlank()) {
            database.instanceDao().markOpened(instanceKey, clockSeconds())
        }
    }

    override suspend fun setNovelCover(
        novelId: String,
        inputStream: InputStream,
        mediaType: String?,
    ) {
        val path = coverStore.saveCoverStream(novelId, inputStream, mediaType)
        database.novelDao().updateCoverPath(novelId, path)
    }

    override suspend fun clearNovelCover(novelId: String) {
        coverStore.deleteCover(novelId)
        database.novelDao().updateCoverPath(novelId, null)
    }

    override suspend fun startOrResumeCursor(instanceKey: String) {
        val instance = database.instanceDao().getByKey(instanceKey)
            ?: throw IllegalArgumentException("Instance not found")
        val pipelineId = instance.pipelineId
            ?: throw IllegalStateException("Raw instances do not use a processing cursor")

        val now = clockSeconds()
        val updatedCursor = if (!instance.cursorId.isNullOrBlank()) {
            try {
                apiClient.patchCursor(
                    cursorId = instance.cursorId,
                    patch = PatchCursorRequest(status = "ACTIVE", trigger = true),
                ).cursor
            } catch (err: EdgeApiException) {
                if (err.statusCode == 404) {
                    recreateActiveCursor(instance, pipelineId)
                } else {
                    throw err
                }
            }
        } else {
            recreateActiveCursor(instance, pipelineId)
        }

        if (updatedCursor != null) {
            // Re-sync cursors so any previously ACTIVE cursor flipped to PENDING reflects accurately.
            upsertInstanceFromCursor(updatedCursor, now)
            runCatchingCancellable { syncFromEdge() }
        }
    }

    override suspend fun stopCursor(instanceKey: String) {
        val instance = database.instanceDao().getByKey(instanceKey)
            ?: throw IllegalArgumentException("Instance not found")
        val cursorId = instance.cursorId ?: return
        val now = clockSeconds()
        try {
            val resp = apiClient.patchCursor(
                cursorId = cursorId,
                patch = PatchCursorRequest(status = "STOPPED"),
            )
            if (resp.cursor != null) {
                upsertInstanceFromCursor(resp.cursor, now)
            }
        } catch (err: EdgeApiException) {
            if (err.statusCode == 404) {
                database.instanceDao().upsert(
                    instance.copy(
                        cursorId = null,
                        cursorStatus = InstanceStatus.LOCAL_ONLY.name,
                        updatedAt = now,
                    ),
                )
            } else {
                throw err
            }
        }
    }

    override suspend fun removeInstance(
        instanceKey: String,
        deleteEdgeCursor: Boolean,
    ) {
        val instance = database.instanceDao().getByKey(instanceKey) ?: return
        if (deleteEdgeCursor && !instance.cursorId.isNullOrBlank()) {
            try {
                apiClient.deleteCursor(instance.cursorId)
            } catch (err: EdgeApiException) {
                if (err.statusCode != 404) throw err
            }
        }
        database.instanceDao().deleteByKey(instanceKey)
        audioStore.deleteInstanceAudio(instanceKey)
        if (authStore.activeInstanceKey.first() == instanceKey) {
            authStore.setActiveInstanceKey(null)
        }
    }

    override suspend fun deleteNovelFromServer(novelId: String) {
        try {
            apiClient.deleteNovel(novelId)
        } catch (err: EdgeApiException) {
            if (err.statusCode != 404) throw err
        }
        val affectedInstances = database.instanceDao().getByNovelId(novelId)
        val activeKey = authStore.activeInstanceKey.first()
        if (activeKey != null && activeKey.startsWith("$novelId::")) {
            authStore.setActiveInstanceKey(null)
        }
        coverStore.deleteCover(novelId)
        database.novelDao().deleteById(novelId)
        for (instance in affectedInstances) {
            audioStore.deleteInstanceAudio(instance.instanceKey)
        }
    }

    override suspend fun exportInstanceAsEpub(
        instanceKey: String,
        outputStream: OutputStream,
        onProgress: (TransferProgress) -> Unit,
    ): ExportResult {
        val instance = database.instanceDao().getByKey(instanceKey)
            ?: throw IllegalArgumentException("Instance not found")
        val localNovel = database.novelDao().getById(instance.novelId)
            ?: throw IllegalArgumentException("Novel metadata not found locally")
        val pipelineName = instance.pipelineId?.let { pid ->
            database.pipelineDao().getById(pid)?.name ?: instance.pipelineNameSnapshot
        }

        val now = clockSeconds()
        val exportChapters: List<ExportChapterData>
        val novelTitle: String
        val novelAuthor: String?
        val metadataObj: JsonObject?

        val downloadedResult = runCatchingCancellable {
            epubTransferService.downloadChaptersForExport(
                novelId = instance.novelId,
                pipelineId = instance.pipelineId,
                onProgress = onProgress,
            )
        }

        if (downloadedResult.isSuccess) {
            val (remoteNovel, chapters) = downloadedResult.getOrThrow()
            novelTitle = remoteNovel.title
            novelAuthor = remoteNovel.author
            metadataObj = remoteNovel.metadata

            // Cache downloaded chapters permanently in SQLite.
            database.withTransaction {
                database.novelDao().upsertPreservingCover(remoteNovel.toEntity(syncedAt = now))
                if (instance.pipelineId == null) {
                    database.chapterDao().upsertRawChapters(
                        chapters.map { ch ->
                            ChapterEntity(
                                novelId = instance.novelId,
                                chapterNumber = ch.chapterNumber,
                                edgeChapterId = ch.id,
                                chapterTitle = ch.chapterTitle,
                                rawContent = ch.content,
                                createdAt = ch.createdAt,
                            )
                        },
                    )
                } else {
                    database.chapterDao().upsertVariants(
                        chapters.map { ch ->
                            ChapterVariantEntity(
                                instanceKey = instanceKey,
                                chapterNumber = ch.chapterNumber,
                                chapterTitle = ch.chapterTitle,
                                content = ch.content,
                                isProcessed = ch.processed,
                                missingAiStageId = ch.missingAiStageId,
                                cachedAt = now,
                            )
                        },
                    )
                }
            }

            exportChapters = chapters.map { ch ->
                ExportChapterData(
                    chapterNumber = ch.chapterNumber,
                    title = ch.chapterTitle,
                    content = ch.content,
                    isProcessed = if (instance.pipelineId == null) true else ch.processed,
                )
            }
        } else {
            // Fallback to locally cached chapters if offline!
            novelTitle = localNovel.title
            novelAuthor = localNovel.author
            metadataObj = localNovel.metadataJson?.let {
                runCatching { json.decodeFromString(JsonObject.serializer(), it) }.getOrNull()
            }
            exportChapters = if (instance.pipelineId == null) {
                database.chapterDao().getRawChapters(instance.novelId)
                    .mapNotNull { ch ->
                        ch.rawContent?.let { content ->
                            ExportChapterData(
                                chapterNumber = ch.chapterNumber,
                                title = ch.chapterTitle,
                                content = content,
                                isProcessed = true,
                            )
                        }
                    }
            } else {
                database.chapterDao().getVariants(instanceKey).map { v ->
                    ExportChapterData(
                        chapterNumber = v.chapterNumber,
                        title = v.chapterTitle,
                        content = v.content,
                        isProcessed = v.isProcessed,
                    )
                }
            }
            if (exportChapters.isEmpty()) {
                throw downloadedResult.exceptionOrNull()
                    ?: IllegalStateException("No cached chapters available offline")
            }
        }

        return epubTransferService.writeEpubToStream(
            title = novelTitle,
            author = novelAuthor,
            metadata = metadataObj,
            pipelineName = pipelineName,
            localCoverPath = localNovel.localCoverPath,
            chapters = exportChapters,
            outputStream = outputStream,
            onProgress = onProgress,
        )
    }

    private suspend fun recreateActiveCursor(
        instance: InstanceEntity,
        pipelineId: String,
    ): CursorDto? {
        val seek = instance.lastReadChapter ?: instance.seekChapter
        return apiClient.createCursor(
            CreateCursorRequest(
                novelId = instance.novelId,
                pipelineId = pipelineId,
                status = "ACTIVE",
                seekChapter = seek.coerceAtLeast(1),
                trigger = true,
            ),
        ).cursor
    }

    private suspend fun reconcileSync(
        remoteNovels: List<NovelDto>,
        remotePipelines: List<PipelineSummaryDto>,
        remoteCursors: List<CursorDto>,
        syncedAt: Long,
    ) {
        val chapterCountByNovel = remoteNovels.associate { it.id to it.chapterCount }
        database.withTransaction {
            for (novel in remoteNovels) {
                database.novelDao().upsertPreservingCover(novel.toEntity(syncedAt = syncedAt))
            }
            database.pipelineDao().upsertAll(remotePipelines.map { it.toEntity(syncedAt = syncedAt) })

            val existingByKey = database.instanceDao().getAll().associateBy { it.instanceKey }
            val remoteCursorKeys = mutableSetOf<String>()

            for (cursor in remoteCursors) {
                val key = InstanceKeys.of(cursor.novelId, cursor.pipelineId)
                remoteCursorKeys.add(key)
                val existing = existingByKey[key]
                database.instanceDao().upsert(mergeCursorIntoInstance(existing, cursor, syncedAt))
            }

            // Preserve locally cached instances whose Edge cursors were completed or deleted.
            for ((key, existing) in existingByKey) {
                if (existing.pipelineId == null) continue // Raw instance
                if (key in remoteCursorKeys) continue
                if (existing.cursorId != null) {
                    val total = chapterCountByNovel[existing.novelId] ?: 0
                    val nextStatus = if (total > 0 && existing.edgeCompletedChapters >= total) {
                        InstanceStatus.COMPLETED.name
                    } else {
                        InstanceStatus.LOCAL_ONLY.name
                    }
                    database.instanceDao().upsert(
                        existing.copy(
                            cursorId = null,
                            cursorStatus = nextStatus,
                            edgeInFlightChapters = 0,
                            updatedAt = syncedAt,
                        ),
                    )
                }
            }
        }
    }

    private suspend fun upsertInstanceFromCursor(cursor: CursorDto, now: Long) {
        val key = InstanceKeys.of(cursor.novelId, cursor.pipelineId)
        val existing = database.instanceDao().getByKey(key)
        database.instanceDao().upsert(mergeCursorIntoInstance(existing, cursor, now))
    }

    private fun mergeCursorIntoInstance(
        existing: InstanceEntity?,
        cursor: CursorDto,
        now: Long,
    ): InstanceEntity {
        val key = InstanceKeys.of(cursor.novelId, cursor.pipelineId)
        return InstanceEntity(
            instanceKey = key,
            novelId = cursor.novelId,
            pipelineId = cursor.pipelineId,
            pipelineNameSnapshot = cursor.pipelineName,
            cursorId = cursor.id,
            cursorStatus = cursor.status,
            cursorPriority = cursor.priority,
            seekChapter = cursor.seekChapter,
            loopToStart = cursor.loopToStart,
            autoAdvance = cursor.autoAdvance,
            windowSize = cursor.windowSize,
            edgeCompletedChapters = cursor.completedChapters,
            edgeInFlightChapters = cursor.inFlightChapters,
            lastReadChapter = existing?.lastReadChapter,
            lastReadScrollOffset = existing?.lastReadScrollOffset ?: 0,
            lastAudioChapter = existing?.lastAudioChapter,
            lastAudioPositionMs = existing?.lastAudioPositionMs ?: 0L,
            lastMode = existing?.lastMode ?: ReadingMode.TEXT.name,
            lastOpenedAt = existing?.lastOpenedAt,
            createdAt = existing?.createdAt ?: cursor.createdAt.takeIf { it > 0L } ?: now,
            updatedAt = cursor.updatedAt.takeIf { it > 0L } ?: now,
        )
    }

    private fun NovelDto.toEntity(syncedAt: Long, coverPath: String? = null): NovelEntity =
        NovelEntity(
            id = id,
            title = title,
            author = author,
            metadataJson = metadata?.toString(),
            chapterCount = chapterCount,
            localCoverPath = coverPath,
            createdAt = createdAt,
            syncedAt = syncedAt,
        )

    private fun PipelineSummaryDto.toEntity(syncedAt: Long): PipelineEntity =
        PipelineEntity(
            id = id,
            name = name,
            description = description,
            stepCount = stepCount,
            createdAt = createdAt,
            syncedAt = syncedAt,
        )

    private fun NovelEntity.toSummary(): NovelSummary =
        NovelSummary(
            id = id,
            title = title,
            author = author,
            chapterCount = chapterCount,
            localCoverPath = localCoverPath,
            createdAt = createdAt,
        )

    private fun PipelineEntity.toSummary(): PipelineSummary =
        PipelineSummary(
            id = id,
            name = name,
            description = description,
            stepCount = stepCount,
            createdAt = createdAt,
        )

    private fun InstanceCardRow.toSummary(): InstanceSummary =
        InstanceSummary(
            instanceKey = instanceKey,
            novelId = novelId,
            novelTitle = novelTitle,
            novelAuthor = novelAuthor,
            totalChapters = totalChapters,
            localCoverPath = localCoverPath,
            pipelineId = pipelineId,
            pipelineName = pipelineName,
            cursorId = cursorId,
            status = InstanceStatus.fromRaw(cursorStatus),
            seekChapter = seekChapter,
            edgeCompletedChapters = edgeCompletedChapters,
            edgeInFlightChapters = edgeInFlightChapters,
            cachedTextChapters = cachedTextChapters,
            cachedAudioChapters = cachedAudioChapters,
            lastReadChapter = lastReadChapter,
            lastAudioChapter = lastAudioChapter,
            lastMode = ReadingMode.fromRaw(lastMode),
            lastOpenedAt = lastOpenedAt,
            updatedAt = updatedAt,
        )

    override suspend fun setDefaultAiConfig(config: AiProviderConfig) {
        authStore.setDefaultAiConfig(config)
    }

    override fun observeChatSessions(novelId: String): Flow<List<ChatSessionSummary>> =
        chatOrchestrator.observeSessionsForNovel(novelId)

    override fun observeAllChatSessions(): Flow<List<ChatSessionSummary>> =
        chatOrchestrator.observeAllSessions()

    override fun observeChatMessages(sessionId: String): Flow<List<ChatMessageItem>> =
        chatOrchestrator.observeMessages(sessionId)

    override suspend fun createChatSession(novelId: String, title: String): String =
        chatOrchestrator.createSession(novelId = novelId, title = title)

    override suspend fun renameChatSession(sessionId: String, title: String) {
        chatOrchestrator.renameSession(sessionId = sessionId, title = title)
    }

    override suspend fun deleteChatSession(sessionId: String) {
        chatOrchestrator.deleteSession(sessionId = sessionId)
    }

    override suspend fun sendChatMessage(sessionId: String, text: String) {
        chatOrchestrator.sendMessage(sessionId = sessionId, userText = text)
    }

    override suspend fun approveChatProposal(
        messageId: String,
        attachToNovelOverride: Boolean?,
    ) {
        chatOrchestrator.approveProposal(
            messageId = messageId,
            attachToNovelOverride = attachToNovelOverride,
        )
    }

    override suspend fun rejectChatProposal(messageId: String, feedback: String?) {
        chatOrchestrator.rejectProposal(messageId = messageId, feedback = feedback)
    }

    // Cloud operations and telemetry.

    override suspend fun pingHealthLatencyMs(): Long {
        val startNanos = System.nanoTime()
        apiClient.health()
        return ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
    }

    override suspend fun getCloudOverview(range: CloudRange): CloudOverview {
        val dto = apiClient.getCloudOverview(range.apiValue)
        return CloudOverview(
            serverTime = dto.serverTime,
            cronFeeder = dto.cronFeeder?.let {
                CronFeederStatus(
                    cron = it.cron,
                    ranAt = it.ranAt,
                    activeCursorId = it.activeCursorId,
                    activeCursorStatus = it.activeCursorStatus,
                    dispatchedCount = it.dispatchedCount,
                    inFlight = it.inFlight,
                    windowSize = it.windowSize,
                    expiredAudioPurged = it.expiredAudioPurged,
                    expiredPairingCodesPurged = it.expiredPairingCodesPurged,
                    aiEventsPruned = it.aiEventsPruned,
                )
            },
            workersOnline = dto.workersSummary.online,
            workersProcessing = dto.workersSummary.processing,
            workersTotal = dto.workersSummary.total,
            avgChapterMs = dto.workersSummary.avgChapterMs,
            activeCursors = dto.queueSummary.activeCursors,
            pendingCursors = dto.queueSummary.pendingCursors,
            inFlight = dto.queueSummary.inFlight,
            windowSize = dto.queueSummary.windowSize,
            failuresCount = dto.queueSummary.failuresCount,
            novelsCount = dto.counts.novels,
            chaptersCount = dto.counts.chapters,
            pipelinesCount = dto.counts.pipelines,
            stagesCount = dto.counts.stages,
            tokensCount = dto.counts.tokens,
        )
    }

    override suspend fun getCloudUsage(range: CloudRange, refresh: Boolean): CloudUsage {
        val dto = apiClient.getCloudUsage(range.apiValue, refresh)
        fun com.readmaxing.core.api.UsageMetricSeriesDto.toDomain() = UsageMetricSeries(
            total = total,
            unit = unit,
            secondaryLabel = secondaryLabel,
            secondaryValue = secondaryValue,
            points = points.map { UsageDataPoint(ts = it.ts, value = it.value, secondary = it.secondary) },
        )
        return CloudUsage(
            range = range,
            bucketInterval = dto.bucketInterval,
            source = dto.source,
            analyticsConfigured = dto.analyticsConfigured,
            warning = dto.warning,
            workers = dto.series.workers.toDomain(),
            d1Writes = dto.series.d1Writes.toDomain(),
            d1Reads = dto.series.d1Reads.toDomain(),
            queues = dto.series.queues.toDomain(),
            r2Ops = dto.series.r2Ops.toDomain(),
        )
    }

    override suspend fun getCloudWorkers(): CloudWorkers {
        val dto = apiClient.getCloudWorkers()
        return CloudWorkers(
            workers = dto.workers.map { w ->
                WorkerNode(
                    tokenId = w.tokenId,
                    name = w.name,
                    online = w.online,
                    state = w.state,
                    uptimeSeconds = w.uptimeSeconds,
                    chaptersCompleted = w.chaptersCompleted,
                    chaptersFailed = w.chaptersFailed,
                    chaptersLast24h = w.chaptersLast24h,
                    avgChapterMs = w.avgChapterMs,
                    recentAvgChapterMs = w.recentAvgChapterMs,
                    lastChapterDurationMs = w.lastChapterDurationMs,
                    chaptersPerHour = w.chaptersPerHour,
                    cpuCores = w.cpuCores,
                    cpuPercent = w.cpuPercent,
                    memoryUsedMb = w.memoryUsedMb,
                    memoryTotalMb = w.memoryTotalMb,
                    loadedModels = w.loadedModels,
                    hostname = w.hostname,
                    platform = w.platform,
                    arch = w.arch,
                    pythonVersion = w.pythonVersion,
                    workerVersion = w.workerVersion,
                    startedAt = w.startedAt,
                    lastHeartbeatAt = w.lastHeartbeatAt,
                    lastCompletedAt = w.lastCompletedAt,
                    currentJob = w.currentJob?.let { j ->
                        WorkerCurrentJob(
                            novelId = j.novelId,
                            novelTitle = j.novelTitle,
                            pipelineId = j.pipelineId,
                            pipelineName = j.pipelineName,
                            chapterNumber = j.chapterNumber,
                            stageType = j.stageType,
                            startedAt = j.startedAt,
                        )
                    },
                )
            },
            onlineThresholdSeconds = dto.onlineThresholdSeconds,
            serverTime = dto.serverTime,
        )
    }

    override suspend fun getCloudAiUsage(range: CloudRange): AiUsage {
        val dto = apiClient.getCloudAi(range.apiValue)
        return AiUsage(
            range = range,
            totalRequests = dto.summary.totalRequests,
            cachedRequests = dto.summary.cachedRequests,
            uncachedRequests = dto.summary.uncachedRequests,
            errorCount = dto.summary.errorCount,
            cacheHitRate = dto.summary.cacheHitRate,
            inputTokens = dto.summary.inputTokens,
            outputTokens = dto.summary.outputTokens,
            totalTokens = dto.summary.totalTokens,
            avgLatencyMs = dto.summary.avgLatencyMs,
            estimatedCostUsd = dto.summary.estimatedCostUsd,
            byModel = dto.byModel.map { m ->
                AiModelBreakdown(
                    provider = m.provider,
                    model = m.model,
                    requests = m.requests,
                    cachedRequests = m.cachedRequests,
                    errorCount = m.errorCount,
                    inputTokens = m.inputTokens,
                    outputTokens = m.outputTokens,
                    totalTokens = m.totalTokens,
                    avgLatencyMs = m.avgLatencyMs,
                    estimatedCostUsd = m.estimatedCostUsd,
                )
            },
            cacheEntryCount = dto.cache.entryCount,
            cacheTotalBytes = dto.cache.totalBytes,
            cacheTopNovels = dto.cache.topNovels.map { n ->
                AiCacheNovelEntry(
                    novelId = n.novelId,
                    novelTitle = n.novelTitle,
                    entryCount = n.entryCount,
                    totalBytes = n.totalBytes,
                )
            },
        )
    }

    override suspend fun getCloudStorage(): CloudStorage {
        val dto = apiClient.getCloudStorage()
        return CloudStorage(
            r2TotalBytes = dto.r2.totalBytes,
            r2ObjectCount = dto.r2.objectCount,
            r2Expiring7dCount = dto.r2.expiring7dCount,
            r2Expiring7dBytes = dto.r2.expiring7dBytes,
            r2ExpiredPendingCount = dto.r2.expiredPendingCount,
            r2ByFormat = dto.r2.byFormat.map { R2FormatBreakdown(it.audioFormat, it.objectCount, it.totalBytes) },
            r2TopNovels = dto.r2.topNovels.map { R2NovelBreakdown(it.novelId, it.novelTitle, it.objectCount, it.totalBytes) },
            d1FileSizeBytes = dto.d1.fileSizeBytes,
            d1ChaptersTextBytes = dto.d1.chaptersTextBytes,
            d1AiCacheBytes = dto.d1.aiCacheBytes,
            d1RowCounts = D1RowCounts(
                novels = dto.d1.rowCounts.novels,
                chapters = dto.d1.rowCounts.chapters,
                chapterAudio = dto.d1.rowCounts.chapterAudio,
                chapterReceipts = dto.d1.rowCounts.chapterReceipts,
                chapterFailures = dto.d1.rowCounts.chapterFailures,
                aiArtifactCache = dto.d1.rowCounts.aiArtifactCache,
                aiUsageEvents = dto.d1.rowCounts.aiUsageEvents,
                pipelines = dto.d1.rowCounts.pipelines,
                cursors = dto.d1.rowCounts.cursors,
                authTokens = dto.d1.rowCounts.authTokens,
            ),
        )
    }

    override suspend fun getRecentActivity(limit: Int): List<RecentActivityItem> =
        apiClient.getCloudActivity(limit).items.map { item ->
            RecentActivityItem(
                novelId = item.novelId,
                novelTitle = item.novelTitle,
                pipelineId = item.pipelineId,
                pipelineName = item.pipelineName,
                chapterNumber = item.chapterNumber,
                chapterTitle = item.chapterTitle,
                workerName = item.workerName,
                durationMs = item.durationMs,
                audioSizeBytes = item.audioSizeBytes,
                failed = item.failed,
                completedAt = item.completedAt,
            )
        }

    override suspend fun listCloudCursors(): CloudCursorsSnapshot {
        val resp = apiClient.listCursors()
        return CloudCursorsSnapshot(
            cursors = resp.cursors.map { c ->
                CloudCursor(
                    id = c.id,
                    novelId = c.novelId,
                    novelTitle = c.novelTitle,
                    novelAuthor = c.novelAuthor,
                    pipelineId = c.pipelineId,
                    pipelineName = c.pipelineName,
                    status = InstanceStatus.fromRaw(c.status),
                    priority = c.priority,
                    seekChapter = c.seekChapter,
                    windowSize = c.windowSize,
                    totalChapters = c.totalChapters,
                    completedChapters = c.completedChapters,
                    inFlightChapters = c.inFlightChapters,
                    updatedAt = c.updatedAt,
                )
            },
            maxCursors = resp.maxCursors,
            defaultWindowSize = resp.defaultWindowSize,
            inFlight = resp.inFlight,
        )
    }

    override suspend fun triggerFeeder() {
        apiClient.triggerFeeder()
    }

    override suspend fun patchCursorStatus(cursorId: String, status: String, trigger: Boolean?) {
        val resp = apiClient.patchCursor(
            cursorId = cursorId,
            patch = PatchCursorRequest(status = status, trigger = trigger),
        )
        if (resp.cursor != null) {
            upsertInstanceFromCursor(resp.cursor, clockSeconds())
        }
    }

    override suspend fun getPipelineDetail(pipelineId: String): PipelineDetail {
        val dto = apiClient.getPipeline(pipelineId)
        return PipelineDetail(
            id = dto.id,
            name = dto.name,
            description = dto.description,
            steps = dto.steps.sortedBy { it.stepOrder }.map { step ->
                val type = StageType.fromRaw(step.stageType)
                val cfg = step.config
                val summary = when (type) {
                    StageType.AI -> listOfNotNull(
                        cfg?.get("provider")?.toString()?.trim('"'),
                        cfg?.get("model_name")?.toString()?.trim('"'),
                    ).joinToString(" Â· ").ifBlank { null }
                    StageType.TTS -> listOfNotNull(
                        cfg?.get("engine_id")?.toString()?.trim('"'),
                        cfg?.get("model_name")?.toString()?.trim('"'),
                        cfg?.get("audio_format")?.toString()?.trim('"'),
                    ).joinToString(" Â· ").ifBlank { null }
                    StageType.REGEX -> {
                        val rules = cfg?.get("rules") as? kotlinx.serialization.json.JsonArray
                        if (rules != null) "${rules.size} regex rule${if (rules.size == 1) "" else "s"}" else null
                    }
                }
                PipelineStepDetail(
                    stepOrder = step.stepOrder,
                    stageType = type,
                    stageId = step.stageId,
                    stageName = step.stageName ?: step.stageId,
                    summary = summary,
                )
            },
            createdAt = dto.createdAt,
        )
    }

    override suspend fun renamePipeline(
        pipelineId: String,
        name: String,
        description: String?,
    ): PipelineSummary {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Pipeline name is required" }
        val updated = apiClient.patchPipeline(
            pipelineId = pipelineId,
            request = com.readmaxing.core.api.PatchPipelineRequest(
                name = cleanName,
                description = description?.trim(),
            ),
        )
        val now = clockSeconds()
        val existing = database.pipelineDao().getById(pipelineId)
        val entity = PipelineEntity(
            id = updated.id,
            name = updated.name,
            description = updated.description,
            stepCount = updated.stepCount,
            hasTts = existing?.hasTts ?: false,
            createdAt = updated.createdAt,
            syncedAt = now,
        )
        database.pipelineDao().upsert(entity)
        return entity.toSummary()
    }

    override suspend fun deletePipeline(pipelineId: String): Int {
        val resp = apiClient.deletePipeline(pipelineId)
        database.pipelineDao().deleteById(pipelineId)
        return resp.deletedAudioObjects
    }

    override suspend fun deleteStage(stageType: StageType, stageId: String) {
        apiClient.deleteStage(stageType.name, stageId)
    }

    override suspend fun listFailures(): List<WorkFailure> =
        apiClient.listAllWorkFailures().map { f ->
            WorkFailure(
                id = f.id,
                novelId = f.novelId,
                novelTitle = f.novelTitle,
                pipelineId = f.pipelineId,
                pipelineName = f.pipelineName,
                chapterNumber = f.chapterNumber,
                chapterTitle = f.chapterTitle,
                failedStageType = f.failedStageType,
                failedStepOrder = f.failedStepOrder,
                errorMessage = f.errorMessage,
                attemptCount = f.attemptCount,
                createdAt = f.createdAt,
            )
        }

    override suspend fun retryFailure(failureId: String) {
        apiClient.deleteWorkFailure(failureId = failureId, trigger = true)
    }

    override suspend fun retryAllFailures(failures: List<WorkFailure>): Int {
        if (failures.isEmpty()) return 0
        val distinctNovels = failures.map { it.novelId }.distinct()
        var deletedTotal = 0
        distinctNovels.forEachIndexed { index, novelId ->
            val resp = apiClient.deleteWorkFailures(
                novelId = novelId,
                trigger = index == distinctNovels.lastIndex,
            )
            deletedTotal += resp.deleted
        }
        return deletedTotal
    }

    override suspend fun clearAiCache(all: Boolean, novelId: String?, aiStageId: String?): Int =
        apiClient.clearAiCache(all = all, novelId = novelId, aiStageId = aiStageId).deleted

    override suspend fun getLocalStorageStats(): LocalStorageStats = coroutineScope {
        val audioDeferred = async { audioStore.storageStats() }
        val coverDeferred = async { coverStore.storageStats() }
        val (audioBytes, audioFiles) = audioDeferred.await()
        val (coverBytes, coverFiles) = coverDeferred.await()
        LocalStorageStats(
            audioBytes = audioBytes,
            audioFileCount = audioFiles,
            coverBytes = coverBytes,
            coverFileCount = coverFiles,
        )
    }

    override suspend fun clearLocalAudioCache() {
        audioStore.clearAll()
        database.chapterDao().clearLocalAudioPaths()
    }

    override suspend fun purgeExpiredEdgeStorage(): PurgeExpiredResult {
        val resp = apiClient.purgeExpiredCloudStorage()
        return PurgeExpiredResult(
            expiredAudioPurged = resp.expiredAudioPurged,
            expiredPairingCodesPurged = resp.expiredPairingCodesPurged,
            aiEventsPruned = resp.aiEventsPruned,
        )
    }

    override suspend fun listTokens(): List<AuthTokenInfo> =
        apiClient.listAllAuthTokens().map { t ->
            AuthTokenInfo(
                id = t.id,
                name = t.name,
                role = t.role,
                createdAt = t.createdAt,
                lastUsedAt = t.lastUsedAt,
                revokedAt = t.revokedAt,
            )
        }

    override suspend fun createPairingCode(role: String, label: String?): PairingCode {
        val resp = apiClient.createPairingCode(
            com.readmaxing.core.api.CreatePairingCodeRequest(
                role = role.trim().uppercase(),
                label = label?.trim()?.takeIf { it.isNotEmpty() },
            ),
        )
        return PairingCode(
            code = resp.code,
            role = resp.role,
            label = resp.label,
            expiresAt = resp.expiresAt,
            expiresIn = resp.expiresIn,
        )
    }

    override suspend fun revokeToken(tokenId: String) {
        apiClient.revokeAuthToken(tokenId)
    }

    companion object {
        fun create(context: Context): ReadMaxingLibrary {
            val appContext = context.applicationContext
            val authStore = AuthStore(appContext)
            val database = ReadMaxingDatabase.create(appContext)
            val apiClient = EdgeApiClient(credentialProvider = authStore)
            val coverStore = CoverStore(File(appContext.filesDir, "covers"))
            val audioStore = AudioStore(File(appContext.filesDir, "audio"))
            val epubTransferService = EpubTransferService(
                apiClient = apiClient,
                coverStore = coverStore,
                tempDir = File(appContext.cacheDir, "epub_work"),
            )
            return ReadMaxingLibraryImpl(
                database = database,
                authStore = authStore,
                apiClient = apiClient,
                coverStore = coverStore,
                audioStore = audioStore,
                epubTransferService = epubTransferService,
            )
        }
    }
}
