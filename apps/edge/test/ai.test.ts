import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderPromptTemplate } from "../workers/api/ai/routes";
import { app } from "../workers/api/api";
import { BOOTSTRAP_SECRET, issueToken, resetDatabase } from "./helpers";

describe("AI generate proxy API", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await resetDatabase();

    adminToken = await issueToken("ADMIN", "ai-admin", BOOTSTRAP_SECRET, "198.51.100.80");
    workerToken = await issueToken("WORKER", "ai-worker", adminToken, "198.51.100.81");
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("proxies Gemini requests via Cloudflare AI Gateway binding and normalizes the response", async () => {
    const mockGatewayRun = vi.fn().mockResolvedValueOnce(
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
    const mockGateway = vi.fn().mockReturnValue({ run: mockGatewayRun });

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
      AI: { gateway: mockGateway } as unknown as Ai,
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

    expect(mockGateway).toHaveBeenCalledWith("readmaxing-ai");
    expect(mockGatewayRun).toHaveBeenCalledTimes(1);
    const [reqData, reqOpts] = mockGatewayRun.mock.calls[0];
    expect(reqData).toMatchObject({
      provider: "google-ai-studio",
      endpoint: "v1beta/models/gemini-2.5-flash:generateContent",
      headers: { "Content-Type": "application/json" },
    });
    expect(reqOpts.extraHeaders).toEqual({
      "cf-aig-authorization": "Bearer aig-secret-token",
    });
    expect(reqOpts.signal).toBeInstanceOf(AbortSignal);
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
        max_tokens: 8192,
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

    const mockGatewayRun = vi
      .fn()
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ error: { message: "Rate limit exceeded" } }), { status: 429 }),
      )
      .mockRejectedValueOnce(new Error("Gateway timed out"));
    const mockAi = { gateway: vi.fn().mockReturnValue({ run: mockGatewayRun }) } as unknown as Ai;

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
      { ...env, AI: mockAi },
    );
    expect(rateLimitedRes.status).toBe(429);

    const networkErrRes = await app.fetch(
      new Request("https://example.com/ai/generate", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.84",
        },
        body: JSON.stringify({ provider: "gemini", model: "gemini-2.5-flash", prompt: "hi" }),
      }),
      { ...env, AI: mockAi },
    );
    expect(networkErrRes.status).toBe(502);
  });

  it("runs an AI stage via POST /ai/run with template rendering, D1 artifact caching, and bypass_cache", async () => {
    await env.DB.prepare(
      "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('novel-ai', 'Test Book', 'Author', NULL, 1000)",
    ).run();
    await env.DB.prepare(
      `INSERT INTO ai_stages (id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at)
       VALUES ('ai-stage-1', 'Polish', 'gemini', 'gemini-2.5-flash', 'Be concise.', 'Title: {{chapter_title}}\n\n{{text}}', 0.3, 1000)`,
    ).run();

    const mockGatewayRun = vi.fn().mockImplementation(
      async () =>
        new Response(
          JSON.stringify({
            candidates: [{ content: { parts: [{ text: "Polished chapter costing $100." }] } }],
            usageMetadata: { promptTokenCount: 50, candidatesTokenCount: 25 },
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
    );
    const mockAi = { gateway: vi.fn().mockReturnValue({ run: mockGatewayRun }) } as unknown as Ai;

    const runStage = (extra: Record<string, unknown> = {}) =>
      app.fetch(
        new Request("https://example.com/ai/run", {
          method: "POST",
          headers: {
            Authorization: `Bearer ${workerToken}`,
            "Content-Type": "application/json",
            "CF-Connecting-IP": "198.51.100.85",
          },
          body: JSON.stringify({
            ai_stage_id: "ai-stage-1",
            novel_id: "novel-ai",
            chapter_title: "Chapter 1",
            text: "Raw chapter costing $100.",
            ...extra,
          }),
        }),
        { ...env, AI: mockAi },
      );

    // 1. Cache miss -> invokes provider and stores in ai_artifact_cache
    const missRes = await runStage();
    expect(missRes.status).toBe(200);
    const missBody = (await missRes.json()) as {
      text: string;
      cached: boolean;
      input_hash: string;
      provider: string;
      model: string;
      usage: { input_tokens: number | null; output_tokens: number | null };
    };
    expect(missBody.cached).toBe(false);
    expect(missBody.text).toBe("Polished chapter costing $100.");
    expect(missBody.input_hash).toMatch(/^[0-9a-f]{64}$/);
    expect(missBody.usage).toEqual({ input_tokens: 50, output_tokens: 25 });
    expect(mockGatewayRun).toHaveBeenCalledTimes(1);

    // Verify rendered prompt preserved literal "$100"
    const sentPayload = mockGatewayRun.mock.calls[0][0].query as {
      contents: Array<{ parts: Array<{ text: string }> }>;
      systemInstruction: { parts: Array<{ text: string }> };
      generationConfig: { temperature: number };
    };
    expect(sentPayload.contents[0].parts[0].text).toBe("Title: Chapter 1\n\nRaw chapter costing $100.");
    expect(sentPayload.systemInstruction.parts[0].text).toBe("Be concise.");
    expect(sentPayload.generationConfig.temperature).toBe(0.3);

    // 2. Cache hit -> returns cached text WITHOUT calling provider again
    const hitRes = await runStage();
    expect(hitRes.status).toBe(200);
    const hitBody = (await hitRes.json()) as {
      text: string;
      cached: boolean;
      input_hash: string;
    };
    expect(hitBody.cached).toBe(true);
    expect(hitBody.text).toBe("Polished chapter costing $100.");
    expect(hitBody.input_hash).toBe(missBody.input_hash);
    expect(mockGatewayRun).toHaveBeenCalledTimes(1);

    // 3. bypass_cache -> forces fresh provider call and updates cache
    const bypassRes = await runStage({ bypass_cache: true });
    expect(bypassRes.status).toBe(200);
    expect(((await bypassRes.json()) as { cached: boolean }).cached).toBe(false);
    expect(mockGatewayRun).toHaveBeenCalledTimes(2);
  });

  it("rejects empty AI output without caching and supports admin DELETE /ai/cache", async () => {
    await env.DB.prepare(
      "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('novel-1', 'Book 1', NULL, NULL, 1000)",
    ).run();
    await env.DB.prepare(
      "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('novel-2', 'Book 2', NULL, NULL, 1000)",
    ).run();
    await env.DB.prepare(
      `INSERT INTO ai_stages (id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at)
       VALUES ('ai-cf', 'CF Stage', 'cloudflare', '@cf/meta/llama-3.1-8b-instruct-fast', NULL, 'Fix text', 0.2, 1000)`,
    ).run();

    // Missing stage / novel -> 404
    const missingStageRes = await exports.default.fetch("https://example.com/ai/run", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.86",
      },
      body: JSON.stringify({ ai_stage_id: "missing", novel_id: "novel-1", text: "hello" }),
    });
    expect(missingStageRes.status).toBe(404);

    // Empty output from provider -> 502 and nothing cached
    const mockAiEmpty = { run: vi.fn().mockResolvedValueOnce({ response: "   " }) } as unknown as Ai;
    const emptyRes = await app.fetch(
      new Request("https://example.com/ai/run", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.86",
        },
        body: JSON.stringify({ ai_stage_id: "ai-cf", novel_id: "novel-1", text: "hello" }),
      }),
      { ...env, AI: mockAiEmpty },
    );
    expect(emptyRes.status).toBe(502);

    const cacheAfterEmpty = await env.DB.prepare("SELECT COUNT(*) AS c FROM ai_artifact_cache").first<{
      c: number;
    }>();
    expect(cacheAfterEmpty?.c).toBe(0);

    // Seed two cache rows for two novels
    await env.DB.prepare(
      `INSERT INTO ai_artifact_cache (ai_stage_id, input_hash, novel_id, output_content, created_at, last_accessed_at)
       VALUES
         ('ai-cf', 'hash-1', 'novel-1', 'out-1', 1000, 1000),
         ('ai-cf', 'hash-2', 'novel-2', 'out-2', 1000, 1000)`,
    ).run();

    // WORKER cannot clear cache
    const workerDelRes = await exports.default.fetch(
      "https://example.com/ai/cache?novel_id=novel-1",
      {
        method: "DELETE",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.86",
        },
      },
    );
    expect(workerDelRes.status).toBe(403);

    // Missing filters -> 400
    const badDelRes = await exports.default.fetch("https://example.com/ai/cache", {
      method: "DELETE",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "CF-Connecting-IP": "198.51.100.86",
      },
    });
    expect(badDelRes.status).toBe(400);

    // Admin clears novel-1 only
    const delRes = await exports.default.fetch("https://example.com/ai/cache?novel_id=novel-1", {
      method: "DELETE",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "CF-Connecting-IP": "198.51.100.86",
      },
    });
    expect(delRes.status).toBe(200);
    expect(await delRes.json()).toEqual({
      deleted: 1,
      novel_id: "novel-1",
      ai_stage_id: null,
    });

    const remaining = await env.DB.prepare("SELECT novel_id FROM ai_artifact_cache").all<{
      novel_id: string;
    }>();
    expect(remaining.results.map((r) => r.novel_id)).toEqual(["novel-2"]);
  });

  it("renders prompt templates in a single pass so {{text}} inside chapter_title is not expanded", () => {
    expect(
      renderPromptTemplate("Title: {{chapter_title}}\nBody: {{text}}", "CHAPTER_BODY", "About {{text}}"),
    ).toBe("Title: About {{text}}\nBody: CHAPTER_BODY");

    expect(
      renderPromptTemplate("Title: {{chapter_title}}", "CHAPTER_BODY", "About {{text}}"),
    ).toBe("Title: About {{text}}\n\nCHAPTER_BODY");
  });

  it("serves enabled AI providers by default and supports admin catalog management", async () => {
    // Default list returns only enabled providers (gemini, cloudflare)
    const workerListRes = await exports.default.fetch("https://example.com/ai/providers", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.87",
      },
    });
    expect(workerListRes.status).toBe(200);
    const workerListBody = (await workerListRes.json()) as {
      providers: Array<{
        id: string;
        display_name: string;
        enabled: boolean;
        models: Array<{ id: string; display_name: string | null }>;
      }>;
    };
    expect(workerListBody.providers.map((p) => p.id)).toEqual(["gemini", "cloudflare"]);
    expect(workerListBody.providers.every((p) => p.enabled)).toBe(true);
    expect(workerListBody.providers[0].models.some((m) => m.id === "gemini-2.5-flash")).toBe(true);

    // WORKER cannot request include_disabled=true or mutate providers/models
    const workerAllRes = await exports.default.fetch(
      "https://example.com/ai/providers?include_disabled=true",
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.87",
        },
      },
    );
    expect(workerAllRes.status).toBe(403);

    const workerPatchRes = await exports.default.fetch("https://example.com/ai/providers/openai", {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.87",
      },
      body: JSON.stringify({ enabled: true }),
    });
    expect(workerPatchRes.status).toBe(403);

    // ADMIN can inspect all providers including disabled ones
    const adminAllRes = await exports.default.fetch(
      "https://example.com/ai/providers?include_disabled=true",
      {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.87",
        },
      },
    );
    expect(adminAllRes.status).toBe(200);
    const adminAllBody = (await adminAllRes.json()) as {
      providers: Array<{ id: string; enabled: boolean }>;
    };
    expect(adminAllBody.providers.map((p) => [p.id, p.enabled])).toEqual([
      ["gemini", true],
      ["cloudflare", true],
      ["openai", false],
      ["anthropic", false],
      ["openrouter", false],
    ]);

    // ADMIN enables openrouter, adds a slash-containing model, rejects duplicate, and deletes it
    const enableRes = await exports.default.fetch("https://example.com/ai/providers/openrouter", {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.87",
      },
      body: JSON.stringify({ enabled: true }),
    });
    expect(enableRes.status).toBe(200);
    expect(((await enableRes.json()) as { enabled: boolean }).enabled).toBe(true);

    const addModelRes = await exports.default.fetch(
      "https://example.com/ai/providers/openrouter/models",
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.87",
        },
        body: JSON.stringify({
          model_id: "meta-llama/llama-4-scout",
          display_name: "Llama 4 Scout",
        }),
      },
    );
    expect(addModelRes.status).toBe(201);
    expect(await addModelRes.json()).toEqual({
      provider_id: "openrouter",
      id: "meta-llama/llama-4-scout",
      display_name: "Llama 4 Scout",
    });

    const dupModelRes = await exports.default.fetch(
      "https://example.com/ai/providers/openrouter/models",
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.87",
        },
        body: JSON.stringify({ model_id: "meta-llama/llama-4-scout" }),
      },
    );
    expect(dupModelRes.status).toBe(409);

    const delModelRes = await exports.default.fetch(
      `https://example.com/ai/providers/openrouter/models?model_id=${encodeURIComponent("meta-llama/llama-4-scout")}`,
      {
        method: "DELETE",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.87",
        },
      },
    );
    expect(delModelRes.status).toBe(200);
    expect(await delModelRes.json()).toEqual({
      deleted: true,
      provider_id: "openrouter",
      model_id: "meta-llama/llama-4-scout",
    });

    const delMissingRes = await exports.default.fetch(
      `https://example.com/ai/providers/openrouter/models?model_id=${encodeURIComponent("meta-llama/llama-4-scout")}`,
      {
        method: "DELETE",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.87",
        },
      },
    );
    expect(delMissingRes.status).toBe(404);
  });

  it("blocks disabled providers and proxies OpenAI, OpenRouter, and Anthropic via AI Gateway once enabled", async () => {
    // OpenAI is disabled by default -> 503 on /ai/generate, 400 on /stages/ai
    const disabledGenRes = await exports.default.fetch("https://example.com/ai/generate", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88",
      },
      body: JSON.stringify({ provider: "openai", model: "gpt-4.1-mini", prompt: "Hello" }),
    });
    expect(disabledGenRes.status).toBe(503);

    const disabledStageRes = await exports.default.fetch("https://example.com/stages/ai", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88",
      },
      body: JSON.stringify({
        name: "Disabled OpenAI",
        provider: "openai",
        model_name: "gpt-4.1-mini",
        user_prompt_template: "{{text}}",
      }),
    });
    expect(disabledStageRes.status).toBe(400);

    // Enable openai, openrouter, anthropic
    for (const providerId of ["openai", "openrouter", "anthropic"]) {
      const res = await exports.default.fetch(`https://example.com/ai/providers/${providerId}`, {
        method: "PATCH",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.88",
        },
        body: JSON.stringify({ enabled: true }),
      });
      expect(res.status).toBe(200);
    }

    // Custom model ID is allowed for enabled providers
    const customStageRes = await exports.default.fetch("https://example.com/stages/ai", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88",
      },
      body: JSON.stringify({
        name: "Custom OpenAI Stage",
        provider: "openai",
        model_name: "gpt-custom-snapshot-2026",
        user_prompt_template: "{{text}}",
      }),
    });
    expect(customStageRes.status).toBe(201);

    // Anthropic rejects temperature > 1
    const badTempStageRes = await exports.default.fetch("https://example.com/stages/ai", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88",
      },
      body: JSON.stringify({
        name: "Hot Claude",
        provider: "anthropic",
        model_name: "claude-sonnet-4-5",
        user_prompt_template: "{{text}}",
        temperature: 1.5,
      }),
    });
    expect(badTempStageRes.status).toBe(400);

    const badTempGenRes = await exports.default.fetch("https://example.com/ai/generate", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88",
      },
      body: JSON.stringify({
        provider: "anthropic",
        model: "claude-sonnet-4-5",
        prompt: "Hi",
        temperature: 1.2,
      }),
    });
    expect(badTempGenRes.status).toBe(400);

    const mockGatewayRun = vi
      .fn()
      // OpenAI response
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            choices: [{ message: { content: "OpenAI output" } }],
            usage: { prompt_tokens: 11, completion_tokens: 7 },
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      )
      // OpenRouter response (array content parts)
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            choices: [
              { message: { content: [{ type: "text", text: "OpenRouter " }, { type: "text", text: "output" }] } },
            ],
            usage: { prompt_tokens: 20, completion_tokens: 9 },
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      )
      // Anthropic response
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            content: [
              { type: "thinking", text: "ignored" },
              { type: "text", text: "Claude output" },
            ],
            usage: { input_tokens: 33, output_tokens: 15 },
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      );
    const mockAi = { gateway: vi.fn().mockReturnValue({ run: mockGatewayRun }) } as unknown as Ai;

    // 1. OpenAI
    const openAiRes = await app.fetch(
      new Request("https://example.com/ai/generate", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.88",
        },
        body: JSON.stringify({
          provider: "openai",
          model: "gpt-4.1-mini",
          system_prompt: "Be crisp.",
          prompt: "Fix me.",
          temperature: 0.4,
        }),
      }),
      { ...env, AI: mockAi, CF_AIG_TOKEN: "aig-token" },
    );
    expect(openAiRes.status).toBe(200);
    expect(await openAiRes.json()).toEqual({
      text: "OpenAI output",
      provider: "openai",
      model: "gpt-4.1-mini",
      usage: { input_tokens: 11, output_tokens: 7 },
    });
    expect(mockGatewayRun.mock.calls[0][0]).toEqual({
      provider: "openai",
      endpoint: "chat/completions",
      headers: { "Content-Type": "application/json" },
      query: {
        model: "gpt-4.1-mini",
        messages: [
          { role: "system", content: "Be crisp." },
          { role: "user", content: "Fix me." },
        ],
        temperature: 0.4,
      },
    });
    expect(mockGatewayRun.mock.calls[0][1].extraHeaders).toEqual({
      "cf-aig-authorization": "Bearer aig-token",
    });

    // 2. OpenRouter
    const openRouterRes = await app.fetch(
      new Request("https://example.com/ai/generate", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.88",
        },
        body: JSON.stringify({
          provider: "openrouter",
          model: "deepseek/deepseek-chat",
          prompt: "Translate this.",
        }),
      }),
      { ...env, AI: mockAi, CF_AIG_TOKEN: "aig-token" },
    );
    expect(openRouterRes.status).toBe(200);
    expect(await openRouterRes.json()).toEqual({
      text: "OpenRouter output",
      provider: "openrouter",
      model: "deepseek/deepseek-chat",
      usage: { input_tokens: 20, output_tokens: 9 },
    });
    expect(mockGatewayRun.mock.calls[1][0]).toEqual({
      provider: "openrouter",
      endpoint: "chat/completions",
      headers: { "Content-Type": "application/json" },
      query: {
        model: "deepseek/deepseek-chat",
        messages: [{ role: "user", content: "Translate this." }],
      },
    });

    // 3. Anthropic
    const anthropicRes = await app.fetch(
      new Request("https://example.com/ai/generate", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.88",
        },
        body: JSON.stringify({
          provider: "anthropic",
          model: "claude-sonnet-4-5",
          system_prompt: "Edit carefully.",
          prompt: "Draft text.",
          temperature: 0.7,
        }),
      }),
      { ...env, AI: mockAi, CF_AIG_TOKEN: "aig-token" },
    );
    expect(anthropicRes.status).toBe(200);
    expect(await anthropicRes.json()).toEqual({
      text: "Claude output",
      provider: "anthropic",
      model: "claude-sonnet-4-5",
      usage: { input_tokens: 33, output_tokens: 15 },
    });
    expect(mockGatewayRun.mock.calls[2][0]).toEqual({
      provider: "anthropic",
      endpoint: "v1/messages",
      headers: {
        "Content-Type": "application/json",
        "anthropic-version": "2023-06-01",
      },
      query: {
        model: "claude-sonnet-4-5",
        max_tokens: 8192,
        messages: [{ role: "user", content: "Draft text." }],
        system: "Edit carefully.",
        temperature: 0.7,
      },
    });

    // Disabling a provider blocks /ai/run on cache miss with 503
    await env.DB.prepare(
      "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('novel-dis', 'Book', NULL, NULL, 1000)",
    ).run();
    const createdCustomStage = (await customStageRes.json()) as { id: string };
    await exports.default.fetch("https://example.com/ai/providers/openai", {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88",
      },
      body: JSON.stringify({ enabled: false }),
    });
    const disabledRunRes = await exports.default.fetch("https://example.com/ai/run", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88",
      },
      body: JSON.stringify({
        ai_stage_id: createdCustomStage.id,
        novel_id: "novel-dis",
        text: "Raw chapter text",
      }),
    });
    expect(disabledRunRes.status).toBe(503);
  });
});
