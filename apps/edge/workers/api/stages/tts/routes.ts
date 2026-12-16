import { Hono } from "hono";
import type { Context } from "hono";
import { requireAuth, type AppEnv } from "../../auth/middleware";
import { buildPaginationMeta, parsePagination } from "../../pagination";

const MAX_ENGINE_ID_LENGTH = 100;
const ENGINE_ID_PATTERN = /^[a-z0-9][a-z0-9_-]*$/;
const MAX_NAME_LENGTH = 200;
const MAX_DESCRIPTION_LENGTH = 500;
const MAX_MODEL_LENGTH = 200;
const MAX_AUDIO_FORMAT_LENGTH = 50;

const DEFAULT_SAMPLE_RATE_HZ = 24000;
const MIN_SAMPLE_RATE_HZ = 8000;
const MAX_SAMPLE_RATE_HZ = 192000;

const DEFAULT_BITRATE_KBPS = 32;
const MIN_BITRATE_KBPS = 8;
const MAX_BITRATE_KBPS = 512;

const DEFAULT_AUDIO_FORMAT = "opus";

interface TtsEngineRow {
  id: string;
  name: string;
  description: string | null;
  param_schema_json: string;
  created_at: number;
}

interface TtsStageRow {
  id: string;
  name: string;
  engine_id: string;
  model_name: string;
  sample_rate_hz: number;
  bitrate_kbps: number;
  audio_format: string;
  config_json: string;
  created_at: number;
}

interface CountRow {
  total: number;
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isIntInRange(value: unknown, min: number, max: number): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= min && value <= max;
}

async function parseJsonObject(c: Context<AppEnv>): Promise<Record<string, unknown> | null> {
  try {
    const parsed: unknown = await c.req.json();
    return isPlainObject(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

export function parseJsonRecord(raw: string): Record<string, unknown> {
  try {
    const parsed: unknown = JSON.parse(raw);
    return isPlainObject(parsed) ? parsed : {};
  } catch {
    return {};
  }
}

function formatTtsEngine(row: TtsEngineRow) {
  return {
    id: row.id,
    name: row.name,
    description: row.description,
    param_schema: parseJsonRecord(row.param_schema_json),
    created_at: row.created_at,
  };
}

function formatTtsStage(row: TtsStageRow) {
  return {
    id: row.id,
    name: row.name,
    engine_id: row.engine_id,
    model_name: row.model_name,
    sample_rate_hz: Number(row.sample_rate_hz),
    bitrate_kbps: Number(row.bitrate_kbps),
    audio_format: row.audio_format,
    config: parseJsonRecord(row.config_json),
    created_at: row.created_at,
  };
}

export const ttsStageRoutes = new Hono<AppEnv>();

ttsStageRoutes.post("/engines", requireAuth({ roles: ["ADMIN"] }), async (c) => {
  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (typeof body.id !== "string") {
    return c.json({ error: "Field 'id' is required" }, 400);
  }
  const id = body.id.trim().toLowerCase();
  if (id.length === 0 || id.length > MAX_ENGINE_ID_LENGTH || !ENGINE_ID_PATTERN.test(id)) {
    return c.json(
      {
        error: `Field 'id' must be 1-${MAX_ENGINE_ID_LENGTH} lowercase letters, digits, '-' or '_'`,
      },
      400,
    );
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

  if (body.param_schema != null && !isPlainObject(body.param_schema)) {
    return c.json({ error: "Field 'param_schema' must be a JSON object" }, 400);
  }
  const paramSchema = body.param_schema ?? {};

  const nowSec = Math.floor(Date.now() / 1000);
  const paramSchemaJson = JSON.stringify(paramSchema);

  try {
    await c.env.DB.prepare(
      `INSERT INTO tts_engines (id, name, description, param_schema_json, created_at)
       VALUES (?, ?, ?, ?, ?)`,
    )
      .bind(id, name, description, paramSchemaJson, nowSec)
      .run();
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    if (message.includes("UNIQUE") || message.includes("PRIMARY KEY")) {
      return c.json({ error: `TTS engine '${id}' already exists` }, 409);
    }
    throw err;
  }

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "tts_engine_created",
      engineId: id,
      name,
      actor: auth.name,
    }),
  );

  return c.json(
    {
      id,
      name,
      description,
      param_schema: paramSchema,
      created_at: nowSec,
    },
    201,
  );
});

ttsStageRoutes.get("/engines", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const pagination = parsePagination(c);
  if (!pagination.ok) {
    return c.json({ error: pagination.error }, 400);
  }
  const { page, limit, offset } = pagination.value;

  const [countRes, enginesRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT COUNT(*) AS total FROM tts_engines"),
    c.env.DB.prepare(
      `SELECT id, name, description, param_schema_json, created_at
       FROM tts_engines
       ORDER BY created_at DESC, id ASC
       LIMIT ? OFFSET ?`,
    ).bind(limit, offset),
  ]);

  const total = Number(((countRes.results[0] as CountRow | undefined)?.total) ?? 0);
  const engines = (enginesRes.results as TtsEngineRow[]).map(formatTtsEngine);

  return c.json({
    engines,
    pagination: buildPaginationMeta(page, limit, total),
  });
});

ttsStageRoutes.post("/", requireAuth({ roles: ["ADMIN"] }), async (c) => {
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

  if (typeof body.engine_id !== "string") {
    return c.json({ error: "Field 'engine_id' is required" }, 400);
  }
  const engineId = body.engine_id.trim().toLowerCase();
  if (engineId.length === 0 || engineId.length > MAX_ENGINE_ID_LENGTH) {
    return c.json(
      { error: `Field 'engine_id' must be between 1 and ${MAX_ENGINE_ID_LENGTH} characters` },
      400,
    );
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

  if (
    body.sample_rate_hz != null &&
    !isIntInRange(body.sample_rate_hz, MIN_SAMPLE_RATE_HZ, MAX_SAMPLE_RATE_HZ)
  ) {
    return c.json(
      {
        error: `Field 'sample_rate_hz' must be an integer between ${MIN_SAMPLE_RATE_HZ} and ${MAX_SAMPLE_RATE_HZ}`,
      },
      400,
    );
  }
  const sampleRateHz = body.sample_rate_hz ?? DEFAULT_SAMPLE_RATE_HZ;

  if (
    body.bitrate_kbps != null &&
    !isIntInRange(body.bitrate_kbps, MIN_BITRATE_KBPS, MAX_BITRATE_KBPS)
  ) {
    return c.json(
      {
        error: `Field 'bitrate_kbps' must be an integer between ${MIN_BITRATE_KBPS} and ${MAX_BITRATE_KBPS}`,
      },
      400,
    );
  }
  const bitrateKbps = body.bitrate_kbps ?? DEFAULT_BITRATE_KBPS;

  if (body.audio_format != null && typeof body.audio_format !== "string") {
    return c.json({ error: "Field 'audio_format' must be a string" }, 400);
  }
  const audioFormat = body.audio_format?.trim().toLowerCase() ?? DEFAULT_AUDIO_FORMAT;
  if (audioFormat.length === 0 || audioFormat.length > MAX_AUDIO_FORMAT_LENGTH) {
    return c.json(
      {
        error: `Field 'audio_format' must be between 1 and ${MAX_AUDIO_FORMAT_LENGTH} characters`,
      },
      400,
    );
  }

  if (body.config != null && !isPlainObject(body.config)) {
    return c.json({ error: "Field 'config' must be a JSON object" }, 400);
  }
  const config = body.config ?? {};

  const engineRow = await c.env.DB.prepare("SELECT id FROM tts_engines WHERE id = ? LIMIT 1")
    .bind(engineId)
    .first<{ id: string }>();
  if (!engineRow) {
    return c.json({ error: `Unknown TTS engine '${engineId}'` }, 400);
  }

  const id = crypto.randomUUID();
  const nowSec = Math.floor(Date.now() / 1000);
  const configJson = JSON.stringify(config);

  await c.env.DB.prepare(
    `INSERT INTO tts_stages (id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  )
    .bind(
      id,
      name,
      engineId,
      modelName,
      sampleRateHz,
      bitrateKbps,
      audioFormat,
      configJson,
      nowSec,
    )
    .run();

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "tts_stage_created",
      stageId: id,
      name,
      engineId,
      modelName,
      actor: auth.name,
    }),
  );

  return c.json(
    {
      id,
      name,
      engine_id: engineId,
      model_name: modelName,
      sample_rate_hz: sampleRateHz,
      bitrate_kbps: bitrateKbps,
      audio_format: audioFormat,
      config,
      created_at: nowSec,
    },
    201,
  );
});

ttsStageRoutes.get("/", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const pagination = parsePagination(c);
  if (!pagination.ok) {
    return c.json({ error: pagination.error }, 400);
  }
  const { page, limit, offset } = pagination.value;

  const [countRes, stagesRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT COUNT(*) AS total FROM tts_stages"),
    c.env.DB.prepare(
      `SELECT id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at
       FROM tts_stages
       ORDER BY created_at DESC, id ASC
       LIMIT ? OFFSET ?`,
    ).bind(limit, offset),
  ]);

  const total = Number(((countRes.results[0] as CountRow | undefined)?.total) ?? 0);
  const stages = (stagesRes.results as TtsStageRow[]).map(formatTtsStage);

  return c.json({
    stages,
    pagination: buildPaginationMeta(page, limit, total),
  });
});
