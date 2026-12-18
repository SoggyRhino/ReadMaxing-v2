import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../auth/middleware";
import { chunkedInQuery } from "../db";
import { deleteR2Objects } from "../novels/routes";
import { paginateQuery, validatePagination } from "../pagination";
import { formatPipelineStep, type PipelineStepRow } from "../stages/formatters";
import { logEvent, unixNow } from "../utils";
import {
  idParam,
  nonEmptyTrimmedString,
  optionalNullableTrimmedString,
  stageTypeSchema,
  validateJson,
  type StageType,
} from "../validation";

const MAX_NAME_LENGTH = 200;
const MAX_DESCRIPTION_LENGTH = 500;
const MAX_STEPS = 50;

interface ValidatedStep {
  step_order: number;
  stage_type: StageType;
  stage_id: string;
}

interface PipelineSummaryRow {
  id: string;
  name: string;
  description: string | null;
  step_count: number;
  created_at: number;
}

interface PipelineRow {
  id: string;
  name: string;
  description: string | null;
  created_at: number;
}

const STAGE_TABLES: Record<StageType, string> = {
  REGEX: "regex_stages",
  AI: "ai_stages",
  TTS: "tts_stages",
};

const pipelineStepInputSchema = z.object({
  stage_type: stageTypeSchema,
  stage_id: nonEmptyTrimmedString(),
});

const createPipelineSchema = z
  .object({
    name: nonEmptyTrimmedString(MAX_NAME_LENGTH),
    description: optionalNullableTrimmedString(MAX_DESCRIPTION_LENGTH),
    steps: z.array(pipelineStepInputSchema).min(1).max(MAX_STEPS),
  })
  .superRefine((data, ctx) => {
    let seenTts = false;
    data.steps.forEach((step, idx) => {
      if (step.stage_type !== "TTS") return;
      if (seenTts) {
        ctx.addIssue({
          code: "custom",
          path: ["steps", idx, "stage_type"],
          message: "A pipeline can have at most one TTS stage",
        });
      } else if (idx !== data.steps.length - 1) {
        ctx.addIssue({
          code: "custom",
          path: ["steps", idx, "stage_type"],
          message: "TTS stage must be the final step in a pipeline",
        });
      }
      seenTts = true;
    });
  })
  .transform((data) => ({
    ...data,
    steps: data.steps.map<ValidatedStep>((step, idx) => ({
      step_order: idx + 1,
      stage_type: step.stage_type,
      stage_id: step.stage_id,
    })),
  }));

const patchPipelineSchema = z
  .object({
    name: nonEmptyTrimmedString(MAX_NAME_LENGTH).optional(),
    description: z
      .string()
      .trim()
      .max(MAX_DESCRIPTION_LENGTH)
      .nullable()
      .transform((v) => (v && v.length > 0 ? v : null))
      .optional(),
  })
  .refine(
    (data) => data.name !== undefined || data.description !== undefined,
    "At least one field ('name', 'description') is required",
  );

function formatPipelineSummary(row: PipelineSummaryRow) {
  return {
    id: row.id,
    name: row.name,
    description: row.description,
    step_count: Number(row.step_count),
    created_at: row.created_at,
  };
}

export const pipelineRoutes = new Hono<AppEnv>();

pipelineRoutes.post("/", requireAdmin, validateJson(createPipelineSchema), async (c) => {
  const { name, description, steps: validatedSteps } = c.req.valid("json");

  // Verify every referenced stage exists in its table before inserting.
  const existingByType: Record<StageType, Set<string>> = {
    REGEX: new Set(),
    AI: new Set(),
    TTS: new Set(),
  };
  await Promise.all(
    (["REGEX", "AI", "TTS"] as const).map(async (stageType) => {
      const ids = validatedSteps
        .filter((step) => step.stage_type === stageType)
        .map((step) => step.stage_id);
      const rows = await chunkedInQuery<{ id: string }>(c.env.DB, {
        buildSql: (placeholders) =>
          `SELECT id FROM ${STAGE_TABLES[stageType]} WHERE id IN (${placeholders})`,
        values: ids,
      });
      for (const row of rows) {
        existingByType[stageType].add(row.id);
      }
    }),
  );

  for (const step of validatedSteps) {
    if (!existingByType[step.stage_type].has(step.stage_id)) {
      return c.json(
        { error: `Unknown ${step.stage_type} stage '${step.stage_id}'` },
        400,
      );
    }
  }

  const pipelineId = crypto.randomUUID();
  const nowSec = unixNow();

  const insertPipelineStmt = c.env.DB.prepare(
    `INSERT INTO pipelines (id, name, description, created_at)
     VALUES (?, ?, ?, ?)`,
  ).bind(pipelineId, name, description, nowSec);

  const insertStepStmts = validatedSteps.map((step) =>
    c.env.DB.prepare(
      `INSERT INTO pipeline_steps (pipeline_id, step_order, stage_type, ai_stage_id, regex_stage_id, tts_stage_id)
       VALUES (?, ?, ?, ?, ?, ?)`,
    ).bind(
      pipelineId,
      step.step_order,
      step.stage_type,
      step.stage_type === "AI" ? step.stage_id : null,
      step.stage_type === "REGEX" ? step.stage_id : null,
      step.stage_type === "TTS" ? step.stage_id : null,
    ),
  );

  await c.env.DB.batch([insertPipelineStmt, ...insertStepStmts]);

  logEvent("pipeline_created", {
    pipelineId,
    name,
    stepCount: validatedSteps.length,
    actor: c.get("auth").name,
  });

  return c.json(
    {
      id: pipelineId,
      name,
      description,
      steps: validatedSteps,
      created_at: nowSec,
    },
    201,
  );
});

pipelineRoutes.get("/", requireAnyRole, validatePagination, async (c) => {
  const pagination = c.req.valid("query");
  const { items: pipelines, pagination: meta } = await paginateQuery<
    PipelineSummaryRow,
    ReturnType<typeof formatPipelineSummary>
  >(c.env.DB, {
    countStmt: c.env.DB.prepare("SELECT COUNT(*) AS total FROM pipelines"),
    itemsStmt: c.env.DB.prepare(
      `SELECT p.id, p.name, p.description, p.created_at,
              COUNT(ps.step_order) AS step_count
       FROM pipelines p
       LEFT JOIN pipeline_steps ps ON ps.pipeline_id = p.id
       GROUP BY p.id
       ORDER BY p.created_at DESC, p.id ASC
       LIMIT ? OFFSET ?`,
    ).bind(pagination.limit, pagination.offset),
    pagination,
    map: formatPipelineSummary,
  });

  return c.json({
    pipelines,
    pagination: meta,
  });
});

pipelineRoutes.get("/:id", requireAnyRole, idParam("Pipeline not found"), async (c) => {
  const pipelineId = c.get("resourceId");

  const [pipelineRes, stepsRes] = await c.env.DB.batch([
    c.env.DB.prepare(
      `SELECT id, name, description, created_at
       FROM pipelines
       WHERE id = ?
       LIMIT 1`,
    ).bind(pipelineId),
    c.env.DB.prepare(
      `SELECT
         ps.step_order,
         ps.stage_type,
         COALESCE(ps.ai_stage_id, ps.regex_stage_id, ps.tts_stage_id) AS stage_id,
         COALESCE(a.name, r.name, t.name) AS stage_name,
         r.rules_json AS regex_rules_json,
         a.provider AS ai_provider,
         a.model_name AS ai_model_name,
         a.system_prompt AS ai_system_prompt,
         a.user_prompt_template AS ai_user_prompt_template,
         a.temperature AS ai_temperature,
         t.engine_id AS tts_engine_id,
         t.model_name AS tts_model_name,
         t.sample_rate_hz AS tts_sample_rate_hz,
         t.bitrate_kbps AS tts_bitrate_kbps,
         t.audio_format AS tts_audio_format,
         t.config_json AS tts_config_json
       FROM pipeline_steps ps
       LEFT JOIN ai_stages a ON a.id = ps.ai_stage_id
       LEFT JOIN regex_stages r ON r.id = ps.regex_stage_id
       LEFT JOIN tts_stages t ON t.id = ps.tts_stage_id
       WHERE ps.pipeline_id = ?
       ORDER BY ps.step_order ASC`,
    ).bind(pipelineId),
  ]);

  const pipeline = pipelineRes.results[0] as PipelineRow | undefined;
  if (!pipeline) {
    return c.json({ error: "Pipeline not found" }, 404);
  }

  const steps = (stepsRes.results as PipelineStepRow[]).map(formatPipelineStep);

  return c.json({
    id: pipeline.id,
    name: pipeline.name,
    description: pipeline.description,
    steps,
    created_at: pipeline.created_at,
  });
});

pipelineRoutes.patch(
  "/:id",
  requireAdmin,
  idParam("Pipeline not found"),
  validateJson(patchPipelineSchema),
  async (c) => {
    const pipelineId = c.get("resourceId");
    const patch = c.req.valid("json");

    const existing = await c.env.DB.prepare(
      `SELECT p.id, p.name, p.description, p.created_at,
              COUNT(ps.step_order) AS step_count
       FROM pipelines p
       LEFT JOIN pipeline_steps ps ON ps.pipeline_id = p.id
       WHERE p.id = ?
       GROUP BY p.id
       LIMIT 1`,
    )
      .bind(pipelineId)
      .first<PipelineSummaryRow>();

    if (!existing) {
      return c.json({ error: "Pipeline not found" }, 404);
    }

    const nextName = patch.name ?? existing.name;
    const nextDescription =
      patch.description !== undefined ? patch.description : existing.description;

    await c.env.DB.prepare("UPDATE pipelines SET name = ?, description = ? WHERE id = ?")
      .bind(nextName, nextDescription, pipelineId)
      .run();

    logEvent("pipeline_updated", {
      pipelineId,
      name: nextName,
      actor: c.get("auth").name,
    });

    return c.json({
      id: existing.id,
      name: nextName,
      description: nextDescription,
      step_count: Number(existing.step_count),
      created_at: existing.created_at,
    });
  },
);

pipelineRoutes.delete("/:id", requireAdmin, idParam("Pipeline not found"), async (c) => {
  const pipelineId = c.get("resourceId");

  const [pipelineRes, audioRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT id FROM pipelines WHERE id = ? LIMIT 1").bind(pipelineId),
    c.env.DB.prepare("SELECT r2_key FROM chapter_audio WHERE pipeline_id = ?").bind(pipelineId),
  ]);

  if (pipelineRes.results.length === 0) {
    return c.json({ error: "Pipeline not found" }, 404);
  }

  const r2Keys = (audioRes.results as Array<{ r2_key: string }>).map((row) => row.r2_key);
  if (r2Keys.length > 0) {
    await deleteR2Objects(c.env.BUCKET, r2Keys);
  }

  await c.env.DB.prepare("DELETE FROM pipelines WHERE id = ?").bind(pipelineId).run();

  logEvent("pipeline_deleted", {
    pipelineId,
    deletedAudioObjects: r2Keys.length,
    actor: c.get("auth").name,
  });

  return c.json({
    deleted: true,
    id: pipelineId,
    deleted_audio_objects: r2Keys.length,
  });
});
