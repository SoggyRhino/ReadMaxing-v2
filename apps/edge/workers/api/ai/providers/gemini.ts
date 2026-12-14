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

export async function generateWithGemini(
  env: ApiEnv,
  params: AiGenerateParams,
): Promise<AiGenerateOutcome> {
  const accountId = env.CF_ACCOUNT_ID?.trim();
  const gatewayId = env.AI_GATEWAY_ID?.trim();
  if (!accountId || !gatewayId) {
    return {
      ok: false,
      status: 503,
      error: "AI Gateway is not configured (missing CF_ACCOUNT_ID or AI_GATEWAY_ID)",
    };
  }

  const url =
    `https://gateway.ai.cloudflare.com/v1/${encodeURIComponent(accountId)}/` +
    `${encodeURIComponent(gatewayId)}/google-ai-studio/v1beta/models/` +
    `${encodeURIComponent(params.model)}:generateContent`;

  const headers: Record<string, string> = {
    "Content-Type": "application/json",
  };
  const aigToken = env.CF_AIG_TOKEN?.trim();
  if (aigToken) {
    headers["cf-aig-authorization"] = `Bearer ${aigToken}`;
  }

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

  const upstreamRes = await fetch(url, {
    method: "POST",
    headers,
    body: JSON.stringify(upstreamBody),
  });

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

  return {
    ok: true,
    data: {
      text,
      provider: "gemini",
      model: params.model,
      usage: {
        input_tokens:
          typeof parsed?.usageMetadata?.promptTokenCount === "number"
            ? parsed!.usageMetadata.promptTokenCount
            : null,
        output_tokens:
          typeof parsed?.usageMetadata?.candidatesTokenCount === "number"
            ? parsed!.usageMetadata.candidatesTokenCount
            : null,
      },
    },
  };
}
