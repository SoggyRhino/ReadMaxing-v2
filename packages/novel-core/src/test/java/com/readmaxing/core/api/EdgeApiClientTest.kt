package com.readmaxing.core.api

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class EdgeApiClientTest {

    private lateinit var server: MockWebServer
    private val observedDelays = mutableListOf<Long>()

    private lateinit var client: EdgeApiClient

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        observedDelays.clear()
        client = EdgeApiClient(
            credentialProvider = object : EdgeCredentialProvider {
                override suspend fun getBaseUrl(): String = server.url("/").toString().trimEnd('/')
                override suspend fun getBearerToken(): String = "secret-token-123"
            },
            delayFn = { ms -> observedDelays.add(ms) },
        )
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    @Test
    fun `redeemPairingCode omits Authorization header and parses response`() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .code(201)
                .body(
                    """
                    {
                      "id": "tok-1",
                      "name": "Pixel 9",
                      "role": "ADMIN",
                      "token": "rm_live_abc",
                      "created_at": 1700000000
                    }
                    """.trimIndent(),
                )
                .build(),
        )

        val resp = client.redeemPairingCode(
            baseUrl = server.url("/").toString().trimEnd('/'),
            code = "ABCD-EFGH",
            deviceName = "Pixel 9",
        )

        assertEquals("tok-1", resp.id)
        assertEquals("ADMIN", resp.role)
        assertEquals("rm_live_abc", resp.token)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/auth/redeem", recorded.url.encodedPath)
        assertNull(recorded.headers["Authorization"])
    }

    @Test
    fun `listAllNovels paginates across pages with bearer token`() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """
                    {
                      "novels": [
                        {"id": "n1", "title": "Book One", "author": "Alice", "chapter_count": 10, "created_at": 100}
                      ],
                      "pagination": {"page": 1, "limit": 1, "total": 2, "total_pages": 2, "has_next": true, "has_prev": false}
                    }
                    """.trimIndent(),
                )
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """
                    {
                      "novels": [
                        {"id": "n2", "title": "Book Two", "author": null, "chapter_count": 5, "created_at": 200}
                      ],
                      "pagination": {"page": 2, "limit": 1, "total": 2, "total_pages": 2, "has_next": false, "has_prev": true}
                    }
                    """.trimIndent(),
                )
                .build(),
        )

        val novels = client.listAllNovels(pageLimit = 1)
        assertEquals(listOf("n1", "n2"), novels.map { it.id })

        val req1 = server.takeRequest()
        val req2 = server.takeRequest()
        assertEquals("Bearer secret-token-123", req1.headers["Authorization"])
        assertEquals("1", req1.url.queryParameter("page"))
        assertEquals("2", req2.url.queryParameter("page"))
    }

    @Test
    fun `retries 429 respecting Retry-After header`() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .code(429)
                .addHeader("Retry-After", "3")
                .body("""{"error":"Rate limit exceeded"}""")
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("""{"cursors":[],"max_cursors":10,"default_window_size":5,"in_flight":0}""")
                .build(),
        )

        val resp = client.listCursors()
        assertTrue(resp.cursors.isEmpty())
        assertEquals(listOf(3000L), observedDelays)
    }

    @Test
    fun `maps 401 responses to EdgeAuthException with server error message`() {
        server.enqueue(
            MockResponse.Builder()
                .code(401)
                .body("""{"error":"Token revoked"}""")
                .build(),
        )

        val err = assertThrows(EdgeAuthException::class.java) {
            kotlinx.coroutines.runBlocking { client.getMe() }
        }
        assertEquals(401, err.statusCode)
        assertEquals("Token revoked", err.message)
    }

    @Test
    fun `lists and manages AI providers and slash-containing model IDs`() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """
                    {
                      "providers": [
                        {
                          "id": "openrouter",
                          "display_name": "OpenRouter",
                          "enabled": true,
                          "models": [
                            {"id": "openai/gpt-4.1-mini", "display_name": "GPT-4.1 Mini (OpenRouter)"}
                          ]
                        }
                      ]
                    }
                    """.trimIndent(),
                )
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """
                    {
                      "id": "openrouter",
                      "display_name": "OpenRouter",
                      "enabled": false,
                      "models": []
                    }
                    """.trimIndent(),
                )
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(201)
                .body(
                    """
                    {
                      "provider_id": "openrouter",
                      "id": "meta-llama/llama-4-scout",
                      "display_name": "Llama 4 Scout"
                    }
                    """.trimIndent(),
                )
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """
                    {
                      "deleted": true,
                      "provider_id": "openrouter",
                      "model_id": "meta-llama/llama-4-scout"
                    }
                    """.trimIndent(),
                )
                .build(),
        )

        val listResp = client.listAiProviders(includeDisabled = true)
        assertEquals(1, listResp.providers.size)
        assertEquals("openai/gpt-4.1-mini", listResp.providers.first().models.first().id)

        val patched = client.patchAiProvider("openrouter", PatchAiProviderRequest(enabled = false))
        assertEquals(false, patched.enabled)

        val added = client.addAiProviderModel(
            "openrouter",
            AddAiProviderModelRequest(modelId = "meta-llama/llama-4-scout", displayName = "Llama 4 Scout"),
        )
        assertEquals("meta-llama/llama-4-scout", added.id)

        val deleted = client.deleteAiProviderModel("openrouter", "meta-llama/llama-4-scout")
        assertTrue(deleted.deleted)

        val listReq = server.takeRequest()
        assertEquals("GET", listReq.method)
        assertEquals("/ai/providers", listReq.url.encodedPath)
        assertEquals("true", listReq.url.queryParameter("include_disabled"))

        val patchReq = server.takeRequest()
        assertEquals("PATCH", patchReq.method)
        assertEquals("/ai/providers/openrouter", patchReq.url.encodedPath)

        val addReq = server.takeRequest()
        assertEquals("POST", addReq.method)
        assertEquals("/ai/providers/openrouter/models", addReq.url.encodedPath)

        val deleteReq = server.takeRequest()
        assertEquals("DELETE", deleteReq.method)
        assertEquals("/ai/providers/openrouter/models", deleteReq.url.encodedPath)
        assertEquals("meta-llama/llama-4-scout", deleteReq.url.queryParameter("model_id"))
    }
}
