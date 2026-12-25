package com.readmaxing.core.chat

import com.readmaxing.core.api.AiGenerateRequest
import com.readmaxing.core.api.EdgeApiClient
import com.readmaxing.core.api.EdgeCredentialProvider
import com.readmaxing.core.auth.AiProviderConfig
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EdgeGenerateChatClientTest {

    @Test
    fun `parses multiple XML tool calls and strips them from visible text`() {
        val raw = """
            Let me inspect Chapter 1 and your existing stages first.
            <tool_call>{"name": "read_chapter", "arguments": {"chapter_number": 1}}</tool_call>
            <tool_call>
            ```json
            {"name": "list_stages", "arguments": {}}
            ```
            </tool_call>
        """.trimIndent()

        val parsed = EdgeGenerateChatClient.parseAssistantOutput(raw)
        assertEquals("Let me inspect Chapter 1 and your existing stages first.", parsed.visibleText)
        assertEquals(2, parsed.toolCalls.size)
        assertEquals("read_chapter", parsed.toolCalls[0].name)
        assertEquals("1", parsed.toolCalls[0].arguments["chapter_number"]?.jsonPrimitive?.content)
        assertEquals("list_stages", parsed.toolCalls[1].name)
    }

    @Test
    fun `keeps malformed tool_call tag instead of crashing`() {
        val raw = "Here is text <tool_call>{not valid json</tool_call>"
        val parsed = EdgeGenerateChatClient.parseAssistantOutput(raw)
        assertTrue(parsed.toolCalls.isEmpty())
        assertTrue(parsed.visibleText.contains("<tool_call>"))
    }

    @Test
    fun `routes completion through existing POST ai generate endpoint`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body(
                        """
                        {
                          "text": "Checking chapter 1.<tool_call>{\"name\":\"read_chapter\",\"arguments\":{\"chapter_number\":1}}</tool_call>",
                          "provider": "gemini",
                          "model": "gemini-2.5-flash",
                          "usage": {"input_tokens": 50, "output_tokens": 20}
                        }
                        """.trimIndent(),
                    )
                    .build(),
            )

            val apiClient = EdgeApiClient(
                credentialProvider = object : EdgeCredentialProvider {
                    override suspend fun getBaseUrl() = server.url("/").toString().trimEnd('/')
                    override suspend fun getBearerToken() = "test-token"
                },
            )
            val chatClient = EdgeGenerateChatClient(apiClient)
            val events = chatClient.complete(
                config = AiProviderConfig(provider = "gemini", model = "gemini-2.5-flash", temperature = 0.3),
                systemPrompt = "You are helpful.",
                messages = listOf(
                    ChatMessageItem(
                        id = "m1",
                        sessionId = "s1",
                        role = ChatRole.USER,
                        content = "Read chapter 1",
                    ),
                ),
                tools = ChatToolExecutor.ALL_TOOL_SPECS,
            ).toList()

            val recorded = server.takeRequest()
            assertEquals("POST", recorded.method)
            assertEquals("/ai/generate", recorded.target)
            assertEquals("Bearer test-token", recorded.headers["Authorization"])

            val completed = events.filterIsInstance<ChatStreamEvent.Completed>().single()
            assertEquals("Checking chapter 1.", completed.text)
            assertEquals(1, completed.toolCalls.size)
            assertEquals("read_chapter", completed.toolCalls[0].name)
            assertEquals(50, completed.inputTokens)
            assertEquals(20, completed.outputTokens)
        } finally {
            server.close()
        }
    }

    @Test
    fun `listAllTtsEngines calls existing GET stages tts engines endpoint`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body(
                        """
                        {
                          "engines": [
                            {"id": "kokoro", "name": "Kokoro TTS", "description": "Fast local TTS", "created_at": 1000}
                          ],
                          "pagination": {"page": 1, "limit": 100, "total": 1, "total_pages": 1, "has_next": false, "has_prev": false}
                        }
                        """.trimIndent(),
                    )
                    .build(),
            )
            val apiClient = EdgeApiClient(
                credentialProvider = object : EdgeCredentialProvider {
                    override suspend fun getBaseUrl() = server.url("/").toString().trimEnd('/')
                    override suspend fun getBearerToken() = "test-token"
                },
            )
            val engines = apiClient.listAllTtsEngines()
            assertEquals(1, engines.size)
            assertEquals("kokoro", engines[0].id)
            assertEquals("Kokoro TTS", engines[0].name)
        } finally {
            server.close()
        }
    }

    @Test
    fun `ChatUiCard polymorphic serialization round-trips PipelineProposalCard cleanly`() {
        val card: ChatUiCard = ChatUiCard.PipelineProposalCard(
            proposalId = "prop-1",
            name = "Clean + Narrate",
            description = "Removes footnotes and narrates with Kokoro",
            steps = listOf(
                ProposedPipelineStep.ExistingStageRef(
                    stageId = "re-1",
                    stageType = "REGEX",
                    stageName = "Strip Footnotes",
                ),
                ProposedPipelineStep.NewInlineStage(
                    draft = StageDraft(
                        name = "Polish Dialogue",
                        type = "AI",
                        provider = "gemini",
                        modelName = "gemini-2.5-flash",
                        userPromptTemplate = "Polish:\n{{text}}",
                        temperature = 0.2,
                    ),
                ),
            ),
            attachToNovel = true,
            status = ProposalStatus.PENDING,
        )

        val encoded = ChatJson.codec.encodeToString(ChatUiCard.serializer(), card)
        val decoded = ChatJson.codec.decodeFromString(ChatUiCard.serializer(), encoded)
        assertEquals(card, decoded)
        assertFalse(encoded.isBlank())
    }
}
