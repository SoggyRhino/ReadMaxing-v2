import { z } from "zod";
import { trimmedEnum } from "../../validation";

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
