import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../../auth/middleware";
import { paginateQuery, validatePagination } from "../../pagination";
import { isUniqueConstraintError, logEvent, parseJsonRecord, unixNow } from "../../utils";
import {
  jsonObjectSchema,
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullableTrimmedString,
  trimmedEnum,
  validateJson,
} from "../../validation";

const MAX_ENGINE_ID_LENGTH = 100;
const ENGINE_ID_PATTERN = /^[a-z0-9][a-z0-9_-]*$/;
const MAX_NAME_LENGTH = 200;
const MAX_DESCRIPTION_LENGTH = 500;
const MAX_MODEL_LENGTH = 200;

export const SUPPORTED_AUDIO_FORMATS = [
  "opus",
  "ogg",
  "mp3",
  "wav",
  "flac",
  "m4a",
  "aac",
] as const;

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

const createTtsEngineSchema = z.object({
  id: z
    .string()
    .trim()
    .toLowerCase()
    .min(1)
    .max(MAX_ENGINE_ID_LENGTH)
    .regex(
      ENGINE_ID_PATTERN,
      `Must be 1-${MAX_ENGINE_ID_LENGTH} lowercase letters, digits, '-' or '_'`,
    ),
  name: nonEmptyTrimmedString(MAX_NAME_LENGTH),
  description: optionalNullableTrimmedString(MAX_DESCRIPTION_LENGTH),
  param_schema: nullishDefault(jsonObjectSchema, {}),
});

const createTtsStageSchema = z.object({
  name: nonEmptyTrimmedString(MAX_NAME_LENGTH),
  engine_id: z.string().trim().toLowerCase().min(1).max(MAX_ENGINE_ID_LENGTH),
  model_name: nonEmptyTrimmedString(MAX_MODEL_LENGTH),
  sample_rate_hz: nullishDefault(
    z.int().min(MIN_SAMPLE_RATE_HZ).max(MAX_SAMPLE_RATE_HZ),
    DEFAULT_SAMPLE_RATE_HZ,
  ),
  bitrate_kbps: nullishDefault(
    z.int().min(MIN_BITRATE_KBPS).max(MAX_BITRATE_KBPS),
    DEFAULT_BITRATE_KBPS,
  ),
  audio_format: nullishDefault(
    trimmedEnum(SUPPORTED_AUDIO_FORMATS, "lower"),
    DEFAULT_AUDIO_FORMAT,
  ),
  config: nullishDefault(jsonObjectSchema, {}),
});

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

ttsStageRoutes.post("/engines", requireAdmin, validateJson(createTtsEngineSchema), async (c) => {
  const { id, name, description, param_schema: paramSchema } = c.req.valid("json");
  const nowSec = unixNow();

  try {
    await c.env.DB.prepare(
      `INSERT INTO tts_engines (id, name, description, param_schema_json, created_at)
       VALUES (?, ?, ?, ?, ?)`,
    )
      .bind(id, name, description, JSON.stringify(paramSchema), nowSec)
      .run();
  } catch (err) {
    if (isUniqueConstraintError(err)) {
      return c.json({ error: `TTS engine '${id}' already exists` }, 409);
    }
    throw err;
  }

  logEvent("tts_engine_created", {
    engineId: id,
    name,
    actor: c.get("auth").name,
  });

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

ttsStageRoutes.get("/engines", requireAnyRole, validatePagination, async (c) => {
  const pagination = c.req.valid("query");
  const { items: engines, pagination: meta } = await paginateQuery<
    TtsEngineRow,
    ReturnType<typeof formatTtsEngine>
  >(c.env.DB, {
    countStmt: c.env.DB.prepare("SELECT COUNT(*) AS total FROM tts_engines"),
    itemsStmt: c.env.DB.prepare(
      `SELECT id, name, description, param_schema_json, created_at
       FROM tts_engines
       ORDER BY created_at DESC, id ASC
       LIMIT ? OFFSET ?`,
    ).bind(pagination.limit, pagination.offset),
    pagination,
    map: formatTtsEngine,
  });

  return c.json({
    engines,
    pagination: meta,
  });
});

ttsStageRoutes.post("/", requireAdmin, validateJson(createTtsStageSchema), async (c) => {
  const {
    name,
    engine_id: engineId,
    model_name: modelName,
    sample_rate_hz: sampleRateHz,
    bitrate_kbps: bitrateKbps,
    audio_format: audioFormat,
    config,
  } = c.req.valid("json");

  const engineRow = await c.env.DB.prepare("SELECT id FROM tts_engines WHERE id = ? LIMIT 1")
    .bind(engineId)
    .first<{ id: string }>();
  if (!engineRow) {
    return c.json({ error: `Unknown TTS engine '${engineId}'` }, 400);
  }

  const id = crypto.randomUUID();
  const nowSec = unixNow();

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
      JSON.stringify(config),
      nowSec,
    )
    .run();

  logEvent("tts_stage_created", {
    stageId: id,
    name,
    engineId,
    modelName,
    actor: c.get("auth").name,
  });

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

ttsStageRoutes.get("/", requireAnyRole, validatePagination, async (c) => {
  const pagination = c.req.valid("query");
  const { items: stages, pagination: meta } = await paginateQuery<
    TtsStageRow,
    ReturnType<typeof formatTtsStage>
  >(c.env.DB, {
    countStmt: c.env.DB.prepare("SELECT COUNT(*) AS total FROM tts_stages"),
    itemsStmt: c.env.DB.prepare(
      `SELECT id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at
       FROM tts_stages
       ORDER BY created_at DESC, id ASC
       LIMIT ? OFFSET ?`,
    ).bind(pagination.limit, pagination.offset),
    pagination,
    map: formatTtsStage,
  });

  return c.json({
    stages,
    pagination: meta,
  });
});
