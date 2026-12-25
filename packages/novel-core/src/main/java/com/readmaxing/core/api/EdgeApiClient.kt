package com.readmaxing.core.api

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.min

interface EdgeCredentialProvider {
    suspend fun getBaseUrl(): String?
    suspend fun getBearerToken(): String?
}

data class AudioStreamResponse(
    val inputStream: InputStream,
    val contentType: String?,
    val contentLength: Long,
    val sha256Header: String?,
    val eTag: String?,
    private val response: Response,
) : AutoCloseable {
    override fun close() {
        response.close()
    }
}

class EdgeApiClient(
    private val credentialProvider: EdgeCredentialProvider,
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val maxRetryAfterMs: Long = DEFAULT_MAX_RETRY_AFTER_MS,
    private val delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
) {
    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
    }

    suspend fun health(overrideBaseUrl: String? = null): HealthResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("health"),
            responseSerializer = HealthResponse.serializer(),
            requireAuth = false,
            overrideBaseUrl = overrideBaseUrl,
        )

    suspend fun redeemPairingCode(
        baseUrl: String,
        code: String,
        deviceName: String,
    ): RedeemResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("auth", "redeem"),
            requestBody = json.encodeToString(
                RedeemRequest.serializer(),
                RedeemRequest(code = code.trim(), deviceName = deviceName.trim()),
            ),
            responseSerializer = RedeemResponse.serializer(),
            requireAuth = false,
            overrideBaseUrl = baseUrl,
        )

    suspend fun getMe(): AuthMeResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("auth", "me"),
            responseSerializer = AuthMeResponse.serializer(),
            requireAuth = true,
        )

    suspend fun listNovels(page: Int = 1, limit: Int = 100): NovelsPageResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("novels"),
            queryParams = mapOf("page" to page.toString(), "limit" to limit.toString()),
            responseSerializer = NovelsPageResponse.serializer(),
        )

    suspend fun listAllNovels(pageLimit: Int = 100): List<NovelDto> =
        collectAllPages(pageLimit) { page, limit ->
            val resp = listNovels(page = page, limit = limit)
            resp.novels to resp.pagination
        }

    suspend fun getNovel(novelId: String): NovelDto =
        requestJson(
            method = "GET",
            pathSegments = listOf("novels", novelId),
            responseSerializer = NovelDto.serializer(),
        )

    suspend fun createNovel(request: CreateNovelRequest): NovelDto =
        requestJson(
            method = "POST",
            pathSegments = listOf("novels"),
            requestBody = json.encodeToString(CreateNovelRequest.serializer(), request),
            responseSerializer = NovelDto.serializer(),
            timeoutSeconds = 120L,
        )

    suspend fun deleteNovel(novelId: String): DeleteNovelResponse =
        requestJson(
            method = "DELETE",
            pathSegments = listOf("novels", novelId),
            responseSerializer = DeleteNovelResponse.serializer(),
        )

    suspend fun listChapters(
        novelId: String,
        page: Int = 1,
        limit: Int = 100,
        includeContent: Boolean = false,
    ): ChaptersPageResponse {
        val params = buildMap {
            put("page", page.toString())
            put("limit", limit.toString())
            if (includeContent) put("include_content", "true")
        }
        return requestJson(
            method = "GET",
            pathSegments = listOf("novels", novelId, "chapters"),
            queryParams = params,
            responseSerializer = ChaptersPageResponse.serializer(),
        )
    }

    suspend fun downloadNovelPage(
        novelId: String,
        pipelineId: String? = null,
        fromChapter: Int? = null,
        toChapter: Int? = null,
        page: Int = 1,
        limit: Int = 100,
    ): DownloadNovelResponse {
        val params = buildMap {
            put("page", page.toString())
            put("limit", limit.toString())
            if (!pipelineId.isNullOrBlank()) put("pipeline_id", pipelineId)
            if (fromChapter != null) put("from_chapter", fromChapter.toString())
            if (toChapter != null) put("to_chapter", toChapter.toString())
        }
        return requestJson(
            method = "GET",
            pathSegments = listOf("novels", novelId, "download"),
            queryParams = params,
            responseSerializer = DownloadNovelResponse.serializer(),
            timeoutSeconds = 60L,
        )
    }

    suspend fun downloadAllChapters(
        novelId: String,
        pipelineId: String? = null,
        fromChapter: Int? = null,
        toChapter: Int? = null,
        pageLimit: Int = 100,
        onPage: (page: Int, totalPages: Int, chaptersLoaded: Int) -> Unit = { _, _, _ -> },
    ): DownloadNovelResponse {
        var page = 1
        var firstNovel: NovelDto? = null
        var pipelineMeta: DownloadPipelineMetaDto? = null
        val allChapters = mutableListOf<ResolvedChapterDto>()
        var processedTotal = 0
        var uncachedTotal = 0
        var lastPagination = PaginationMeta()

        while (true) {
            val response = downloadNovelPage(
                novelId = novelId,
                pipelineId = pipelineId,
                fromChapter = fromChapter,
                toChapter = toChapter,
                page = page,
                limit = pageLimit,
            )
            if (firstNovel == null) {
                firstNovel = response.novel
                pipelineMeta = response.pipeline
            }
            allChapters.addAll(response.chapters)
            processedTotal += response.stats.processedChapters
            uncachedTotal += response.stats.uncachedChapters
            lastPagination = response.pagination
            onPage(page, maxOf(response.pagination.totalPages, page), allChapters.size)
            if (!response.pagination.hasNext) break
            page++
        }

        return DownloadNovelResponse(
            novel = firstNovel,
            pipeline = pipelineMeta,
            chapters = allChapters,
            stats = DownloadStatsDto(
                totalChapters = allChapters.size,
                processedChapters = processedTotal,
                uncachedChapters = uncachedTotal,
            ),
            pagination = lastPagination,
        )
    }

    suspend fun downloadChapter(
        novelId: String,
        chapterNumber: Int,
        pipelineId: String? = null,
    ): DownloadChapterResponse {
        val params = if (!pipelineId.isNullOrBlank()) mapOf("pipeline_id" to pipelineId) else emptyMap()
        return requestJson(
            method = "GET",
            pathSegments = listOf("novels", novelId, "download", "chapters", chapterNumber.toString()),
            queryParams = params,
            responseSerializer = DownloadChapterResponse.serializer(),
        )
    }

    suspend fun listPipelines(page: Int = 1, limit: Int = 100): PipelinesPageResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("pipelines"),
            queryParams = mapOf("page" to page.toString(), "limit" to limit.toString()),
            responseSerializer = PipelinesPageResponse.serializer(),
        )

    suspend fun listAllPipelines(pageLimit: Int = 100): List<PipelineSummaryDto> =
        collectAllPages(pageLimit) { page, limit ->
            val resp = listPipelines(page = page, limit = limit)
            resp.pipelines to resp.pagination
        }

    suspend fun getPipeline(pipelineId: String): PipelineDetailDto =
        requestJson(
            method = "GET",
            pathSegments = listOf("pipelines", pipelineId),
            responseSerializer = PipelineDetailDto.serializer(),
        )

    suspend fun createPipeline(request: CreatePipelineRequest): PipelineDetailDto =
        requestJson(
            method = "POST",
            pathSegments = listOf("pipelines"),
            requestBody = json.encodeToString(CreatePipelineRequest.serializer(), request),
            responseSerializer = PipelineDetailDto.serializer(),
        )

    suspend fun listStages(page: Int = 1, limit: Int = 100): StagesPageResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("stages"),
            queryParams = mapOf("page" to page.toString(), "limit" to limit.toString()),
            responseSerializer = StagesPageResponse.serializer(),
        )

    suspend fun listAllStages(pageLimit: Int = 100): List<StageSummaryDto> =
        collectAllPages(pageLimit) { page, limit ->
            val resp = listStages(page = page, limit = limit)
            resp.stages to resp.pagination
        }

    suspend fun createRegexStage(request: CreateRegexStageRequest): CreatedStageResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("stages", "regex"),
            requestBody = json.encodeToString(CreateRegexStageRequest.serializer(), request),
            responseSerializer = CreatedStageResponse.serializer(),
        )

    suspend fun createAiStage(request: CreateAiStageRequest): CreatedStageResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("stages", "ai"),
            requestBody = json.encodeToString(CreateAiStageRequest.serializer(), request),
            responseSerializer = CreatedStageResponse.serializer(),
        )

    suspend fun createTtsStage(request: CreateTtsStageRequest): CreatedStageResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("stages", "tts"),
            requestBody = json.encodeToString(CreateTtsStageRequest.serializer(), request),
            responseSerializer = CreatedStageResponse.serializer(),
        )

    suspend fun listAiProviders(includeDisabled: Boolean = false): AiProvidersResponse {
        val params = if (includeDisabled) mapOf("include_disabled" to "true") else emptyMap()
        return requestJson(
            method = "GET",
            pathSegments = listOf("ai", "providers"),
            queryParams = params,
            responseSerializer = AiProvidersResponse.serializer(),
        )
    }

    suspend fun patchAiProvider(
        providerId: String,
        request: PatchAiProviderRequest,
    ): AiProviderDto =
        requestJson(
            method = "PATCH",
            pathSegments = listOf("ai", "providers", providerId),
            requestBody = json.encodeToString(PatchAiProviderRequest.serializer(), request),
            responseSerializer = AiProviderDto.serializer(),
        )

    suspend fun addAiProviderModel(
        providerId: String,
        request: AddAiProviderModelRequest,
    ): AddedAiProviderModelResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("ai", "providers", providerId, "models"),
            requestBody = json.encodeToString(AddAiProviderModelRequest.serializer(), request),
            responseSerializer = AddedAiProviderModelResponse.serializer(),
        )

    suspend fun deleteAiProviderModel(
        providerId: String,
        modelId: String,
    ): DeleteAiProviderModelResponse =
        requestJson(
            method = "DELETE",
            pathSegments = listOf("ai", "providers", providerId, "models"),
            queryParams = mapOf("model_id" to modelId),
            responseSerializer = DeleteAiProviderModelResponse.serializer(),
        )

    suspend fun listTtsEngines(page: Int = 1, limit: Int = 100): TtsEnginesPageResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("stages", "tts", "engines"),
            queryParams = mapOf("page" to page.toString(), "limit" to limit.toString()),
            responseSerializer = TtsEnginesPageResponse.serializer(),
        )

    suspend fun listAllTtsEngines(pageLimit: Int = 100): List<TtsEngineDto> =
        collectAllPages(pageLimit) { page, limit ->
            val resp = listTtsEngines(page = page, limit = limit)
            resp.engines to resp.pagination
        }

    suspend fun aiGenerate(request: AiGenerateRequest): AiGenerateResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("ai", "generate"),
            requestBody = json.encodeToString(AiGenerateRequest.serializer(), request),
            responseSerializer = AiGenerateResponse.serializer(),
            timeoutSeconds = 90L,
        )

    suspend fun listCursors(): CursorsListResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("cursors"),
            responseSerializer = CursorsListResponse.serializer(),
        )

    suspend fun getCursor(cursorId: String): CursorDto =
        requestJson(
            method = "GET",
            pathSegments = listOf("cursors", cursorId),
            responseSerializer = CursorDto.serializer(),
        )

    suspend fun createCursor(request: CreateCursorRequest): CursorMutationResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("cursors"),
            requestBody = json.encodeToString(CreateCursorRequest.serializer(), request),
            responseSerializer = CursorMutationResponse.serializer(),
        )

    suspend fun patchCursor(cursorId: String, patch: PatchCursorRequest): CursorMutationResponse =
        requestJson(
            method = "PATCH",
            pathSegments = listOf("cursors", cursorId),
            requestBody = json.encodeToString(PatchCursorRequest.serializer(), patch),
            responseSerializer = CursorMutationResponse.serializer(),
        )

    suspend fun deleteCursor(cursorId: String): DeleteCursorResponse =
        requestJson(
            method = "DELETE",
            pathSegments = listOf("cursors", cursorId),
            responseSerializer = DeleteCursorResponse.serializer(),
        )

    suspend fun triggerFeeder(): CursorMutationResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("cursors", "trigger"),
            requestBody = "{}",
            responseSerializer = CursorMutationResponse.serializer(),
        )

    // ── Cloud Telemetry & Operations ─────────────────────────────────────────

    suspend fun getCloudOverview(range: String = "24h"): CloudOverviewResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("cloud", "overview"),
            queryParams = mapOf("range" to range),
            responseSerializer = CloudOverviewResponse.serializer(),
        )

    suspend fun getCloudUsage(range: String = "24h", refresh: Boolean = false): CloudUsageResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("cloud", "usage"),
            queryParams = buildMap {
                put("range", range)
                if (refresh) put("refresh", "true")
            },
            responseSerializer = CloudUsageResponse.serializer(),
        )

    suspend fun getCloudWorkers(): CloudWorkersResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("cloud", "workers"),
            responseSerializer = CloudWorkersResponse.serializer(),
        )

    suspend fun getCloudAi(range: String = "24h"): CloudAiUsageResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("cloud", "ai"),
            queryParams = mapOf("range" to range),
            responseSerializer = CloudAiUsageResponse.serializer(),
        )

    suspend fun getCloudStorage(): CloudStorageResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("cloud", "storage"),
            responseSerializer = CloudStorageResponse.serializer(),
        )

    suspend fun purgeExpiredCloudStorage(): PurgeExpiredResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("cloud", "storage", "purge-expired"),
            requestBody = "{}",
            responseSerializer = PurgeExpiredResponse.serializer(),
        )

    suspend fun getCloudActivity(limit: Int = 20): CloudActivityResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("cloud", "activity"),
            queryParams = mapOf("limit" to limit.toString()),
            responseSerializer = CloudActivityResponse.serializer(),
        )

    // ── Work Failures ────────────────────────────────────────────────────────

    suspend fun listWorkFailures(
        page: Int = 1,
        limit: Int = 50,
        novelId: String? = null,
        pipelineId: String? = null,
    ): WorkFailuresPageResponse {
        val params = buildMap {
            put("page", page.toString())
            put("limit", limit.toString())
            if (!novelId.isNullOrBlank()) put("novel_id", novelId)
            if (!pipelineId.isNullOrBlank()) put("pipeline_id", pipelineId)
        }
        return requestJson(
            method = "GET",
            pathSegments = listOf("work", "failures"),
            queryParams = params,
            responseSerializer = WorkFailuresPageResponse.serializer(),
        )
    }

    suspend fun listAllWorkFailures(pageLimit: Int = 100): List<WorkFailureDto> =
        collectAllPages(pageLimit) { page, limit ->
            val resp = listWorkFailures(page = page, limit = limit)
            resp.failures to resp.pagination
        }

    suspend fun deleteWorkFailure(
        failureId: String,
        trigger: Boolean = true,
    ): DeleteFailureResponse =
        requestJson(
            method = "DELETE",
            pathSegments = listOf("work", "failures", failureId),
            queryParams = mapOf("trigger" to trigger.toString()),
            responseSerializer = DeleteFailureResponse.serializer(),
        )

    suspend fun deleteWorkFailures(
        novelId: String? = null,
        pipelineId: String? = null,
        chapterNumber: Int? = null,
        trigger: Boolean = true,
    ): DeleteFailuresBulkResponse {
        val params = buildMap {
            if (!novelId.isNullOrBlank()) put("novel_id", novelId)
            if (!pipelineId.isNullOrBlank()) put("pipeline_id", pipelineId)
            if (chapterNumber != null) put("chapter_number", chapterNumber.toString())
            put("trigger", trigger.toString())
        }
        return requestJson(
            method = "DELETE",
            pathSegments = listOf("work", "failures"),
            queryParams = params,
            responseSerializer = DeleteFailuresBulkResponse.serializer(),
        )
    }

    // ── AI Cache & Pipeline/Stage Mutations ──────────────────────────────────

    suspend fun clearAiCache(
        all: Boolean = false,
        novelId: String? = null,
        aiStageId: String? = null,
    ): ClearAiCacheResponse {
        val params = buildMap {
            if (all) put("all", "true")
            if (!novelId.isNullOrBlank()) put("novel_id", novelId)
            if (!aiStageId.isNullOrBlank()) put("ai_stage_id", aiStageId)
        }
        return requestJson(
            method = "DELETE",
            pathSegments = listOf("ai", "cache"),
            queryParams = params,
            responseSerializer = ClearAiCacheResponse.serializer(),
        )
    }

    suspend fun patchPipeline(
        pipelineId: String,
        request: PatchPipelineRequest,
    ): PipelineSummaryDto =
        requestJson(
            method = "PATCH",
            pathSegments = listOf("pipelines", pipelineId),
            requestBody = json.encodeToString(PatchPipelineRequest.serializer(), request),
            responseSerializer = PipelineSummaryDto.serializer(),
        )

    suspend fun deletePipeline(pipelineId: String): DeletePipelineResponse =
        requestJson(
            method = "DELETE",
            pathSegments = listOf("pipelines", pipelineId),
            responseSerializer = DeletePipelineResponse.serializer(),
        )

    suspend fun deleteStage(stageType: String, stageId: String): DeleteStageResponse {
        val segment = stageType.trim().lowercase()
        return requestJson(
            method = "DELETE",
            pathSegments = listOf("stages", segment, stageId),
            responseSerializer = DeleteStageResponse.serializer(),
        )
    }

    // ── Auth Tokens & Pairing ────────────────────────────────────────────────

    suspend fun listAuthTokens(page: Int = 1, limit: Int = 100): AuthTokensPageResponse =
        requestJson(
            method = "GET",
            pathSegments = listOf("auth", "tokens"),
            queryParams = mapOf("page" to page.toString(), "limit" to limit.toString()),
            responseSerializer = AuthTokensPageResponse.serializer(),
        )

    suspend fun listAllAuthTokens(pageLimit: Int = 100): List<AuthTokenDto> =
        collectAllPages(pageLimit) { page, limit ->
            val resp = listAuthTokens(page = page, limit = limit)
            resp.tokens to resp.pagination
        }

    suspend fun createPairingCode(request: CreatePairingCodeRequest): PairingCodeResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("auth", "pair"),
            requestBody = json.encodeToString(CreatePairingCodeRequest.serializer(), request),
            responseSerializer = PairingCodeResponse.serializer(),
        )

    suspend fun revokeAuthToken(tokenId: String): RevokeTokenResponse =
        requestJson(
            method = "POST",
            pathSegments = listOf("auth", "revoke"),
            requestBody = json.encodeToString(RevokeTokenRequest.serializer(), RevokeTokenRequest(tokenId)),
            responseSerializer = RevokeTokenResponse.serializer(),
        )

    suspend fun listAudio(
        novelId: String,
        pipelineId: String? = null,
        page: Int = 1,
        limit: Int = 100,
    ): NovelAudioPageResponse {
        val params = buildMap {
            put("page", page.toString())
            put("limit", limit.toString())
            if (!pipelineId.isNullOrBlank()) put("pipeline_id", pipelineId)
        }
        return requestJson(
            method = "GET",
            pathSegments = listOf("novels", novelId, "audio"),
            queryParams = params,
            responseSerializer = NovelAudioPageResponse.serializer(),
        )
    }

    suspend fun openChapterAudioStream(
        novelId: String,
        chapterNumber: Int,
        pipelineId: String,
        rangeHeader: String? = null,
    ): AudioStreamResponse {
        val url = buildUrl(
            overrideBaseUrl = null,
            pathSegments = listOf("novels", novelId, "chapters", chapterNumber.toString(), "audio"),
            queryParams = mapOf("pipeline_id" to pipelineId),
        )
        val headers = buildMap {
            put("Accept", "*/*")
            if (!rangeHeader.isNullOrBlank()) put("Range", rangeHeader)
        }
        val response = executeWithRetry(
            method = "GET",
            url = url,
            body = null,
            requireAuth = true,
            extraHeaders = headers,
            timeoutSeconds = 120L,
        )
        if (!response.isSuccessful) {
            val errorText = response.use { it.body.string() }
            throw buildHttpError(response.code, response.message, errorText, url.toString())
        }
        val body = response.body
        return AudioStreamResponse(
            inputStream = body.byteStream(),
            contentType = response.header("Content-Type"),
            contentLength = body.contentLength(),
            sha256Header = response.header("X-Audio-Sha256"),
            eTag = response.header("ETag"),
            response = response,
        )
    }

    internal suspend fun <T> collectAllPages(
        pageLimit: Int,
        maxPages: Int = MAX_PAGES,
        fetchPage: suspend (page: Int, limit: Int) -> Pair<List<T>, PaginationMeta>,
    ): List<T> {
        val items = mutableListOf<T>()
        var page = 1
        while (page <= maxPages) {
            val (pageItems, meta) = fetchPage(page, pageLimit)
            if (pageItems.isEmpty()) break
            items.addAll(pageItems)
            if (!meta.hasNext) break
            page++
        }
        return items
    }

    private suspend fun <T> requestJson(
        method: String,
        pathSegments: List<String>,
        queryParams: Map<String, String> = emptyMap(),
        requestBody: String? = null,
        responseSerializer: KSerializer<T>,
        requireAuth: Boolean = true,
        overrideBaseUrl: String? = null,
        timeoutSeconds: Long? = null,
    ): T {
        val url = buildUrl(overrideBaseUrl, pathSegments, queryParams)
        val body = requestBody?.toRequestBody(JSON_MEDIA_TYPE)
        val response = executeWithRetry(
            method = method,
            url = url,
            body = body,
            requireAuth = requireAuth,
            extraHeaders = mapOf("Accept" to "application/json"),
            timeoutSeconds = timeoutSeconds,
        )
        val rawBody = response.use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) {
                throw buildHttpError(resp.code, resp.message, text, url.toString())
            }
            text
        }
        return try {
            json.decodeFromString(responseSerializer, rawBody)
        } catch (err: Exception) {
            throw EdgeApiException(
                statusCode = null,
                message = "Failed to parse server response: ${err.message}",
                url = url.toString(),
                cause = err,
            )
        }
    }

    private suspend fun buildUrl(
        overrideBaseUrl: String?,
        pathSegments: List<String>,
        queryParams: Map<String, String>,
    ): HttpUrl {
        val rawBase = (overrideBaseUrl ?: credentialProvider.getBaseUrl())?.trim()?.trimEnd('/')
        if (rawBase.isNullOrBlank()) {
            throw EdgeConfigException("Server URL is not configured. Pair this device first.")
        }
        val parsed = rawBase.toHttpUrlOrNull()
            ?: throw EdgeConfigException("Invalid server URL: $rawBase")

        val builder = parsed.newBuilder()
        for (segment in pathSegments) {
            builder.addPathSegment(segment)
        }
        for ((key, value) in queryParams) {
            builder.addQueryParameter(key, value)
        }
        return builder.build()
    }

    private suspend fun executeWithRetry(
        method: String,
        url: HttpUrl,
        body: RequestBody?,
        requireAuth: Boolean,
        extraHeaders: Map<String, String>,
        timeoutSeconds: Long?,
    ): Response {
        val token = if (requireAuth) {
            credentialProvider.getBearerToken()?.takeIf { it.isNotBlank() }
                ?: throw EdgeAuthException(401, "Device is not paired.", url.toString())
        } else {
            null
        }

        val client = if (timeoutSeconds != null) {
            httpClient.newBuilder()
                .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .build()
        } else {
            httpClient
        }

        var attempt = 0
        while (true) {
            val requestBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)

            extraHeaders.forEach { (k, v) -> requestBuilder.header(k, v) }
            if (token != null) {
                requestBuilder.header("Authorization", "Bearer $token")
            }

            when (method) {
                "GET" -> requestBuilder.get()
                "DELETE" -> if (body != null) requestBuilder.delete(body) else requestBuilder.delete()
                "POST" -> requestBuilder.post(body ?: EMPTY_BODY)
                "PATCH" -> requestBuilder.patch(body ?: EMPTY_BODY)
                "PUT" -> requestBuilder.put(body ?: EMPTY_BODY)
                else -> requestBuilder.method(method, body)
            }

            val response = try {
                withContext(ioDispatcher) {
                    client.newCall(requestBuilder.build()).execute()
                }
            } catch (err: IOException) {
                throw EdgeApiException(
                    statusCode = null,
                    message = err.message ?: "Network error contacting server",
                    url = url.toString(),
                    cause = err,
                )
            }

            if (response.code == 429 && attempt < maxRetries) {
                val delayMs = parseRetryAfterMs(response.header("Retry-After"), attempt)
                response.close()
                delayFn(delayMs)
                attempt++
                continue
            }

            return response
        }
    }

    private fun parseRetryAfterMs(headerValue: String?, attempt: Int): Long {
        val parsedMs = headerValue?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            raw.toDoubleOrNull()?.let { seconds -> (seconds.coerceAtLeast(0.0) * 1000.0).toLong() }
                ?: runCatching {
                    val target = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                    (target.toInstant().toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(0L)
                }.getOrNull()
        }
        val fallbackMs = (1000L shl attempt)
        return min(parsedMs ?: fallbackMs, maxRetryAfterMs)
    }

    private fun buildHttpError(
        statusCode: Int,
        reasonPhrase: String,
        bodyText: String,
        url: String,
    ): EdgeApiException {
        val detail = runCatching {
            json.decodeFromString(EdgeErrorBody.serializer(), bodyText).error
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: reasonPhrase.ifBlank { "HTTP $statusCode" }

        return if (statusCode == 401 || statusCode == 403) {
            EdgeAuthException(statusCode = statusCode, message = detail, url = url)
        } else {
            EdgeApiException(statusCode = statusCode, message = detail, url = url)
        }
    }

    companion object {
        const val USER_AGENT = "readmaxing-android/0.1"
        const val DEFAULT_MAX_RETRIES = 2
        const val DEFAULT_MAX_RETRY_AFTER_MS = 60_000L
        const val MAX_PAGES = 1000
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)

        fun defaultOkHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
    }
}

