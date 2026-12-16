import { Hono } from "hono";
import { z } from "zod";
import { aiProviderSchema, temperatureSchema, type AiProvider } from "../../ai/providers/types";
import { requireAdmin, requireAnyRole, type AppEnv } from "../../auth/middleware";
import { paginateQuery, validatePagination } from "../../pagination";
import { logEvent, unixNow } from "../../utils";
import {
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullablePreservedString,
  validateJson,
} from "../../validation";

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

const createAiStageSchema = z.object({
  name: nonEmptyTrimmedString(MAX_NAME_LENGTH),
  provider: aiProviderSchema,
  model_name: nonEmptyTrimmedString(MAX_MODEL_LENGTH),
  system_prompt: optionalNullablePreservedString(),
  user_prompt_template: z
    .string()
    .refine((v) => v.trim().length > 0, "Must be a non-empty string"),
  temperature: nullishDefault(temperatureSchema, DEFAULT_TEMPERATURE),
});

export const aiStageRoutes = new Hono<AppEnv>();

aiStageRoutes.post("/", requireAdmin, validateJson(createAiStageSchema), async (c) => {
  const {
    name,
    provider,
    model_name: modelName,
    system_prompt: systemPrompt,
    user_prompt_template: userPromptTemplate,
    temperature,
  } = c.req.valid("json");

  const id = crypto.randomUUID();
  const nowSec = unixNow();

  await c.env.DB.prepare(
    `INSERT INTO ai_stages (id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
  )
    .bind(id, name, provider, modelName, systemPrompt, userPromptTemplate, temperature, nowSec)
    .run();

  logEvent("ai_stage_created", {
    stageId: id,
    name,
    provider,
    modelName,
    actor: c.get("auth").name,
  });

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

aiStageRoutes.get("/", requireAnyRole, validatePagination, async (c) => {
  const pagination = c.req.valid("query");
  const { items: stages, pagination: meta } = await paginateQuery<AiStageRow>(c.env.DB, {
    countStmt: c.env.DB.prepare("SELECT COUNT(*) AS total FROM ai_stages"),
    itemsStmt: c.env.DB.prepare(
      `SELECT id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at
       FROM ai_stages
       ORDER BY created_at DESC, id ASC
       LIMIT ? OFFSET ?`,
    ).bind(pagination.limit, pagination.offset),
    pagination,
  });

  return c.json({
    stages,
    pagination: meta,
  });
});
