import { Hono } from "hono";
import type { Context } from "hono";
import { isValidTemperature, parseProvider, type AiProvider } from "../../ai/providers/types";
import { requireAuth, type AppEnv } from "../../auth/middleware";
import { buildPaginationMeta, parsePagination } from "../../pagination";

const MAX_NAME_LENGTH = 200;
const MAX_MODEL_LENGTH = 200;
const DEFAULT_TEMPERATURE = 0.2;

interface AiStageRow {
  id: string;
  name: string;
  provider: AiProvider;
  model_name: string;
  system_prompt: string | null;
  user_prompt_template: string;
  temperature: number | null;
  created_at: number;
}

interface CountRow {
  total: number;
}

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

function formatAiStage(row: AiStageRow) {
  return {
    id: row.id,
    name: row.name,
    provider: row.provider,
    model_name: row.model_name,
    system_prompt: row.system_prompt,
    user_prompt_template: row.user_prompt_template,
    temperature: row.temperature,
    created_at: row.created_at,
  };
}

export const aiStageRoutes = new Hono<AppEnv>();

aiStageRoutes.post("/", requireAuth({ roles: ["ADMIN"] }), async (c) => {
  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (typeof body.name !== "string") {
    return c.json({ error: "Field 'name' is required" }, 400);
  }
  const name = body.name.trim();
  if (name.length === 0 || name.length > MAX_NAME_LENGTH) {
    return c.json(
      { error: `Field 'name' must be between 1 and ${MAX_NAME_LENGTH} characters` },
      400,
    );
  }

  const provider = parseProvider(body.provider);
  if (!provider) {
    return c.json({ error: "Field 'provider' must be 'gemini' or 'cloudflare'" }, 400);
  }

  if (typeof body.model_name !== "string") {
    return c.json({ error: "Field 'model_name' is required" }, 400);
  }
  const modelName = body.model_name.trim();
  if (modelName.length === 0 || modelName.length > MAX_MODEL_LENGTH) {
    return c.json(
      { error: `Field 'model_name' must be between 1 and ${MAX_MODEL_LENGTH} characters` },
      400,
    );
  }

  if (body.system_prompt != null && typeof body.system_prompt !== "string") {
    return c.json({ error: "Field 'system_prompt' must be a string" }, 400);
  }
  const systemPrompt = body.system_prompt?.trim() ? body.system_prompt : null;

  if (typeof body.user_prompt_template !== "string" || body.user_prompt_template.trim().length === 0) {
    return c.json({ error: "Field 'user_prompt_template' must be a non-empty string" }, 400);
  }
  const userPromptTemplate = body.user_prompt_template;

  if (body.temperature != null && !isValidTemperature(body.temperature)) {
    return c.json({ error: "Field 'temperature' must be a number between 0 and 2" }, 400);
  }
  const temperature = body.temperature ?? DEFAULT_TEMPERATURE;

  const id = crypto.randomUUID();
  const nowSec = Math.floor(Date.now() / 1000);

  await c.env.DB.prepare(
    `INSERT INTO ai_stages (id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
  )
    .bind(id, name, provider, modelName, systemPrompt, userPromptTemplate, temperature, nowSec)
    .run();

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "ai_stage_created",
      stageId: id,
      name,
      provider,
      modelName,
      actor: auth.name,
    }),
  );

  return c.json(
    {
      id,
      name,
      provider,
      model_name: modelName,
      system_prompt: systemPrompt,
      user_prompt_template: userPromptTemplate,
      temperature,
      created_at: nowSec,
    },
    201,
  );
});

aiStageRoutes.get("/", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const pagination = parsePagination(c);
  if (!pagination.ok) {
    return c.json({ error: pagination.error }, 400);
  }
  const { page, limit, offset } = pagination.value;

  const [countRes, stagesRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT COUNT(*) AS total FROM ai_stages"),
    c.env.DB.prepare(
      `SELECT id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at
       FROM ai_stages
       ORDER BY created_at DESC, id ASC
       LIMIT ? OFFSET ?`,
    ).bind(limit, offset),
  ]);

  const total = Number(((countRes.results[0] as CountRow | undefined)?.total) ?? 0);
  const stages = (stagesRes.results as AiStageRow[]).map(formatAiStage);

  return c.json({
    stages,
    pagination: buildPaginationMeta(page, limit, total),
  });
});
