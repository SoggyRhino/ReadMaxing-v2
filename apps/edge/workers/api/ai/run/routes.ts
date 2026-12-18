import { Hono } from "hono";
import type { Context } from "hono";
import { z } from "zod";
import { sha256Hex } from "../../auth/crypto";
import { requireAnyRole, type AppEnv } from "../../auth/middleware";
import { logError, logEvent, unixNow } from "../../utils";
import {
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullablePreservedString,
  validateJson,
} from "../../validation";
import { generateWithProvider } from "../providers";
import type { AiProvider } from "../providers/types";

interface AiStageRow {
  id: string;
  name: string;
  provider: AiProvider;
  model_name: string;
  system_prompt: string | null;
  user_prompt_template: string;
  temperature: number | null;
}

interface CacheRow {
  output_content: string;
}

const aiRunSchema = z.object({
  ai_stage_id: nonEmptyTrimmedString(),
  novel_id: nonEmptyTrimmedString(),
  text: z.string().refine((v) => v.trim().length > 0, "Must be a non-empty string"),
  chapter_title: optionalNullablePreservedString(),
  bypass_cache: nullishDefault(z.boolean(), false),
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

async function scheduleBackgroundWork(c: Context<AppEnv>, work: Promise<unknown>): Promise<void> {
  try {
    c.executionCtx.waitUntil(work);
  } catch {
    await work;
  }
}

export const aiRunRoutes = new Hono<AppEnv>();

aiRunRoutes.post("/", requireAnyRole, validateJson(aiRunSchema), async (c) => {
  const {
    ai_stage_id: aiStageId,
    novel_id: novelId,
    text,
    chapter_title: chapterTitle,
    bypass_cache: bypassCache,
  } = c.req.valid("json");

  const [stageRes, novelRes] = await c.env.DB.batch([
    c.env.DB.prepare(
      `SELECT id, name, provider, model_name, system_prompt, user_prompt_template, temperature
       FROM ai_stages
       WHERE id = ?
       LIMIT 1`,
    ).bind(aiStageId),
    c.env.DB.prepare("SELECT id FROM novels WHERE id = ? LIMIT 1").bind(novelId),
  ]);

  const stage = stageRes.results[0] as AiStageRow | undefined;
  if (!stage) {
    return c.json({ error: "AI stage not found" }, 404);
  }
  if (novelRes.results.length === 0) {
    return c.json({ error: "Novel not found" }, 404);
  }

  const prompt = renderPromptTemplate(stage.user_prompt_template, text, chapterTitle);
  const inputHash = await sha256Hex(prompt);
  const nowSec = unixNow();
  const actor = c.get("auth").name;

  if (!bypassCache) {
    const cached = await c.env.DB.prepare(
      `SELECT output_content
       FROM ai_artifact_cache
       WHERE ai_stage_id = ? AND input_hash = ?
       LIMIT 1`,
    )
      .bind(aiStageId, inputHash)
      .first<CacheRow>();

    if (cached) {
      const touchPromise = c.env.DB.prepare(
        `UPDATE ai_artifact_cache
         SET last_accessed_at = ?
         WHERE ai_stage_id = ? AND input_hash = ?`,
      )
        .bind(nowSec, aiStageId, inputHash)
        .run()
        .catch((err) => {
          logError("ai_cache_touch_failed", {
            aiStageId,
            inputHash,
            error: err instanceof Error ? err.message : String(err),
          });
        });
      await scheduleBackgroundWork(c, touchPromise);

      logEvent("ai_stage_run", {
        aiStageId,
        novelId,
        provider: stage.provider,
        model: stage.model_name,
        cached: true,
        inputHash,
        actor,
      });

      return c.json({
        text: cached.output_content,
        cached: true,
        input_hash: inputHash,
        provider: stage.provider,
        model: stage.model_name,
        usage: {
          input_tokens: null,
          output_tokens: null,
        },
      });
    }
  }

  const outcome = await generateWithProvider(c.env, stage.provider, {
    model: stage.model_name,
    prompt,
    systemPrompt: stage.system_prompt,
    temperature: stage.temperature,
  });

  if (!outcome.ok) {
    return c.json({ error: outcome.error }, outcome.status);
  }

  if (outcome.data.text.trim().length === 0) {
    return c.json({ error: "AI provider returned empty output" }, 502);
  }

  const storedAt = unixNow();
  await c.env.DB.prepare(
    `INSERT INTO ai_artifact_cache (
       ai_stage_id, input_hash, novel_id, output_content, created_at, last_accessed_at
     ) VALUES (?, ?, ?, ?, ?, ?)
     ON CONFLICT(ai_stage_id, input_hash) DO UPDATE SET
       novel_id = excluded.novel_id,
       output_content = excluded.output_content,
       last_accessed_at = excluded.last_accessed_at`,
  )
    .bind(aiStageId, inputHash, novelId, outcome.data.text, storedAt, storedAt)
    .run();

  logEvent("ai_stage_run", {
    aiStageId,
    novelId,
    provider: outcome.data.provider,
    model: outcome.data.model,
    cached: false,
    inputHash,
    inputTokens: outcome.data.usage.input_tokens,
    outputTokens: outcome.data.usage.output_tokens,
    actor,
  });

  return c.json({
    ...outcome.data,
    cached: false,
    input_hash: inputHash,
  });
});
