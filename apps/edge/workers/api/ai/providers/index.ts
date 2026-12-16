import { generateWithCloudflare } from "./cloudflare";
import { generateWithGemini } from "./gemini";
import type { AiGenerateOutcome, AiGenerateParams, AiProvider } from "./types";

export function generateWithProvider(
  env: ApiEnv,
  provider: AiProvider,
  params: AiGenerateParams,
): Promise<AiGenerateOutcome> {
  return provider === "gemini"
    ? generateWithGemini(env, params)
    : generateWithCloudflare(env, params);
}
