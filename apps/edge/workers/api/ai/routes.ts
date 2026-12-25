import { Hono } from "hono";
import { z } from "zod";
import { sha256Hex } from "../auth/crypto";
import { requireAdmin, requireAnyRole, type AppEnv } from "../auth/middleware";
import { assertEntitiesExist } from "../db";
import { isUniqueConstraintError, logError, logEvent, unixNow, waitUntilSafe } from "../utils";
import {
  booleanQuerySchema,
  idParam,
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullablePreservedString,
  optionalNullableTrimmedString,
  validateJson,
  validateQuery,
} from "../validation";
import { getAiProvider, isAiProviderEnabled, listAiProviders } from "./catalog";
import {
  aiProviderSchema,
  generateWithProvider,
  temperatureSchema,
  validateProviderTemperature,
  type AiProvider,
} from "./providers";

const MAX_MODEL_LENGTH = 200;
const MAX_DISPLAY_NAME_LENGTH = 200;

interface AiStageRow {
  id: string;
  name: string;
  provider: AiProvider;
  model_name: string;
  system_prompt: string | null;
  user_prompt_template: string;
  temperature: number | null;
}

interface AiUsageEventInput {
  endpoint: "run" | "generate";
  provider: string;
  model: string;
  aiStageId: string | null;
  novelId: string | null;
  cached: boolean;
  status: "ok" | "error";
  inputTokens: number | null;
  outputTokens: number | null;
  latencyMs: number;
  actor: string;
  createdAt: number;
}

function buildAiUsageStmt(db: D1Database, ev: AiUsageEventInput): D1PreparedStatement {
  return db
    .prepare(
      `INSERT INTO ai_usage_events (
         id, endpoint, provider, model, ai_stage_id, novel_id,
         cached, status, input_tokens, output_tokens, latency_ms, actor, created_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
    .bind(
      crypto.randomUUID(),
      ev.endpoint,
      ev.provider,
      ev.model,
      ev.aiStageId,
      ev.novelId,
      ev.cached ? 1 : 0,
      ev.status,
      ev.inputTokens,
      ev.outputTokens,
      ev.latencyMs,
      ev.actor,
      ev.createdAt,
    );
}

function recordAiUsageAsync(db: D1Database, ev: AiUsageEventInput): Promise<void> {
  return buildAiUsageStmt(db, ev)
    .run()
    .then(() => undefined)
    .catch((err) => {
      logError("ai_usage_event_insert_failed", {
        endpoint: ev.endpoint,
        provider: ev.provider,
        model: ev.model,
        error: err instanceof Error ? err.message : String(err),
      });
    });
}

const aiGenerateSchema = z.object({
  provider: aiProviderSchema,
  model: nonEmptyTrimmedString(MAX_MODEL_LENGTH),
  prompt: z.string().refine((v) => v.trim().length > 0, "Must be a non-empty string"),
  system_prompt: optionalNullablePreservedString(),
  temperature: nullishDefault(temperatureSchema, null),
});

const aiRunSchema = z.object({
  ai_stage_id: nonEmptyTrimmedString(),
  novel_id: nonEmptyTrimmedString(),
  text: z.string().refine((v) => v.trim().length > 0, "Must be a non-empty string"),
  chapter_title: optionalNullablePreservedString(),
  bypass_cache: nullishDefault(z.boolean(), false),
});

const clearCacheQuerySchema = z
  .object({
    all: booleanQuerySchema,
    novel_id: nonEmptyTrimmedString().optional(),
    ai_stage_id: nonEmptyTrimmedString().optional(),
  })
  .refine(
    (q) => q.all || q.novel_id !== undefined || q.ai_stage_id !== undefined,
    "At least one of 'novel_id', 'ai_stage_id', or 'all=true' is required",
  );

const listProvidersQuerySchema = z.object({
  include_disabled: booleanQuerySchema,
});

const patchProviderSchema = z
  .object({
    enabled: z.boolean().optional(),
    display_name: nonEmptyTrimmedString(MAX_DISPLAY_NAME_LENGTH).optional(),
    sort_order: z.int().min(0).max(10_000).optional(),
  })
  .refine(
    (data) =>
      data.enabled !== undefined ||
      data.display_name !== undefined ||
      data.sort_order !== undefined,
    "At least one field ('enabled', 'display_name', 'sort_order') is required",
  );

const addProviderModelSchema = z.object({
  model_id: nonEmptyTrimmedString(MAX_MODEL_LENGTH),
  display_name: optionalNullableTrimmedString(MAX_DISPLAY_NAME_LENGTH),
  sort_order: nullishDefault(z.int().min(0).max(10_000), 100),
});

const deleteProviderModelQuerySchema = z.object({
  model_id: nonEmptyTrimmedString(MAX_MODEL_LENGTH),
});

export function renderPromptTemplate(
  template: string,
  text: string,
  chapterTitle: string | null,
): string {
  const title = chapterTitle ?? "";
  let hasTextPlaceholder = false;
  const rendered = template.replace(/\{\{(chapter_title|text)\}\}/g, (_match, key: string) => {
    if (key === "chapter_title") {
      return title;
    }
    hasTextPlaceholder = true;
    return text;
  });
  return hasTextPlaceholder ? rendered : `${rendered}\n\n${text}`;
}

export const aiRoutes = new Hono<AppEnv>();

aiRoutes.get("/providers", requireAnyRole, validateQuery(listProvidersQuerySchema), async (c) => {
  const { include_disabled: includeDisabled } = c.req.valid("query");
  if (includeDisabled && c.get("auth").role !== "ADMIN") {
    return c.json({ error: "Forbidden" }, 403);
  }

  const providers = await listAiProviders(c.env.DB, { includeDisabled });
  return c.json({ providers });
});

aiRoutes.patch(
  "/providers/:id",
  requireAdmin,
  idParam("AI provider not found"),
  validateJson(patchProviderSchema),
  async (c) => {
    const rawId = c.get("resourceId");
    const parsedId = aiProviderSchema.safeParse(rawId);
    if (!parsedId.success) {
      return c.json({ error: "AI provider not found" }, 404);
    }

    const providerId = parsedId.data;
    const patch = c.req.valid("json");
    const existing = await c.env.DB.prepare(
      `SELECT id, display_name, enabled, sort_order
       FROM ai_providers
       WHERE id = ?
       LIMIT 1`,
    )
      .bind(providerId)
      .first<{ id: AiProvider; display_name: string; enabled: number; sort_order: number }>();

    if (!existing) {
      return c.json({ error: "AI provider not found" }, 404);
    }

    const nextEnabled = patch.enabled !== undefined ? (patch.enabled ? 1 : 0) : existing.enabled;
    const nextDisplayName = patch.display_name ?? existing.display_name;
    const nextSortOrder = patch.sort_order ?? existing.sort_order;
    const nowSec = unixNow();

    await c.env.DB.prepare(
      `UPDATE ai_providers
       SET enabled = ?, display_name = ?, sort_order = ?, updated_at = ?
       WHERE id = ?`,
    )
      .bind(nextEnabled, nextDisplayName, nextSortOrder, nowSec, providerId)
      .run();

    logEvent("ai_provider_updated", {
      providerId,
      enabled: nextEnabled === 1,
      displayName: nextDisplayName,
      actor: c.get("auth").name,
    });

    const updated = await getAiProvider(c.env.DB, providerId);
    return c.json(updated);
  },
);

aiRoutes.post(
  "/providers/:id/models",
  requireAdmin,
  idParam("AI provider not found"),
  validateJson(addProviderModelSchema),
  async (c) => {
    const rawId = c.get("resourceId");
    const parsedId = aiProviderSchema.safeParse(rawId);
    if (!parsedId.success) {
      return c.json({ error: "AI provider not found" }, 404);
    }

    const providerId = parsedId.data;
    const exists = await c.env.DB.prepare("SELECT id FROM ai_providers WHERE id = ? LIMIT 1")
      .bind(providerId)
      .first<{ id: string }>();
    if (!exists) {
      return c.json({ error: "AI provider not found" }, 404);
    }

    const { model_id: modelId, display_name: displayName, sort_order: sortOrder } = c.req.valid("json");
    const nowSec = unixNow();

    try {
      await c.env.DB.prepare(
        `INSERT INTO ai_provider_models (provider_id, model_id, display_name, sort_order, created_at)
         VALUES (?, ?, ?, ?, ?)`,
      )
        .bind(providerId, modelId, displayName, sortOrder, nowSec)
        .run();
    } catch (err) {
      if (isUniqueConstraintError(err)) {
        return c.json(
          { error: `Model '${modelId}' already exists for provider '${providerId}'` },
          409,
        );
      }
      throw err;
    }

    logEvent("ai_provider_model_added", {
      providerId,
      modelId,
      displayName,
      actor: c.get("auth").name,
    });

    return c.json(
      {
        provider_id: providerId,
        id: modelId,
        display_name: displayName,
      },
      201,
    );
  },
);

aiRoutes.delete(
  "/providers/:id/models",
  requireAdmin,
  idParam("AI provider not found"),
  validateQuery(deleteProviderModelQuerySchema),
  async (c) => {
    const rawId = c.get("resourceId");
    const parsedId = aiProviderSchema.safeParse(rawId);
    if (!parsedId.success) {
      return c.json({ error: "AI provider not found" }, 404);
    }

    const providerId = parsedId.data;
    const { model_id: modelId } = c.req.valid("query");

    const exists = await c.env.DB.prepare("SELECT id FROM ai_providers WHERE id = ? LIMIT 1")
      .bind(providerId)
      .first<{ id: string }>();
    if (!exists) {
      return c.json({ error: "AI provider not found" }, 404);
    }

    const res = await c.env.DB.prepare(
      "DELETE FROM ai_provider_models WHERE provider_id = ? AND model_id = ?",
    )
      .bind(providerId, modelId)
      .run();

    const deletedCount = Number(res.meta?.changes ?? 0);
    if (deletedCount === 0) {
      return c.json({ error: "AI model not found" }, 404);
    }

    logEvent("ai_provider_model_deleted", {
      providerId,
      modelId,
      actor: c.get("auth").name,
    });

    return c.json({
      deleted: true,
      provider_id: providerId,
      model_id: modelId,
    });
  },
);

aiRoutes.post("/generate", requireAnyRole, validateJson(aiGenerateSchema), async (c) => {
  const {
    provider,
    model,
    prompt,
    system_prompt: systemPrompt,
    temperature,
  } = c.req.valid("json");
  const actor = c.get("auth").name;
  const startMs = Date.now();

  const tempError = validateProviderTemperature(provider, temperature);
  if (tempError) {
    return c.json({ error: tempError }, 400);
  }

  if (!(await isAiProviderEnabled(c.env.DB, provider))) {
    return c.json({ error: `AI provider '${provider}' is currently disabled` }, 503);
  }

  const outcome = await generateWithProvider(c.env, provider, {
    model,
    prompt,
    systemPrompt,
    temperature,
  });
  const latencyMs = Math.max(0, Date.now() - startMs);
  const nowSec = unixNow();

  if (!outcome.ok) {
    await waitUntilSafe(
      c,
      recordAiUsageAsync(c.env.DB, {
        endpoint: "generate",
        provider,
        model,
        aiStageId: null,
        novelId: null,
        cached: false,
        status: "error",
        inputTokens: null,
        outputTokens: null,
        latencyMs,
        actor,
        createdAt: nowSec,
      }),
    );
    return c.json({ error: outcome.error }, outcome.status);
  }

  await waitUntilSafe(
    c,
    recordAiUsageAsync(c.env.DB, {
      endpoint: "generate",
      provider: outcome.data.provider,
      model: outcome.data.model,
      aiStageId: null,
      novelId: null,
      cached: false,
      status: "ok",
      inputTokens: outcome.data.usage.input_tokens,
      outputTokens: outcome.data.usage.output_tokens,
      latencyMs,
      actor,
      createdAt: nowSec,
    }),
  );

  logEvent("ai_generate", {
    provider,
    model,
    inputTokens: outcome.data.usage.input_tokens,
    outputTokens: outcome.data.usage.output_tokens,
    latencyMs,
    actor,
  });

  return c.json(outcome.data);
});

aiRoutes.post("/run", requireAnyRole, validateJson(aiRunSchema), async (c) => {
  const {
    ai_stage_id: aiStageId,
    novel_id: novelId,
    text,
    chapter_title: chapterTitle,
    bypass_cache: bypassCache,
  } = c.req.valid("json");

  const check = await assertEntitiesExist(c.env.DB, [
    {
      statement: c.env.DB.prepare(
        `SELECT id, name, provider, model_name, system_prompt, user_prompt_template, temperature
         FROM ai_stages
         WHERE id = ?
         LIMIT 1`,
      ).bind(aiStageId),
      error: "AI stage not found",
    },
    {
      statement: c.env.DB.prepare("SELECT id FROM novels WHERE id = ? LIMIT 1").bind(novelId),
      error: "Novel not found",
    },
  ]);

  if (!check.ok) {
    return c.json({ error: check.error }, check.status);
  }

  const stage = check.results[0].results[0] as AiStageRow;
  const prompt = renderPromptTemplate(stage.user_prompt_template, text, chapterTitle);
  const inputHash = await sha256Hex(prompt);
  const nowSec = unixNow();
  const actor = c.get("auth").name;

  if (!bypassCache) {
    const cacheStartMs = Date.now();
    const cached = await c.env.DB.prepare(
      `SELECT output_content
       FROM ai_artifact_cache
       WHERE ai_stage_id = ? AND input_hash = ?
       LIMIT 1`,
    )
      .bind(aiStageId, inputHash)
      .first<{ output_content: string }>();

    if (cached) {
      const cacheLatencyMs = Math.max(0, Date.now() - cacheStartMs);
      const touchAndLogPromise = c.env.DB.batch([
        c.env.DB.prepare(
          `UPDATE ai_artifact_cache
           SET last_accessed_at = ?
           WHERE ai_stage_id = ? AND input_hash = ?`,
        ).bind(nowSec, aiStageId, inputHash),
        buildAiUsageStmt(c.env.DB, {
          endpoint: "run",
          provider: stage.provider,
          model: stage.model_name,
          aiStageId,
          novelId,
          cached: true,
          status: "ok",
          inputTokens: null,
          outputTokens: null,
          latencyMs: cacheLatencyMs,
          actor,
          createdAt: nowSec,
        }),
      ]).catch((err) => {
        logError("ai_cache_touch_failed", {
          aiStageId,
          inputHash,
          error: err instanceof Error ? err.message : String(err),
        });
      });
      await waitUntilSafe(c, touchAndLogPromise);

      logEvent("ai_stage_run", {
        aiStageId,
        novelId,
        provider: stage.provider,
        model: stage.model_name,
        cached: true,
        inputHash,
        latencyMs: cacheLatencyMs,
        actor,
      });

      return c.json({
        text: cached.output_content,
        cached: true,
        input_hash: inputHash,
        provider: stage.provider,
        model: stage.model_name,
        usage: { input_tokens: null, output_tokens: null },
      });
    }
  }

  if (!(await isAiProviderEnabled(c.env.DB, stage.provider))) {
    return c.json({ error: `AI provider '${stage.provider}' is currently disabled` }, 503);
  }

  const startMs = Date.now();
  const outcome = await generateWithProvider(c.env, stage.provider, {
    model: stage.model_name,
    prompt,
    systemPrompt: stage.system_prompt,
    temperature: stage.temperature,
  });
  const latencyMs = Math.max(0, Date.now() - startMs);

  if (!outcome.ok) {
    await waitUntilSafe(
      c,
      recordAiUsageAsync(c.env.DB, {
        endpoint: "run",
        provider: stage.provider,
        model: stage.model_name,
        aiStageId,
        novelId,
        cached: false,
        status: "error",
        inputTokens: null,
        outputTokens: null,
        latencyMs,
        actor,
        createdAt: unixNow(),
      }),
    );
    return c.json({ error: outcome.error }, outcome.status);
  }

  if (outcome.data.text.trim().length === 0) {
    await waitUntilSafe(
      c,
      recordAiUsageAsync(c.env.DB, {
        endpoint: "run",
        provider: outcome.data.provider,
        model: outcome.data.model,
        aiStageId,
        novelId,
        cached: false,
        status: "error",
        inputTokens: outcome.data.usage.input_tokens,
        outputTokens: outcome.data.usage.output_tokens,
        latencyMs,
        actor,
        createdAt: unixNow(),
      }),
    );
    return c.json({ error: "AI provider returned empty output" }, 502);
  }

  const storedAt = unixNow();
  await c.env.DB.batch([
    c.env.DB.prepare(
      `INSERT INTO ai_artifact_cache (
         ai_stage_id, input_hash, novel_id, output_content, created_at, last_accessed_at
       ) VALUES (?, ?, ?, ?, ?, ?)
       ON CONFLICT(ai_stage_id, input_hash) DO UPDATE SET
         novel_id = excluded.novel_id,
         output_content = excluded.output_content,
         last_accessed_at = excluded.last_accessed_at`,
    ).bind(aiStageId, inputHash, novelId, outcome.data.text, storedAt, storedAt),
    buildAiUsageStmt(c.env.DB, {
      endpoint: "run",
      provider: outcome.data.provider,
      model: outcome.data.model,
      aiStageId,
      novelId,
      cached: false,
      status: "ok",
      inputTokens: outcome.data.usage.input_tokens,
      outputTokens: outcome.data.usage.output_tokens,
      latencyMs,
      actor,
      createdAt: storedAt,
    }),
  ]);

  logEvent("ai_stage_run", {
    aiStageId,
    novelId,
    provider: outcome.data.provider,
    model: outcome.data.model,
    cached: false,
    inputHash,
    inputTokens: outcome.data.usage.input_tokens,
    outputTokens: outcome.data.usage.output_tokens,
    latencyMs,
    actor,
  });

  return c.json({
    ...outcome.data,
    cached: false,
    input_hash: inputHash,
  });
});

aiRoutes.delete("/cache", requireAdmin, validateQuery(clearCacheQuerySchema), async (c) => {
  const { all, novel_id: novelId, ai_stage_id: aiStageId } = c.req.valid("query");

  let res: D1Result;
  if (all && novelId === undefined && aiStageId === undefined) {
    res = await c.env.DB.prepare("DELETE FROM ai_artifact_cache").run();
  } else {
    const conditions: string[] = [];
    const params: string[] = [];
    if (novelId !== undefined) {
      conditions.push("novel_id = ?");
      params.push(novelId);
    }
    if (aiStageId !== undefined) {
      conditions.push("ai_stage_id = ?");
      params.push(aiStageId);
    }
    res = await c.env.DB.prepare(
      `DELETE FROM ai_artifact_cache WHERE ${conditions.join(" AND ")}`,
    )
      .bind(...params)
      .run();
  }

  const deletedCount = Number(res.meta?.changes ?? 0);

  logEvent("ai_cache_cleared", {
    all,
    novelId: novelId ?? null,
    aiStageId: aiStageId ?? null,
    deletedCount,
    actor: c.get("auth").name,
  });

  return c.json({
    deleted: deletedCount,
    novel_id: novelId ?? null,
    ai_stage_id: aiStageId ?? null,
  });
});
