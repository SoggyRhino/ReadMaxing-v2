package com.readmaxing.core.chat

import com.readmaxing.core.StageSummary
import com.readmaxing.core.runCatchingCancellable
import com.readmaxing.core.StageType
import com.readmaxing.core.auth.AiProviderConfig
import com.readmaxing.core.db.ChatMessageEntity
import com.readmaxing.core.db.ChatSessionEntity
import com.readmaxing.core.db.ReadMaxingDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

interface ChatMutationCallbacks {
    suspend fun createRegexStage(name: String, pattern: String, replacement: String, flags: String): StageSummary
    suspend fun createAiStage(
        name: String,
        provider: String,
        modelName: String,
        systemPrompt: String?,
        userPromptTemplate: String,
        temperature: Double,
    ): StageSummary

    suspend fun createTtsStage(
        name: String,
        engineId: String,
        modelName: String,
        sampleRateHz: Int,
        bitrateKbps: Int,
        audioFormat: String,
    ): StageSummary

    suspend fun createPipeline(name: String, description: String?, steps: List<StageSummary>): com.readmaxing.core.PipelineSummary
    suspend fun createInstance(novelId: String, pipelineId: String?, startImmediately: Boolean): String
    suspend fun syncFromEdge()
}

class ChatOrchestrator(
    private val database: ReadMaxingDatabase,
    private val defaultAiConfigFlow: Flow<AiProviderConfig>,
    private val completionClient: ChatCompletionClient,
    private val toolExecutor: ChatToolExecutor,
    private val mutations: ChatMutationCallbacks,
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    private val _turnProgress = MutableStateFlow<ChatTurnProgress?>(null)
    val turnProgress: StateFlow<ChatTurnProgress?> = _turnProgress.asStateFlow()

    fun observeSessionsForNovel(novelId: String): Flow<List<ChatSessionSummary>> =
        database.chatDao().observeSessionsForNovel(novelId).map { rows ->
            rows.map { row ->
                ChatSessionSummary(
                    id = row.id,
                    novelId = row.novelId,
                    novelTitle = row.novelTitle,
                    localCoverPath = row.localCoverPath,
                    title = row.title,
                    messageCount = row.messageCount,
                    createdAt = row.createdAt,
                    updatedAt = row.updatedAt,
                )
            }
        }

    fun observeAllSessions(): Flow<List<ChatSessionSummary>> =
        database.chatDao().observeAllSessions().map { rows ->
            rows.map { row ->
                ChatSessionSummary(
                    id = row.id,
                    novelId = row.novelId,
                    novelTitle = row.novelTitle,
                    localCoverPath = row.localCoverPath,
                    title = row.title,
                    messageCount = row.messageCount,
                    createdAt = row.createdAt,
                    updatedAt = row.updatedAt,
                )
            }
        }

    fun observeMessages(sessionId: String): Flow<List<ChatMessageItem>> =
        database.chatDao().observeMessages(sessionId).map { entities ->
            entities.map { it.toDomain() }
        }

    suspend fun createSession(novelId: String, title: String = DEFAULT_SESSION_TITLE): String {
        val now = clockSeconds()
        val id = UUID.randomUUID().toString()
        database.chatDao().upsertSession(
            ChatSessionEntity(
                id = id,
                novelId = novelId,
                title = title.trim().ifEmpty { DEFAULT_SESSION_TITLE },
                createdAt = now,
                updatedAt = now,
            ),
        )
        return id
    }

    suspend fun renameSession(sessionId: String, title: String) {
        val clean = title.trim()
        require(clean.isNotEmpty()) { "Chat title cannot be empty" }
        database.chatDao().updateSessionTitle(sessionId, clean.take(80), clockSeconds())
    }

    suspend fun deleteSession(sessionId: String) {
        database.chatDao().deleteSession(sessionId)
    }

    suspend fun sendMessage(sessionId: String, userText: String) {
        val cleanText = userText.trim()
        require(cleanText.isNotEmpty()) { "Message cannot be empty" }

        val session = database.chatDao().getSessionById(sessionId)
            ?: throw IllegalArgumentException("Chat session not found")
        val novel = database.novelDao().getById(session.novelId)
            ?: throw IllegalArgumentException("Novel not found for chat session")

        val now = clockSeconds()
        if (session.title == DEFAULT_SESSION_TITLE) {
            val autoTitle = buildAutoTitle(cleanText)
            database.chatDao().updateSessionTitle(sessionId, autoTitle, now)
        }

        appendMessage(
            sessionId = sessionId,
            role = ChatRole.USER,
            content = cleanText,
        )

        val aiConfig = defaultAiConfigFlow.first()
        val systemPrompt = buildNovelSystemPrompt(
            novelId = novel.id,
            title = novel.title,
            author = novel.author,
            chapterCount = novel.chapterCount,
        )

        try {
            runAgentLoop(
                sessionId = sessionId,
                novelId = novel.id,
                aiConfig = aiConfig,
                systemPrompt = systemPrompt,
            )
        } finally {
            _turnProgress.value = null
        }
    }

    suspend fun approveProposal(
        messageId: String,
        attachToNovelOverride: Boolean? = null,
    ) {
        val entity = database.chatDao().getMessageById(messageId)
            ?: throw IllegalArgumentException("Proposal message not found")
        val session = database.chatDao().getSessionById(entity.sessionId)
            ?: throw IllegalArgumentException("Chat session not found")
        val card = decodeCard(entity.uiCardJson)
            ?: throw IllegalArgumentException("Message does not contain a proposal card")

        when (card) {
            is ChatUiCard.StageProposalCard -> {
                if (card.status == ProposalStatus.APPROVED || card.status == ProposalStatus.CREATING) return
                saveCard(messageId, card.copy(status = ProposalStatus.CREATING, errorMessage = null))
                try {
                    val created = createStageFromDraft(card.draft)
                    saveCard(
                        messageId,
                        card.copy(
                            status = ProposalStatus.APPROVED,
                            createdStageId = created.id,
                            errorMessage = null,
                        ),
                    )
                    appendMessage(
                        sessionId = session.id,
                        role = ChatRole.TOOL,
                        content = "{\"approved\":true,\"stage_id\":\"${created.id}\",\"stage_name\":\"${created.name}\",\"stage_type\":\"${created.type.name}\"}",
                        toolName = "propose_stage_result",
                    )
                } catch (err: Exception) {
                    saveCard(
                        messageId,
                        card.copy(
                            status = ProposalStatus.FAILED,
                            errorMessage = err.message ?: "Failed to create stage",
                        ),
                    )
                    throw err
                }
            }

            is ChatUiCard.PipelineProposalCard -> {
                if (card.status == ProposalStatus.APPROVED || card.status == ProposalStatus.CREATING) return
                val shouldAttach = attachToNovelOverride ?: card.attachToNovel
                saveCard(
                    messageId,
                    card.copy(
                        attachToNovel = shouldAttach,
                        status = ProposalStatus.CREATING,
                        errorMessage = null,
                    ),
                )
                try {
                    val resolvedSteps = mutableListOf<StageSummary>()
                    val updatedStepRefs = mutableListOf<ProposedPipelineStep>()
                    for (step in card.steps) {
                        when (step) {
                            is ProposedPipelineStep.ExistingStageRef -> {
                                val summary = step.details?.toStageSummary(step.stageId)
                                    ?: StageSummary(
                                        id = step.stageId,
                                        type = StageType.fromRaw(step.stageType),
                                        name = step.stageName,
                                    )
                                resolvedSteps.add(summary)
                                updatedStepRefs.add(step)
                            }
                            is ProposedPipelineStep.NewInlineStage -> {
                                val createdStage = createStageFromDraft(step.draft)
                                resolvedSteps.add(createdStage)
                                updatedStepRefs.add(
                                    ProposedPipelineStep.ExistingStageRef(
                                        stageId = createdStage.id,
                                        stageType = createdStage.type.name,
                                        stageName = createdStage.name,
                                        details = step.draft,
                                    ),
                                )
                            }
                        }
                    }

                    val createdPipeline = mutations.createPipeline(
                        name = card.name,
                        description = card.description,
                        steps = resolvedSteps,
                    )
                    val createdInstanceKey = if (shouldAttach) {
                        mutations.createInstance(
                            novelId = session.novelId,
                            pipelineId = createdPipeline.id,
                            startImmediately = card.startCursor,
                        )
                    } else {
                        null
                    }
                    runCatchingCancellable { mutations.syncFromEdge() }

                    saveCard(
                        messageId,
                        card.copy(
                            steps = updatedStepRefs,
                            attachToNovel = shouldAttach,
                            status = ProposalStatus.APPROVED,
                            createdPipelineId = createdPipeline.id,
                            createdInstanceKey = createdInstanceKey,
                            errorMessage = null,
                        ),
                    )
                    appendMessage(
                        sessionId = session.id,
                        role = ChatRole.TOOL,
                        content = buildString {
                            append("{\"approved\":true,\"pipeline_id\":\"${createdPipeline.id}\",\"pipeline_name\":\"${createdPipeline.name}\"")
                            if (createdInstanceKey != null) {
                                append(",\"attached_instance_key\":\"$createdInstanceKey\"")
                            }
                            append("}")
                        },
                        toolName = "propose_pipeline_result",
                    )
                } catch (err: Exception) {
                    saveCard(
                        messageId,
                        card.copy(
                            status = ProposalStatus.FAILED,
                            errorMessage = err.message ?: "Failed to create pipeline",
                        ),
                    )
                    throw err
                }
            }

            is ChatUiCard.PipelineDisplayCard -> Unit
        }
    }

    suspend fun rejectProposal(messageId: String, feedback: String? = null) {
        val entity = database.chatDao().getMessageById(messageId) ?: return
        val card = decodeCard(entity.uiCardJson) ?: return
        val updated = when (card) {
            is ChatUiCard.PipelineProposalCard -> card.copy(status = ProposalStatus.REJECTED, errorMessage = null)
            is ChatUiCard.StageProposalCard -> card.copy(status = ProposalStatus.REJECTED, errorMessage = null)
            is ChatUiCard.PipelineDisplayCard -> return
        }
        saveCard(messageId, updated)
        val cleanFeedback = feedback?.trim()?.takeIf { it.isNotEmpty() }
        appendMessage(
            sessionId = entity.sessionId,
            role = ChatRole.TOOL,
            content = if (cleanFeedback != null) {
                "{\"approved\":false,\"reason\":${kotlinx.serialization.json.JsonPrimitive(cleanFeedback)}}"
            } else {
                "{\"approved\":false}"
            },
            toolName = "proposal_rejected",
        )
        if (cleanFeedback != null) {
            sendMessage(entity.sessionId, "I rejected that proposal. Please adjust it: $cleanFeedback")
        }
    }

    private suspend fun runAgentLoop(
        sessionId: String,
        novelId: String,
        aiConfig: AiProviderConfig,
        systemPrompt: String,
    ) {
        val tools = toolExecutor.toolSpecs()
        for (iteration in 0 until MAX_TOOL_ITERATIONS) {
            val history = database.chatDao().getMessages(sessionId).map { it.toDomain() }
            _turnProgress.value = ChatTurnProgress(
                sessionId = sessionId,
                statusLabel = if (iteration == 0) "Thinking…" else "Analyzing tool results…",
            )

            var completed: ChatStreamEvent.Completed? = null
            val streamedBuffer = StringBuilder()

            completionClient.complete(
                config = aiConfig,
                systemPrompt = systemPrompt,
                messages = history,
                tools = tools,
            ).collect { event ->
                when (event) {
                    is ChatStreamEvent.TextDelta -> {
                        streamedBuffer.append(event.delta)
                        _turnProgress.value = ChatTurnProgress(
                            sessionId = sessionId,
                            statusLabel = "Responding…",
                            streamingText = streamedBuffer.toString(),
                        )
                    }
                    is ChatStreamEvent.Completed -> {
                        completed = event
                    }
                }
            }

            val result = completed ?: ChatStreamEvent.Completed(
                text = streamedBuffer.toString(),
                toolCalls = emptyList(),
            )

            if (result.toolCalls.isEmpty()) {
                appendMessage(
                    sessionId = sessionId,
                    role = ChatRole.ASSISTANT,
                    content = result.text.ifBlank { "(Empty response from AI provider)" },
                )
                return
            }

            // Execute each requested tool call and collect enriched summaries & cards.
            val enrichedCalls = mutableListOf<ChatToolCall>()
            val toolResults = mutableListOf<Pair<ChatToolCall, ToolExecutionResult>>()
            var pauseForApproval = false

            for (call in result.toolCalls) {
                _turnProgress.value = ChatTurnProgress(
                    sessionId = sessionId,
                    statusLabel = toolExecutor.progressLabelFor(call),
                    streamingText = result.text,
                )
                val exec = toolExecutor.execute(novelId = novelId, call = call)
                val withSummary = call.copy(summary = exec.displaySummary)
                enrichedCalls.add(withSummary)
                toolResults.add(withSummary to exec)
                if (exec.awaitsUserApproval) {
                    pauseForApproval = true
                }
            }

            appendMessage(
                sessionId = sessionId,
                role = ChatRole.ASSISTANT,
                content = result.text,
                toolCalls = enrichedCalls,
            )

            for ((call, exec) in toolResults) {
                appendMessage(
                    sessionId = sessionId,
                    role = ChatRole.TOOL,
                    content = exec.outputJson,
                    toolCallId = call.id,
                    toolName = call.name,
                    uiCard = exec.uiCard,
                )
            }

            if (pauseForApproval) {
                // If the model emitted only the proposal tool call without any accompanying prose,
                // add a concise prompt inviting the user to review & approve the card.
                if (result.text.isBlank()) {
                    appendMessage(
                        sessionId = sessionId,
                        role = ChatRole.ASSISTANT,
                        content = "I've prepared a proposal above for you to review. Expand any step to inspect details, then tap **Approve** to create it on Edge or **Reject** to ask for changes.",
                    )
                }
                return
            }
        }

        appendMessage(
            sessionId = sessionId,
            role = ChatRole.ASSISTANT,
            content = "I reached the maximum number of tool steps for this turn. Let me know if you'd like me to continue.",
        )
    }

    private suspend fun createStageFromDraft(draft: StageDraft): StageSummary = when (draft.stageType) {
        StageType.REGEX -> mutations.createRegexStage(
            name = draft.name,
            pattern = draft.pattern.orEmpty(),
            replacement = draft.replacement.orEmpty(),
            flags = draft.flags ?: "m",
        )
        StageType.AI -> mutations.createAiStage(
            name = draft.name,
            provider = draft.provider ?: "gemini",
            modelName = draft.modelName ?: "gemini-2.5-flash",
            systemPrompt = draft.systemPrompt,
            userPromptTemplate = draft.userPromptTemplate ?: "{{text}}",
            temperature = draft.temperature ?: 0.2,
        )
        StageType.TTS -> mutations.createTtsStage(
            name = draft.name,
            engineId = draft.engineId ?: "kokoro",
            modelName = draft.modelName ?: "kokoro-v1.0",
            sampleRateHz = draft.sampleRateHz ?: 24000,
            bitrateKbps = draft.bitrateKbps ?: 32,
            audioFormat = draft.audioFormat ?: "opus",
        )
    }

    private suspend fun appendMessage(
        sessionId: String,
        role: ChatRole,
        content: String,
        toolCalls: List<ChatToolCall> = emptyList(),
        toolCallId: String? = null,
        toolName: String? = null,
        uiCard: ChatUiCard? = null,
    ): String {
        val now = clockSeconds()
        val nextSeq = database.chatDao().getMaxSequence(sessionId) + 1L
        val id = UUID.randomUUID().toString()
        val toolCallsJson = toolCalls.takeIf { it.isNotEmpty() }?.let {
            ChatJson.codec.encodeToString(ListSerializer(ChatToolCall.serializer()), it)
        }
        val cardJson = uiCard?.let {
            ChatJson.codec.encodeToString(ChatUiCard.serializer(), it)
        }
        database.chatDao().upsertMessage(
            ChatMessageEntity(
                id = id,
                sessionId = sessionId,
                role = role.name,
                content = content,
                toolCallsJson = toolCallsJson,
                toolCallId = toolCallId,
                toolName = toolName,
                uiCardJson = cardJson,
                createdAt = now,
                sequence = nextSeq,
            ),
        )
        database.chatDao().touchSession(sessionId, now)
        return id
    }

    private suspend fun saveCard(messageId: String, card: ChatUiCard) {
        val encoded = ChatJson.codec.encodeToString(ChatUiCard.serializer(), card)
        database.chatDao().updateMessageCard(messageId, encoded)
    }

    private fun ChatMessageEntity.toDomain(): ChatMessageItem = ChatMessageItem(
        id = id,
        sessionId = sessionId,
        role = ChatRole.fromRaw(role),
        content = content,
        toolCalls = decodeToolCalls(toolCallsJson),
        toolCallId = toolCallId,
        toolName = toolName,
        uiCard = decodeCard(uiCardJson),
        createdAt = createdAt,
        sequence = sequence,
    )

    private fun decodeToolCalls(raw: String?): List<ChatToolCall> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            ChatJson.codec.decodeFromString(ListSerializer(ChatToolCall.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private fun decodeCard(raw: String?): ChatUiCard? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            ChatJson.codec.decodeFromString(ChatUiCard.serializer(), raw)
        }.getOrNull()
    }

    private fun buildNovelSystemPrompt(
        novelId: String,
        title: String,
        author: String?,
        chapterCount: Int,
    ): String = buildString {
        appendLine("You are ReadMaxing Assistant, an AI companion scoped strictly to one novel in the user's library.")
        appendLine()
        appendLine("## Scoped Novel")
        appendLine("- Title: $title")
        if (!author.isNullOrBlank()) appendLine("- Author: $author")
        appendLine("- Novel ID: $novelId")
        appendLine("- Chapters: $chapterCount")
        appendLine()
        appendLine("## Guidelines")
        appendLine("- Be concise, helpful, and format answers cleanly in Markdown.")
        appendLine("- Use tools to read chapters, search text, or inspect existing stages/pipelines rather than guessing.")
        appendLine("- Before proposing a REGEX stage, test your pattern on a real chapter with `test_regex_on_chapter`.")
        appendLine("- Check `list_stages` first so you can reuse existing stages when building pipelines.")
        appendLine("- Pipelines may have at most one TTS stage, and any TTS stage must be the final step.")
        appendLine("- Use `display_pipeline` to show an existing pipeline visually, and `propose_stage` / `propose_pipeline` to let the user review and approve creations.")
    }

    private fun buildAutoTitle(firstUserMessage: String): String {
        val collapsed = firstUserMessage.replace(Regex("\\s+"), " ").trim()
        return if (collapsed.length <= 48) collapsed else collapsed.take(45).trimEnd() + "…"
    }

    companion object {
        const val DEFAULT_SESSION_TITLE = "New chat"
        const val MAX_TOOL_ITERATIONS = 8
    }
}
