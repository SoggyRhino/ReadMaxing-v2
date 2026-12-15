import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { app } from "../workers/api/api";

const BOOTSTRAP_SECRET = "rm_boot_test_bootstrap_secret_value_32chars";

async function issueToken(
  role: "ADMIN" | "WORKER",
  deviceName: string,
  authBearer: string,
  ip: string,
): Promise<string> {
  const pairRes = await exports.default.fetch("https://example.com/auth/pair", {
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

  const redeemRes = await exports.default.fetch("https://example.com/auth/redeem", {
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

describe("AI generate proxy API", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await env.DB.prepare("DELETE FROM auth_tokens").run();
    await env.DB.prepare("DELETE FROM pairing_codes").run();

    adminToken = await issueToken("ADMIN", "ai-admin", BOOTSTRAP_SECRET, "198.51.100.80");
    workerToken = await issueToken("WORKER", "ai-worker", adminToken, "198.51.100.81");
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("proxies Gemini requests via Cloudflare AI Gateway and normalizes the response", async () => {
    const fetchSpy = vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          candidates: [
            {
              content: {
                parts: [{ text: "Cleaned chapter text." }],
              },
            },
          ],
          usageMetadata: {
            promptTokenCount: 120,
            candidatesTokenCount: 45,
          },
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      ),
    );

    const req = new Request("https://example.com/ai/generate", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.82",
      },
      body: JSON.stringify({
        provider: "gemini",
        model: "gemini-2.5-flash",
        system_prompt: "Clean up OCR typos.",
        prompt: "Teh hero walked in.",
        temperature: 0.2,
      }),
    });

    const res = await app.fetch(req, {
      ...env,
      CF_ACCOUNT_ID: "acct-123",
      CF_AIG_TOKEN: "aig-secret-token",
    });

    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({
      text: "Cleaned chapter text.",
      provider: "gemini",
      model: "gemini-2.5-flash",
      usage: {
        input_tokens: 120,
        output_tokens: 45,
      },
    });

    expect(fetchSpy).toHaveBeenCalledTimes(1);
    const [calledUrl, calledInit] = fetchSpy.mock.calls[0];
    expect(String(calledUrl)).toBe(
      "https://gateway.ai.cloudflare.com/v1/acct-123/readmaxing-ai/google-ai-studio/v1beta/models/gemini-2.5-flash:generateContent",
    );
    expect((calledInit?.headers as Record<string, string>)["cf-aig-authorization"]).toBe(
      "Bearer aig-secret-token",
    );
  });

  it("proxies Cloudflare Workers AI via env.AI and normalizes the response for ADMIN too", async () => {
    const mockRun = vi.fn().mockResolvedValueOnce({
      response: "Normalized Workers AI text.",
      usage: {
        prompt_tokens: 80,
        completion_tokens: 20,
      },
    });

    const req = new Request("https://example.com/ai/generate", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.83",
      },
      body: JSON.stringify({
        provider: "cloudflare",
        model: "@cf/meta/llama-3.1-8b-instruct-fast",
        prompt: "Summarize this paragraph.",
      }),
    });

    const res = await app.fetch(req, {
      ...env,
      AI: { run: mockRun } as unknown as Ai,
    });

    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({
      text: "Normalized Workers AI text.",
      provider: "cloudflare",
      model: "@cf/meta/llama-3.1-8b-instruct-fast",
      usage: {
        input_tokens: 80,
        output_tokens: 20,
      },
    });

    expect(mockRun).toHaveBeenCalledWith(
      "@cf/meta/llama-3.1-8b-instruct-fast",
      {
        messages: [{ role: "user", content: "Summarize this paragraph." }],
      },
      { gateway: { id: "readmaxing-ai" } },
    );
  });

  it("validates request fields and maps upstream rate limits to 429", async () => {
    const badProviderRes = await exports.default.fetch("https://example.com/ai/generate", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.84",
      },
      body: JSON.stringify({ provider: "unknown", model: "gemini-2.5-flash", prompt: "hi" }),
    });
    expect(badProviderRes.status).toBe(400);

    const missingModelRes = await exports.default.fetch("https://example.com/ai/generate", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.84",
      },
      body: JSON.stringify({ provider: "gemini", prompt: "hi" }),
    });
    expect(missingModelRes.status).toBe(400);

    const emptyPromptRes = await exports.default.fetch("https://example.com/ai/generate", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.84",
      },
      body: JSON.stringify({ provider: "gemini", model: "gemini-2.5-flash", prompt: "   " }),
    });
    expect(emptyPromptRes.status).toBe(400);

    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(JSON.stringify({ error: { message: "Rate limit exceeded" } }), { status: 429 }),
    );
    const rateLimitedRes = await app.fetch(
      new Request("https://example.com/ai/generate", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.84",
        },
        body: JSON.stringify({ provider: "gemini", model: "gemini-2.5-flash", prompt: "hi" }),
      }),
      { ...env, CF_ACCOUNT_ID: "acct-123" },
    );
    expect(rateLimitedRes.status).toBe(429);
  });
});
