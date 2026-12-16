import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../auth/middleware";
import { paginateQuery, validatePagination } from "../pagination";
import {
  logEvent,
  parseJsonArray,
  parseJsonRecord,
  trimmedParam,
  unixNow,
} from "../utils";
import {
  nonEmptyTrimmedString,
  optionalNullableTrimmedString,
  stageTypeSchema,
  validateJson,
  type StageType,
} from "../validation";
import type { RegexRule } from "../stages/regex/routes";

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

interface PipelineStepRow {
  step_order: number;
  stage_type: StageType;
  stage_id: string;
  stage_name: string | null;
  regex_rules_json: string | null;
  ai_provider: string | null;
  ai_model_name: string | null;
  ai_system_prompt: string | null;
  ai_user_prompt_template: string | null;
  ai_temperature: number | null;
  tts_engine_id: string | null;
  tts_model_name: string | null;
  tts_sample_rate_hz: number | null;
  tts_bitrate_kbps: number | null;
  tts_audio_format: string | null;
  tts_config_json: string | null;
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
  const idsByType: Record<StageType, Set<string>> = {
    REGEX: new Set(),
    AI: new Set(),
    TTS: new Set(),
  };
  for (const step of validatedSteps) {
    idsByType[step.stage_type].add(step.stage_id);
  }

  const checkTypes: StageType[] = [];
  const checkStmts: D1PreparedStatement[] = [];
  for (const stageType of ["REGEX", "AI", "TTS"] as const) {
    const ids = [...idsByType[stageType]];
    if (ids.length === 0) continue;
    const placeholders = ids.map(() => "?").join(", ");
    checkTypes.push(stageType);
    checkStmts.push(
      c.env.DB.prepare(
        `SELECT id FROM ${STAGE_TABLES[stageType]} WHERE id IN (${placeholders})`,
      ).bind(...ids),
    );
  }

  const checkResults = await c.env.DB.batch(checkStmts);
  const existingByType: Record<StageType, Set<string>> = {
    REGEX: new Set(),
    AI: new Set(),
    TTS: new Set(),
  };
  for (let i = 0; i < checkTypes.length; i++) {
    const rows = checkResults[i].results as Array<{ id: string }>;
    for (const row of rows) {
      existingByType[checkTypes[i]].add(row.id);
    }
  }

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

pipelineRoutes.get("/:id", requireAnyRole, async (c) => {
  const pipelineId = trimmedParam(c, "id");
  if (!pipelineId) {
    return c.json({ error: "Pipeline not found" }, 404);
  }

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

  const steps = (stepsRes.results as PipelineStepRow[]).map((row) => {
    let config: Record<string, unknown>;
    if (row.stage_type === "REGEX") {
      config = {
        rules: parseJsonArray<RegexRule>(row.regex_rules_json),
      };
    } else if (row.stage_type === "AI") {
      config = {
        provider: row.ai_provider,
        model_name: row.ai_model_name,
        system_prompt: row.ai_system_prompt,
        user_prompt_template: row.ai_user_prompt_template,
        temperature: row.ai_temperature,
      };
    } else {
      config = {
        engine_id: row.tts_engine_id,
        model_name: row.tts_model_name,
        sample_rate_hz:
          row.tts_sample_rate_hz === null ? null : Number(row.tts_sample_rate_hz),
        bitrate_kbps: row.tts_bitrate_kbps === null ? null : Number(row.tts_bitrate_kbps),
        audio_format: row.tts_audio_format,
        config: parseJsonRecord(row.tts_config_json),
      };
    }

    return {
      step_order: Number(row.step_order),
      stage_type: row.stage_type,
      stage_id: row.stage_id,
      stage_name: row.stage_name,
      config,
    };
  });

  return c.json({
    id: pipeline.id,
    name: pipeline.name,
    description: pipeline.description,
    steps,
    created_at: pipeline.created_at,
  });
});
