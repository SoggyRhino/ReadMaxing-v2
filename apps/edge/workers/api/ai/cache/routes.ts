import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, type AppEnv } from "../../auth/middleware";
import { logEvent } from "../../utils";
import { nonEmptyTrimmedString, validateQuery } from "../../validation";

const clearCacheQuerySchema = z
  .object({
    novel_id: nonEmptyTrimmedString().optional(),
    ai_stage_id: nonEmptyTrimmedString().optional(),
  })
  .refine(
    (q) => q.novel_id !== undefined || q.ai_stage_id !== undefined,
    "At least one of 'novel_id' or 'ai_stage_id' is required",
  );

export const aiCacheRoutes = new Hono<AppEnv>();

aiCacheRoutes.delete("/", requireAdmin, validateQuery(clearCacheQuerySchema), async (c) => {
  const { novel_id: novelId, ai_stage_id: aiStageId } = c.req.valid("query");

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

  const res = await c.env.DB.prepare(
    `DELETE FROM ai_artifact_cache WHERE ${conditions.join(" AND ")}`,
  )
    .bind(...params)
    .run();

  const deletedCount = Number(res.meta?.changes ?? 0);

  logEvent("ai_cache_cleared", {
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
