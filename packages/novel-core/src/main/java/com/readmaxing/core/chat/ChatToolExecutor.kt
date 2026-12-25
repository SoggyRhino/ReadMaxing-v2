package com.readmaxing.core.chat

import com.readmaxing.core.StageSummary
import com.readmaxing.core.runCatchingCancellable
import com.readmaxing.core.StageType
import com.readmaxing.core.api.EdgeApiClient
import com.readmaxing.core.api.PipelineStepDto
import com.readmaxing.core.db.ChapterEntity
import com.readmaxing.core.db.InstanceKeys
import com.readmaxing.core.db.ReadMaxingDatabase
import com.readmaxing.core.text.HtmlTextExtractor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.regex.Pattern

data class ToolExecutionResult(
    val outputJson: String,
    val displaySummary: String,
    val uiCard: ChatUiCard? = null,
    val awaitsUserApproval: Boolean = false,
)

class ChatToolExecutor(
    private val database: ReadMaxingDatabase,
    private val apiClient: EdgeApiClient,
    private val listStagesFn: suspend () -> List<StageSummary>,
    private val syncChapterListFn: suspend (instanceKey: String) -> Unit,
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    fun toolSpecs(): List<ChatToolSpec> = ALL_TOOL_SPECS

    fun progressLabelFor(call: ChatToolCall): String = when (call.name) {
        "get_novel_info" -> "Checking novel details…"
        "list_chapters" -> "Listing chapters…"
        "read_chapter" -> {
            val ch = call.arguments.intArg("chapter_number")
            if (ch != null) "Reading Chapter $ch…" else "Reading chapter…"
        }
        "search_chapters" -> "Searching novel chapters…"
        "list_stages" -> "Listing stages & TTS engines…"
        "list_pipelines" -> "Listing pipelines…"
        "test_regex_on_chapter" -> {
            val ch = call.arguments.intArg("chapter_number")
            if (ch != null) "Testing regex on Chapter $ch…" else "Testing regex…"
        }
        "display_pipeline" -> "Loading pipeline preview…"
        "propose_stage" -> "Preparing stage proposal…"
        "propose_pipeline" -> "Preparing pipeline proposal…"
        else -> "Running ${call.name}…"
    }

    suspend fun execute(
        novelId: String,
        call: ChatToolCall,
    ): ToolExecutionResult = runCatchingCancellable {
        when (call.name) {
            "get_novel_info" -> executeGetNovelInfo(novelId)
            "list_chapters" -> executeListChapters(novelId, call.arguments)
            "read_chapter" -> executeReadChapter(novelId, call.arguments)
            "search_chapters" -> executeSearchChapters(novelId, call.arguments)
            "list_stages" -> executeListStages()
            "list_pipelines" -> executeListPipelines()
            "test_regex_on_chapter" -> executeTestRegex(novelId, call.arguments)
            "display_pipeline" -> executeDisplayPipeline(novelId, call.arguments)
            "propose_stage" -> executeProposeStage(call.arguments)
            "propose_pipeline" -> executeProposePipeline(call.arguments)
            else -> ToolExecutionResult(
                outputJson = errorJson("Unknown tool '${call.name}'"),
                displaySummary = "Unknown tool: ${call.name}",
            )
        }
    }.getOrElse { err ->
        ToolExecutionResult(
            outputJson = errorJson(err.message ?: "Tool execution failed"),
            displaySummary = "${call.name} failed",
        )
    }

    private suspend fun executeGetNovelInfo(novelId: String): ToolExecutionResult {
        val novel = database.novelDao().getById(novelId)
            ?: return ToolExecutionResult(errorJson("Novel not found"), "Novel not found")
        val instances = database.instanceDao().getByNovelId(novelId)
        val payload = buildJsonObject {
            put("novel_id", novel.id)
            put("title", novel.title)
            novel.author?.let { put("author", it) }
            put("chapter_count", novel.chapterCount)
            put(
                "instances",
                buildJsonArray {
                    for (inst in instances) {
                        add(
                            buildJsonObject {
                                put("instance_key", inst.instanceKey)
                                inst.pipelineId?.let { put("pipeline_id", it) }
                                inst.pipelineNameSnapshot?.let { put("pipeline_name", it) }
                                put("status", inst.cursorStatus)
                                put("completed_chapters", inst.edgeCompletedChapters)
                                inst.lastReadChapter?.let { put("last_read_chapter", it) }
                            },
                        )
                    }
                },
            )
        }
        return ToolExecutionResult(
            outputJson = payload.toString(),
            displaySummary = "Checked novel info (${novel.chapterCount} chapters)",
        )
    }

    private suspend fun executeListChapters(novelId: String, args: JsonObject): ToolExecutionResult {
        val from = (args.intArg("from_chapter") ?: 1).coerceAtLeast(1)
        val requestedLimit = (args.intArg("limit") ?: 50).coerceIn(1, 100)
        val to = args.intArg("to_chapter") ?: (from + requestedLimit - 1)

        var chapters = database.chapterDao().getRawChapters(novelId)
        if (chapters.isEmpty()) {
            val rawKey = InstanceKeys.of(novelId, null)
            runCatchingCancellable { syncChapterListFn(rawKey) }
            chapters = database.chapterDao().getRawChapters(novelId)
            if (chapters.isEmpty()) {
                val remote = apiClient.listChapters(novelId = novelId, page = 1, limit = 100, includeContent = false)
                chapters = remote.chapters.map {
                    ChapterEntity(
                        novelId = novelId,
                        chapterNumber = it.chapterNumber,
                        edgeChapterId = it.id,
                        chapterTitle = it.chapterTitle,
                        rawContent = null,
                        createdAt = it.createdAt,
                    )
                }
                if (chapters.isNotEmpty()) {
                    database.chapterDao().upsertMetadataPreservingContent(chapters)
                }
            }
        }

        val filtered = chapters
            .filter { it.chapterNumber in from..to }
            .take(requestedLimit)

        val payload = buildJsonObject {
            put("novel_id", novelId)
            put("total_known_chapters", chapters.size)
            put("returned_count", filtered.size)
            put(
                "chapters",
                buildJsonArray {
                    for (ch in filtered) {
                        add(
                            buildJsonObject {
                                put("chapter_number", ch.chapterNumber)
                                ch.chapterTitle?.let { put("title", it) }
                                put("cached_locally", ch.rawContent != null)
                            },
                        )
                    }
                },
            )
        }
        return ToolExecutionResult(
            outputJson = payload.toString(),
            displaySummary = "Listed ${filtered.size} chapters ($from–$to)",
        )
    }

    private suspend fun executeReadChapter(novelId: String, args: JsonObject): ToolExecutionResult {
        val chapterNumber = args.intArg("chapter_number")
            ?: return ToolExecutionResult(errorJson("Missing required integer 'chapter_number'"), "Missing chapter number")
        val pipelineId = args.stringArg("pipeline_id")
        val offset = (args.intArg("offset") ?: 0).coerceAtLeast(0)
        val maxChars = (args.intArg("max_chars") ?: DEFAULT_READ_MAX_CHARS).coerceIn(500, HARD_READ_MAX_CHARS)

        val resolved = fetchChapterText(novelId, chapterNumber, pipelineId)
        val plain = HtmlTextExtractor.extractPlainText(resolved.content)
        val safeOffset = offset.coerceAtMost(plain.length)
        val end = (safeOffset + maxChars).coerceAtMost(plain.length)
        val slice = plain.substring(safeOffset, end)

        val payload = buildJsonObject {
            put("novel_id", novelId)
            put("chapter_number", chapterNumber)
            resolved.title?.let { put("title", it) }
            pipelineId?.let { put("pipeline_id", it) }
            put("processed", resolved.isProcessed)
            put("total_chars", plain.length)
            put("offset", safeOffset)
            put("returned_chars", slice.length)
            put("has_more", end < plain.length)
            put("text", slice)
        }
        return ToolExecutionResult(
            outputJson = payload.toString(),
            displaySummary = "Read Ch. $chapterNumber (${slice.length} chars)",
        )
    }

    private suspend fun executeSearchChapters(novelId: String, args: JsonObject): ToolExecutionResult {
        val query = args.stringArg("query")
            ?: return ToolExecutionResult(errorJson("Missing required string 'query'"), "Missing search query")
        val isRegex = args.boolArg("is_regex") ?: false
        val maxMatches = (args.intArg("max_matches") ?: 10).coerceIn(1, 25)

        val pattern = try {
            if (isRegex) {
                Pattern.compile(query, Pattern.CASE_INSENSITIVE or Pattern.MULTILINE)
            } else {
                Pattern.compile(Pattern.quote(query), Pattern.CASE_INSENSITIVE)
            }
        } catch (err: Exception) {
            return ToolExecutionResult(errorJson("Invalid regex pattern: ${err.message}"), "Invalid search regex")
        }

        val chapters = database.chapterDao().getRawChapters(novelId)
        val cachedChapters = chapters.filter { !it.rawContent.isNullOrBlank() }

        val matches = mutableListOf<JsonObject>()
        for (ch in cachedChapters) {
            if (matches.size >= maxMatches) break
            val plain = HtmlTextExtractor.extractPlainText(ch.rawContent.orEmpty())
            val matcher = pattern.matcher(plain)
            if (matcher.find()) {
                val start = (matcher.start() - 60).coerceAtLeast(0)
                val end = (matcher.end() + 80).coerceAtMost(plain.length)
                matches.add(
                    buildJsonObject {
                        put("chapter_number", ch.chapterNumber)
                        ch.chapterTitle?.let { put("title", it) }
                        put("snippet", plain.substring(start, end).replace('\n', ' '))
                    },
                )
            }
        }

        val payload = buildJsonObject {
            put("query", query)
            put("searched_cached_chapters", cachedChapters.size)
            put("total_known_chapters", chapters.size)
            put("match_count", matches.size)
            put("matches", JsonArray(matches))
        }
        return ToolExecutionResult(
            outputJson = payload.toString(),
            displaySummary = "Searched cached chapters (${matches.size} matches)",
        )
    }

    private suspend fun executeListStages(): ToolExecutionResult {
        val stages = listStagesFn()
        val engines = runCatchingCancellable { apiClient.listAllTtsEngines() }.getOrDefault(emptyList())
        val payload = buildJsonObject {
            put(
                "stages",
                buildJsonArray {
                    for (stage in stages) {
                        add(
                            buildJsonObject {
                                put("id", stage.id)
                                put("type", stage.type.name)
                                put("name", stage.name)
                                stage.provider?.let { put("provider", it) }
                                stage.modelName?.let { put("model_name", it) }
                                stage.engineId?.let { put("engine_id", it) }
                                stage.audioFormat?.let { put("audio_format", it) }
                                stage.pattern?.let { put("pattern", it) }
                                stage.replacement?.let { put("replacement", it) }
                                stage.flags?.let { put("flags", it) }
                                stage.systemPrompt?.let { put("system_prompt", it.take(300)) }
                                stage.userPromptTemplate?.let { put("user_prompt_template", it.take(300)) }
                            },
                        )
                    }
                },
            )
            put(
                "tts_engines",
                buildJsonArray {
                    for (engine in engines) {
                        add(
                            buildJsonObject {
                                put("id", engine.id)
                                put("name", engine.name)
                                engine.description?.let { put("description", it) }
                            },
                        )
                    }
                },
            )
        }
        return ToolExecutionResult(
            outputJson = payload.toString(),
            displaySummary = "Listed ${stages.size} stages & ${engines.size} TTS engines",
        )
    }

    private suspend fun executeListPipelines(): ToolExecutionResult {
        val remote = apiClient.listAllPipelines()
        val payload = buildJsonObject {
            put(
                "pipelines",
                buildJsonArray {
                    for (p in remote) {
                        add(
                            buildJsonObject {
                                put("id", p.id)
                                put("name", p.name)
                                p.description?.let { put("description", it) }
                                put("step_count", p.stepCount)
                            },
                        )
                    }
                },
            )
        }
        return ToolExecutionResult(
            outputJson = payload.toString(),
            displaySummary = "Listed ${remote.size} pipelines",
        )
    }

    private suspend fun executeTestRegex(novelId: String, args: JsonObject): ToolExecutionResult {
        val chapterNumber = args.intArg("chapter_number")
            ?: return ToolExecutionResult(errorJson("Missing required integer 'chapter_number'"), "Missing chapter number")
        val patternStr = args.stringArg("pattern")
            ?: return ToolExecutionResult(errorJson("Missing required string 'pattern'"), "Missing regex pattern")
        val replacement = args["replacement"]?.jsonPrimitive?.content ?: ""
        val flags = (args.stringArg("flags") ?: "m").lowercase()

        val invalidFlags = flags.filterNot { it in setOf('i', 'm', 's') }
        if (invalidFlags.isNotEmpty()) {
            return ToolExecutionResult(
                outputJson = errorJson("Unsupported regex flags '$invalidFlags'. Allowed flags: i, m, s."),
                displaySummary = "Invalid regex flags",
            )
        }

        val compiled = try {
            Pattern.compile(patternStr, toJavaRegexFlags(flags))
        } catch (err: Exception) {
            return ToolExecutionResult(
                outputJson = errorJson("Invalid regex pattern: ${err.message}"),
                displaySummary = "Invalid regex syntax",
            )
        }

        val resolved = fetchChapterText(novelId, chapterNumber, pipelineId = null)
        val plain = HtmlTextExtractor.extractPlainText(resolved.content)
        val matcher = compiled.matcher(plain)
        var matchCount = 0
        val previews = mutableListOf<JsonObject>()
        while (matcher.find()) {
            matchCount++
            if (previews.size < 5) {
                val matchedText = matcher.group(0).orEmpty()
                val replacedText = runCatching {
                    Pattern.compile(patternStr, toJavaRegexFlags(flags))
                        .matcher(matchedText)
                        .replaceFirst(replacement)
                }.getOrDefault(replacement)
                val ctxStart = (matcher.start() - 35).coerceAtLeast(0)
                val ctxEnd = (matcher.end() + 35).coerceAtMost(plain.length)
                previews.add(
                    buildJsonObject {
                        put("matched", matchedText.take(120))
                        put("replaced_with", replacedText.take(120))
                        put("context", plain.substring(ctxStart, ctxEnd).replace('\n', ' '))
                    },
                )
            }
        }

        val payload = buildJsonObject {
            put("chapter_number", chapterNumber)
            put("pattern", patternStr)
            put("replacement", replacement)
            put("flags", flags)
            put("match_count", matchCount)
            put("sample_matches", JsonArray(previews))
        }
        return ToolExecutionResult(
            outputJson = payload.toString(),
            displaySummary = "Tested regex on Ch. $chapterNumber ($matchCount matches)",
        )
    }

    private suspend fun executeDisplayPipeline(novelId: String, args: JsonObject): ToolExecutionResult {
        val pipelineId = args.stringArg("pipeline_id")
            ?: return ToolExecutionResult(errorJson("Missing required string 'pipeline_id'"), "Missing pipeline ID")
        val detail = apiClient.getPipeline(pipelineId)
        val attached = database.instanceDao().getByKey(InstanceKeys.of(novelId, pipelineId))
        val steps = detail.steps.sortedBy { it.stepOrder }.map { it.toProposedStep() }
        val card = ChatUiCard.PipelineDisplayCard(
            pipelineId = detail.id,
            name = detail.name,
            description = detail.description,
            steps = steps,
            attachedInstanceStatus = attached?.cursorStatus,
        )
        val payload = buildJsonObject {
            put("displayed", true)
            put("pipeline_id", detail.id)
            put("name", detail.name)
            put("step_count", steps.size)
        }
        return ToolExecutionResult(
            outputJson = payload.toString(),
            displaySummary = "Displayed pipeline '${detail.name}'",
            uiCard = card,
            awaitsUserApproval = false,
        )
    }

    private fun executeProposeStage(args: JsonObject): ToolExecutionResult {
        val draft = parseStageDraft(args)
            ?: return ToolExecutionResult(
                outputJson = errorJson("Invalid stage proposal. Provide valid 'type' (REGEX|AI|TTS), 'name', and type-specific fields."),
                displaySummary = "Invalid stage proposal",
            )
        val validationErr = validateStageDraft(draft)
        if (validationErr != null) {
            return ToolExecutionResult(errorJson(validationErr), "Invalid stage proposal")
        }

        val card = ChatUiCard.StageProposalCard(
            proposalId = UUID.randomUUID().toString(),
            draft = draft,
            status = ProposalStatus.PENDING,
        )
        val payload = buildJsonObject {
            put("status", "awaiting_user_approval")
            put("proposal_id", card.proposalId)
            put("stage_name", draft.name)
            put("stage_type", draft.type)
        }
        return ToolExecutionResult(
            outputJson = payload.toString(),
            displaySummary = "Proposed ${draft.type} stage '${draft.name}'",
            uiCard = card,
            awaitsUserApproval = true,
        )
    }

    private suspend fun executeProposePipeline(args: JsonObject): ToolExecutionResult {
        val name = args.stringArg("name")
            ?: return ToolExecutionResult(errorJson("Missing required string 'name'"), "Invalid pipeline proposal")
        val description = args.stringArg("description")
        val attachToNovel = args.boolArg("attach_to_novel") ?: false
        val startCursor = args.boolArg("start_cursor") ?: true
        val rawSteps = runCatching { args["steps"]?.jsonArray }.getOrNull()
            ?: return ToolExecutionResult(errorJson("Missing required array 'steps'"), "Invalid pipeline proposal")
        if (rawSteps.isEmpty()) {
            return ToolExecutionResult(errorJson("Pipeline 'steps' must contain at least one step"), "Invalid pipeline proposal")
        }

        val existingStagesById = runCatchingCancellable { listStagesFn().associateBy { it.id } }.getOrDefault(emptyMap())
        val parsedSteps = mutableListOf<ProposedPipelineStep>()

        for ((idx, item) in rawSteps.withIndex()) {
            val stepObj = runCatching { item.jsonObject }.getOrNull()
                ?: return ToolExecutionResult(errorJson("Step ${idx + 1} must be a JSON object"), "Invalid pipeline step")
            val existingStageId = stepObj.stringArg("stage_id")
            if (existingStageId != null) {
                val found = existingStagesById[existingStageId]
                val stageType = stepObj.stringArg("stage_type")?.uppercase() ?: found?.type?.name
                    ?: return ToolExecutionResult(
                        outputJson = errorJson("Unknown existing stage_id '$existingStageId' and missing 'stage_type'"),
                        displaySummary = "Unknown stage reference",
                    )
                val stageName = found?.name ?: stepObj.stringArg("name") ?: existingStageId
                parsedSteps.add(
                    ProposedPipelineStep.ExistingStageRef(
                        stageId = existingStageId,
                        stageType = stageType,
                        stageName = stageName,
                        details = found?.toStageDraft(),
                    ),
                )
            } else {
                val draft = parseStageDraft(stepObj)
                    ?: return ToolExecutionResult(
                        outputJson = errorJson("Step ${idx + 1} must provide either 'stage_id' or a full inline stage definition (type, name, and config fields)"),
                        displaySummary = "Invalid pipeline step",
                    )
                val err = validateStageDraft(draft)
                if (err != null) {
                    return ToolExecutionResult(errorJson("Step ${idx + 1}: $err"), "Invalid pipeline step")
                }
                parsedSteps.add(ProposedPipelineStep.NewInlineStage(draft))
            }
        }

        // Enforce Edge's pipeline constraints: at most one TTS stage, and TTS must be last.
        val ttsIndices = parsedSteps.mapIndexedNotNull { idx, step ->
            if (step.stageTypeName.equals("TTS", ignoreCase = true)) idx else null
        }
        if (ttsIndices.size > 1) {
            return ToolExecutionResult(
                outputJson = errorJson("A pipeline can have at most one TTS stage."),
                displaySummary = "Invalid pipeline (multiple TTS)",
            )
        }
        if (ttsIndices.size == 1 && ttsIndices.first() != parsedSteps.lastIndex) {
            return ToolExecutionResult(
                outputJson = errorJson("TTS stage must be the final step in a pipeline."),
                displaySummary = "Invalid pipeline (TTS not last)",
            )
        }

        val card = ChatUiCard.PipelineProposalCard(
            proposalId = UUID.randomUUID().toString(),
            name = name,
            description = description,
            steps = parsedSteps,
            attachToNovel = attachToNovel,
            startCursor = startCursor,
            status = ProposalStatus.PENDING,
        )
        val payload = buildJsonObject {
            put("status", "awaiting_user_approval")
            put("proposal_id", card.proposalId)
            put("pipeline_name", name)
            put("step_count", parsedSteps.size)
        }
        return ToolExecutionResult(
            outputJson = payload.toString(),
            displaySummary = "Proposed pipeline '$name' (${parsedSteps.size} steps)",
            uiCard = card,
            awaitsUserApproval = true,
        )
    }

    private data class ResolvedChapterText(
        val title: String?,
        val content: String,
        val isProcessed: Boolean,
    )

    private suspend fun fetchChapterText(
        novelId: String,
        chapterNumber: Int,
        pipelineId: String?,
    ): ResolvedChapterText {
        if (pipelineId.isNullOrBlank()) {
            val cached = database.chapterDao().getRawChapter(novelId, chapterNumber)
            if (!cached?.rawContent.isNullOrBlank()) {
                return ResolvedChapterText(cached.chapterTitle, cached.rawContent.orEmpty(), isProcessed = true)
            }
            val remote = apiClient.downloadChapter(novelId = novelId, chapterNumber = chapterNumber, pipelineId = null)
            database.chapterDao().upsertRawChapter(
                ChapterEntity(
                    novelId = novelId,
                    chapterNumber = remote.chapter.chapterNumber,
                    edgeChapterId = remote.chapter.id,
                    chapterTitle = remote.chapter.chapterTitle,
                    rawContent = remote.chapter.content,
                    createdAt = remote.chapter.createdAt.takeIf { it > 0L } ?: clockSeconds(),
                ),
            )
            return ResolvedChapterText(remote.chapter.chapterTitle, remote.chapter.content, isProcessed = true)
        } else {
            val instanceKey = InstanceKeys.of(novelId, pipelineId)
            val cachedVariant = database.chapterDao().getVariant(instanceKey, chapterNumber)
            if (cachedVariant != null) {
                return ResolvedChapterText(cachedVariant.chapterTitle, cachedVariant.content, cachedVariant.isProcessed)
            }
            val remote = apiClient.downloadChapter(novelId = novelId, chapterNumber = chapterNumber, pipelineId = pipelineId)
            return ResolvedChapterText(remote.chapter.chapterTitle, remote.chapter.content, remote.chapter.processed)
        }
    }

    private fun parseStageDraft(obj: JsonObject): StageDraft? {
        val rawType = (obj.stringArg("type") ?: obj.stringArg("stage_type"))?.uppercase() ?: return null
        if (rawType !in setOf("REGEX", "AI", "TTS")) return null
        val name = obj.stringArg("name") ?: return null
        return StageDraft(
            name = name,
            type = rawType,
            pattern = obj.stringArg("pattern"),
            replacement = obj["replacement"]?.jsonPrimitive?.content,
            flags = obj.stringArg("flags") ?: if (rawType == "REGEX") "m" else null,
            provider = obj.stringArg("provider")?.lowercase(),
            modelName = obj.stringArg("model_name") ?: obj.stringArg("model"),
            systemPrompt = obj.stringArg("system_prompt"),
            userPromptTemplate = obj.stringArg("user_prompt_template"),
            temperature = obj.doubleArg("temperature"),
            engineId = obj.stringArg("engine_id")?.lowercase(),
            sampleRateHz = obj.intArg("sample_rate_hz"),
            bitrateKbps = obj.intArg("bitrate_kbps"),
            audioFormat = obj.stringArg("audio_format")?.lowercase(),
        )
    }

    private fun validateStageDraft(draft: StageDraft): String? = when (draft.stageType) {
        StageType.REGEX -> {
            val pat = draft.pattern?.takeIf { it.isNotEmpty() }
                ?: return "REGEX stage requires a non-empty 'pattern'."
            val flags = (draft.flags ?: "m").lowercase()
            val badFlags = flags.filterNot { it in setOf('i', 'm', 's') }
            if (badFlags.isNotEmpty()) return "Unsupported regex flags '$badFlags' (allowed: i, m, s)."
            runCatching { Pattern.compile(pat, toJavaRegexFlags(flags)) }.exceptionOrNull()?.let {
                "Invalid regex syntax: ${it.message}"
            }
        }
        StageType.AI -> {
            if (draft.provider.isNullOrBlank()) return "AI stage requires 'provider' (e.g. 'gemini' or 'cloudflare')."
            if (draft.modelName.isNullOrBlank()) return "AI stage requires 'model_name'."
            if (draft.userPromptTemplate.isNullOrBlank()) return "AI stage requires 'user_prompt_template' (use {{text}})."
            null
        }
        StageType.TTS -> {
            if (draft.engineId.isNullOrBlank()) return "TTS stage requires 'engine_id' (call list_stages to see available engines)."
            if (draft.modelName.isNullOrBlank()) return "TTS stage requires 'model_name'."
            null
        }
    }

    private fun PipelineStepDto.toProposedStep(): ProposedPipelineStep.ExistingStageRef {
        val cfg = config
        val typeUpper = stageType.uppercase()
        val details = when (typeUpper) {
            "REGEX" -> {
                val firstRule = runCatching { cfg?.get("rules")?.jsonArray?.firstOrNull()?.jsonObject }.getOrNull()
                StageDraft(
                    name = stageName ?: stageId,
                    type = "REGEX",
                    pattern = firstRule?.stringArg("pattern"),
                    replacement = firstRule?.get("replacement")?.jsonPrimitive?.content,
                    flags = firstRule?.stringArg("flags") ?: "m",
                )
            }
            "AI" -> StageDraft(
                name = stageName ?: stageId,
                type = "AI",
                provider = cfg?.stringArg("provider"),
                modelName = cfg?.stringArg("model_name"),
                systemPrompt = cfg?.stringArg("system_prompt"),
                userPromptTemplate = cfg?.stringArg("user_prompt_template"),
                temperature = cfg?.doubleArg("temperature"),
            )
            "TTS" -> StageDraft(
                name = stageName ?: stageId,
                type = "TTS",
                engineId = cfg?.stringArg("engine_id"),
                modelName = cfg?.stringArg("model_name"),
                sampleRateHz = cfg?.intArg("sample_rate_hz"),
                bitrateKbps = cfg?.intArg("bitrate_kbps"),
                audioFormat = cfg?.stringArg("audio_format"),
            )
            else -> null
        }
        return ProposedPipelineStep.ExistingStageRef(
            stageId = stageId,
            stageType = typeUpper,
            stageName = stageName ?: stageId,
            details = details,
        )
    }

    private fun StageSummary.toStageDraft(): StageDraft = StageDraft(
        name = name,
        type = type.name,
        pattern = pattern,
        replacement = replacement,
        flags = flags,
        provider = provider,
        modelName = modelName,
        systemPrompt = systemPrompt,
        userPromptTemplate = userPromptTemplate,
        engineId = engineId,
        audioFormat = audioFormat,
    )

    companion object {
        private const val DEFAULT_READ_MAX_CHARS = 12_000
        private const val HARD_READ_MAX_CHARS = 24_000

        internal fun toJavaRegexFlags(flags: String): Int {
            var mask = 0
            if ('i' in flags) mask = mask or Pattern.CASE_INSENSITIVE
            if ('m' in flags) mask = mask or Pattern.MULTILINE
            if ('s' in flags) mask = mask or Pattern.DOTALL
            return mask
        }

        private fun errorJson(message: String): String =
            buildJsonObject { put("error", message) }.toString()

        private fun JsonObject.stringArg(key: String): String? =
            runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

        private fun JsonObject.intArg(key: String): Int? =
            runCatching { this[key]?.jsonPrimitive?.intOrNull }.getOrNull()

        private fun JsonObject.doubleArg(key: String): Double? =
            runCatching { this[key]?.jsonPrimitive?.doubleOrNull }.getOrNull()

        private fun JsonObject.boolArg(key: String): Boolean? =
            runCatching { this[key]?.jsonPrimitive?.booleanOrNull }.getOrNull()

        val ALL_TOOL_SPECS: List<ChatToolSpec> = listOf(
            ChatToolSpec(
                name = "get_novel_info",
                description = "Get metadata, chapter count, and attached pipeline instances for the current novel.",
                parametersSchema = "{}",
            ),
            ChatToolSpec(
                name = "list_chapters",
                description = "List chapter numbers and titles for the current novel.",
                parametersSchema = "{\"from_chapter\": 1, \"to_chapter\": 50, \"limit\": 50}",
            ),
            ChatToolSpec(
                name = "read_chapter",
                description = "Read text of a chapter from the current novel. Supports optional pipeline_id and offset/max_chars pagination.",
                parametersSchema = "{\"chapter_number\": 1, \"pipeline_id\": \"optional\", \"offset\": 0, \"max_chars\": 12000}",
            ),
            ChatToolSpec(
                name = "search_chapters",
                description = "Search locally cached chapters of the current novel for a keyword or regex pattern.",
                parametersSchema = "{\"query\": \"term\", \"is_regex\": false, \"max_matches\": 10}",
            ),
            ChatToolSpec(
                name = "list_stages",
                description = "List all existing REGEX, AI, and TTS stages plus registered TTS engines on Edge so you can reuse existing stages.",
                parametersSchema = "{}",
            ),
            ChatToolSpec(
                name = "list_pipelines",
                description = "List all existing pipelines on Edge.",
                parametersSchema = "{}",
            ),
            ChatToolSpec(
                name = "test_regex_on_chapter",
                description = "Dry-run a regex pattern/replacement on a real chapter from this novel and inspect match count and sample replacements before proposing a stage.",
                parametersSchema = "{\"chapter_number\": 1, \"pattern\": \"regex\", \"replacement\": \"\", \"flags\": \"m\"}",
            ),
            ChatToolSpec(
                name = "display_pipeline",
                description = "Display an existing pipeline visually as an interactive card in chat so the user can review its stages.",
                parametersSchema = "{\"pipeline_id\": \"existing-pipeline-id\"}",
            ),
            ChatToolSpec(
                name = "propose_stage",
                description = "Propose creating a single new REGEX, AI, or TTS stage. Renders an Approve/Reject review card for the user.",
                parametersSchema = "{\"type\": \"REGEX|AI|TTS\", \"name\": \"...\", \"pattern\": \"...\", \"replacement\": \"...\", \"flags\": \"m\", \"provider\": \"gemini\", \"model_name\": \"gemini-2.5-flash\", \"system_prompt\": \"...\", \"user_prompt_template\": \"... {{text}}\", \"temperature\": 0.2, \"engine_id\": \"kokoro\", \"audio_format\": \"opus\"}",
            ),
            ChatToolSpec(
                name = "propose_pipeline",
                description = "Propose creating a new pipeline combining existing stages (by stage_id + stage_type) and/or new inline stages. Renders an interactive Pipeline Review Card for user approval. At most one TTS stage, and TTS must be last.",
                parametersSchema = "{\"name\": \"...\", \"description\": \"...\", \"attach_to_novel\": true, \"start_cursor\": true, \"steps\": [{\"stage_id\": \"existing-id\", \"stage_type\": \"REGEX\"}, {\"type\": \"AI\", \"name\": \"Polish\", \"provider\": \"gemini\", \"model_name\": \"gemini-2.5-flash\", \"user_prompt_template\": \"Polish:\\n{{text}}\"}]}",
            ),
        )
    }
}
