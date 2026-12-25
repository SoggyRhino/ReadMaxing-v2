import { env } from "cloudflare:workers";
import { beforeEach, describe, expect, it, vi } from "vitest";
import cronFeeder from "../workers/cron-feeder";

describe("cron-feeder scheduled worker", () => {
  beforeEach(async () => {
    await env.DB.batch([
      env.DB.prepare("DELETE FROM ai_usage_events"),
      env.DB.prepare("DELETE FROM system_status"),
      env.DB.prepare("DELETE FROM chapter_dispatches"),
      env.DB.prepare("DELETE FROM chapter_receipts"),
      env.DB.prepare("DELETE FROM chapter_failures"),
      env.DB.prepare("DELETE FROM chapter_audio"),
      env.DB.prepare("DELETE FROM novel_cursors"),
      env.DB.prepare("DELETE FROM pipeline_steps"),
      env.DB.prepare("DELETE FROM pipelines"),
      env.DB.prepare("DELETE FROM tts_stages"),
      env.DB.prepare("DELETE FROM tts_engines"),
      env.DB.prepare("DELETE FROM chapters"),
      env.DB.prepare("DELETE FROM novels"),
      env.DB.prepare("DELETE FROM pairing_codes"),
    ]);
  });

  it("runs the window feeder on scheduled tick and dispatches chapters for the active cursor", async () => {
    await env.DB.batch([
      env.DB.prepare(
        "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('n1', 'Cron Book', 'Author', NULL, 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('c1', 'n1', 1, 'Ch 1', 'Body 1', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('c2', 'n1', 2, 'Ch 2', 'Body 2', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO pipelines (id, name, description, created_at) VALUES ('p1', 'Cron Pipe', NULL, 1000)",
      ),
      env.DB.prepare(
        `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
         VALUES ('cur-1', 'n1', 'p1', 'ACTIVE', 0, 1, 0, 1, 5, 1000, 1000)`,
      ),
    ]);

    const sentBatches: unknown[] = [];
    const mockQueue = {
      sendBatch: vi.fn(async (messages: Iterable<unknown>) => {
        sentBatches.push(...messages);
      }),
    } as unknown as Queue;

    const logSpy = vi.spyOn(console, "log").mockImplementation(() => {});

    await cronFeeder.scheduled(
      { cron: "*/5 * * * *", scheduledTime: Date.now(), noRetry() {} } as ScheduledController,
      {
        ...env,
        WORK_QUEUE: mockQueue,
        MAX_IN_FLIGHT: "25",
        DISPATCH_BATCH_SIZE: "10",
      } as CronFeederEnv,
      {} as ExecutionContext,
    );

    expect(sentBatches).toHaveLength(2);
    expect(logSpy).toHaveBeenCalledTimes(1);
    const logged = JSON.parse(String(logSpy.mock.calls[0][0])) as Record<string, unknown>;
    expect(logged).toMatchObject({
      worker: "readmaxing-cron-feeder",
      event: "window_feeder_tick",
      cron: "*/5 * * * *",
      activeCursorId: "cur-1",
      activeCursorStatus: "ACTIVE",
      dispatchedCount: 2,
      inFlight: 2,
      windowSize: 5,
      expiredAudioPurged: 0,
      expiredPairingCodesPurged: 0,
      aiEventsPruned: 0,
    });

    const statusRow = await env.DB.prepare(
      "SELECT value_json, updated_at FROM system_status WHERE key = 'cron_feeder_last_run'",
    ).first<{ value_json: string; updated_at: number }>();
    expect(statusRow).not.toBeNull();
    const statusJson = JSON.parse(statusRow!.value_json) as Record<string, unknown>;
    expect(statusJson).toMatchObject({
      cron: "*/5 * * * *",
      active_cursor_id: "cur-1",
      active_cursor_status: "ACTIVE",
      dispatched_count: 2,
      in_flight: 2,
      window_size: 5,
    });

    logSpy.mockRestore();
  });

  it("purges expired chapter_audio, deletes expired pairing_codes, and prunes old ai_usage_events", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const expiredKey = "audio/n1/p1/1.opus";
    const activeKey = "audio/n1/p1/2.opus";

    await env.DB.batch([
      env.DB.prepare(
        "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('n1', 'Cleanup Book', 'Author', NULL, 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('c1', 'n1', 1, 'Ch 1', 'Body 1', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('c2', 'n1', 2, 'Ch 2', 'Body 2', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO tts_engines (id, name, description, param_schema_json, created_at) VALUES ('eng-1', 'Eng', NULL, '{}', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO tts_stages (id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at) VALUES ('tts-1', 'TTS', 'eng-1', 'm', 24000, 32, 'opus', '{}', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO pipelines (id, name, description, created_at) VALUES ('p1', 'Cleanup Pipe', NULL, 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO chapter_audio (id, novel_id, chapter_number, pipeline_id, tts_stage_id, r2_key, sha256_hash, size_bytes, expires_at, created_at) VALUES ('aud-exp', 'n1', 1, 'p1', 'tts-1', ?, 'h1', 4, ?, 1000)",
      ).bind(expiredKey, nowSec - 60),
      env.DB.prepare(
        "INSERT INTO chapter_audio (id, novel_id, chapter_number, pipeline_id, tts_stage_id, r2_key, sha256_hash, size_bytes, expires_at, created_at) VALUES ('aud-act', 'n1', 2, 'p1', 'tts-1', ?, 'h2', 4, ?, 1000)",
      ).bind(activeKey, nowSec + 3600),
      env.DB.prepare(
        "INSERT INTO pairing_codes (code, role, label, expires_at, used_at, created_at) VALUES ('EXP12345', 'WORKER', 'old', ?, NULL, 1000)",
      ).bind(nowSec - 60),
      env.DB.prepare(
        "INSERT INTO pairing_codes (code, role, label, expires_at, used_at, created_at) VALUES ('ACT12345', 'WORKER', 'fresh', ?, NULL, 1000)",
      ).bind(nowSec + 3600),
      env.DB.prepare(
        "INSERT INTO ai_usage_events (id, endpoint, provider, model, cached, status, created_at) VALUES ('ai-old', 'generate', 'gemini', 'gemini-2.5-flash', 0, 'ok', ?)",
      ).bind(nowSec - 91 * 86_400),
      env.DB.prepare(
        "INSERT INTO ai_usage_events (id, endpoint, provider, model, cached, status, created_at) VALUES ('ai-fresh', 'generate', 'gemini', 'gemini-2.5-flash', 0, 'ok', ?)",
      ).bind(nowSec - 3600),
    ]);

    await env.BUCKET.put(expiredKey, new Uint8Array([1, 2, 3, 4]));
    await env.BUCKET.put(activeKey, new Uint8Array([5, 6, 7, 8]));

    const mockQueue = { sendBatch: vi.fn(async () => {}) } as unknown as Queue;
    const logSpy = vi.spyOn(console, "log").mockImplementation(() => {});

    await cronFeeder.scheduled(
      { cron: "*/5 * * * *", scheduledTime: Date.now(), noRetry() {} } as ScheduledController,
      {
        ...env,
        WORK_QUEUE: mockQueue,
        MAX_IN_FLIGHT: "25",
        DISPATCH_BATCH_SIZE: "10",
      } as CronFeederEnv,
      {} as ExecutionContext,
    );

    const logged = JSON.parse(String(logSpy.mock.calls[0][0])) as Record<string, unknown>;
    expect(logged).toMatchObject({
      expiredAudioPurged: 1,
      expiredPairingCodesPurged: 1,
      aiEventsPruned: 1,
    });
    logSpy.mockRestore();

    // R2: expired removed, active preserved
    expect(await env.BUCKET.get(expiredKey)).toBeNull();
    expect(await env.BUCKET.get(activeKey)).not.toBeNull();

    // D1: expired removed, active preserved
    const audioLeft = await env.DB.prepare("SELECT id FROM chapter_audio").all<{ id: string }>();
    expect(audioLeft.results.map((r) => r.id)).toEqual(["aud-act"]);

    const codesLeft = await env.DB.prepare("SELECT code FROM pairing_codes").all<{ code: string }>();
    expect(codesLeft.results.map((r) => r.code)).toEqual(["ACT12345"]);

    const aiLeft = await env.DB.prepare("SELECT id FROM ai_usage_events").all<{ id: string }>();
    expect(aiLeft.results.map((r) => r.id)).toEqual(["ai-fresh"]);
  });
});
