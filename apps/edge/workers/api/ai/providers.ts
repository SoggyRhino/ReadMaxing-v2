import { z } from "zod";
import { trimmedEnum } from "../validation";

export const aiProviderSchema = trimmedEnum(["gemini", "cloudflare"], "lower");
export type AiProvider = z.infer<typeof aiProviderSchema>;

export const temperatureSchema = z.number().min(0).max(2);

export interface AiGenerateParams {
  model: string;
  prompt: string;
  systemPrompt: string | null;
  temperature: number | null;
}

export interface NormalizedAiResponse {
  text: string;
  provider: AiProvider;
  model: string;
  usage: {
    input_tokens: number | null;
    output_tokens: number | null;
  };
}

export type AiGenerateOutcome =
  | { ok: true; data: NormalizedAiResponse }
  | { ok: false; status: 429 | 502 | 503; error: string };

interface CloudflareAiResponsePayload {
  response?: string;
  choices?: Array<{ message?: { content?: string } }>;
  usage?: { prompt_tokens?: number; completion_tokens?: number };
}

interface GeminiResponsePayload {
  candidates?: Array<{ content?: { parts?: Array<{ text?: string }> } }>;
  usageMetadata?: { promptTokenCount?: number; candidatesTokenCount?: number };
  error?: { message?: string };
}

const DEFAULT_MAX_TOKENS = 8192;
const GEMINI_TIMEOUT_MS = 60_000;

export async function generateWithCloudflare(
  env: ApiEnv,
  params: AiGenerateParams,
): Promise<AiGenerateOutcome> {
  if (!env.AI) {
    return { ok: false, status: 503, error: "Cloudflare AI binding is not configured" };
  }

  const messages: Array<{ role: "system" | "user"; content: string }> = [];
  if (params.systemPrompt) {
    messages.push({ role: "system", content: params.systemPrompt });
  }
  messages.push({ role: "user", content: params.prompt });

  const aiInput: Record<string, unknown> = {
    messages,
    max_tokens: DEFAULT_MAX_TOKENS,
    ...(params.temperature !== null ? { temperature: params.temperature } : {}),
  };

  const gatewayId = env.AI_GATEWAY_ID?.trim();
  const options = gatewayId ? { gateway: { id: gatewayId } } : undefined;

  let rawResult: unknown;
  try {
    rawResult = await env.AI.run(
      params.model as Parameters<Ai["run"]>[0],
      aiInput as Parameters<Ai["run"]>[1],
      options,
    );
  } catch (err) {
    return {
      ok: false,
      status: 502,
      error: `Cloudflare AI request failed: ${err instanceof Error ? err.message : String(err)}`,
    };
  }

  const result = (typeof rawResult === "object" && rawResult !== null
    ? rawResult
    : {}) as CloudflareAiResponsePayload;

  const text =
    typeof result.response === "string"
      ? result.response
      : typeof result.choices?.[0]?.message?.content === "string"
        ? result.choices[0].message.content
        : "";

  return {
    ok: true,
    data: {
      text,
      provider: "cloudflare",
      model: params.model,
      usage: {
        input_tokens:
          typeof result.usage?.prompt_tokens === "number" ? result.usage.prompt_tokens : null,
        output_tokens:
          typeof result.usage?.completion_tokens === "number"
            ? result.usage.completion_tokens
            : null,
      },
    },
  };
}

export async function generateWithGemini(
  env: ApiEnv,
  params: AiGenerateParams,
): Promise<AiGenerateOutcome> {
  const gatewayId = env.AI_GATEWAY_ID?.trim();
  if (!env.AI || !gatewayId) {
    return {
      ok: false,
      status: 503,
      error: "AI Gateway is not configured (missing AI binding or AI_GATEWAY_ID)",
    };
  }

  const aigToken = env.CF_AIG_TOKEN?.trim();
  const upstreamBody: Record<string, unknown> = {
    contents: [{ role: "user", parts: [{ text: params.prompt }] }],
    ...(params.systemPrompt
      ? { systemInstruction: { parts: [{ text: params.systemPrompt }] } }
      : {}),
    ...(params.temperature !== null
      ? { generationConfig: { temperature: params.temperature } }
      : {}),
  };

  let upstreamRes: Response;
  try {
    upstreamRes = await env.AI.gateway(gatewayId).run(
      {
        provider: "google-ai-studio",
        endpoint: `v1beta/models/${encodeURIComponent(params.model)}:generateContent`,
        headers: { "Content-Type": "application/json" },
        query: upstreamBody,
      },
      {
        ...(aigToken ? { extraHeaders: { "cf-aig-authorization": `Bearer ${aigToken}` } } : {}),
        signal: AbortSignal.timeout(GEMINI_TIMEOUT_MS),
      },
    );
  } catch (err) {
    return {
      ok: false,
      status: 502,
      error: `Upstream Gemini request failed: ${err instanceof Error ? err.message : String(err)}`,
    };
  }

  let parsed: GeminiResponsePayload | null = null;
  try {
    parsed = (await upstreamRes.json()) as GeminiResponsePayload;
  } catch {
    parsed = null;
  }

  if (!upstreamRes.ok) {
    return {
      ok: false,
      status: upstreamRes.status === 429 ? 429 : 502,
      error: parsed?.error?.message || `Upstream Gemini request failed (${upstreamRes.status})`,
    };
  }

  const parts = parsed?.candidates?.[0]?.content?.parts ?? [];
  const text = parts.map((p) => (typeof p.text === "string" ? p.text : "")).join("");
  const usage = parsed?.usageMetadata;

  return {
    ok: true,
    data: {
      text,
      provider: "gemini",
      model: params.model,
      usage: {
        input_tokens: typeof usage?.promptTokenCount === "number" ? usage.promptTokenCount : null,
        output_tokens:
          typeof usage?.candidatesTokenCount === "number" ? usage.candidatesTokenCount : null,
      },
    },
  };
}

export async function generateWithProvider(
  env: ApiEnv,
  provider: AiProvider,
  params: AiGenerateParams,
): Promise<AiGenerateOutcome> {
  switch (provider) {
    case "gemini":
      return generateWithGemini(env, params);
    case "cloudflare":
      return generateWithCloudflare(env, params);
    default: {
      const exhaustive: never = provider;
      throw new Error(`Unsupported AI provider: ${String(exhaustive)}`);
    }
  }
}
