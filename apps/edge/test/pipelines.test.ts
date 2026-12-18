import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";
import { BOOTSTRAP_SECRET, issueToken, resetDatabase } from "./helpers";

describe("pipelines API", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await resetDatabase();

    adminToken = await issueToken("ADMIN", "pipelines-admin", BOOTSTRAP_SECRET, "198.51.100.90");
    workerToken = await issueToken("WORKER", "pipelines-worker", adminToken, "198.51.100.91");

    await env.DB.prepare(
      `INSERT INTO regex_stages (id, name, rules_json, created_at)
       VALUES (?, ?, ?, ?)`,
    )
      .bind(
        "regex-1",
        "Strip footnotes",
        JSON.stringify([{ pattern: "\\[\\d+\\]", replacement: "", flags: "m" }]),
        1000,
      )
      .run();

    await env.DB.prepare(
      `INSERT INTO ai_stages (id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
    )
      .bind("ai-1", "Polish narration", "gemini", "gemini-2.5-flash", null, "Polish:\n{{text}}", 0.2, 1001)
      .run();

    await env.DB.prepare(
      `INSERT INTO tts_engines (id, name, description, param_schema_json, created_at)
       VALUES (?, ?, NULL, '{}', ?)`,
    )
      .bind("kokoro", "Kokoro TTS", 1002)
      .run();

    await env.DB.prepare(
      `INSERT INTO tts_stages (id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
      .bind("tts-1", "Kokoro narrator", "kokoro", "kokoro-v1.0", 24000, 32, "opus", "{}", 1003)
      .run();

    await env.DB.prepare(
      `INSERT INTO tts_stages (id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
      .bind("tts-2", "Kokoro fast", "kokoro", "kokoro-v1.0", 24000, 32, "opus", "{}", 1004)
      .run();
  });

  it("creates, lists, and fetches a pipeline with ordered stages", async () => {
    const createRes = await exports.default.fetch("http://example.com/pipelines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.92",
      },
      body: JSON.stringify({
        name: "Standard Audiobook",
        description: "Clean, polish, and synthesize",
        steps: [
          { stage_type: "regex", stage_id: "regex-1" },
          { stage_type: "AI", stage_id: "ai-1" },
          { stage_type: "TTS", stage_id: "tts-1" },
        ],
      }),
    });

    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as {
      id: string;
      name: string;
      description: string | null;
      steps: Array<{ step_order: number; stage_type: string; stage_id: string }>;
      created_at: number;
    };
    expect(created.id).toBeTruthy();
    expect(created).toMatchObject({
      name: "Standard Audiobook",
      description: "Clean, polish, and synthesize",
      steps: [
        { step_order: 1, stage_type: "REGEX", stage_id: "regex-1" },
        { step_order: 2, stage_type: "AI", stage_id: "ai-1" },
        { step_order: 3, stage_type: "TTS", stage_id: "tts-1" },
      ],
    });

    const listRes = await exports.default.fetch("http://example.com/pipelines", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.92",
      },
    });
    expect(listRes.status).toBe(200);
    const listBody = (await listRes.json()) as {
      pipelines: Array<{ id: string; name: string; step_count: number }>;
      pagination: { total: number };
    };
    expect(listBody.pagination.total).toBe(1);
    expect(listBody.pipelines[0]).toMatchObject({
      id: created.id,
      name: "Standard Audiobook",
      step_count: 3,
    });

    const detailRes = await exports.default.fetch(`http://example.com/pipelines/${created.id}`, {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.92",
      },
    });
    expect(detailRes.status).toBe(200);
    expect(await detailRes.json()).toMatchObject({
      id: created.id,
      name: "Standard Audiobook",
      description: "Clean, polish, and synthesize",
      steps: [
        {
          step_order: 1,
          stage_type: "REGEX",
          stage_id: "regex-1",
          stage_name: "Strip footnotes",
          config: {
            rules: [{ pattern: "\\[\\d+\\]", replacement: "", flags: "m" }],
          },
        },
        {
          step_order: 2,
          stage_type: "AI",
          stage_id: "ai-1",
          stage_name: "Polish narration",
          config: {
            provider: "gemini",
            model_name: "gemini-2.5-flash",
            system_prompt: null,
            user_prompt_template: "Polish:\n{{text}}",
            temperature: 0.2,
          },
        },
        {
          step_order: 3,
          stage_type: "TTS",
          stage_id: "tts-1",
          stage_name: "Kokoro narrator",
          config: {
            engine_id: "kokoro",
            model_name: "kokoro-v1.0",
            sample_rate_hz: 24000,
            bitrate_kbps: 32,
            audio_format: "opus",
            config: {},
          },
        },
      ],
    });

    const missingRes = await exports.default.fetch("http://example.com/pipelines/does-not-exist", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.92",
      },
    });
    expect(missingRes.status).toBe(404);
  });

  it("supports text-only pipelines and repeated non-TTS stages", async () => {
    const res = await exports.default.fetch("http://example.com/pipelines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.93",
      },
      body: JSON.stringify({
        name: "Double cleanup",
        steps: [
          { stage_type: "REGEX", stage_id: "regex-1" },
          { stage_type: "REGEX", stage_id: "regex-1" },
        ],
      }),
    });
    expect(res.status).toBe(201);
    const created = (await res.json()) as {
      description: string | null;
      steps: Array<{ step_order: number; stage_type: string; stage_id: string }>;
    };
    expect(created.description).toBeNull();
    expect(created.steps).toEqual([
      { step_order: 1, stage_type: "REGEX", stage_id: "regex-1" },
      { step_order: 2, stage_type: "REGEX", stage_id: "regex-1" },
    ]);
  });

  it("blocks WORKER tokens and validates steps, references, and TTS placement", async () => {
    const forbiddenRes = await exports.default.fetch("http://example.com/pipelines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.94",
      },
      body: JSON.stringify({
        name: "Blocked",
        steps: [{ stage_type: "REGEX", stage_id: "regex-1" }],
      }),
    });
    expect(forbiddenRes.status).toBe(403);

    const post = (payload: unknown) =>
      exports.default.fetch("http://example.com/pipelines", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.94",
        },
        body: JSON.stringify(payload),
      });

    expect((await post({ name: "", steps: [{ stage_type: "REGEX", stage_id: "regex-1" }] })).status).toBe(400);
    expect((await post({ name: "Empty steps", steps: [] })).status).toBe(400);
    expect((await post({ name: "Bad type", steps: [{ stage_type: "OTHER", stage_id: "regex-1" }] })).status).toBe(400);
    expect((await post({ name: "Empty stage ID", steps: [{ stage_type: "REGEX", stage_id: "  " }] })).status).toBe(400);
    expect((await post({ name: "Missing stage", steps: [{ stage_type: "AI", stage_id: "missing-ai" }] })).status).toBe(400);
    expect(
      (
        await post({
          name: "TTS not last",
          steps: [
            { stage_type: "TTS", stage_id: "tts-1" },
            { stage_type: "REGEX", stage_id: "regex-1" },
          ],
        })
      ).status,
    ).toBe(400);
    expect(
      (
        await post({
          name: "Two TTS stages",
          steps: [
            { stage_type: "TTS", stage_id: "tts-1" },
            { stage_type: "TTS", stage_id: "tts-2" },
          ],
        })
      ).status,
    ).toBe(400);
  });

  it("patches pipeline metadata (preserving omitted description) and deletes pipelines with R2 cleanup", async () => {
    await env.DB.batch([
      env.DB.prepare(
        "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('n-pipe', 'Novel', NULL, NULL, 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('ch-pipe-1', 'n-pipe', 1, 'One', 'Body', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO tts_engines (id, name, description, param_schema_json, created_at) VALUES ('eng-pipe', 'Eng', NULL, '{}', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO tts_stages (id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at) VALUES ('tts-pipe', 'TTS', 'eng-pipe', 'm', 24000, 32, 'opus', '{}', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO pipelines (id, name, description, created_at) VALUES ('pipe-del', 'Original', 'Keep me', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO pipeline_steps (pipeline_id, step_order, stage_type, ai_stage_id, regex_stage_id, tts_stage_id) VALUES ('pipe-del', 1, 'TTS', NULL, NULL, 'tts-pipe')",
      ),
      env.DB.prepare(
        "INSERT INTO chapter_audio (id, novel_id, chapter_number, pipeline_id, tts_stage_id, r2_key, sha256_hash, size_bytes, expires_at, created_at) VALUES ('aud-pipe', 'n-pipe', 1, 'pipe-del', 'tts-pipe', 'audio/n-pipe/pipe-del/1.opus', 'h', 4, 9999999999, 1000)",
      ),
    ]);
    await env.BUCKET.put("audio/n-pipe/pipe-del/1.opus", new Uint8Array([1, 2, 3, 4]));

    // WORKER blocked
    expect(
      (
        await exports.default.fetch("http://example.com/pipelines/pipe-del", {
          method: "PATCH",
          headers: {
            Authorization: `Bearer ${workerToken}`,
            "Content-Type": "application/json",
            "CF-Connecting-IP": "198.51.100.89",
          },
          body: JSON.stringify({ name: "Nope" }),
        })
      ).status,
    ).toBe(403);

    // Empty PATCH -> 400
    expect(
      (
        await exports.default.fetch("http://example.com/pipelines/pipe-del", {
          method: "PATCH",
          headers: {
            Authorization: `Bearer ${adminToken}`,
            "Content-Type": "application/json",
            "CF-Connecting-IP": "198.51.100.89",
          },
          body: JSON.stringify({}),
        })
      ).status,
    ).toBe(400);

    // PATCH name preserves description
    const patchRes = await exports.default.fetch("http://example.com/pipelines/pipe-del", {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.89",
      },
      body: JSON.stringify({ name: "Renamed" }),
    });
    expect(patchRes.status).toBe(200);
    expect(await patchRes.json()).toEqual({
      id: "pipe-del",
      name: "Renamed",
      description: "Keep me",
      step_count: 1,
      created_at: 1000,
    });

    // Missing DELETE -> 404
    expect(
      (
        await exports.default.fetch("http://example.com/pipelines/missing", {
          method: "DELETE",
          headers: {
            Authorization: `Bearer ${adminToken}`,
            "CF-Connecting-IP": "198.51.100.89",
          },
        })
      ).status,
    ).toBe(404);

    // WORKER blocked on DELETE
    expect(
      (
        await exports.default.fetch("http://example.com/pipelines/pipe-del", {
          method: "DELETE",
          headers: {
            Authorization: `Bearer ${workerToken}`,
            "CF-Connecting-IP": "198.51.100.89",
          },
        })
      ).status,
    ).toBe(403);

    // DELETE cleans up R2 object and cascades D1 rows
    const delRes = await exports.default.fetch("http://example.com/pipelines/pipe-del", {
      method: "DELETE",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "CF-Connecting-IP": "198.51.100.89",
      },
    });
    expect(delRes.status).toBe(200);
    expect(await delRes.json()).toEqual({
      deleted: true,
      id: "pipe-del",
      deleted_audio_objects: 1,
    });
    expect(await env.BUCKET.get("audio/n-pipe/pipe-del/1.opus")).toBeNull();

    const [pipeLeft, stepsLeft, audioLeft] = await env.DB.batch([
      env.DB.prepare("SELECT id FROM pipelines WHERE id = 'pipe-del'"),
      env.DB.prepare("SELECT pipeline_id FROM pipeline_steps WHERE pipeline_id = 'pipe-del'"),
      env.DB.prepare("SELECT id FROM chapter_audio WHERE pipeline_id = 'pipe-del'"),
    ]);
    expect(pipeLeft.results).toHaveLength(0);
    expect(stepsLeft.results).toHaveLength(0);
    expect(audioLeft.results).toHaveLength(0);
  });
});
