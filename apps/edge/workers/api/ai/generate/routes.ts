import { Hono } from "hono";
import { z } from "zod";
import { requireAnyRole, type AppEnv } from "../../auth/middleware";
import { logEvent } from "../../utils";
import {
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullablePreservedString,
  validateJson,
} from "../../validation";
import { generateWithCloudflare } from "../providers/cloudflare";
import { generateWithGemini } from "../providers/gemini";
import { aiProviderSchema, temperatureSchema } from "../providers/types";

const MAX_MODEL_LENGTH = 200;

const aiGenerateSchema = z.object({
  provider: aiProviderSchema,
  model: nonEmptyTrimmedString(MAX_MODEL_LENGTH),
  prompt: z.string().refine((v) => v.trim().length > 0, "Must be a non-empty string"),
  system_prompt: optionalNullablePreservedString(),
  temperature: nullishDefault(temperatureSchema, null),
});

export const aiGenerateRoutes = new Hono<AppEnv>();

aiGenerateRoutes.post("/", requireAnyRole, validateJson(aiGenerateSchema), async (c) => {
  const {
    provider,
    model,
    prompt,
    system_prompt: systemPrompt,
    temperature,
  } = c.req.valid("json");

  const outcome =
    provider === "gemini"
      ? await generateWithGemini(c.env, { model, prompt, systemPrompt, temperature })
      : await generateWithCloudflare(c.env, { model, prompt, systemPrompt, temperature });

  if (!outcome.ok) {
    return c.json({ error: outcome.error }, outcome.status);
  }

  logEvent("ai_generate", {
    provider,
    model,
    inputTokens: outcome.data.usage.input_tokens,
    outputTokens: outcome.data.usage.output_tokens,
    actor: c.get("auth").name,
  });

  return c.json(outcome.data);
});
