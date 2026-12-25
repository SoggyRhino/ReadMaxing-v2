import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../../auth/middleware";
import { paginateQuery, validatePagination } from "../../pagination";
import { isUniqueConstraintError, logEvent, unixNow } from "../../utils";
import {
  idParam,
  jsonObjectSchema,
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullableTrimmedString,
  trimmedEnum,
  validateJson,
} from "../../validation";
import {
  formatTtsEngine,
  formatTtsStage,
  type TtsEngineRow,
  type TtsStageRow,
} from "../formatters";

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

const patchTtsEngineSchema = z
  .object({
    name: nonEmptyTrimmedString(MAX_NAME_LENGTH).optional(),
    description: z
      .string()
      .trim()
      .max(MAX_DESCRIPTION_LENGTH)
      .nullable()
      .transform((v) => (v && v.length > 0 ? v : null))
      .optional(),
    param_schema: jsonObjectSchema.optional(),
  })
  .refine(
    (data) =>
      data.name !== undefined ||
      data.description !== undefined ||
      data.param_schema !== undefined,
    "At least one field ('name', 'description', 'param_schema') is required",
  );

const patchTtsStageSchema = z
  .object({
    name: nonEmptyTrimmedString(MAX_NAME_LENGTH).optional(),
    engine_id: z.string().trim().toLowerCase().min(1).max(MAX_ENGINE_ID_LENGTH).optional(),
    model_name: nonEmptyTrimmedString(MAX_MODEL_LENGTH).optional(),
    sample_rate_hz: z.int().min(MIN_SAMPLE_RATE_HZ).max(MAX_SAMPLE_RATE_HZ).optional(),
    bitrate_kbps: z.int().min(MIN_BITRATE_KBPS).max(MAX_BITRATE_KBPS).optional(),
    audio_format: trimmedEnum(SUPPORTED_AUDIO_FORMATS, "lower").optional(),
    config: jsonObjectSchema.optional(),
  })
  .refine(
    (data) =>
      data.name !== undefined ||
      data.engine_id !== undefined ||
      data.model_name !== undefined ||
      data.sample_rate_hz !== undefined ||
      data.bitrate_kbps !== undefined ||
      data.audio_format !== undefined ||
      data.config !== undefined,
    "At least one field ('name', 'engine_id', 'model_name', 'sample_rate_hz', 'bitrate_kbps', 'audio_format', 'config') is required",
  );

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

ttsStageRoutes.patch(
  "/engines/:id",
  requireAdmin,
  idParam("TTS engine not found"),
  validateJson(patchTtsEngineSchema),
  async (c) => {
    const engineId = c.get("resourceId");
    const patch = c.req.valid("json");

    const existing = await c.env.DB.prepare(
      `SELECT id, name, description, param_schema_json, created_at
       FROM tts_engines
       WHERE id = ?
       LIMIT 1`,
    )
      .bind(engineId)
      .first<TtsEngineRow>();

    if (!existing) {
      return c.json({ error: "TTS engine not found" }, 404);
    }

    const nextName = patch.name ?? existing.name;
    const nextDescription =
      patch.description !== undefined ? patch.description : existing.description;
    const nextParamSchemaJson =
      patch.param_schema !== undefined
        ? JSON.stringify(patch.param_schema)
        : existing.param_schema_json;

    await c.env.DB.prepare(
      "UPDATE tts_engines SET name = ?, description = ?, param_schema_json = ? WHERE id = ?",
    )
      .bind(nextName, nextDescription, nextParamSchemaJson, engineId)
      .run();

    logEvent("tts_engine_updated", {
      engineId,
      name: nextName,
      actor: c.get("auth").name,
    });

    return c.json(
      formatTtsEngine({
        id: existing.id,
        name: nextName,
        description: nextDescription,
        param_schema_json: nextParamSchemaJson,
        created_at: existing.created_at,
      }),
    );
  },
);

ttsStageRoutes.delete("/engines/:id", requireAdmin, idParam("TTS engine not found"), async (c) => {
  const engineId = c.get("resourceId");

  const [engineRes, refRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT id FROM tts_engines WHERE id = ? LIMIT 1").bind(engineId),
    c.env.DB.prepare("SELECT COUNT(*) AS total FROM tts_stages WHERE engine_id = ?").bind(
      engineId,
    ),
  ]);

  if (engineRes.results.length === 0) {
    return c.json({ error: "TTS engine not found" }, 404);
  }

  const refCount = Number(((refRes.results[0] as { total: number } | undefined)?.total) ?? 0);
  if (refCount > 0) {
    return c.json(
      { error: `TTS engine is referenced by ${refCount} TTS stage(s); delete those stages first` },
      409,
    );
  }

  await c.env.DB.prepare("DELETE FROM tts_engines WHERE id = ?").bind(engineId).run();

  logEvent("tts_engine_deleted", {
    engineId,
    actor: c.get("auth").name,
  });

  return c.json({ deleted: true, id: engineId });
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

ttsStageRoutes.patch(
  "/:id",
  requireAdmin,
  idParam("TTS stage not found"),
  validateJson(patchTtsStageSchema),
  async (c) => {
    const stageId = c.get("resourceId");
    const patch = c.req.valid("json");

    const existing = await c.env.DB.prepare(
      `SELECT id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at
       FROM tts_stages
       WHERE id = ?
       LIMIT 1`,
    )
      .bind(stageId)
      .first<TtsStageRow>();

    if (!existing) {
      return c.json({ error: "TTS stage not found" }, 404);
    }

    if (patch.engine_id !== undefined && patch.engine_id !== existing.engine_id) {
      const engineRow = await c.env.DB.prepare("SELECT id FROM tts_engines WHERE id = ? LIMIT 1")
        .bind(patch.engine_id)
        .first<{ id: string }>();
      if (!engineRow) {
        return c.json({ error: `Unknown TTS engine '${patch.engine_id}'` }, 400);
      }
    }

    if (patch.audio_format !== undefined && patch.audio_format !== existing.audio_format) {
      const audioRef = await c.env.DB.prepare(
        "SELECT COUNT(*) AS total FROM chapter_audio WHERE tts_stage_id = ?",
      )
        .bind(stageId)
        .first<{ total: number }>();
      const audioRefCount = Number(audioRef?.total ?? 0);
      if (audioRefCount > 0) {
        return c.json(
          {
            error: `Cannot change audio_format while ${audioRefCount} chapter audio record(s) reference this TTS stage`,
          },
          409,
        );
      }
    }

    const nextName = patch.name ?? existing.name;
    const nextEngineId = patch.engine_id ?? existing.engine_id;
    const nextModelName = patch.model_name ?? existing.model_name;
    const nextSampleRateHz = patch.sample_rate_hz ?? Number(existing.sample_rate_hz);
    const nextBitrateKbps = patch.bitrate_kbps ?? Number(existing.bitrate_kbps);
    const nextAudioFormat = patch.audio_format ?? existing.audio_format;
    const nextConfigJson =
      patch.config !== undefined ? JSON.stringify(patch.config) : existing.config_json;

    await c.env.DB.prepare(
      `UPDATE tts_stages
       SET name = ?, engine_id = ?, model_name = ?, sample_rate_hz = ?,
           bitrate_kbps = ?, audio_format = ?, config_json = ?
       WHERE id = ?`,
    )
      .bind(
        nextName,
        nextEngineId,
        nextModelName,
        nextSampleRateHz,
        nextBitrateKbps,
        nextAudioFormat,
        nextConfigJson,
        stageId,
      )
      .run();

    logEvent("tts_stage_updated", {
      stageId,
      name: nextName,
      engineId: nextEngineId,
      modelName: nextModelName,
      actor: c.get("auth").name,
    });

    return c.json(
      formatTtsStage({
        id: existing.id,
        name: nextName,
        engine_id: nextEngineId,
        model_name: nextModelName,
        sample_rate_hz: nextSampleRateHz,
        bitrate_kbps: nextBitrateKbps,
        audio_format: nextAudioFormat,
        config_json: nextConfigJson,
        created_at: existing.created_at,
      }),
    );
  },
);

ttsStageRoutes.delete("/:id", requireAdmin, idParam("TTS stage not found"), async (c) => {
  const stageId = c.get("resourceId");

  const [stageRes, stepRefRes, audioRefRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT id FROM tts_stages WHERE id = ? LIMIT 1").bind(stageId),
    c.env.DB.prepare("SELECT COUNT(*) AS total FROM pipeline_steps WHERE tts_stage_id = ?").bind(
      stageId,
    ),
    c.env.DB.prepare("SELECT COUNT(*) AS total FROM chapter_audio WHERE tts_stage_id = ?").bind(
      stageId,
    ),
  ]);

  if (stageRes.results.length === 0) {
    return c.json({ error: "TTS stage not found" }, 404);
  }

  const stepRefCount = Number(((stepRefRes.results[0] as { total: number } | undefined)?.total) ?? 0);
  if (stepRefCount > 0) {
    return c.json(
      { error: `TTS stage is referenced by ${stepRefCount} pipeline step(s); delete those pipelines first` },
      409,
    );
  }

  const audioRefCount = Number(((audioRefRes.results[0] as { total: number } | undefined)?.total) ?? 0);
  if (audioRefCount > 0) {
    return c.json(
      { error: `TTS stage is referenced by ${audioRefCount} chapter audio record(s); delete them first` },
      409,
    );
  }

  await c.env.DB.prepare("DELETE FROM tts_stages WHERE id = ?").bind(stageId).run();

  logEvent("tts_stage_deleted", {
    stageId,
    actor: c.get("auth").name,
  });

  return c.json({ deleted: true, id: stageId });
});
