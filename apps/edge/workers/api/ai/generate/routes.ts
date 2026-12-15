import { Hono } from "hono";
import type { Context } from "hono";
import { requireAuth, type AppEnv } from "../../auth/middleware";
import { generateWithCloudflare } from "../providers/cloudflare";
import { generateWithGemini } from "../providers/gemini";
import { isValidTemperature, parseProvider } from "../providers/types";

const MAX_MODEL_LENGTH = 200;

async function parseJsonObject(c: Context<AppEnv>): Promise<Record<string, unknown> | null> {
  try {
    const parsed: unknown = await c.req.json();
    if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
      return null;
    }
    return parsed as Record<string, unknown>;
  } catch {
    return null;
  }
}

export const aiGenerateRoutes = new Hono<AppEnv>();

aiGenerateRoutes.post("/", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  const provider = parseProvider(body.provider);
  if (!provider) {
    return c.json({ error: "Field 'provider' must be 'gemini' or 'cloudflare'" }, 400);
  }

  if (typeof body.model !== "string") {
    return c.json({ error: "Field 'model' is required" }, 400);
  }
  const model = body.model.trim();
  if (model.length === 0 || model.length > MAX_MODEL_LENGTH) {
    return c.json(
      { error: `Field 'model' must be between 1 and ${MAX_MODEL_LENGTH} characters` },
      400,
    );
  }

  if (typeof body.prompt !== "string" || body.prompt.trim().length === 0) {
    return c.json({ error: "Field 'prompt' must be a non-empty string" }, 400);
  }
  const prompt = body.prompt;

  if (body.system_prompt != null && typeof body.system_prompt !== "string") {
    return c.json({ error: "Field 'system_prompt' must be a string" }, 400);
  }
  const systemPrompt = body.system_prompt?.trim() ? body.system_prompt : null;

  if (body.temperature != null && !isValidTemperature(body.temperature)) {
    return c.json({ error: "Field 'temperature' must be a number between 0 and 2" }, 400);
  }
  const temperature = body.temperature ?? null;

  const outcome =
    provider === "gemini"
      ? await generateWithGemini(c.env, { model, prompt, systemPrompt, temperature })
      : await generateWithCloudflare(c.env, { model, prompt, systemPrompt, temperature });

  if (!outcome.ok) {
    return c.json({ error: outcome.error }, outcome.status);
  }

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "ai_generate",
      provider,
      model,
      inputTokens: outcome.data.usage.input_tokens,
      outputTokens: outcome.data.usage.output_tokens,
      actor: auth.name,
    }),
  );

  return c.json(outcome.data);
});
