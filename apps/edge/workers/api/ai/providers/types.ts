export type AiProvider = "gemini" | "cloudflare";

export function parseProvider(input: unknown): AiProvider | null {
  if (typeof input !== "string") return null;
  const normalized = input.trim().toLowerCase();
  if (normalized === "gemini" || normalized === "cloudflare") {
    return normalized;
  }
  return null;
}

export function isValidTemperature(value: unknown): value is number {
  return typeof value === "number" && Number.isFinite(value) && value >= 0 && value <= 2;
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
