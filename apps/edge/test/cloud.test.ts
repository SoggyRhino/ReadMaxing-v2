import { env } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { app } from "../workers/api/api";
import { BOOTSTRAP_SECRET, issueToken, resetDatabase } from "./helpers";

const QUEUE_ENV_OVERRIDES = {
  CF_ACCOUNT_ID: "acct-cloud-123",
  CF_QUEUE_ID: "queue-cloud-456",
  CF_QUEUE_API_TOKEN: "cf-queue-secret",
};

async function seedFixture() {
  const nowSec = Math.floor(Date.now() / 1000);
  await env.DB.batch([
    env.DB.prepare(
      "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('n1', 'Dune', 'Frank Herbert', NULL, ?)",
    ).bind(nowSec - 5000),
    env.DB.prepare(
      "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('c1', 'n1', 1, 'Arrival', 'Hello Arrakis text content', ?)",
    ).bind(nowSec - 4000),
    env.DB.prepare(
      "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('c2', 'n1', 2, 'Desert', 'Second chapter text content', ?)",
    ).bind(nowSec - 4000),
    env.DB.prepare(
      "INSERT INTO tts_engines (id, name, description, param_schema_json, created_at) VALUES ('eng-1', 'Kokoro', NULL, '{}', ?)",
    ).bind(nowSec - 4000),
    env.DB.prepare(
      "INSERT INTO tts_stages (id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at) VALUES ('tts-1', 'Kokoro Opus', 'eng-1', 'kokoro-v1.0', 24000, 32, 'opus', '{}', ?)",
    ).bind(nowSec - 4000),
    env.DB.prepare(
      "INSERT INTO ai_stages (id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at) VALUES ('ai-1', 'Clean OCR', 'gemini', 'gemini-2.5-flash', 'Clean text', 'Clean: {{text}}', 0.2, ?)",
    ).bind(nowSec - 4000),
    env.DB.prepare(
      "INSERT INTO pipelines (id, name, description, created_at) VALUES ('p1', 'Main Pipe', 'Default', ?)",
    ).bind(nowSec - 4000),
  ]);
}

describe("Cloud telemetry & operations API", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await resetDatabase();
    adminToken = await issueToken("ADMIN", "android-admin", BOOTSTRAP_SECRET, "198.51.100.200");
    workerToken = await issueToken("WORKER", "oracle-arm-1", adminToken, "198.51.100.201");
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("enforces requireAdmin on all /cloud/* routes (WORKER gets 403)", async () => {
    const endpoints: Array<{ method: string; path: string }> = [
      { method: "GET", path: "/cloud/overview" },
      { method: "GET", path: "/cloud/usage" },
      { method: "GET", path: "/cloud/workers" },
      { method: "GET", path: "/cloud/ai" },
      { method: "GET", path: "/cloud/storage" },
      { method: "POST", path: "/cloud/storage/purge-expired" },
      { method: "GET", path: "/cloud/activity" },
    ];

    for (const ep of endpoints) {
      const res = await app.fetch(
        new Request(`https://example.com${ep.path}`, {
          method: ep.method,
          headers: {
            Authorization: `Bearer ${workerToken}`,
            "CF-Connecting-IP": "198.51.100.202",
          },
        }),
        env,
      );
      expect(res.status, `Expected 403 for WORKER on ${ep.method} ${ep.path}`).toBe(403);
    }
  });

  it("registers worker heartbeats, preserves cumulative counters across restarts, and aggregates /cloud/workers & /cloud/activity", async () => {
    await seedFixture();
    const nowSec = Math.floor(Date.now() / 1000);

    // Worker sends initial PROCESSING heartbeat
    const hb1 = await app.fetch(
      new Request("https://example.com/work/heartbeat", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.203",
        },
        body: JSON.stringify({
          state: "PROCESSING",
          started_at: nowSec - 3600,
          hostname: "oracle-vm-1",
          platform: "Linux",
          arch: "aarch64",
          python_version: "3.12.8",
          worker_version: "0.2.0",
          cpu_cores: 4,
          cpu_percent: 42.5,
          memory_used_mb: 2400,
          memory_total_mb: 24000,
          loaded_models: ["kokoro:kokoro-v1.0"],
          current_job: {
            novel_id: "n1",
            pipeline_id: "p1",
            chapter_number: 1,
            stage_type: "TTS",
            started_at: nowSec - 12,
          },
        }),
      }),
      env,
    );
    expect(hb1.status).toBe(200);

    // Mock Queue ACK for /work/complete & /work/fail
    vi.spyOn(globalThis, "fetch").mockImplementation(
      async () =>
        new Response(JSON.stringify({ success: true, result: {} }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        }),
    );

    // Complete chapter 1 with timing metrics
    const completeRes = await app.fetch(
      new Request("https://example.com/work/complete", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.203",
        },
        body: JSON.stringify({
          lease_id: "lease-1",
          novel_id: "n1",
          pipeline_id: "p1",
          chapter_number: 1,
          duration_ms: 18_400,
          stage_timings: { REGEX: 120, AI: 3200, TTS: 14_500, UPLOAD: 580 },
        }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(completeRes.status).toBe(200);

    // Permanent failure on chapter 2 increments chapters_failed
    const failRes = await app.fetch(
      new Request("https://example.com/work/fail", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.203",
        },
        body: JSON.stringify({
          lease_id: "lease-2",
          novel_id: "n1",
          pipeline_id: "p1",
          chapter_number: 2,
          error_message: "TTS synthesis crash",
          failed_stage_type: "TTS",
          permanent: true,
          duration_ms: 4200,
        }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(failRes.status).toBe(200);

    // Subsequent heartbeat (e.g. after restart) must preserve cumulative counters
    const hb2 = await app.fetch(
      new Request("https://example.com/work/heartbeat", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.203",
        },
        body: JSON.stringify({
          state: "IDLE",
          started_at: nowSec - 60,
          hostname: "oracle-vm-1",
          loaded_models: ["kokoro:kokoro-v1.0"],
          current_job: null,
        }),
      }),
      env,
    );
    expect(hb2.status).toBe(200);

    const workersRes = await app.fetch(
      new Request("https://example.com/cloud/workers", {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.204",
        },
      }),
      env,
    );
    expect(workersRes.status).toBe(200);
    const workersBody = (await workersRes.json()) as {
      online_threshold_seconds: number;
      workers: Array<Record<string, unknown>>;
    };
    expect(workersBody.online_threshold_seconds).toBe(90);
    expect(workersBody.workers).toHaveLength(1);
    expect(workersBody.workers[0]).toMatchObject({
      name: "oracle-arm-1",
      online: true,
      state: "IDLE",
      chapters_completed: 1,
      chapters_failed: 1,
      chapters_last_24h: 1,
      avg_chapter_ms: 18_400,
      recent_avg_chapter_ms: 18_400,
      last_chapter_duration_ms: 18_400,
      loaded_models: ["kokoro:kokoro-v1.0"],
      current_job: null,
    });

    // Check /cloud/activity shows both receipts
    const activityRes = await app.fetch(
      new Request("https://example.com/cloud/activity?limit=10", {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.204",
        },
      }),
      env,
    );
    expect(activityRes.status).toBe(200);
    const activityBody = (await activityRes.json()) as {
      items: Array<Record<string, unknown>>;
    };
    expect(activityBody.items).toHaveLength(2);
    const ch1 = activityBody.items.find((item) => item.chapter_number === 1);
    const ch2 = activityBody.items.find((item) => item.chapter_number === 2);
    expect(ch1).toMatchObject({
      novel_title: "Dune",
      pipeline_name: "Main Pipe",
      worker_name: "oracle-arm-1",
      duration_ms: 18_400,
      failed: false,
    });
    expect(ch2).toMatchObject({
      worker_name: "oracle-arm-1",
      duration_ms: 4200,
      failed: true,
    });

    // Simulate stale heartbeat (> 90s) -> online becomes false
    await env.DB.prepare("UPDATE worker_nodes SET last_heartbeat_at = ?")
      .bind(nowSec - 180)
      .run();

    const staleRes = await app.fetch(
      new Request("https://example.com/cloud/workers", {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.204",
        },
      }),
      env,
    );
    const staleBody = (await staleRes.json()) as { workers: Array<{ online: boolean }> };
    expect(staleBody.workers[0].online).toBe(false);
  });

  it("logs AI usage events on /ai/run (miss + hit) and /ai/generate, aggregates /cloud/ai, and supports DELETE /ai/cache?all=true", async () => {
    await seedFixture();

    const mockGatewayRun = vi.fn().mockImplementation(
      async () =>
        new Response(
          JSON.stringify({
            candidates: [{ content: { parts: [{ text: "Cleaned output" }] } }],
            usageMetadata: { promptTokenCount: 1000, candidatesTokenCount: 500 },
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
    );
    const aiEnv = {
      ...env,
      AI: { gateway: () => ({ run: mockGatewayRun }) } as unknown as Ai,
    };

    // 1. /ai/run cache miss
    const run1 = await app.fetch(
      new Request("https://example.com/ai/run", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.205",
        },
        body: JSON.stringify({ ai_stage_id: "ai-1", novel_id: "n1", text: "Raw chapter text" }),
      }),
      aiEnv,
    );
    expect(run1.status).toBe(200);

    // 2. /ai/run cache hit
    const run2 = await app.fetch(
      new Request("https://example.com/ai/run", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.205",
        },
        body: JSON.stringify({ ai_stage_id: "ai-1", novel_id: "n1", text: "Raw chapter text" }),
      }),
      aiEnv,
    );
    expect(run2.status).toBe(200);
    expect((await run2.json()) as { cached: boolean }).toMatchObject({ cached: true });

    // 3. /ai/generate direct call
    const gen1 = await app.fetch(
      new Request("https://example.com/ai/generate", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.205",
        },
        body: JSON.stringify({
          provider: "gemini",
          model: "gemini-2.5-flash",
          prompt: "Hello",
        }),
      }),
      aiEnv,
    );
    expect(gen1.status).toBe(200);

    // Fetch /cloud/ai
    const aiRes = await app.fetch(
      new Request("https://example.com/cloud/ai?range=24h", {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.206",
        },
      }),
      env,
    );
    expect(aiRes.status).toBe(200);
    const aiBody = (await aiRes.json()) as {
      summary: {
        total_requests: number;
        cached_requests: number;
        uncached_requests: number;
        input_tokens: number;
        output_tokens: number;
        total_tokens: number;
        estimated_cost_usd: number | null;
      };
      by_model: Array<{ provider: string; model: string; requests: number }>;
      cache: { entry_count: number; total_bytes: number };
    };
    expect(aiBody.summary).toMatchObject({
      total_requests: 3,
      cached_requests: 1,
      uncached_requests: 2,
      input_tokens: 2000,
      output_tokens: 1000,
      total_tokens: 3000,
    });
    expect(aiBody.summary.estimated_cost_usd).not.toBeNull();
    expect(aiBody.by_model).toHaveLength(1);
    expect(aiBody.cache.entry_count).toBe(1);
    expect(aiBody.cache.total_bytes).toBeGreaterThan(0);

    // Clear all AI cache
    const clearRes = await app.fetch(
      new Request("https://example.com/ai/cache?all=true", {
        method: "DELETE",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.206",
        },
      }),
      env,
    );
    expect(clearRes.status).toBe(200);
    expect(await clearRes.json()).toEqual({
      deleted: 1,
      novel_id: null,
      ai_stage_id: null,
    });
  });

  it("returns d1_fallback on /cloud/usage when analytics token is unset and cloudflare_graphql when mocked", async () => {
    await seedFixture();

    // 1. D1 fallback when CF_ANALYTICS_API_TOKEN is unset
    const fallbackRes = await app.fetch(
      new Request("https://example.com/cloud/usage?range=24h", {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.207",
        },
      }),
      env,
    );
    expect(fallbackRes.status).toBe(200);
    const fallbackBody = (await fallbackRes.json()) as {
      source: string;
      analytics_configured: boolean;
      bucket_interval: string;
      series: { workers: { points: unknown[] } };
    };
    expect(fallbackBody.source).toBe("d1_fallback");
    expect(fallbackBody.analytics_configured).toBe(false);
    expect(fallbackBody.bucket_interval).toBe("hour");
    expect(fallbackBody.series.workers.points).toHaveLength(24);

    // 2. Mocked Cloudflare GraphQL Analytics response
    const nowHourIso = new Date(Math.floor(Date.now() / 3_600_000) * 3_600_000).toISOString();
    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          data: {
            viewer: {
              accounts: [
                {
                  workersInvocationsAdaptive: [
                    {
                      dimensions: { datetimeHour: nowHourIso },
                      sum: { requests: 1200, errors: 3, subrequests: 400 },
                      quantiles: { cpuTimeP50: 3800, cpuTimeP99: 12100 },
                    },
                  ],
                  d1AnalyticsAdaptiveGroups: [
                    {
                      dimensions: { datetimeHour: nowHourIso },
                      sum: { rowsRead: 50000, rowsWritten: 4200, readQueries: 900, writeQueries: 310 },
                    },
                  ],
                  queueMessageOperationsAdaptiveGroups: [
                    {
                      dimensions: { datetimeHour: nowHourIso },
                      sum: { billableOperations: 85 },
                    },
                  ],
                  queuesBacklogAdaptiveGroups: [{ avg: { messages: 4, bytes: 1024 } }],
                  r2OperationsAdaptiveGroups: [
                    {
                      dimensions: { datetimeHour: nowHourIso, actionType: "PutObject" },
                      sum: { requests: 25 },
                    },
                    {
                      dimensions: { datetimeHour: nowHourIso, actionType: "GetObject" },
                      sum: { requests: 180 },
                    },
                  ],
                },
              ],
            },
          },
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      ),
    );

    const gqlRes = await app.fetch(
      new Request("https://example.com/cloud/usage?range=24h&refresh=true", {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.207",
        },
      }),
      {
        ...env,
        ...QUEUE_ENV_OVERRIDES,
        CF_ANALYTICS_API_TOKEN: "analytics-token",
      },
    );
    expect(gqlRes.status).toBe(200);
    const gqlBody = (await gqlRes.json()) as {
      source: string;
      analytics_configured: boolean;
      series: {
        workers: { total: number; secondary_value: string };
        d1_writes: { total: number };
        d1_reads: { total: number };
        queues: { total: number; secondary_value: string };
        r2_ops: { total: number; secondary_value: string };
      };
    };
    expect(gqlBody.source).toBe("cloudflare_graphql");
    expect(gqlBody.analytics_configured).toBe(true);
    expect(gqlBody.series.workers.total).toBe(1200);
    expect(gqlBody.series.workers.secondary_value).toContain("3 errors");
    expect(gqlBody.series.d1_writes.total).toBe(4200);
    expect(gqlBody.series.d1_reads.total).toBe(50000);
    expect(gqlBody.series.queues.total).toBe(85);
    expect(gqlBody.series.r2_ops.total).toBe(205);
    expect(gqlBody.series.r2_ops.secondary_value).toContain("Class A: 25");
  });

  it("reports /cloud/storage breakdown, purges expired audio via POST /cloud/storage/purge-expired, and returns /cloud/overview", async () => {
    await seedFixture();
    const nowSec = Math.floor(Date.now() / 1000);

    await env.DB.batch([
      env.DB.prepare(
        "INSERT INTO chapter_audio (id, novel_id, chapter_number, pipeline_id, tts_stage_id, r2_key, sha256_hash, size_bytes, expires_at, created_at) VALUES ('aud-1', 'n1', 1, 'p1', 'tts-1', 'audio/n1/p1/1.opus', 'h1', 102400, ?, ?)",
      ).bind(nowSec - 60, nowSec - 1000),
      env.DB.prepare(
        "INSERT INTO chapter_audio (id, novel_id, chapter_number, pipeline_id, tts_stage_id, r2_key, sha256_hash, size_bytes, expires_at, created_at) VALUES ('aud-2', 'n1', 2, 'p1', 'tts-1', 'audio/n1/p1/2.opus', 'h2', 204800, ?, ?)",
      ).bind(nowSec + 3 * 86_400, nowSec - 500),
    ]);
    await env.BUCKET.put("audio/n1/p1/1.opus", new Uint8Array([1, 2, 3]));
    await env.BUCKET.put("audio/n1/p1/2.opus", new Uint8Array([4, 5, 6]));

    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(JSON.stringify({ success: true, result: { file_size: 4_194_304 } }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      }),
    );

    const storageRes = await app.fetch(
      new Request("https://example.com/cloud/storage", {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.208",
        },
      }),
      {
        ...env,
        CF_ACCOUNT_ID: "acct-cloud-123",
        CF_ANALYTICS_API_TOKEN: "analytics-token",
      },
    );
    expect(storageRes.status).toBe(200);
    const storageBody = (await storageRes.json()) as {
      r2: {
        total_bytes: number;
        object_count: number;
        expiring_7d_count: number;
        expired_pending_count: number;
      };
      d1: { file_size_bytes: number | null; row_counts: { novels: number; chapters: number } };
    };
    expect(storageBody.r2).toMatchObject({
      total_bytes: 307_200,
      object_count: 2,
      expiring_7d_count: 1,
      expired_pending_count: 1,
    });
    expect(storageBody.d1.file_size_bytes).toBe(4_194_304);
    expect(storageBody.d1.row_counts).toMatchObject({ novels: 1, chapters: 2 });

    // Purge expired audio
    const purgeRes = await app.fetch(
      new Request("https://example.com/cloud/storage/purge-expired", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.208",
        },
      }),
      env,
    );
    expect(purgeRes.status).toBe(200);
    expect(await purgeRes.json()).toEqual({
      expired_audio_purged: 1,
      expired_pairing_codes_purged: 0,
      ai_events_pruned: 0,
    });
    expect(await env.BUCKET.get("audio/n1/p1/1.opus")).toBeNull();
    expect(await env.BUCKET.get("audio/n1/p1/2.opus")).not.toBeNull();

    // Overview endpoint
    const overviewRes = await app.fetch(
      new Request("https://example.com/cloud/overview?range=7d", {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.208",
        },
      }),
      env,
    );
    expect(overviewRes.status).toBe(200);
    const overviewBody = (await overviewRes.json()) as {
      counts: { novels: number; chapters: number; pipelines: number; stages: number };
    };
    expect(overviewBody.counts).toMatchObject({
      novels: 1,
      chapters: 2,
      pipelines: 1,
      stages: 2,
    });
  });
});
