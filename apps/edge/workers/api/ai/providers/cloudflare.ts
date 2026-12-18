import type { AiGenerateOutcome, AiGenerateParams } from "./types";

interface CloudflareAiResponsePayload {
  response?: string;
  choices?: Array<{
    message?: {
      content?: string;
    };
  }>;
  usage?: {
    prompt_tokens?: number;
    completion_tokens?: number;
  };
}

const DEFAULT_MAX_TOKENS = 8192;

export async function generateWithCloudflare(
  env: ApiEnv,
  params: AiGenerateParams,
): Promise<AiGenerateOutcome> {
  if (!env.AI) {
    return {
      ok: false,
      status: 503,
      error: "Cloudflare AI binding is not configured",
    };
  }

  const messages: Array<{ role: "system" | "user"; content: string }> = [];
  if (params.systemPrompt) {
    messages.push({ role: "system", content: params.systemPrompt });
  }
  messages.push({ role: "user", content: params.prompt });

  const aiInput: Record<string, unknown> = {
    messages,
    max_tokens: DEFAULT_MAX_TOKENS,
  };
  if (params.temperature !== null) {
    aiInput.temperature = params.temperature;
  }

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
    const message = err instanceof Error ? err.message : String(err);
    return {
      ok: false,
      status: 502,
      error: `Cloudflare AI request failed: ${message}`,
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
