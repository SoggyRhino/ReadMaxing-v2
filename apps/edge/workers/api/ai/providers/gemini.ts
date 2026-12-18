import type { AiGenerateOutcome, AiGenerateParams } from "./types";

interface GeminiResponsePayload {
  candidates?: Array<{
    content?: {
      parts?: Array<{
        text?: string;
      }>;
    };
  }>;
  usageMetadata?: {
    promptTokenCount?: number;
    candidatesTokenCount?: number;
  };
  error?: {
    message?: string;
  };
}

const GEMINI_TIMEOUT_MS = 60_000;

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
  const extraHeaders = aigToken
    ? { "cf-aig-authorization": `Bearer ${aigToken}` }
    : undefined;

  const upstreamBody: Record<string, unknown> = {
    contents: [
      {
        role: "user",
        parts: [{ text: params.prompt }],
      },
    ],
  };
  if (params.systemPrompt) {
    upstreamBody.systemInstruction = {
      parts: [{ text: params.systemPrompt }],
    };
  }
  if (params.temperature !== null) {
    upstreamBody.generationConfig = {
      temperature: params.temperature,
    };
  }

  let upstreamRes: Response;
  try {
    upstreamRes = await env.AI.gateway(gatewayId).run(
      {
        provider: "google-ai-studio",
        endpoint: `v1beta/models/${encodeURIComponent(params.model)}:generateContent`,
        headers: {
          "Content-Type": "application/json",
        },
        query: upstreamBody,
      },
      {
        ...(extraHeaders ? { extraHeaders } : {}),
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
    const detail = parsed?.error?.message || `Upstream Gemini request failed (${upstreamRes.status})`;
    return {
      ok: false,
      status: upstreamRes.status === 429 ? 429 : 502,
      error: detail,
    };
  }

  const parts = parsed?.candidates?.[0]?.content?.parts ?? [];
  const text = parts
    .map((p) => (typeof p.text === "string" ? p.text : ""))
    .join("");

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
