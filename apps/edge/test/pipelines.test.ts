import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";

const BOOTSTRAP_SECRET = "rm_boot_test_bootstrap_secret_value_32chars";

async function issueToken(
  role: "ADMIN" | "WORKER",
  deviceName: string,
  authBearer: string,
  ip: string,
): Promise<string> {
  const pairRes = await exports.default.fetch("http://example.com/auth/pair", {
    method: "POST",
    headers: {
      Authorization: `Bearer ${authBearer}`,
      "Content-Type": "application/json",
      "CF-Connecting-IP": ip,
    },
    body: JSON.stringify({ role }),
  });
  expect(pairRes.status).toBe(201);
  const { code } = (await pairRes.json()) as { code: string };

  const redeemRes = await exports.default.fetch("http://example.com/auth/redeem", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "CF-Connecting-IP": ip,
    },
    body: JSON.stringify({ code, device_name: deviceName }),
  });
  expect(redeemRes.status).toBe(201);
  const { token } = (await redeemRes.json()) as { token: string };
  return token;
}

describe("pipelines API", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await env.DB.prepare("DELETE FROM pipeline_steps").run();
    await env.DB.prepare("DELETE FROM pipelines").run();
    await env.DB.prepare("DELETE FROM tts_stages").run();
    await env.DB.prepare("DELETE FROM tts_engines").run();
    await env.DB.prepare("DELETE FROM ai_stages").run();
    await env.DB.prepare("DELETE FROM regex_stages").run();
    await env.DB.prepare("DELETE FROM auth_tokens").run();
    await env.DB.prepare("DELETE FROM pairing_codes").run();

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
});
