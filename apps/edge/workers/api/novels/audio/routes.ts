import { Hono } from "hono";
import { z } from "zod";
import { sha256BytesHex } from "../../auth/crypto";
import { requireAdmin, requireAnyRole, type AppEnv } from "../../auth/middleware";
import {
  buildPaginationMeta,
  paginationQueryFields,
  toPaginationParams,
} from "../../pagination";
import { logEvent, trimmedParam, unixNow } from "../../utils";
import {
  nonEmptyTrimmedString,
  positiveIntStringSchema,
  validateParam,
  validateQuery,
} from "../../validation";

const MAX_AUDIO_BYTES = 50 * 1024 * 1024; // 50 MiB
const DEFAULT_AUDIO_TTL_SECONDS = 30 * 24 * 60 * 60; // 30 days
const MIN_AUDIO_TTL_SECONDS = 60;
const MAX_AUDIO_TTL_SECONDS = 365 * 24 * 60 * 60;

const AUDIO_CONTENT_TYPES: Readonly<Record<string, string>> = {
  opus: "audio/ogg; codecs=opus",
  ogg: "audio/ogg",
  mp3: "audio/mpeg",
  wav: "audio/wav",
  flac: "audio/flac",
  m4a: "audio/mp4",
  aac: "audio/aac",
};

interface ChapterAudioRow {
  id: string;
  novel_id: string;
  chapter_number: number;
  pipeline_id: string;
  tts_stage_id: string;
  r2_key: string;
  sha256_hash: string;
  size_bytes: number;
  expires_at: number;
  created_at: number;
  audio_format: string;
  sample_rate_hz: number;
  bitrate_kbps: number;
}

interface TtsStageMetaRow {
  id: string;
  audio_format: string;
  sample_rate_hz: number;
  bitrate_kbps: number;
}

interface CountRow {
  total: number;
}

const chapterNumberParamSchema = z.object({
  chapterNumber: positiveIntStringSchema,
});

const pipelineQuerySchema = z.object({
  pipeline_id: nonEmptyTrimmedString(),
});

const uploadAudioQuerySchema = z.object({
  pipeline_id: nonEmptyTrimmedString(),
  tts_stage_id: nonEmptyTrimmedString().optional(),
  ttl_seconds: z
    .string()
    .regex(/^\d+$/, "Must be an integer")
    .transform((v) => Number(v))
    .refine(
      (v) =>
        Number.isSafeInteger(v) &&
        v >= MIN_AUDIO_TTL_SECONDS &&
        v <= MAX_AUDIO_TTL_SECONDS,
      `Must be between ${MIN_AUDIO_TTL_SECONDS} and ${MAX_AUDIO_TTL_SECONDS}`,
    )
    .optional(),
});

const listAudioQuerySchema = z
  .object({
    ...paginationQueryFields,
    pipeline_id: nonEmptyTrimmedString().optional(),
  })
  .transform(({ page, limit, pipeline_id }) => ({
    ...toPaginationParams({ page, limit }),
    pipelineId: pipeline_id ?? null,
  }));

function contentTypeForFormat(audioFormat: string): string {
  return AUDIO_CONTENT_TYPES[audioFormat.toLowerCase()] ?? "application/octet-stream";
}

function formatAudioMeta(row: ChapterAudioRow) {
  return {
    id: row.id,
    novel_id: row.novel_id,
    chapter_number: Number(row.chapter_number),
    pipeline_id: row.pipeline_id,
    tts_stage_id: row.tts_stage_id,
    r2_key: row.r2_key,
    sha256_hash: row.sha256_hash,
    size_bytes: Number(row.size_bytes),
    audio_format: row.audio_format,
    sample_rate_hz: Number(row.sample_rate_hz),
    bitrate_kbps: Number(row.bitrate_kbps),
    expires_at: Number(row.expires_at),
    created_at: Number(row.created_at),
  };
}

interface ParsedByteRange {
  offset: number;
  length: number;
  start: number;
  end: number;
}

function parseRangeHeader(
  rangeHeader: string,
  totalSize: number,
): ParsedByteRange | "invalid" | "unsatisfiable" {
  const match = /^bytes=(\d*)-(\d*)$/i.exec(rangeHeader.trim());
  if (!match) return "invalid";
  const [, startStr, endStr] = match;
  if (!startStr && !endStr) return "invalid";
  if (totalSize <= 0) return "unsatisfiable";

  let start: number;
  let end: number;
  if (!startStr) {
    const suffix = Number(endStr);
    if (!Number.isSafeInteger(suffix) || suffix <= 0) return "unsatisfiable";
    start = Math.max(0, totalSize - suffix);
    end = totalSize - 1;
  } else {
    start = Number(startStr);
    end = endStr ? Math.min(Number(endStr), totalSize - 1) : totalSize - 1;
    if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start > end || start >= totalSize) {
      return "unsatisfiable";
    }
  }

  return {
    offset: start,
    length: end - start + 1,
    start,
    end,
  };
}

export const novelAudioRoutes = new Hono<AppEnv>();

novelAudioRoutes.get("/", requireAnyRole, validateQuery(listAudioQuerySchema), async (c) => {
  const novelId = trimmedParam(c, "id");
  if (!novelId) {
    return c.json({ error: "Novel not found" }, 404);
  }

  const { page, limit, offset, pipelineId } = c.req.valid("query");

  const whereClause = pipelineId
    ? "ca.novel_id = ? AND ca.pipeline_id = ?"
    : "ca.novel_id = ?";
  const filterParams = pipelineId ? [novelId, pipelineId] : [novelId];

  const [novelRes, countRes, audioRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT id FROM novels WHERE id = ? LIMIT 1").bind(novelId),
    c.env.DB.prepare(`SELECT COUNT(*) AS total FROM chapter_audio ca WHERE ${whereClause}`).bind(
      ...filterParams,
    ),
    c.env.DB.prepare(
      `SELECT
         ca.id, ca.novel_id, ca.chapter_number, ca.pipeline_id, ca.tts_stage_id,
         ca.r2_key, ca.sha256_hash, ca.size_bytes, ca.expires_at, ca.created_at,
         ts.audio_format, ts.sample_rate_hz, ts.bitrate_kbps
       FROM chapter_audio ca
       JOIN tts_stages ts ON ts.id = ca.tts_stage_id
       WHERE ${whereClause}
       ORDER BY ca.chapter_number ASC, ca.pipeline_id ASC
       LIMIT ? OFFSET ?`,
    ).bind(...filterParams, limit, offset),
  ]);

  if (novelRes.results.length === 0) {
    return c.json({ error: "Novel not found" }, 404);
  }

  const total = Number(((countRes.results[0] as CountRow | undefined)?.total) ?? 0);
  const audio = (audioRes.results as ChapterAudioRow[]).map(formatAudioMeta);

  return c.json({
    novel_id: novelId,
    audio,
    pagination: buildPaginationMeta(page, limit, total),
  });
});

export const chapterAudioRoutes = new Hono<AppEnv>();

chapterAudioRoutes.put(
  "/",
  requireAnyRole,
  validateParam(chapterNumberParamSchema),
  validateQuery(uploadAudioQuerySchema),
  async (c) => {
    const novelId = trimmedParam(c, "id");
    if (!novelId) {
      return c.json({ error: "Novel not found" }, 404);
    }

    const { chapterNumber } = c.req.valid("param");
    const {
      pipeline_id: pipelineId,
      tts_stage_id: requestedTtsStageId,
      ttl_seconds: ttlSeconds,
    } = c.req.valid("query");

    const [chapterRes, pipelineRes, pipelineTtsRes, existingRes] = await c.env.DB.batch([
      c.env.DB.prepare(
        "SELECT id FROM chapters WHERE novel_id = ? AND chapter_number = ? LIMIT 1",
      ).bind(novelId, chapterNumber),
      c.env.DB.prepare("SELECT id FROM pipelines WHERE id = ? LIMIT 1").bind(pipelineId),
      c.env.DB.prepare(
        `SELECT ts.id, ts.audio_format, ts.sample_rate_hz, ts.bitrate_kbps
         FROM pipeline_steps ps
         JOIN tts_stages ts ON ts.id = ps.tts_stage_id
         WHERE ps.pipeline_id = ? AND ps.stage_type = 'TTS'
         LIMIT 1`,
      ).bind(pipelineId),
      c.env.DB.prepare(
        `SELECT id, r2_key
         FROM chapter_audio
         WHERE novel_id = ? AND pipeline_id = ? AND chapter_number = ?
         LIMIT 1`,
      ).bind(novelId, pipelineId, chapterNumber),
    ]);

    if (chapterRes.results.length === 0) {
      return c.json({ error: "Chapter not found" }, 404);
    }
    if (pipelineRes.results.length === 0) {
      return c.json({ error: "Pipeline not found" }, 404);
    }

    let ttsStage = pipelineTtsRes.results[0] as TtsStageMetaRow | undefined;
    if (requestedTtsStageId) {
      if (!ttsStage || ttsStage.id !== requestedTtsStageId) {
        const directTts = await c.env.DB.prepare(
          "SELECT id, audio_format, sample_rate_hz, bitrate_kbps FROM tts_stages WHERE id = ? LIMIT 1",
        )
          .bind(requestedTtsStageId)
          .first<TtsStageMetaRow>();
        if (!directTts) {
          return c.json({ error: `Unknown TTS stage '${requestedTtsStageId}'` }, 400);
        }
        ttsStage = directTts;
      }
    }

    if (!ttsStage) {
      return c.json(
        { error: "Pipeline has no TTS stage; pass 'tts_stage_id' explicitly" },
        400,
      );
    }

    const contentLengthHeader = c.req.header("content-length");
    if (contentLengthHeader) {
      const declaredLen = Number(contentLengthHeader);
      if (Number.isFinite(declaredLen) && declaredLen > MAX_AUDIO_BYTES) {
        return c.json(
          { error: `Audio payload exceeds maximum size of ${MAX_AUDIO_BYTES} bytes` },
          413,
        );
      }
    }

    const audioBuffer = await c.req.arrayBuffer();
    const sizeBytes = audioBuffer.byteLength;
    if (sizeBytes === 0) {
      return c.json({ error: "Audio body must not be empty" }, 400);
    }
    if (sizeBytes > MAX_AUDIO_BYTES) {
      return c.json(
        { error: `Audio payload exceeds maximum size of ${MAX_AUDIO_BYTES} bytes` },
        413,
      );
    }

    const sha256Hash = await sha256BytesHex(audioBuffer);
    const expectedHash = c.req.header("x-audio-sha256")?.trim().toLowerCase();
    if (expectedHash && expectedHash !== sha256Hash) {
      return c.json(
        { error: "Uploaded audio SHA-256 does not match X-Audio-Sha256 header" },
        400,
      );
    }

    const audioFormat = ttsStage.audio_format;
    const contentType = c.req.header("content-type")?.trim() || contentTypeForFormat(audioFormat);
    const r2Key = `audio/${novelId}/${pipelineId}/${chapterNumber}.${audioFormat}`;
    const nowSec = unixNow();
    const expiresAt = nowSec + (ttlSeconds ?? DEFAULT_AUDIO_TTL_SECONDS);

    await c.env.BUCKET.put(r2Key, audioBuffer, {
      httpMetadata: {
        contentType,
      },
      customMetadata: {
        novel_id: novelId,
        pipeline_id: pipelineId,
        chapter_number: String(chapterNumber),
        tts_stage_id: ttsStage.id,
        sha256: sha256Hash,
      },
    });

    const existing = existingRes.results[0] as { id: string; r2_key: string } | undefined;
    const audioId = existing?.id ?? crypto.randomUUID();

    if (existing) {
      await c.env.DB.prepare(
        `UPDATE chapter_audio
         SET tts_stage_id = ?, r2_key = ?, sha256_hash = ?, size_bytes = ?,
             expires_at = ?, created_at = ?
         WHERE id = ?`,
      )
        .bind(ttsStage.id, r2Key, sha256Hash, sizeBytes, expiresAt, nowSec, audioId)
        .run();

      if (existing.r2_key !== r2Key) {
        await c.env.BUCKET.delete(existing.r2_key).catch(() => {});
      }
    } else {
      await c.env.DB.prepare(
        `INSERT INTO chapter_audio (
           id, novel_id, chapter_number, pipeline_id, tts_stage_id,
           r2_key, sha256_hash, size_bytes, expires_at, created_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      )
        .bind(
          audioId,
          novelId,
          chapterNumber,
          pipelineId,
          ttsStage.id,
          r2Key,
          sha256Hash,
          sizeBytes,
          expiresAt,
          nowSec,
        )
        .run();
    }

    logEvent("chapter_audio_uploaded", {
      audioId,
      novelId,
      pipelineId,
      chapterNumber,
      ttsStageId: ttsStage.id,
      sizeBytes,
      audioFormat,
      actor: c.get("auth").name,
    });

    return c.json(
      {
        id: audioId,
        novel_id: novelId,
        chapter_number: chapterNumber,
        pipeline_id: pipelineId,
        tts_stage_id: ttsStage.id,
        r2_key: r2Key,
        sha256_hash: sha256Hash,
        size_bytes: sizeBytes,
        audio_format: audioFormat,
        sample_rate_hz: Number(ttsStage.sample_rate_hz),
        bitrate_kbps: Number(ttsStage.bitrate_kbps),
        expires_at: expiresAt,
        created_at: nowSec,
      },
      201,
    );
  },
);

chapterAudioRoutes.get(
  "/",
  requireAnyRole,
  validateParam(chapterNumberParamSchema),
  validateQuery(pipelineQuerySchema),
  async (c) => {
    const novelId = trimmedParam(c, "id");
    if (!novelId) {
      return c.json({ error: "Novel not found" }, 404);
    }

    const { chapterNumber } = c.req.valid("param");
    const { pipeline_id: pipelineId } = c.req.valid("query");

    const row = await c.env.DB.prepare(
      `SELECT
         ca.id, ca.novel_id, ca.chapter_number, ca.pipeline_id, ca.tts_stage_id,
         ca.r2_key, ca.sha256_hash, ca.size_bytes, ca.expires_at, ca.created_at,
         ts.audio_format, ts.sample_rate_hz, ts.bitrate_kbps
       FROM chapter_audio ca
       JOIN tts_stages ts ON ts.id = ca.tts_stage_id
       WHERE ca.novel_id = ? AND ca.pipeline_id = ? AND ca.chapter_number = ?
       LIMIT 1`,
    )
      .bind(novelId, pipelineId, chapterNumber)
      .first<ChapterAudioRow>();

    if (!row) {
      return c.json({ error: "Chapter audio not found" }, 404);
    }

    const totalSize = Number(row.size_bytes);
    const rangeHeader = c.req.header("range");
    let parsedRange: ParsedByteRange | null = null;

    if (rangeHeader) {
      const rangeResult = parseRangeHeader(rangeHeader, totalSize);
      if (rangeResult === "invalid" || rangeResult === "unsatisfiable") {
        return new Response(null, {
          status: 416,
          headers: {
            "Content-Range": `bytes */${totalSize}`,
          },
        });
      }
      parsedRange = rangeResult;
    }

    const object = parsedRange
      ? await c.env.BUCKET.get(row.r2_key, {
          range: { offset: parsedRange.offset, length: parsedRange.length },
        })
      : await c.env.BUCKET.get(row.r2_key);

    if (!object) {
      return c.json({ error: "Audio object missing from storage" }, 404);
    }

    const headers = new Headers();
    headers.set(
      "Content-Type",
      object.httpMetadata?.contentType || contentTypeForFormat(row.audio_format),
    );
    headers.set("Accept-Ranges", "bytes");
    headers.set("ETag", object.httpEtag);
    headers.set("X-Audio-Sha256", row.sha256_hash);
    headers.set("Cache-Control", "private, max-age=3600");

    if (parsedRange) {
      headers.set("Content-Length", String(parsedRange.length));
      headers.set("Content-Range", `bytes ${parsedRange.start}-${parsedRange.end}/${totalSize}`);
      return new Response(object.body, { status: 206, headers });
    }

    headers.set("Content-Length", String(object.size));
    return new Response(object.body, { status: 200, headers });
  },
);

chapterAudioRoutes.delete(
  "/",
  requireAdmin,
  validateParam(chapterNumberParamSchema),
  validateQuery(pipelineQuerySchema),
  async (c) => {
    const novelId = trimmedParam(c, "id");
    if (!novelId) {
      return c.json({ error: "Novel not found" }, 404);
    }

    const { chapterNumber } = c.req.valid("param");
    const { pipeline_id: pipelineId } = c.req.valid("query");

    const row = await c.env.DB.prepare(
      `SELECT id, r2_key
       FROM chapter_audio
       WHERE novel_id = ? AND pipeline_id = ? AND chapter_number = ?
       LIMIT 1`,
    )
      .bind(novelId, pipelineId, chapterNumber)
      .first<{ id: string; r2_key: string }>();

    if (!row) {
      return c.json({ error: "Chapter audio not found" }, 404);
    }

    await c.env.BUCKET.delete(row.r2_key);
    await c.env.DB.prepare("DELETE FROM chapter_audio WHERE id = ?").bind(row.id).run();

    logEvent("chapter_audio_deleted", {
      audioId: row.id,
      novelId,
      pipelineId,
      chapterNumber,
      r2Key: row.r2_key,
      actor: c.get("auth").name,
    });

    return c.json({
      deleted: true,
      id: row.id,
      r2_key: row.r2_key,
    });
  },
);
