package com.readmaxing.core.chat

import com.readmaxing.core.api.AiGenerateRequest
import com.readmaxing.core.api.EdgeApiClient
import com.readmaxing.core.auth.AiProviderConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

/**
 * Streaming-capable LLM completion abstraction for Chat.
 *
 * v1 routes through Edge's existing `POST /ai/generate` endpoint via [EdgeGenerateChatClient].
 * TODO(edge-ai): Add an SSE / native multi-turn tool-calling implementation here once Edge
 * exposes a dedicated chat/streaming endpoint across multiple providers.
 */
interface ChatCompletionClient {
    fun complete(
        config: AiProviderConfig,
        systemPrompt: String,
        messages: List<ChatMessageItem>,
        tools: List<ChatToolSpec>,
    ): Flow<ChatStreamEvent>
}

class EdgeGenerateChatClient(
    private val apiClient: EdgeApiClient,
) : ChatCompletionClient {

    override fun complete(
        config: AiProviderConfig,
        systemPrompt: String,
        messages: List<ChatMessageItem>,
        tools: List<ChatToolSpec>,
    ): Flow<ChatStreamEvent> = flow {
        val fullSystemPrompt = buildSystemPromptWithTools(systemPrompt, tools)
        val transcriptPrompt = buildTranscriptPrompt(messages)

        // TODO(edge-ai): Switch from POST /ai/generate to native multi-turn / streaming endpoint
        // once Edge multi-provider chat API is available.
        val response = apiClient.aiGenerate(
            AiGenerateRequest(
                provider = config.provider,
                model = config.model,
                prompt = transcriptPrompt,
                systemPrompt = fullSystemPrompt,
                temperature = config.temperature,
            ),
        )

        val parsed = parseAssistantOutput(response.text)
        if (parsed.visibleText.isNotEmpty()) {
            emit(ChatStreamEvent.TextDelta(parsed.visibleText))
        }
        emit(
            ChatStreamEvent.Completed(
                text = parsed.visibleText,
                toolCalls = parsed.toolCalls,
                inputTokens = response.usage.inputTokens,
                outputTokens = response.usage.outputTokens,
            ),
        )
    }

    internal data class ParsedAssistantOutput(
        val visibleText: String,
        val toolCalls: List<ChatToolCall>,
    )

    companion object {
        private const val MAX_TRANSCRIPT_CHARS = 48_000
        private const val MAX_HISTORICAL_TOOL_OUTPUT_CHARS = 4_000
        private val TOOL_CALL_TAG_REGEX = Regex(
            pattern = "<tool_call>\\s*(.*?)\\s*</tool_call>",
            options = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )

        internal fun buildSystemPromptWithTools(
            baseSystemPrompt: String,
            tools: List<ChatToolSpec>,
        ): String {
            if (tools.isEmpty()) return baseSystemPrompt
            val toolDocs = tools.joinToString("\n\n") { tool ->
                """
                - `${tool.name}`: ${tool.description}
                  Parameters JSON: ${tool.parametersSchema}
                """.trimIndent()
            }
            return buildString {
                appendLine(baseSystemPrompt.trim())
                appendLine()
                appendLine("## Tool Calling Protocol")
                appendLine("You have access to the following tools. To invoke a tool, emit one or more blocks using this exact XML tag format containing valid JSON:")
                appendLine("<tool_call>{\"name\": \"tool_name\", \"arguments\": {...}}</tool_call>")
                appendLine("Rules:")
                appendLine("1. Emit ONLY valid JSON inside <tool_call>...</tool_call>. Do not wrap JSON in markdown fences.")
                appendLine("2. Wait for the tool result before assuming what a chapter contains or what stages exist.")
                appendLine("3. When calling `propose_stage` or `propose_pipeline`, briefly explain your proposal in normal prose alongside the tool call so the user can review and approve the card.")
                appendLine("4. Never claim a stage or pipeline was created until the user approves the proposal card.")
                appendLine()
                appendLine("## Available Tools")
                append(toolDocs)
            }
        }

        internal fun buildTranscriptPrompt(messages: List<ChatMessageItem>): String {
            if (messages.isEmpty()) return "Hello."
            val lastIndex = messages.lastIndex
            val formattedTurns = messages.mapIndexed { idx, msg ->
                val isRecent = idx >= lastIndex - 3
                when (msg.role) {
                    ChatRole.USER -> "USER:\n${msg.content}"
                    ChatRole.ASSISTANT -> buildString {
                        appendLine("ASSISTANT:")
                        if (msg.content.isNotBlank()) {
                            appendLine(msg.content)
                        }
                        if (msg.toolCalls.isNotEmpty()) {
                            for (call in msg.toolCalls) {
                                appendLine("<tool_call>{\"name\":${JsonPrimitive(call.name)},\"arguments\":${call.arguments}}</tool_call>")
                            }
                        }
                    }.trimEnd()

                    ChatRole.TOOL -> {
                        val content = if (!isRecent && msg.content.length > MAX_HISTORICAL_TOOL_OUTPUT_CHARS) {
                            msg.content.take(MAX_HISTORICAL_TOOL_OUTPUT_CHARS) + "\n...[truncated older tool output]..."
                        } else {
                            msg.content
                        }
                        "TOOL_RESULT (${msg.toolName ?: "tool"}):\n$content"
                    }
                }
            }

            // Keep newest turns within MAX_TRANSCRIPT_CHARS.
            val selected = ArrayDeque<String>()
            var totalChars = 0
            for (turn in formattedTurns.asReversed()) {
                if (selected.isNotEmpty() && totalChars + turn.length > MAX_TRANSCRIPT_CHARS) {
                    break
                }
                selected.addFirst(turn)
                totalChars += turn.length + 2
            }

            return buildString {
                append(selected.joinToString("\n\n"))
                append("\n\nASSISTANT:")
            }
        }

        internal fun parseAssistantOutput(rawText: String): ParsedAssistantOutput {
            val calls = mutableListOf<ChatToolCall>()
            val cleaned = TOOL_CALL_TAG_REGEX.replace(rawText) { match ->
                val inner = stripOptionalCodeFence(match.groupValues[1].trim())
                val parsed = parseSingleToolCall(inner)
                if (parsed != null) {
                    calls.add(parsed)
                    ""
                } else {
                    match.value
                }
            }.trim()

            return ParsedAssistantOutput(
                visibleText = cleaned,
                toolCalls = calls,
            )
        }

        private fun stripOptionalCodeFence(raw: String): String {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("```")) return trimmed
            val firstNewline = trimmed.indexOf('\n')
            if (firstNewline == -1) return trimmed
            val body = trimmed.substring(firstNewline + 1)
            return body.removeSuffix("```").trim()
        }

        private fun parseSingleToolCall(jsonText: String): ChatToolCall? {
            val element = runCatching { ChatJson.codec.parseToJsonElement(jsonText) }.getOrNull()
                ?: return null
            val obj = runCatching { element.jsonObject }.getOrNull() ?: return null
            val name = runCatching { obj["name"]?.jsonPrimitive?.content }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            val args = runCatching { obj["arguments"]?.jsonObject }.getOrNull()
                ?: runCatching { obj["args"]?.jsonObject }.getOrNull()
                ?: JsonObject(emptyMap())
            return ChatToolCall(
                id = "call_${UUID.randomUUID().toString().take(8)}",
                name = name,
                arguments = args,
            )
        }
    }
}
