import { Hono } from "hono";
import type { Context } from "hono";
import { requireAuth, type AppEnv } from "../auth/middleware";
import { buildPaginationMeta, parsePagination } from "../pagination";
import { parseRulesJson } from "../stages/regex/routes";
import { parseJsonRecord } from "../stages/tts/routes";

const MAX_NAME_LENGTH = 200;
const MAX_DESCRIPTION_LENGTH = 500;
const MAX_STEPS = 50;

type StageType = "REGEX" | "AI" | "TTS";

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

interface CountRow {
  total: number;
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

async function parseJsonObject(c: Context<AppEnv>): Promise<Record<string, unknown> | null> {
  try {
    const parsed: unknown = await c.req.json();
    return isPlainObject(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

function parseStageType(input: unknown): StageType | null {
  if (typeof input !== "string") return null;
  const normalized = input.trim().toUpperCase();
  if (normalized === "REGEX" || normalized === "AI" || normalized === "TTS") {
    return normalized;
  }
  return null;
}

const STAGE_TABLES: Record<StageType, string> = {
  REGEX: "regex_stages",
  AI: "ai_stages",
  TTS: "tts_stages",
};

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

pipelineRoutes.post("/", requireAuth({ roles: ["ADMIN"] }), async (c) => {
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

  if (body.description != null && typeof body.description !== "string") {
    return c.json({ error: "Field 'description' must be a string" }, 400);
  }
  const trimmedDescription = body.description?.trim() ?? "";
  if (trimmedDescription.length > MAX_DESCRIPTION_LENGTH) {
    return c.json(
      { error: `Field 'description' must be at most ${MAX_DESCRIPTION_LENGTH} characters` },
      400,
    );
  }
  const description = trimmedDescription.length > 0 ? trimmedDescription : null;

  if (!Array.isArray(body.steps) || body.steps.length === 0) {
    return c.json({ error: "Field 'steps' must be a non-empty array" }, 400);
  }
  if (body.steps.length > MAX_STEPS) {
    return c.json({ error: `Field 'steps' must contain at most ${MAX_STEPS} steps` }, 400);
  }

  const validatedSteps: ValidatedStep[] = [];
  let seenTts = false;

  for (let idx = 0; idx < body.steps.length; idx++) {
    const rawItem: unknown = body.steps[idx];
    if (!isPlainObject(rawItem)) {
      return c.json({ error: `steps[${idx}] must be an object` }, 400);
    }

    const stageType = parseStageType(rawItem.stage_type);
    if (!stageType) {
      return c.json(
        { error: `steps[${idx}].stage_type must be 'REGEX', 'AI', or 'TTS'` },
        400,
      );
    }

    if (typeof rawItem.stage_id !== "string" || rawItem.stage_id.trim().length === 0) {
      return c.json({ error: `steps[${idx}].stage_id must be a non-empty string` }, 400);
    }
    const stageId = rawItem.stage_id.trim();

    if (stageType === "TTS") {
      if (seenTts) {
        return c.json({ error: "A pipeline can have at most one TTS stage" }, 400);
      }
      if (idx !== body.steps.length - 1) {
        return c.json({ error: "TTS stage must be the final step in a pipeline" }, 400);
      }
      seenTts = true;
    }

    validatedSteps.push({
      step_order: idx + 1,
      stage_type: stageType,
      stage_id: stageId,
    });
  }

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
  const nowSec = Math.floor(Date.now() / 1000);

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

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "pipeline_created",
      pipelineId,
      name,
      stepCount: validatedSteps.length,
      actor: auth.name,
    }),
  );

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

pipelineRoutes.get("/", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const pagination = parsePagination(c);
  if (!pagination.ok) {
    return c.json({ error: pagination.error }, 400);
  }
  const { page, limit, offset } = pagination.value;

  const [countRes, pipelinesRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT COUNT(*) AS total FROM pipelines"),
    c.env.DB.prepare(
      `SELECT p.id, p.name, p.description, p.created_at,
              COUNT(ps.step_order) AS step_count
       FROM pipelines p
       LEFT JOIN pipeline_steps ps ON ps.pipeline_id = p.id
       GROUP BY p.id
       ORDER BY p.created_at DESC, p.id ASC
       LIMIT ? OFFSET ?`,
    ).bind(limit, offset),
  ]);

  const total = Number(((countRes.results[0] as CountRow | undefined)?.total) ?? 0);
  const pipelines = (pipelinesRes.results as PipelineSummaryRow[]).map(formatPipelineSummary);

  return c.json({
    pipelines,
    pagination: buildPaginationMeta(page, limit, total),
  });
});

pipelineRoutes.get("/:id", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const pipelineId = c.req.param("id").trim();
  if (pipelineId.length === 0) {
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
        rules: parseRulesJson(row.regex_rules_json ?? "[]"),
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
        config: parseJsonRecord(row.tts_config_json ?? "{}"),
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
