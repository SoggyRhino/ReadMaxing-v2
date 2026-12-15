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

describe("pipeline stages API", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await env.DB.prepare("DELETE FROM ai_stages").run();
    await env.DB.prepare("DELETE FROM regex_stages").run();
    await env.DB.prepare("DELETE FROM auth_tokens").run();
    await env.DB.prepare("DELETE FROM pairing_codes").run();

    adminToken = await issueToken("ADMIN", "stages-admin", BOOTSTRAP_SECRET, "198.51.100.70");
    workerToken = await issueToken("WORKER", "stages-worker", adminToken, "198.51.100.71");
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

  it("lists regex and AI stages via GET /stages with type metadata and pagination", async () => {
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
      `INSERT INTO regex_stages (id, name, rules_json, created_at)
       VALUES (?, ?, ?, ?)`,
    )
      .bind(
        "stage-regex-2",
        "Collapse blank lines",
        JSON.stringify([{ pattern: "\\n{3,}", replacement: "\\n\\n", flags: "g" }]),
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
      id: "stage-regex-2",
      type: "REGEX",
      name: "Collapse blank lines",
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
});
