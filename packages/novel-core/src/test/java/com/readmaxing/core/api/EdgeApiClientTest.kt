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
    fun `collectAllPages stops on empty page and respects maxPages`() = runTest {
        var calls = 0
        val emptyStop = client.collectAllPages(pageLimit = 10, maxPages = 5) { page, _ ->
            calls++
            if (page == 1) {
                listOf("a") to PaginationMeta(page = 1, limit = 10, total = 99, totalPages = 10, hasNext = true, hasPrev = false)
            } else {
                emptyList<String>() to PaginationMeta(page = page, limit = 10, total = 99, totalPages = 10, hasNext = true, hasPrev = true)
            }
        }
        assertEquals(listOf("a"), emptyStop)
        assertEquals(2, calls)

        calls = 0
        val capped = client.collectAllPages(pageLimit = 1, maxPages = 3) { page, _ ->
            calls++
            listOf("item-$page") to PaginationMeta(page = page, limit = 1, total = 100, totalPages = 100, hasNext = true, hasPrev = page > 1)
        }
        assertEquals(listOf("item-1", "item-2", "item-3"), capped)
        assertEquals(3, calls)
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
        server.enqueue(MockResponse.Builder().code(200).body("""{"providers":[{"id":"openrouter","display_name":"OpenRouter","enabled":true,"models":[{"id":"openai/gpt-4.1-mini","display_name":"GPT-4.1 Mini"}]}]}""").build())
        server.enqueue(MockResponse.Builder().code(200).body("""{"id":"openrouter","display_name":"OpenRouter","enabled":false,"models":[]}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"provider_id":"openrouter","id":"meta-llama/llama-4-scout","display_name":"Llama 4 Scout"}""").build())
        server.enqueue(MockResponse.Builder().code(200).body("""{"deleted":true,"provider_id":"openrouter","model_id":"meta-llama/llama-4-scout"}""").build())

        val listed = client.listAiProviders(includeDisabled = true)
        assertEquals("openai/gpt-4.1-mini", listed.providers.first().models.first().id)
        assertEquals(false, client.patchAiProvider("openrouter", PatchAiProviderRequest(enabled = false)).enabled)
        assertEquals("meta-llama/llama-4-scout", client.addAiProviderModel(
            "openrouter",
            AddAiProviderModelRequest(modelId = "meta-llama/llama-4-scout", displayName = "Llama 4 Scout"),
        ).id)
        assertTrue(client.deleteAiProviderModel("openrouter", "meta-llama/llama-4-scout").deleted)

        val listRequest = server.takeRequest()
        assertEquals("/ai/providers", listRequest.url.encodedPath)
        assertEquals("true", listRequest.url.queryParameter("include_disabled"))
        assertEquals("/ai/providers/openrouter", server.takeRequest().url.encodedPath)
        assertEquals("/ai/providers/openrouter/models", server.takeRequest().url.encodedPath)
        val deleteRequest = server.takeRequest()
        assertEquals("/ai/providers/openrouter/models", deleteRequest.url.encodedPath)
        assertEquals("meta-llama/llama-4-scout", deleteRequest.url.queryParameter("model_id"))
    }

    @Test
    fun `fetches cloud overview, usage, workers, ai, storage, purge, and activity`() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """
                    {
                      "server_time": 1700000100,
                      "cron_feeder": {
                        "cron": "*/5 * * * *",
                        "ran_at": 1700000040,
                        "dispatched_count": 3,
                        "in_flight": 6,
                        "window_size": 25
                      },
                      "workers_summary": {"online": 1, "processing": 1, "total": 2, "avg_chapter_ms": 18400},
                      "queue_summary": {"active_cursors": 1, "pending_cursors": 2, "in_flight": 6, "window_size": 25, "failures_count": 1},
                      "counts": {"novels": 5, "chapters": 400, "pipelines": 2, "stages": 6, "tokens": 3}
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
                      "range": "7d",
                      "bucket_interval": "day",
                      "source": "cloudflare_graphql",
                      "analytics_configured": true,
                      "warning": null,
                      "series": {
                        "workers": {"total": 1200, "unit": "requests", "secondary_value": "0 errors", "points": [{"ts": 1700000000, "value": 1200, "secondary": 0}]},
                        "d1_writes": {"total": 4100, "unit": "rows written", "points": []},
                        "d1_reads": {"total": 50000, "unit": "rows read", "points": []},
                        "queues": {"total": 80, "unit": "ops", "points": []},
                        "r2_ops": {"total": 220, "unit": "ops", "points": []}
                      }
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
                      "online_threshold_seconds": 90,
                      "server_time": 1700000100,
                      "workers": [
                        {
                          "token_id": "tok-w1",
                          "name": "oracle-arm-1",
                          "online": true,
                          "state": "PROCESSING",
                          "uptime_seconds": 7200,
                          "chapters_completed": 42,
                          "chapters_failed": 1,
                          "chapters_last_24h": 18,
                          "avg_chapter_ms": 18400,
                          "loaded_models": ["kokoro:kokoro-v1.0"],
                          "current_job": {
                            "novel_id": "n1",
                            "novel_title": "Dune",
                            "pipeline_id": "p1",
                            "pipeline_name": "Main",
                            "chapter_number": 12,
                            "stage_type": "TTS",
                            "started_at": 1700000090
                          }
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
                      "range": "24h",
                      "summary": {
                        "total_requests": 10,
                        "cached_requests": 6,
                        "uncached_requests": 4,
                        "error_count": 0,
                        "cache_hit_rate": 0.6,
                        "input_tokens": 20000,
                        "output_tokens": 5000,
                        "total_tokens": 25000,
                        "avg_latency_ms": 1400,
                        "estimated_cost_usd": 0.0185
                      },
                      "by_model": [
                        {"provider": "gemini", "model": "gemini-2.5-flash", "requests": 10, "total_tokens": 25000}
                      ],
                      "cache": {"entry_count": 40, "total_bytes": 65536, "top_novels": []}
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
                      "r2": {"total_bytes": 1048576, "object_count": 12, "expiring_7d_count": 2, "expiring_7d_bytes": 204800, "expired_pending_count": 1},
                      "d1": {"file_size_bytes": 2097152, "chapters_text_bytes": 512000, "ai_cache_bytes": 65536, "row_counts": {"novels": 5, "chapters": 400}}
                    }
                    """.trimIndent(),
                )
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("""{"expired_audio_purged": 1, "expired_pairing_codes_purged": 2, "ai_events_pruned": 0}""")
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """
                    {
                      "items": [
                        {"novel_id": "n1", "novel_title": "Dune", "pipeline_id": "p1", "pipeline_name": "Main", "chapter_number": 11, "worker_name": "oracle-arm-1", "duration_ms": 16200, "audio_size_bytes": 98304, "failed": false, "completed_at": 1700000050}
                      ]
                    }
                    """.trimIndent(),
                )
                .build(),
        )

        val overview = client.getCloudOverview("7d")
        assertEquals(1, overview.workersSummary.online)
        assertEquals(1, overview.queueSummary.failuresCount)

        val usage = client.getCloudUsage("7d", refresh = true)
        assertEquals("cloudflare_graphql", usage.source)
        assertEquals(1200L, usage.series.workers.total)

        val workers = client.getCloudWorkers()
        assertEquals(1, workers.workers.size)
        assertEquals("Dune", workers.workers.first().currentJob?.novelTitle)

        val ai = client.getCloudAi("24h")
        assertEquals(25000L, ai.summary.totalTokens)
        assertEquals(40, ai.cache.entryCount)

        val storage = client.getCloudStorage()
        assertEquals(1048576L, storage.r2.totalBytes)
        assertEquals(2097152L, storage.d1.fileSizeBytes)

        val purge = client.purgeExpiredCloudStorage()
        assertEquals(1, purge.expiredAudioPurged)

        val activity = client.getCloudActivity(10)
        assertEquals(1, activity.items.size)
        assertEquals(16200L, activity.items.first().durationMs)

        assertEquals("/cloud/overview", server.takeRequest().url.encodedPath)
        val usageReq = server.takeRequest()
        assertEquals("/cloud/usage", usageReq.url.encodedPath)
        assertEquals("true", usageReq.url.queryParameter("refresh"))
        assertEquals("/cloud/workers", server.takeRequest().url.encodedPath)
        assertEquals("/cloud/ai", server.takeRequest().url.encodedPath)
        assertEquals("/cloud/storage", server.takeRequest().url.encodedPath)
        assertEquals("/cloud/storage/purge-expired", server.takeRequest().url.encodedPath)
        assertEquals("/cloud/activity", server.takeRequest().url.encodedPath)
    }

    @Test
    fun `handles work failures, auth tokens, pairing, ai cache clear, and pipeline or stage mutations`() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """
                    {
                      "failures": [
                        {"id": "f1", "novel_id": "n1", "novel_title": "Dune", "pipeline_id": "p1", "pipeline_name": "Main", "chapter_number": 5, "error_message": "TTS crash", "attempt_count": 3, "created_at": 1700000000}
                      ],
                      "pagination": {"page": 1, "limit": 50, "total": 1, "total_pages": 1, "has_next": false, "has_prev": false}
                    }
                    """.trimIndent(),
                )
                .build(),
        )
        server.enqueue(MockResponse.Builder().code(200).body("""{"deleted": true, "id": "f1"}""").build())
        server.enqueue(MockResponse.Builder().code(200).body("""{"deleted": 12}""").build())
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """
                    {
                      "tokens": [{"id": "t1", "name": "Pixel", "role": "ADMIN", "created_at": 1700000000}],
                      "pagination": {"page": 1, "limit": 100, "total": 1, "total_pages": 1, "has_next": false, "has_prev": false}
                    }
                    """.trimIndent(),
                )
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(201)
                .body("""{"code": "ABCD-EFGH", "role": "WORKER", "label": "Oracle", "expires_at": 1700000300, "expires_in": 300}""")
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("""{"id": "t1", "name": "Pixel", "role": "ADMIN", "revoked": true, "already_revoked": false, "revoked_at": 1700000200}""")
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("""{"id": "p1", "name": "Renamed Pipe", "description": "Desc", "step_count": 2, "created_at": 100}""")
                .build(),
        )
        server.enqueue(MockResponse.Builder().code(200).body("""{"deleted": true, "id": "p1", "deleted_audio_objects": 4}""").build())
        server.enqueue(MockResponse.Builder().code(200).body("""{"deleted": true, "id": "s1"}""").build())

        val failures = client.listAllWorkFailures()
        assertEquals(1, failures.size)
        assertTrue(client.deleteWorkFailure("f1", trigger = true).deleted)
        assertEquals(12, client.clearAiCache(all = true).deleted)

        val tokens = client.listAllAuthTokens()
        assertEquals(1, tokens.size)
        val pair = client.createPairingCode(CreatePairingCodeRequest(role = "WORKER", label = "Oracle"))
        assertEquals("ABCD-EFGH", pair.code)
        assertTrue(client.revokeAuthToken("t1").revoked)

        val patched = client.patchPipeline("p1", PatchPipelineRequest(name = "Renamed Pipe", description = "Desc"))
        assertEquals("Renamed Pipe", patched.name)
        assertEquals(4, client.deletePipeline("p1").deletedAudioObjects)
        assertTrue(client.deleteStage("AI", "s1").deleted)

        assertEquals("/work/failures", server.takeRequest().url.encodedPath)
        assertEquals("/work/failures/f1", server.takeRequest().url.encodedPath)
        val cacheReq = server.takeRequest()
        assertEquals("/ai/cache", cacheReq.url.encodedPath)
        assertEquals("true", cacheReq.url.queryParameter("all"))
        assertEquals("/auth/tokens", server.takeRequest().url.encodedPath)
        assertEquals("/auth/pair", server.takeRequest().url.encodedPath)
        assertEquals("/auth/revoke", server.takeRequest().url.encodedPath)
        assertEquals("/pipelines/p1", server.takeRequest().url.encodedPath)
        assertEquals("/pipelines/p1", server.takeRequest().url.encodedPath)
        assertEquals("/stages/ai/s1", server.takeRequest().url.encodedPath)
    }
}
