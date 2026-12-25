import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";
import { BOOTSTRAP_SECRET, issueToken, resetDatabase } from "./helpers";

describe("pipeline stages API", () => {
  let adminToken: string;
  let workerToken: string;
  let testIpSeq = 1;

  beforeEach(async () => {
    await resetDatabase();

    const ipOffset = testIpSeq++;
    adminToken = await issueToken(
      "ADMIN",
      "stages-admin",
      BOOTSTRAP_SECRET,
      `198.51.101.${ipOffset}`,
    );
    workerToken = await issueToken(
      "WORKER",
      "stages-worker",
      adminToken,
      `198.51.102.${ipOffset}`,
    );
  });

  it("creates and lists regex stages with multiple pattern/replacement rules", async () => {
    const createRes = await exports.default.fetch("http://example.com/stages/regex", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.72",
      },
      body: JSON.stringify({
        name: "Clean webnovel formatting",
        rules: [
          { pattern: "\\[TL:.*?\\]", replacement: "" },
          { pattern: "Chapter (\\d+):\\s*(.+)", replacement: "Chapter $1 - $2", flags: "mi" },
        ],
      }),
    });

    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as {
      id: string;
      name: string;
      rules: Array<{ pattern: string; replacement: string; flags: string }>;
      created_at: number;
    };
    expect(created.id).toBeTruthy();
    expect(created.name).toBe("Clean webnovel formatting");
    expect(created.rules).toEqual([
      { pattern: "\\[TL:.*?\\]", replacement: "", flags: "m" },
      { pattern: "Chapter (\\d+):\\s*(.+)", replacement: "Chapter $1 - $2", flags: "mi" },
    ]);

    const listRes = await exports.default.fetch("http://example.com/stages/regex", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.72",
      },
    });
    expect(listRes.status).toBe(200);
    const listBody = (await listRes.json()) as {
      stages: Array<{ id: string; name: string; rules: unknown[] }>;
      pagination: { total: number };
    };
    expect(listBody.stages).toHaveLength(1);
    expect(listBody.stages[0].id).toBe(created.id);
    expect(listBody.stages[0].rules).toHaveLength(2);
    expect(listBody.pagination.total).toBe(1);
  });

  it("blocks WORKER tokens from creating regex stages and validates rules", async () => {
    const forbiddenRes = await exports.default.fetch("http://example.com/stages/regex", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.73",
      },
      body: JSON.stringify({
        name: "Blocked",
        rules: [{ pattern: "foo", replacement: "bar" }],
      }),
    });
    expect(forbiddenRes.status).toBe(403);

    const post = (payload: unknown) =>
      exports.default.fetch("http://example.com/stages/regex", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.73",
        },
        body: JSON.stringify(payload),
      });

    expect((await post({ name: "", rules: [{ pattern: "a", replacement: "b" }] })).status).toBe(400);
    expect((await post({ name: "Empty rules", rules: [] })).status).toBe(400);
    expect((await post({ name: "Empty pattern", rules: [{ pattern: "", replacement: "" }] })).status).toBe(400);
    expect((await post({ name: "Missing replacement", rules: [{ pattern: "a" }] })).status).toBe(400);
  });

  it("creates and lists AI stages with defaults and custom parameters", async () => {
    const customRes = await exports.default.fetch("http://example.com/stages/ai", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.75",
      },
      body: JSON.stringify({
        name: "Proofread chapter",
        provider: "gemini",
        model_name: "gemini-2.5-pro",
        system_prompt: "Fix typos while preserving tone.",
        user_prompt_template: "Proofread the following chapter:\n\n{{text}}",
        temperature: 0,
      }),
    });

    expect(customRes.status).toBe(201);
    const customCreated = (await customRes.json()) as {
      id: string;
      name: string;
      provider: string;
      model_name: string;
      system_prompt: string | null;
      user_prompt_template: string;
      temperature: number;
      created_at: number;
    };
    expect(customCreated.id).toBeTruthy();
    expect(customCreated).toMatchObject({
      name: "Proofread chapter",
      provider: "gemini",
      model_name: "gemini-2.5-pro",
      system_prompt: "Fix typos while preserving tone.",
      user_prompt_template: "Proofread the following chapter:\n\n{{text}}",
      temperature: 0,
    });

    const defaultsRes = await exports.default.fetch("http://example.com/stages/ai", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.75",
      },
      body: JSON.stringify({
        name: "Fast rewrite",
        provider: " Cloudflare ",
        model_name: "@cf/meta/llama-3.1-8b-instruct-fast",
        user_prompt_template: "Rewrite for audio:\n{{text}}",
      }),
    });

    expect(defaultsRes.status).toBe(201);
    const defaultsCreated = (await defaultsRes.json()) as {
      id: string;
      provider: string;
      model_name: string;
      system_prompt: string | null;
      temperature: number;
    };
    expect(defaultsCreated).toMatchObject({
      provider: "cloudflare",
      model_name: "@cf/meta/llama-3.1-8b-instruct-fast",
      system_prompt: null,
      temperature: 0.2,
    });

    const listRes = await exports.default.fetch("http://example.com/stages/ai", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.75",
      },
    });
    expect(listRes.status).toBe(200);
    const listBody = (await listRes.json()) as {
      stages: Array<{ id: string; provider: string; model_name: string }>;
      pagination: { total: number };
    };
    expect(listBody.stages).toHaveLength(2);
    expect(listBody.pagination.total).toBe(2);
    expect(listBody.stages.map((s) => s.id).sort()).toEqual(
      [customCreated.id, defaultsCreated.id].sort(),
    );
  });

  it("blocks WORKER tokens from creating AI stages and validates fields", async () => {
    const forbiddenRes = await exports.default.fetch("http://example.com/stages/ai", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.76",
      },
      body: JSON.stringify({
        name: "Blocked",
        provider: "gemini",
        model_name: "gemini-2.5-flash",
        user_prompt_template: "{{text}}",
      }),
    });
    expect(forbiddenRes.status).toBe(403);

    const post = (payload: unknown) =>
      exports.default.fetch("http://example.com/stages/ai", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.76",
        },
        body: JSON.stringify(payload),
      });

    expect((await post({ name: "", provider: "gemini", model_name: "gemini-2.5-flash", user_prompt_template: "{{text}}" })).status).toBe(400);
    expect((await post({ name: "Bad provider", provider: "openai", model_name: "gpt-4o", user_prompt_template: "{{text}}" })).status).toBe(400);
    expect((await post({ name: "Missing model", provider: "gemini", user_prompt_template: "{{text}}" })).status).toBe(400);
    expect((await post({ name: "Null model", provider: "gemini", model_name: null, user_prompt_template: "{{text}}" })).status).toBe(400);
    expect((await post({ name: "Empty model", provider: "gemini", model_name: "   ", user_prompt_template: "{{text}}" })).status).toBe(400);
    expect((await post({ name: "Bad system", provider: "gemini", model_name: "gemini-2.5-flash", system_prompt: 123, user_prompt_template: "{{text}}" })).status).toBe(400);
    expect((await post({ name: "Empty prompt", provider: "gemini", model_name: "gemini-2.5-flash", user_prompt_template: "   " })).status).toBe(400);
    expect((await post({ name: "Low temp", provider: "gemini", model_name: "gemini-2.5-flash", user_prompt_template: "{{text}}", temperature: -0.1 })).status).toBe(400);
    expect((await post({ name: "High temp", provider: "gemini", model_name: "gemini-2.5-flash", user_prompt_template: "{{text}}", temperature: 2.1 })).status).toBe(400);
    expect((await post({ name: "String temp", provider: "gemini", model_name: "gemini-2.5-flash", user_prompt_template: "{{text}}", temperature: "0.2" })).status).toBe(400);
  });

  it("creates and lists TTS engines and enforces unique engine IDs", async () => {
    const createKokoroRes = await exports.default.fetch("http://example.com/stages/tts/engines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.77",
      },
      body: JSON.stringify({
        id: "Kokoro",
        name: "Kokoro TTS",
        description: "Fast lightweight neural TTS",
        param_schema: {
          voice_id: { type: "string", required: true },
          speed: { type: "number", min: 0.5, max: 2.0, default: 1.0 },
        },
      }),
    });
    expect(createKokoroRes.status).toBe(201);
    expect(await createKokoroRes.json()).toMatchObject({
      id: "kokoro",
      name: "Kokoro TTS",
      description: "Fast lightweight neural TTS",
      param_schema: {
        voice_id: { type: "string", required: true },
        speed: { type: "number", min: 0.5, max: 2.0, default: 1.0 },
      },
    });

    const dupRes = await exports.default.fetch("http://example.com/stages/tts/engines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.77",
      },
      body: JSON.stringify({ id: "KOKORO", name: "Duplicate" }),
    });
    expect(dupRes.status).toBe(409);

    const createPiperRes = await exports.default.fetch("http://example.com/stages/tts/engines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.77",
      },
      body: JSON.stringify({ id: "piper", name: "Piper" }),
    });
    expect(createPiperRes.status).toBe(201);
    expect(await createPiperRes.json()).toMatchObject({
      id: "piper",
      name: "Piper",
      description: null,
      param_schema: {},
    });

    const forbiddenRes = await exports.default.fetch("http://example.com/stages/tts/engines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.77",
      },
      body: JSON.stringify({ id: "blocked", name: "Blocked" }),
    });
    expect(forbiddenRes.status).toBe(403);

    const postEngine = (payload: unknown) =>
      exports.default.fetch("http://example.com/stages/tts/engines", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.77",
        },
        body: JSON.stringify(payload),
      });
    expect((await postEngine({ id: "bad slug!", name: "Bad" })).status).toBe(400);
    expect((await postEngine({ id: "valid", name: "   " })).status).toBe(400);
    expect((await postEngine({ id: "valid", name: "Valid", param_schema: ["bad"] })).status).toBe(400);

    const listRes = await exports.default.fetch("http://example.com/stages/tts/engines", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.77",
      },
    });
    expect(listRes.status).toBe(200);
    const listBody = (await listRes.json()) as {
      engines: Array<{ id: string }>;
      pagination: { total: number };
    };
    expect(listBody.pagination.total).toBe(2);
    expect(listBody.engines.map((e) => e.id).sort()).toEqual(["kokoro", "piper"]);
  });

  it("creates and lists TTS stages with defaults and custom parameters", async () => {
    const engineRes = await exports.default.fetch("http://example.com/stages/tts/engines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.78",
      },
      body: JSON.stringify({ id: "kokoro", name: "Kokoro TTS" }),
    });
    expect(engineRes.status).toBe(201);

    const customRes = await exports.default.fetch("http://example.com/stages/tts", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.78",
      },
      body: JSON.stringify({
        name: "Kokoro warm narrator",
        engine_id: "Kokoro",
        model_name: "kokoro-v1.0",
        sample_rate_hz: 48000,
        bitrate_kbps: 64,
        audio_format: "MP3",
        config: { voice_id: "af_heart", speed: 1.05 },
      }),
    });
    expect(customRes.status).toBe(201);
    const customCreated = (await customRes.json()) as { id: string };
    expect(customCreated).toMatchObject({
      name: "Kokoro warm narrator",
      engine_id: "kokoro",
      model_name: "kokoro-v1.0",
      sample_rate_hz: 48000,
      bitrate_kbps: 64,
      audio_format: "mp3",
      config: { voice_id: "af_heart", speed: 1.05 },
    });

    const defaultsRes = await exports.default.fetch("http://example.com/stages/tts", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.78",
      },
      body: JSON.stringify({
        name: "Kokoro default audio",
        engine_id: "kokoro",
        model_name: "kokoro-v1.0",
      }),
    });
    expect(defaultsRes.status).toBe(201);
    const defaultsCreated = (await defaultsRes.json()) as { id: string };
    expect(defaultsCreated).toMatchObject({
      engine_id: "kokoro",
      model_name: "kokoro-v1.0",
      sample_rate_hz: 24000,
      bitrate_kbps: 32,
      audio_format: "opus",
      config: {},
    });

    const listRes = await exports.default.fetch("http://example.com/stages/tts", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.78",
      },
    });
    expect(listRes.status).toBe(200);
    const listBody = (await listRes.json()) as {
      stages: Array<{ id: string }>;
      pagination: { total: number };
    };
    expect(listBody.pagination.total).toBe(2);
    expect(listBody.stages.map((s) => s.id).sort()).toEqual(
      [customCreated.id, defaultsCreated.id].sort(),
    );
  });

  it("blocks WORKER tokens from creating TTS stages and validates fields", async () => {
    await env.DB.prepare(
      "INSERT INTO tts_engines (id, name, description, param_schema_json, created_at) VALUES (?, ?, NULL, '{}', ?)",
    )
      .bind("kokoro", "Kokoro TTS", 1000)
      .run();

    const forbiddenRes = await exports.default.fetch("http://example.com/stages/tts", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.79",
      },
      body: JSON.stringify({
        name: "Blocked",
        engine_id: "kokoro",
        model_name: "kokoro-v1.0",
      }),
    });
    expect(forbiddenRes.status).toBe(403);

    const post = (payload: unknown) =>
      exports.default.fetch("http://example.com/stages/tts", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.79",
        },
        body: JSON.stringify(payload),
      });

    expect((await post({ name: "", engine_id: "kokoro", model_name: "kokoro-v1.0" })).status).toBe(400);
    expect((await post({ name: "Unknown engine", engine_id: "missing", model_name: "v1" })).status).toBe(400);
    expect((await post({ name: "Missing model", engine_id: "kokoro" })).status).toBe(400);
    expect((await post({ name: "Null model", engine_id: "kokoro", model_name: null })).status).toBe(400);
    expect((await post({ name: "Empty model", engine_id: "kokoro", model_name: "   " })).status).toBe(400);
    expect((await post({ name: "Low rate", engine_id: "kokoro", model_name: "v1", sample_rate_hz: 4000 })).status).toBe(400);
    expect((await post({ name: "Float rate", engine_id: "kokoro", model_name: "v1", sample_rate_hz: 24000.5 })).status).toBe(400);
    expect((await post({ name: "Low bitrate", engine_id: "kokoro", model_name: "v1", bitrate_kbps: 4 })).status).toBe(400);
    expect((await post({ name: "Empty format", engine_id: "kokoro", model_name: "v1", audio_format: "  " })).status).toBe(400);
    expect((await post({ name: "Array config", engine_id: "kokoro", model_name: "v1", config: [] })).status).toBe(400);
  });

  it("lists regex, AI, and TTS stages via GET /stages with type metadata and pagination", async () => {
    await env.DB.prepare(
      `INSERT INTO regex_stages (id, name, rules_json, created_at)
       VALUES (?, ?, ?, ?)`,
    )
      .bind(
        "stage-regex-1",
        "Strip footnotes",
        JSON.stringify([{ pattern: "\\[\\d+\\]", replacement: "", flags: "gm" }]),
        1000,
      )
      .run();

    await env.DB.prepare(
      `INSERT INTO ai_stages (id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
    )
      .bind(
        "stage-ai-1",
        "TTS narration polish",
        "gemini",
        "gemini-2.5-flash",
        "Keep dialogue natural.",
        "Polish for speech:\n{{text}}",
        0.3,
        2000,
      )
      .run();

    await env.DB.prepare(
      `INSERT INTO tts_engines (id, name, description, param_schema_json, created_at)
       VALUES (?, ?, NULL, '{}', ?)`,
    )
      .bind("kokoro", "Kokoro TTS", 2500)
      .run();

    await env.DB.prepare(
      `INSERT INTO tts_stages (id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
      .bind(
        "stage-tts-1",
        "Kokoro narrator",
        "kokoro",
        "kokoro-v1.0",
        24000,
        32,
        "opus",
        JSON.stringify({ voice_id: "af_heart", speed: 1.0 }),
        3000,
      )
      .run();

    const page1Res = await exports.default.fetch("http://example.com/stages?page=1&limit=2", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.74",
      },
    });
    expect(page1Res.status).toBe(200);
    const page1 = (await page1Res.json()) as {
      stages: Array<Record<string, unknown>>;
      pagination: { total: number; total_pages: number; has_next: boolean; has_prev: boolean };
    };
    expect(page1.pagination).toMatchObject({
      total: 3,
      total_pages: 2,
      has_next: true,
      has_prev: false,
    });
    expect(page1.stages).toHaveLength(2);
    expect(page1.stages[0]).toMatchObject({
      id: "stage-tts-1",
      type: "TTS",
      name: "Kokoro narrator",
      engine_id: "kokoro",
      model_name: "kokoro-v1.0",
      sample_rate_hz: 24000,
      bitrate_kbps: 32,
      audio_format: "opus",
      config: { voice_id: "af_heart", speed: 1.0 },
    });
    expect(page1.stages[1]).toMatchObject({
      id: "stage-ai-1",
      type: "AI",
      name: "TTS narration polish",
      provider: "gemini",
      model_name: "gemini-2.5-flash",
      system_prompt: "Keep dialogue natural.",
      user_prompt_template: "Polish for speech:\n{{text}}",
      temperature: 0.3,
    });

    const page2Res = await exports.default.fetch("http://example.com/stages?page=2&limit=2", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.74",
      },
    });
    expect(page2Res.status).toBe(200);
    const page2 = (await page2Res.json()) as {
      stages: Array<Record<string, unknown>>;
      pagination: { total: number; has_next: boolean; has_prev: boolean };
    };
    expect(page2.pagination).toMatchObject({
      total: 3,
      has_next: false,
      has_prev: true,
    });
    expect(page2.stages).toHaveLength(1);
    expect(page2.stages[0]).toMatchObject({
      id: "stage-regex-1",
      type: "REGEX",
      name: "Strip footnotes",
      rules: [{ pattern: "\\[\\d+\\]", replacement: "", flags: "gm" }],
    });
  });

  it("rejects invalid regex patterns and unsupported flags on POST /stages/regex", async () => {
    const badPatternRes = await exports.default.fetch("http://example.com/stages/regex", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.75",
      },
      body: JSON.stringify({
        name: "Broken pattern",
        rules: [{ pattern: "[unclosed", replacement: "", flags: "m" }],
      }),
    });
    expect(badPatternRes.status).toBe(400);

    const badFlagRes = await exports.default.fetch("http://example.com/stages/regex", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.75",
      },
      body: JSON.stringify({
        name: "Unsupported flag",
        rules: [{ pattern: "foo", replacement: "bar", flags: "g" }],
      }),
    });
    expect(badFlagRes.status).toBe(400);
  });

  it("rejects disallowed audio_format values on POST /stages/tts", async () => {
    const engineRes = await exports.default.fetch("http://example.com/stages/tts/engines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.76",
      },
      body: JSON.stringify({
        id: "kokoro-fmt-test",
        name: "Kokoro",
      }),
    });
    expect(engineRes.status).toBe(201);

    const badFmtRes = await exports.default.fetch("http://example.com/stages/tts", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.76",
      },
      body: JSON.stringify({
        name: "Bad format stage",
        engine_id: "kokoro-fmt-test",
        model_name: "kokoro-v1.0",
        audio_format: "../exe",
      }),
    });
    expect(badFmtRes.status).toBe(400);
  });

  it("supports PATCH and DELETE with 409 reference protection for regex, AI, TTS stages, and TTS engines", async () => {
    await env.DB.batch([
      env.DB.prepare(
        "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('n-st', 'Novel', NULL, NULL, 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('ch-st-1', 'n-st', 1, 'One', 'Body', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO regex_stages (id, name, rules_json, created_at) VALUES ('rx-1', 'Rx', '[{\"pattern\":\"a\",\"replacement\":\"b\",\"flags\":\"m\"}]', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO ai_stages (id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at) VALUES ('ai-1', 'Ai', 'gemini', 'g', 'Keep sys', '{{text}}', 0.2, 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO tts_engines (id, name, description, param_schema_json, created_at) VALUES ('eng-1', 'Eng', 'Keep desc', '{}', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO tts_stages (id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at) VALUES ('tts-1', 'Tts', 'eng-1', 'm', 24000, 32, 'opus', '{}', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO pipelines (id, name, description, created_at) VALUES ('p-ref', 'Ref Pipe', NULL, 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO pipeline_steps (pipeline_id, step_order, stage_type, ai_stage_id, regex_stage_id, tts_stage_id) VALUES ('p-ref', 1, 'REGEX', NULL, 'rx-1', NULL)",
      ),
      env.DB.prepare(
        "INSERT INTO pipeline_steps (pipeline_id, step_order, stage_type, ai_stage_id, regex_stage_id, tts_stage_id) VALUES ('p-ref', 2, 'AI', 'ai-1', NULL, NULL)",
      ),
      env.DB.prepare(
        "INSERT INTO pipeline_steps (pipeline_id, step_order, stage_type, ai_stage_id, regex_stage_id, tts_stage_id) VALUES ('p-ref', 3, 'TTS', NULL, NULL, 'tts-1')",
      ),
      env.DB.prepare(
        "INSERT INTO chapter_audio (id, novel_id, chapter_number, pipeline_id, tts_stage_id, r2_key, sha256_hash, size_bytes, expires_at, created_at) VALUES ('aud-ref', 'n-st', 1, 'p-ref', 'tts-1', 'audio/ref.opus', 'h', 1, 9999999999, 1000)",
      ),
    ]);

    const req = (path: string, method: "PATCH" | "DELETE", body?: unknown, token = adminToken) =>
      exports.default.fetch(`http://example.com${path}`, {
        method,
        headers: {
          Authorization: `Bearer ${token}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.77",
        },
        ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
      });

    // WORKER blocked
    expect((await req("/stages/regex/rx-1", "PATCH", { name: "x" }, workerToken)).status).toBe(403);
    expect((await req("/stages/ai/ai-1", "DELETE", undefined, workerToken)).status).toBe(403);
    expect((await req("/stages/tts/engines/eng-1", "DELETE", undefined, workerToken)).status).toBe(403);

    // PATCH preserves omitted nullable fields
    const patchAi = await req("/stages/ai/ai-1", "PATCH", { name: "Ai Renamed" });
    expect(patchAi.status).toBe(200);
    expect(await patchAi.json()).toMatchObject({
      id: "ai-1",
      name: "Ai Renamed",
      system_prompt: "Keep sys",
    });

    const patchEng = await req("/stages/tts/engines/eng-1", "PATCH", { name: "Eng Renamed" });
    expect(patchEng.status).toBe(200);
    expect(await patchEng.json()).toMatchObject({
      id: "eng-1",
      name: "Eng Renamed",
      description: "Keep desc",
    });

    const patchRx = await req("/stages/regex/rx-1", "PATCH", { name: "Rx Renamed" });
    expect(patchRx.status).toBe(200);
    expect(await patchRx.json()).toMatchObject({ id: "rx-1", name: "Rx Renamed" });

    // Changing audio_format while chapter_audio references the stage is blocked (EDGE-09)
    const conflictTts = await req("/stages/tts/tts-1", "PATCH", { audio_format: "mp3" });
    expect(conflictTts.status).toBe(409);

    const patchTts = await req("/stages/tts/tts-1", "PATCH", { bitrate_kbps: 64 });
    expect(patchTts.status).toBe(200);
    expect(await patchTts.json()).toMatchObject({ id: "tts-1", bitrate_kbps: 64, audio_format: "opus" });

    // Unknown engine on TTS PATCH -> 400
    expect((await req("/stages/tts/tts-1", "PATCH", { engine_id: "nope" })).status).toBe(400);

    // All deletes blocked with 409 while referenced
    expect((await req("/stages/regex/rx-1", "DELETE")).status).toBe(409);
    expect((await req("/stages/ai/ai-1", "DELETE")).status).toBe(409);
    expect((await req("/stages/tts/tts-1", "DELETE")).status).toBe(409);
    expect((await req("/stages/tts/engines/eng-1", "DELETE")).status).toBe(409);

    // Remove pipeline steps & pipeline -> audio cascades, stages become deletable
    await env.DB.prepare("DELETE FROM pipelines WHERE id = 'p-ref'").run();

    // Engine still blocked until TTS stage is deleted
    expect((await req("/stages/tts/engines/eng-1", "DELETE")).status).toBe(409);

    expect((await req("/stages/regex/rx-1", "DELETE")).status).toBe(200);
    expect((await req("/stages/ai/ai-1", "DELETE")).status).toBe(200);
    expect((await req("/stages/tts/tts-1", "DELETE")).status).toBe(200);
    expect((await req("/stages/tts/engines/eng-1", "DELETE")).status).toBe(200);

    // Deleting again -> 404
    expect((await req("/stages/regex/rx-1", "DELETE")).status).toBe(404);
    expect((await req("/stages/ai/ai-1", "DELETE")).status).toBe(404);
    expect((await req("/stages/tts/tts-1", "DELETE")).status).toBe(404);
    expect((await req("/stages/tts/engines/eng-1", "DELETE")).status).toBe(404);
  });

  it("clears ai_artifact_cache when PATCH /stages/ai/:id changes generation fields (EDGE-02)", async () => {
    await env.DB.prepare(
      "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('n-cache', 'Cache Novel', NULL, NULL, 1000)",
    ).run();
    const createRes = await exports.default.fetch("http://example.com/stages/ai", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.99",
      },
      body: JSON.stringify({
        name: "Cache Stage",
        provider: "gemini",
        model_name: "gemini-2.5-pro",
        system_prompt: "Old system",
        user_prompt_template: "Clean: {{text}}",
        temperature: 0.2,
      }),
    });
    expect(createRes.status).toBe(201);
    const { id: stageId } = (await createRes.json()) as { id: string };

    await env.DB.prepare(
      `INSERT INTO ai_artifact_cache (ai_stage_id, input_hash, novel_id, output_content, created_at, last_accessed_at)
       VALUES (?, 'hash-1', 'n-cache', 'cached output', 1000, 1000)`,
    )
      .bind(stageId)
      .run();

    // Name-only patch must preserve cache
    const namePatch = await exports.default.fetch(`http://example.com/stages/ai/${stageId}`, {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.99",
      },
      body: JSON.stringify({ name: "Renamed Stage" }),
    });
    expect(namePatch.status).toBe(200);
    const afterName = await env.DB.prepare(
      "SELECT COUNT(*) AS total FROM ai_artifact_cache WHERE ai_stage_id = ?",
    )
      .bind(stageId)
      .first<{ total: number }>();
    expect(Number(afterName?.total)).toBe(1);

    // Changing temperature must invalidate cache
    const tempPatch = await exports.default.fetch(`http://example.com/stages/ai/${stageId}`, {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.99",
      },
      body: JSON.stringify({ temperature: 0.7 }),
    });
    expect(tempPatch.status).toBe(200);
    const afterTemp = await env.DB.prepare(
      "SELECT COUNT(*) AS total FROM ai_artifact_cache WHERE ai_stage_id = ?",
    )
      .bind(stageId)
      .first<{ total: number }>();
    expect(Number(afterTemp?.total)).toBe(0);
  });

  it("rejects unsafe ReDoS patterns and excessive rules/pattern length on regex stages (EDGE-07)", async () => {
    const req = (body: unknown) =>
      exports.default.fetch("http://example.com/stages/regex", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.98",
        },
        body: JSON.stringify(body),
      });

    // Nested quantifier ReDoS
    expect((await req({ name: "Bad1", rules: [{ pattern: "(a+)+", replacement: "" }] })).status).toBe(400);
    expect((await req({ name: "Bad2", rules: [{ pattern: "(.*)*", replacement: "" }] })).status).toBe(400);
    // Repeated identical alternation inside repeating group
    expect((await req({ name: "Bad3", rules: [{ pattern: "(a|a)+", replacement: "" }] })).status).toBe(400);
    // Pattern length > 500
    expect((await req({ name: "TooLong", rules: [{ pattern: "a".repeat(501), replacement: "" }] })).status).toBe(400);
    // Rules count > 100
    const tooMany = Array.from({ length: 101 }, (_, i) => ({ pattern: `word${i}`, replacement: "" }));
    expect((await req({ name: "TooMany", rules: tooMany })).status).toBe(400);
    // Safe regex still accepted
    expect((await req({ name: "Safe", rules: [{ pattern: "^Chapter\\s+\\d+", replacement: "" }] })).status).toBe(201);
  });

  it("blocks changing audio_format when chapter_audio rows reference the TTS stage (EDGE-09)", async () => {
    await env.DB.batch([
      env.DB.prepare("INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('n-fmt', 'Fmt', NULL, NULL, 1000)"),
      env.DB.prepare("INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('ch-fmt', 'n-fmt', 1, 'Ch 1', 'Text', 1000)"),
      env.DB.prepare("INSERT INTO tts_engines (id, name, description, param_schema_json, created_at) VALUES ('eng-fmt', 'Eng', NULL, '{}', 1000)"),
      env.DB.prepare(
        `INSERT INTO tts_stages (id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at)
         VALUES ('tts-fmt', 'Stage', 'eng-fmt', 'm1', 24000, 32, 'opus', '{}', 1000)`,
      ),
      env.DB.prepare("INSERT INTO pipelines (id, name, description, created_at) VALUES ('p-fmt', 'Pipe', NULL, 1000)"),
      env.DB.prepare(
        `INSERT INTO chapter_audio (id, novel_id, chapter_number, pipeline_id, tts_stage_id, r2_key, sha256_hash, size_bytes, expires_at, created_at)
         VALUES ('a-fmt', 'n-fmt', 1, 'p-fmt', 'tts-fmt', 'audio/n-fmt/p-fmt/1.opus', 'h', 10, 9999999999, 1000)`,
      ),
    ]);

    const conflictRes = await exports.default.fetch("http://example.com/stages/tts/tts-fmt", {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.97",
      },
      body: JSON.stringify({ audio_format: "mp3" }),
    });
    expect(conflictRes.status).toBe(409);

    // Same format or name change is still allowed
    const okRes = await exports.default.fetch("http://example.com/stages/tts/tts-fmt", {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.97",
      },
      body: JSON.stringify({ name: "Stage Renamed", audio_format: "opus" }),
    });
    expect(okRes.status).toBe(200);
  });
});
