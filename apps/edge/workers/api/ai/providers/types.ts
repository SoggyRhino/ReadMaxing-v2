export type AiProvider = "gemini" | "cloudflare";

export const DEFAULT_MODELS: Record<AiProvider, string> = {
  gemini: "gemini-2.5-flash",
  cloudflare: "@cf/meta/llama-3.1-8b-instruct-fast",
};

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
