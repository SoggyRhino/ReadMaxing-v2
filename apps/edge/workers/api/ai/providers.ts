import { z } from "zod";
import { trimmedEnum } from "../validation";

export const SUPPORTED_AI_PROVIDERS = [
  "gemini",
  "cloudflare",
  "openai",
  "anthropic",
  "openrouter",
] as const;

export const aiProviderSchema = trimmedEnum(SUPPORTED_AI_PROVIDERS, "lower");
export type AiProvider = z.infer<typeof aiProviderSchema>;

export const temperatureSchema = z.number().min(0).max(2);

export function validateProviderTemperature(
  provider: AiProvider,
  temperature: number | null | undefined,
): string | null {
  if (temperature === null || temperature === undefined) {
    return null;
  }
  if (provider === "anthropic" && temperature > 1) {
    return "Field 'temperature': Anthropic supports temperature between 0 and 1";
  }
  return null;
}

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

interface OpenAiCompatContentPart {
  type?: string;
  text?: string;
}

interface OpenAiCompatResponsePayload {
  choices?: Array<{
    message?: {
      content?: string | OpenAiCompatContentPart[] | null;
    };
  }>;
  usage?: {
    prompt_tokens?: number;
    completion_tokens?: number;
  };
  error?: { message?: string };
}

interface AnthropicResponsePayload {
  content?: Array<{ type?: string; text?: string }>;
  usage?: {
    input_tokens?: number;
    output_tokens?: number;
  };
  error?: { message?: string };
}

const DEFAULT_MAX_TOKENS = 8192;
const GATEWAY_TIMEOUT_MS = 60_000;
const ANTHROPIC_API_VERSION = "2023-06-01";

type GatewayJsonOutcome<T> =
  | { ok: true; data: T | null }
  | { ok: false; status: 429 | 502 | 503; error: string };

async function runGatewayJsonRequest<T extends { error?: { message?: string } }>(
  env: ApiEnv,
  options: {
    providerLabel: string;
    gatewayProvider: AIGatewayProviders;
    endpoint: string;
    headers?: Record<string, string>;
    body: Record<string, unknown>;
  },
): Promise<GatewayJsonOutcome<T>> {
  const gatewayId = env.AI_GATEWAY_ID?.trim();
  if (!env.AI || !gatewayId) {
    return {
      ok: false,
      status: 503,
      error: "AI Gateway is not configured (missing AI binding or AI_GATEWAY_ID)",
    };
  }

  const aigToken = env.CF_AIG_TOKEN?.trim();
  let upstreamRes: Response;
  try {
    upstreamRes = await env.AI.gateway(gatewayId).run(
      {
        provider: options.gatewayProvider,
        endpoint: options.endpoint,
        headers: {
          "Content-Type": "application/json",
          ...(options.headers ?? {}),
        },
        query: options.body,
      },
      {
        ...(aigToken ? { extraHeaders: { "cf-aig-authorization": `Bearer ${aigToken}` } } : {}),
        signal: AbortSignal.timeout(GATEWAY_TIMEOUT_MS),
      },
    );
  } catch (err) {
    return {
      ok: false,
      status: 502,
      error: `Upstream ${options.providerLabel} request failed: ${err instanceof Error ? err.message : String(err)}`,
    };
  }

  let parsed: T | null = null;
  try {
    parsed = (await upstreamRes.json()) as T;
  } catch {
    parsed = null;
  }

  if (!upstreamRes.ok) {
    return {
      ok: false,
      status: upstreamRes.status === 429 ? 429 : 502,
      error:
        parsed?.error?.message ||
        `Upstream ${options.providerLabel} request failed (${upstreamRes.status})`,
    };
  }

  return { ok: true, data: parsed };
}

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
  const upstreamBody: Record<string, unknown> = {
    contents: [{ role: "user", parts: [{ text: params.prompt }] }],
    ...(params.systemPrompt
      ? { systemInstruction: { parts: [{ text: params.systemPrompt }] } }
      : {}),
    ...(params.temperature !== null
      ? { generationConfig: { temperature: params.temperature } }
      : {}),
  };

  const outcome = await runGatewayJsonRequest<GeminiResponsePayload>(env, {
    providerLabel: "Gemini",
    gatewayProvider: "google-ai-studio",
    endpoint: `v1beta/models/${encodeURIComponent(params.model)}:generateContent`,
    body: upstreamBody,
  });

  if (!outcome.ok) {
    return outcome;
  }

  const parts = outcome.data?.candidates?.[0]?.content?.parts ?? [];
  const text = parts.map((p) => (typeof p.text === "string" ? p.text : "")).join("");
  const usage = outcome.data?.usageMetadata;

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

function extractOpenAiCompatText(
  content: string | OpenAiCompatContentPart[] | null | undefined,
): string {
  if (typeof content === "string") {
    return content;
  }
  if (Array.isArray(content)) {
    return content
      .map((part) => (typeof part.text === "string" ? part.text : ""))
      .join("");
  }
  return "";
}

export async function generateWithOpenAiCompat(
  env: ApiEnv,
  provider: "openai" | "openrouter",
  params: AiGenerateParams,
): Promise<AiGenerateOutcome> {
  const messages: Array<{ role: "system" | "user"; content: string }> = [];
  if (params.systemPrompt) {
    messages.push({ role: "system", content: params.systemPrompt });
  }
  messages.push({ role: "user", content: params.prompt });

  const upstreamBody: Record<string, unknown> = {
    model: params.model,
    messages,
    ...(params.temperature !== null ? { temperature: params.temperature } : {}),
  };

  const outcome = await runGatewayJsonRequest<OpenAiCompatResponsePayload>(env, {
    providerLabel: provider === "openai" ? "OpenAI" : "OpenRouter",
    gatewayProvider: provider,
    endpoint: "chat/completions",
    body: upstreamBody,
  });

  if (!outcome.ok) {
    return outcome;
  }

  const text = extractOpenAiCompatText(outcome.data?.choices?.[0]?.message?.content);
  const usage = outcome.data?.usage;

  return {
    ok: true,
    data: {
      text,
      provider,
      model: params.model,
      usage: {
        input_tokens: typeof usage?.prompt_tokens === "number" ? usage.prompt_tokens : null,
        output_tokens: typeof usage?.completion_tokens === "number" ? usage.completion_tokens : null,
      },
    },
  };
}

export async function generateWithAnthropic(
  env: ApiEnv,
  params: AiGenerateParams,
): Promise<AiGenerateOutcome> {
  const upstreamBody: Record<string, unknown> = {
    model: params.model,
    max_tokens: DEFAULT_MAX_TOKENS,
    messages: [{ role: "user", content: params.prompt }],
    ...(params.systemPrompt ? { system: params.systemPrompt } : {}),
    ...(params.temperature !== null ? { temperature: params.temperature } : {}),
  };

  const outcome = await runGatewayJsonRequest<AnthropicResponsePayload>(env, {
    providerLabel: "Anthropic",
    gatewayProvider: "anthropic",
    endpoint: "v1/messages",
    headers: { "anthropic-version": ANTHROPIC_API_VERSION },
    body: upstreamBody,
  });

  if (!outcome.ok) {
    return outcome;
  }

  const blocks = outcome.data?.content ?? [];
  const text = blocks
    .filter((block) => block.type === "text" && typeof block.text === "string")
    .map((block) => block.text ?? "")
    .join("");
  const usage = outcome.data?.usage;

  return {
    ok: true,
    data: {
      text,
      provider: "anthropic",
      model: params.model,
      usage: {
        input_tokens: typeof usage?.input_tokens === "number" ? usage.input_tokens : null,
        output_tokens: typeof usage?.output_tokens === "number" ? usage.output_tokens : null,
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
    case "openai":
      return generateWithOpenAiCompat(env, "openai", params);
    case "openrouter":
      return generateWithOpenAiCompat(env, "openrouter", params);
    case "anthropic":
      return generateWithAnthropic(env, params);
    default: {
      const exhaustive: never = provider;
      throw new Error(`Unsupported AI provider: ${String(exhaustive)}`);
    }
  }
}
