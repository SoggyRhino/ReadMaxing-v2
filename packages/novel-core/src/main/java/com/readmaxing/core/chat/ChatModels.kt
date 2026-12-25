package com.readmaxing.core.chat

import com.readmaxing.core.StageSummary
import com.readmaxing.core.StageType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

enum class ChatRole {
    USER,
    ASSISTANT,
    TOOL;

    companion object {
        fun fromRaw(raw: String?): ChatRole =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ASSISTANT
    }
}

data class ChatSessionSummary(
    val id: String,
    val novelId: String,
    val novelTitle: String,
    val localCoverPath: String?,
    val title: String,
    val messageCount: Int,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class ChatToolCall(
    val id: String,
    val name: String,
    val arguments: JsonObject = JsonObject(emptyMap()),
    val summary: String? = null,
)

@Serializable
enum class ProposalStatus {
    PENDING,
    CREATING,
    APPROVED,
    REJECTED,
    FAILED,
}

@Serializable
data class StageDraft(
    val name: String,
    val type: String, // REGEX, AI, TTS
    val pattern: String? = null,
    val replacement: String? = null,
    val flags: String? = null,
    val provider: String? = null,
    val modelName: String? = null,
    val systemPrompt: String? = null,
    val userPromptTemplate: String? = null,
    val temperature: Double? = null,
    val engineId: String? = null,
    val sampleRateHz: Int? = null,
    val bitrateKbps: Int? = null,
    val audioFormat: String? = null,
) {
    val stageType: StageType get() = StageType.fromRaw(type)

    fun toStageSummary(id: String = "draft"): StageSummary =
        StageSummary(
            id = id,
            type = stageType,
            name = name,
            provider = provider,
            modelName = modelName,
            engineId = engineId,
            audioFormat = audioFormat,
            systemPrompt = systemPrompt,
            userPromptTemplate = userPromptTemplate,
            pattern = pattern,
            replacement = replacement,
            flags = flags,
        )
}

@Serializable
sealed interface ProposedPipelineStep {
    val displayName: String
    val stageTypeName: String

    @Serializable
    @SerialName("existing")
    data class ExistingStageRef(
        val stageId: String,
        val stageType: String,
        val stageName: String,
        val details: StageDraft? = null,
    ) : ProposedPipelineStep {
        override val displayName: String get() = stageName
        override val stageTypeName: String get() = stageType
    }

    @Serializable
    @SerialName("new")
    data class NewInlineStage(
        val draft: StageDraft,
    ) : ProposedPipelineStep {
        override val displayName: String get() = draft.name
        override val stageTypeName: String get() = draft.type
    }
}

@Serializable
sealed interface ChatUiCard {
    @Serializable
    @SerialName("pipeline_proposal")
    data class PipelineProposalCard(
        val proposalId: String,
        val name: String,
        val description: String? = null,
        val steps: List<ProposedPipelineStep>,
        val attachToNovel: Boolean = false,
        val startCursor: Boolean = true,
        val status: ProposalStatus = ProposalStatus.PENDING,
        val createdPipelineId: String? = null,
        val createdInstanceKey: String? = null,
        val errorMessage: String? = null,
    ) : ChatUiCard

    @Serializable
    @SerialName("stage_proposal")
    data class StageProposalCard(
        val proposalId: String,
        val draft: StageDraft,
        val status: ProposalStatus = ProposalStatus.PENDING,
        val createdStageId: String? = null,
        val errorMessage: String? = null,
    ) : ChatUiCard

    @Serializable
    @SerialName("pipeline_display")
    data class PipelineDisplayCard(
        val pipelineId: String,
        val name: String,
        val description: String? = null,
        val steps: List<ProposedPipelineStep>,
        val attachedInstanceStatus: String? = null,
    ) : ChatUiCard
}

data class ChatMessageItem(
    val id: String,
    val sessionId: String,
    val role: ChatRole,
    val content: String,
    val toolCalls: List<ChatToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val uiCard: ChatUiCard? = null,
    val createdAt: Long = 0L,
    val sequence: Long = 0L,
)

data class ChatTurnProgress(
    val sessionId: String,
    val statusLabel: String,
    val streamingText: String = "",
)

sealed interface ChatStreamEvent {
    data class TextDelta(val delta: String) : ChatStreamEvent
    data class Completed(
        val text: String,
        val toolCalls: List<ChatToolCall>,
        val inputTokens: Int? = null,
        val outputTokens: Int? = null,
    ) : ChatStreamEvent
}

data class ChatToolSpec(
    val name: String,
    val description: String,
    val parametersSchema: String,
)

object ChatJson {
    val codec: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        classDiscriminator = "card_kind"
    }
}
