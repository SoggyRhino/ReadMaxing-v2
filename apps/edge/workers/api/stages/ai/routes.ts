import { Hono } from "hono";
import { z } from "zod";
import { isAiProviderEnabled } from "../../ai/catalog";
import {
  aiProviderSchema,
  temperatureSchema,
  validateProviderTemperature,
} from "../../ai/providers";
import { requireAdmin, requireAnyRole, type AppEnv } from "../../auth/middleware";
import { paginateQuery, validatePagination } from "../../pagination";
import { logEvent, unixNow } from "../../utils";
import {
  idParam,
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullablePreservedString,
  validateJson,
} from "../../validation";
import type { AiStageRow } from "../formatters";

const MAX_NAME_LENGTH = 200;
const MAX_MODEL_LENGTH = 200;
const DEFAULT_TEMPERATURE = 0.2;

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

const patchAiStageSchema = z
  .object({
    name: nonEmptyTrimmedString(MAX_NAME_LENGTH).optional(),
    provider: aiProviderSchema.optional(),
    model_name: nonEmptyTrimmedString(MAX_MODEL_LENGTH).optional(),
    system_prompt: z
      .string()
      .nullable()
      .transform((v) => (v && v.trim().length > 0 ? v : null))
      .optional(),
    user_prompt_template: z
      .string()
      .refine((v) => v.trim().length > 0, "Must be a non-empty string")
      .optional(),
    temperature: temperatureSchema.nullable().optional(),
  })
  .refine(
    (data) =>
      data.name !== undefined ||
      data.provider !== undefined ||
      data.model_name !== undefined ||
      data.system_prompt !== undefined ||
      data.user_prompt_template !== undefined ||
      data.temperature !== undefined,
    "At least one field ('name', 'provider', 'model_name', 'system_prompt', 'user_prompt_template', 'temperature') is required",
  );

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

  const tempError = validateProviderTemperature(provider, temperature);
  if (tempError) {
    return c.json({ error: tempError }, 400);
  }

  if (!(await isAiProviderEnabled(c.env.DB, provider))) {
    return c.json({ error: `AI provider '${provider}' is currently disabled` }, 400);
  }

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

aiStageRoutes.patch(
  "/:id",
  requireAdmin,
  idParam("AI stage not found"),
  validateJson(patchAiStageSchema),
  async (c) => {
    const stageId = c.get("resourceId");
    const patch = c.req.valid("json");

    const existing = await c.env.DB.prepare(
      `SELECT id, name, provider, model_name, system_prompt, user_prompt_template, temperature, created_at
       FROM ai_stages
       WHERE id = ?
       LIMIT 1`,
    )
      .bind(stageId)
      .first<AiStageRow>();

    if (!existing) {
      return c.json({ error: "AI stage not found" }, 404);
    }

    const nextName = patch.name ?? existing.name;
    const nextProvider = patch.provider ?? existing.provider;
    const nextModelName = patch.model_name ?? existing.model_name;
    const nextSystemPrompt =
      patch.system_prompt !== undefined ? patch.system_prompt : existing.system_prompt;
    const nextUserPromptTemplate = patch.user_prompt_template ?? existing.user_prompt_template;
    const nextTemperature =
      patch.temperature !== undefined ? patch.temperature : existing.temperature;

    const tempError = validateProviderTemperature(nextProvider, nextTemperature);
    if (tempError) {
      return c.json({ error: tempError }, 400);
    }

    if (patch.provider !== undefined && !(await isAiProviderEnabled(c.env.DB, nextProvider))) {
      return c.json({ error: `AI provider '${nextProvider}' is currently disabled` }, 400);
    }

    const generationChanged =
      nextProvider !== existing.provider ||
      nextModelName !== existing.model_name ||
      nextSystemPrompt !== existing.system_prompt ||
      nextUserPromptTemplate !== existing.user_prompt_template ||
      nextTemperature !== existing.temperature;

    const updateStmt = c.env.DB.prepare(
      `UPDATE ai_stages
       SET name = ?, provider = ?, model_name = ?, system_prompt = ?,
           user_prompt_template = ?, temperature = ?
       WHERE id = ?`,
    ).bind(
      nextName,
      nextProvider,
      nextModelName,
      nextSystemPrompt,
      nextUserPromptTemplate,
      nextTemperature,
      stageId,
    );

    if (generationChanged) {
      await c.env.DB.batch([
        updateStmt,
        c.env.DB.prepare("DELETE FROM ai_artifact_cache WHERE ai_stage_id = ?").bind(stageId),
      ]);
    } else {
      await updateStmt.run();
    }

    logEvent("ai_stage_updated", {
      stageId,
      name: nextName,
      provider: nextProvider,
      modelName: nextModelName,
      cacheInvalidated: generationChanged,
      actor: c.get("auth").name,
    });

    return c.json({
      id: existing.id,
      name: nextName,
      provider: nextProvider,
      model_name: nextModelName,
      system_prompt: nextSystemPrompt,
      user_prompt_template: nextUserPromptTemplate,
      temperature: nextTemperature,
      created_at: existing.created_at,
    });
  },
);

aiStageRoutes.delete("/:id", requireAdmin, idParam("AI stage not found"), async (c) => {
  const stageId = c.get("resourceId");

  const [stageRes, refRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT id FROM ai_stages WHERE id = ? LIMIT 1").bind(stageId),
    c.env.DB.prepare(
      "SELECT COUNT(*) AS total FROM pipeline_steps WHERE ai_stage_id = ?",
    ).bind(stageId),
  ]);

  if (stageRes.results.length === 0) {
    return c.json({ error: "AI stage not found" }, 404);
  }

  const refCount = Number(((refRes.results[0] as { total: number } | undefined)?.total) ?? 0);
  if (refCount > 0) {
    return c.json(
      { error: `AI stage is referenced by ${refCount} pipeline step(s); delete those pipelines first` },
      409,
    );
  }

  await c.env.DB.prepare("DELETE FROM ai_stages WHERE id = ?").bind(stageId).run();

  logEvent("ai_stage_deleted", {
    stageId,
    actor: c.get("auth").name,
  });

  return c.json({ deleted: true, id: stageId });
});
