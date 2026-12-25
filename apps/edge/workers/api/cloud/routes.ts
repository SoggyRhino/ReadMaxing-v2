import { Hono } from "hono";
import { z } from "zod";
import { purgeExpiredArtifacts } from "../../../shared/cleanup";
import { DEFAULT_MAX_IN_FLIGHT } from "../../../shared/window-feeder";
import { requireAdmin, type AppEnv } from "../auth/middleware";
import { logEvent, parseJsonArray, safeJsonParse, unixNow } from "../utils";
import { booleanQuerySchema, positiveIntStringSchema, validateQuery } from "../validation";
import {
  fetchCloudUsage,
  fetchD1FileSizeBytes,
  rangeToSeconds,
  type CloudRange,
} from "./analytics";
import { estimateModelCostUsd } from "./pricing";

export const ONLINE_THRESHOLD_SECONDS = 90;
const SEVEN_DAYS_SECONDS = 7 * 86_400;

const cloudRangeSchema = z
  .string()
  .optional()
  .transform((raw) => (raw ?? "24h").trim().toLowerCase())
  .pipe(z.enum(["24h", "7d", "30d"]));

const overviewQuerySchema = z.object({
  range: cloudRangeSchema,
});

const usageQuerySchema = z.object({
  range: cloudRangeSchema,
  refresh: booleanQuerySchema,
});

const aiQuerySchema = z.object({
  range: cloudRangeSchema,
});

const activityQuerySchema = z.object({
  limit: positiveIntStringSchema
    .optional()
    .transform((v) => Math.min(v ?? 20, 100)),
});

interface CountRow {
  count: number;
}

interface WorkerRow {
  token_id: string;
  name: string;
  hostname: string | null;
  platform: string | null;
  arch: string | null;
  python_version: string | null;
  worker_version: string | null;
  cpu_cores: number | null;
  cpu_percent: number | null;
  memory_used_mb: number | null;
  memory_total_mb: number | null;
  loaded_models_json: string;
  state: "IDLE" | "PROCESSING" | "DRAINING" | "STOPPED";
  started_at: number;
  last_heartbeat_at: number;
  current_novel_id: string | null;
  current_novel_title: string | null;
  current_pipeline_id: string | null;
  current_pipeline_name: string | null;
  current_chapter_number: number | null;
  current_stage_type: string | null;
  current_job_started_at: number | null;
  chapters_completed: number;
  chapters_failed: number;
  total_processing_ms: number;
  last_chapter_duration_ms: number | null;
  last_completed_at: number | null;
}

interface WorkerRecentRow {
  worker_token_id: string;
  chapters_last_24h: number;
  recent_avg_chapter_ms: number | null;
}

interface AiModelAggRow {
  provider: string;
  model: string;
  requests: number;
  cached_requests: number;
  error_count: number;
  input_tokens: number;
  output_tokens: number;
  avg_latency_ms: number | null;
}

export const cloudRoutes = new Hono<AppEnv>();

cloudRoutes.use("*", requireAdmin);

cloudRoutes.get("/overview", validateQuery(overviewQuerySchema), async (c) => {
  const { range } = c.req.valid("query");
  const nowSec = unixNow();
  const onlineCutoff = nowSec - ONLINE_THRESHOLD_SECONDS;
  const rangeCutoff = nowSec - rangeToSeconds(range as CloudRange);

  const [
    cronRes,
    workersRes,
    avgDurationRes,
    cursorsRes,
    inFlightRes,
    failuresRes,
    countsRes,
  ] = await c.env.DB.batch([
    c.env.DB.prepare(
      "SELECT value_json, updated_at FROM system_status WHERE key = 'cron_feeder_last_run' LIMIT 1",
    ),
    c.env.DB.prepare(
      `SELECT
         COUNT(*) AS total,
         SUM(CASE WHEN state != 'STOPPED' AND last_heartbeat_at >= ? THEN 1 ELSE 0 END) AS online,
         SUM(CASE WHEN state = 'PROCESSING' AND last_heartbeat_at >= ? THEN 1 ELSE 0 END) AS processing
       FROM worker_nodes`,
    ).bind(onlineCutoff, onlineCutoff),
    c.env.DB.prepare(
      `SELECT AVG(processing_duration_ms) AS avg_ms
       FROM chapter_receipts
       WHERE completed_at >= ?
         AND failure_id IS NULL
         AND processing_duration_ms IS NOT NULL`,
    ).bind(rangeCutoff),
    c.env.DB.prepare(
      `SELECT
         SUM(CASE WHEN status = 'ACTIVE' THEN 1 ELSE 0 END) AS active_cursors,
         SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END) AS pending_cursors,
         MAX(CASE WHEN status = 'ACTIVE' THEN window_size ELSE NULL END) AS active_window_size
       FROM novel_cursors`,
    ),
    c.env.DB.prepare(
      `SELECT COUNT(*) AS count
       FROM chapter_dispatches d
       WHERE NOT EXISTS (
         SELECT 1 FROM chapter_receipts r
         WHERE r.novel_id = d.novel_id
           AND r.pipeline_id = d.pipeline_id
           AND r.chapter_number = d.chapter_number
       )`,
    ),
    c.env.DB.prepare("SELECT COUNT(*) AS count FROM chapter_failures"),
    c.env.DB.prepare(
      `SELECT
         (SELECT COUNT(*) FROM novels) AS novels,
         (SELECT COUNT(*) FROM chapters) AS chapters,
         (SELECT COUNT(*) FROM pipelines) AS pipelines,
         (SELECT COUNT(*) FROM ai_stages) + (SELECT COUNT(*) FROM regex_stages) + (SELECT COUNT(*) FROM tts_stages) AS stages,
         (SELECT COUNT(*) FROM auth_tokens WHERE revoked_at IS NULL) AS tokens`,
    ),
  ]);

  const cronRow = cronRes.results[0] as { value_json: string; updated_at: number } | undefined;
  const cronFeeder = cronRow
    ? safeJsonParse<Record<string, unknown> | null>(cronRow.value_json, null)
    : null;

  const workersRow = workersRes.results[0] as
    | { total: number; online: number | null; processing: number | null }
    | undefined;
  const avgDurationRow = avgDurationRes.results[0] as { avg_ms: number | null } | undefined;
  const cursorsRow = cursorsRes.results[0] as
    | {
        active_cursors: number | null;
        pending_cursors: number | null;
        active_window_size: number | null;
      }
    | undefined;
  const inFlight = Number(((inFlightRes.results[0] as CountRow | undefined)?.count) ?? 0);
  const failuresCount = Number(((failuresRes.results[0] as CountRow | undefined)?.count) ?? 0);
  const countsRow = countsRes.results[0] as
    | { novels: number; chapters: number; pipelines: number; stages: number; tokens: number }
    | undefined;

  return c.json({
    server_time: nowSec,
    cron_feeder: cronFeeder,
    workers_summary: {
      online: Number(workersRow?.online ?? 0),
      processing: Number(workersRow?.processing ?? 0),
      total: Number(workersRow?.total ?? 0),
      avg_chapter_ms:
        avgDurationRow?.avg_ms !== null && avgDurationRow?.avg_ms !== undefined
          ? Math.round(Number(avgDurationRow.avg_ms))
          : null,
    },
    queue_summary: {
      active_cursors: Number(cursorsRow?.active_cursors ?? 0),
      pending_cursors: Number(cursorsRow?.pending_cursors ?? 0),
      in_flight: inFlight,
      window_size:
        cursorsRow?.active_window_size !== null && cursorsRow?.active_window_size !== undefined
          ? Number(cursorsRow.active_window_size)
          : DEFAULT_MAX_IN_FLIGHT,
      failures_count: failuresCount,
    },
    counts: {
      novels: Number(countsRow?.novels ?? 0),
      chapters: Number(countsRow?.chapters ?? 0),
      pipelines: Number(countsRow?.pipelines ?? 0),
      stages: Number(countsRow?.stages ?? 0),
      tokens: Number(countsRow?.tokens ?? 0),
    },
  });
});

cloudRoutes.get("/usage", validateQuery(usageQuerySchema), async (c) => {
  const { range, refresh } = c.req.valid("query");
  const payload = await fetchCloudUsage(c.env, range as CloudRange, unixNow(), { refresh });
  return c.json(payload);
});

cloudRoutes.get("/workers", async (c) => {
  const nowSec = unixNow();
  const last24hCutoff = nowSec - 86_400;

  const [workersRes, recentRes] = await c.env.DB.batch([
    c.env.DB.prepare(
      `SELECT
         w.token_id,
         w.name,
         w.hostname,
         w.platform,
         w.arch,
         w.python_version,
         w.worker_version,
         w.cpu_cores,
         w.cpu_percent,
         w.memory_used_mb,
         w.memory_total_mb,
         w.loaded_models_json,
         w.state,
         w.started_at,
         w.last_heartbeat_at,
         w.current_novel_id,
         n.title AS current_novel_title,
         w.current_pipeline_id,
         p.name AS current_pipeline_name,
         w.current_chapter_number,
         w.current_stage_type,
         w.current_job_started_at,
         w.chapters_completed,
         w.chapters_failed,
         w.total_processing_ms,
         w.last_chapter_duration_ms,
         w.last_completed_at
       FROM worker_nodes w
       LEFT JOIN novels n ON n.id = w.current_novel_id
       LEFT JOIN pipelines p ON p.id = w.current_pipeline_id
       ORDER BY w.last_heartbeat_at DESC, w.name ASC`,
    ),
    c.env.DB.prepare(
      `SELECT
         worker_token_id,
         COUNT(*) AS chapters_last_24h,
         AVG(processing_duration_ms) AS recent_avg_chapter_ms
       FROM chapter_receipts
       WHERE worker_token_id IS NOT NULL
         AND failure_id IS NULL
         AND completed_at >= ?
       GROUP BY worker_token_id`,
    ).bind(last24hCutoff),
  ]);

  const recentByToken = new Map<string, WorkerRecentRow>();
  for (const row of recentRes.results as WorkerRecentRow[]) {
    recentByToken.set(row.worker_token_id, row);
  }

  const workers = (workersRes.results as WorkerRow[]).map((row) => {
    const online =
      row.state !== "STOPPED" && nowSec - Number(row.last_heartbeat_at) <= ONLINE_THRESHOLD_SECONDS;
    const uptimeSeconds = online
      ? Math.max(0, nowSec - Number(row.started_at))
      : Math.max(0, Number(row.last_heartbeat_at) - Number(row.started_at));
    const chaptersCompleted = Number(row.chapters_completed);
    const totalProcessingMs = Number(row.total_processing_ms);
    const avgChapterMs =
      chaptersCompleted > 0 && totalProcessingMs > 0
        ? Math.round(totalProcessingMs / chaptersCompleted)
        : null;

    const recent = recentByToken.get(row.token_id);
    const chaptersLast24h = Number(recent?.chapters_last_24h ?? 0);
    const recentAvgChapterMs =
      recent?.recent_avg_chapter_ms !== null && recent?.recent_avg_chapter_ms !== undefined
        ? Math.round(Number(recent.recent_avg_chapter_ms))
        : null;

    const effectiveHours = Math.max(1 / 60, Math.min(24, uptimeSeconds / 3600));
    const chaptersPerHour =
      chaptersLast24h > 0
        ? Math.round((chaptersLast24h / Math.max(1, effectiveHours)) * 10) / 10
        : 0;

    const currentJob =
      online && row.current_novel_id && row.current_pipeline_id && row.current_chapter_number !== null
        ? {
            novel_id: row.current_novel_id,
            novel_title: row.current_novel_title,
            pipeline_id: row.current_pipeline_id,
            pipeline_name: row.current_pipeline_name,
            chapter_number: Number(row.current_chapter_number),
            stage_type: row.current_stage_type,
            started_at:
              row.current_job_started_at === null ? null : Number(row.current_job_started_at),
          }
        : null;

    return {
      token_id: row.token_id,
      name: row.name,
      online,
      state: row.state,
      uptime_seconds: uptimeSeconds,
      chapters_completed: chaptersCompleted,
      chapters_failed: Number(row.chapters_failed),
      chapters_last_24h: chaptersLast24h,
      avg_chapter_ms: avgChapterMs,
      recent_avg_chapter_ms: recentAvgChapterMs,
      last_chapter_duration_ms:
        row.last_chapter_duration_ms === null ? null : Number(row.last_chapter_duration_ms),
      chapters_per_hour: chaptersPerHour,
      cpu_cores: row.cpu_cores === null ? null : Number(row.cpu_cores),
      cpu_percent: row.cpu_percent === null ? null : Number(row.cpu_percent),
      memory_used_mb: row.memory_used_mb === null ? null : Number(row.memory_used_mb),
      memory_total_mb: row.memory_total_mb === null ? null : Number(row.memory_total_mb),
      loaded_models: parseJsonArray<string>(row.loaded_models_json),
      hostname: row.hostname,
      platform: row.platform,
      arch: row.arch,
      python_version: row.python_version,
      worker_version: row.worker_version,
      started_at: Number(row.started_at),
      last_heartbeat_at: Number(row.last_heartbeat_at),
      last_completed_at: row.last_completed_at === null ? null : Number(row.last_completed_at),
      current_job: currentJob,
    };
  });

  // Sort online workers first, then processing, then most recently seen
  workers.sort((a, b) => {
    if (a.online !== b.online) return a.online ? -1 : 1;
    if (a.state === "PROCESSING" && b.state !== "PROCESSING") return -1;
    if (b.state === "PROCESSING" && a.state !== "PROCESSING") return 1;
    return b.last_heartbeat_at - a.last_heartbeat_at;
  });

  return c.json({
    workers,
    online_threshold_seconds: ONLINE_THRESHOLD_SECONDS,
    server_time: nowSec,
  });
});

cloudRoutes.get("/ai", validateQuery(aiQuerySchema), async (c) => {
  const { range } = c.req.valid("query");
  const nowSec = unixNow();
  const cutoff = nowSec - rangeToSeconds(range as CloudRange);

  const [byModelRes, cacheStatsRes, topCacheNovelsRes] = await c.env.DB.batch([
    c.env.DB.prepare(
      `SELECT
         provider,
         model,
         COUNT(*) AS requests,
         SUM(CASE WHEN cached = 1 THEN 1 ELSE 0 END) AS cached_requests,
         SUM(CASE WHEN status = 'error' THEN 1 ELSE 0 END) AS error_count,
         COALESCE(SUM(CASE WHEN cached = 0 THEN COALESCE(input_tokens, 0) ELSE 0 END), 0) AS input_tokens,
         COALESCE(SUM(CASE WHEN cached = 0 THEN COALESCE(output_tokens, 0) ELSE 0 END), 0) AS output_tokens,
         AVG(CASE WHEN cached = 0 AND latency_ms IS NOT NULL THEN latency_ms ELSE NULL END) AS avg_latency_ms
       FROM ai_usage_events
       WHERE created_at >= ?
       GROUP BY provider, model
       ORDER BY (input_tokens + output_tokens) DESC, requests DESC`,
    ).bind(cutoff),
    c.env.DB.prepare(
      `SELECT
         COUNT(*) AS entry_count,
         COALESCE(SUM(LENGTH(CAST(output_content AS BLOB))), 0) AS total_bytes
       FROM ai_artifact_cache`,
    ),
    c.env.DB.prepare(
      `SELECT
         ac.novel_id,
         n.title AS novel_title,
         COUNT(*) AS entry_count,
         COALESCE(SUM(LENGTH(CAST(ac.output_content AS BLOB))), 0) AS total_bytes
       FROM ai_artifact_cache ac
       JOIN novels n ON n.id = ac.novel_id
       GROUP BY ac.novel_id
       ORDER BY total_bytes DESC
       LIMIT 8`,
    ),
  ]);

  let totalRequests = 0;
  let cachedRequests = 0;
  let errorCount = 0;
  let inputTokens = 0;
  let outputTokens = 0;
  let weightedLatencySum = 0;
  let weightedLatencyCount = 0;
  let estimatedCostSum = 0;
  let hasAnyEstimatedCost = false;

  const byModel = (byModelRes.results as AiModelAggRow[]).map((row) => {
    const reqs = Number(row.requests);
    const cached = Number(row.cached_requests);
    const uncached = Math.max(0, reqs - cached);
    const errs = Number(row.error_count);
    const inTok = Number(row.input_tokens);
    const outTok = Number(row.output_tokens);
    const avgLat =
      row.avg_latency_ms !== null && row.avg_latency_ms !== undefined
        ? Math.round(Number(row.avg_latency_ms))
        : null;
    const cost = estimateModelCostUsd(row.provider, row.model, inTok, outTok);

    totalRequests += reqs;
    cachedRequests += cached;
    errorCount += errs;
    inputTokens += inTok;
    outputTokens += outTok;
    if (avgLat !== null && uncached > 0) {
      weightedLatencySum += avgLat * uncached;
      weightedLatencyCount += uncached;
    }
    if (cost !== null) {
      estimatedCostSum += cost;
      hasAnyEstimatedCost = true;
    }

    return {
      provider: row.provider,
      model: row.model,
      requests: reqs,
      cached_requests: cached,
      error_count: errs,
      input_tokens: inTok,
      output_tokens: outTok,
      total_tokens: inTok + outTok,
      avg_latency_ms: avgLat,
      estimated_cost_usd: cost,
    };
  });

  const uncachedRequests = Math.max(0, totalRequests - cachedRequests);
  const cacheHitRate =
    totalRequests > 0 ? Math.round((cachedRequests / totalRequests) * 1000) / 1000 : 0;
  const avgLatencyMs =
    weightedLatencyCount > 0 ? Math.round(weightedLatencySum / weightedLatencyCount) : null;

  const cacheStatsRow = cacheStatsRes.results[0] as
    | { entry_count: number; total_bytes: number }
    | undefined;

  return c.json({
    range,
    summary: {
      total_requests: totalRequests,
      cached_requests: cachedRequests,
      uncached_requests: uncachedRequests,
      error_count: errorCount,
      cache_hit_rate: cacheHitRate,
      input_tokens: inputTokens,
      output_tokens: outputTokens,
      total_tokens: inputTokens + outputTokens,
      avg_latency_ms: avgLatencyMs,
      estimated_cost_usd: hasAnyEstimatedCost
        ? Math.round(estimatedCostSum * 1_000_000) / 1_000_000
        : null,
    },
    by_model: byModel,
    cache: {
      entry_count: Number(cacheStatsRow?.entry_count ?? 0),
      total_bytes: Number(cacheStatsRow?.total_bytes ?? 0),
      top_novels: (
        topCacheNovelsRes.results as Array<{
          novel_id: string;
          novel_title: string;
          entry_count: number;
          total_bytes: number;
        }>
      ).map((r) => ({
        novel_id: r.novel_id,
        novel_title: r.novel_title,
        entry_count: Number(r.entry_count),
        total_bytes: Number(r.total_bytes),
      })),
    },
  });
});

cloudRoutes.get("/storage", async (c) => {
  const nowSec = unixNow();
  const soonCutoff = nowSec + SEVEN_DAYS_SECONDS;

  const [d1FileSizeBytes, batchResults] = await Promise.all([
    fetchD1FileSizeBytes(c.env),
    c.env.DB.batch([
      c.env.DB.prepare(
        `SELECT
           COALESCE(SUM(size_bytes), 0) AS total_bytes,
           COUNT(*) AS object_count,
           SUM(CASE WHEN expires_at > ? AND expires_at <= ? THEN 1 ELSE 0 END) AS expiring_7d_count,
           COALESCE(SUM(CASE WHEN expires_at > ? AND expires_at <= ? THEN size_bytes ELSE 0 END), 0) AS expiring_7d_bytes,
           SUM(CASE WHEN expires_at <= ? THEN 1 ELSE 0 END) AS expired_pending_count
         FROM chapter_audio`,
      ).bind(nowSec, soonCutoff, nowSec, soonCutoff, nowSec),
      c.env.DB.prepare(
        `SELECT
           COALESCE(ts.audio_format, 'unknown') AS audio_format,
           COUNT(*) AS object_count,
           COALESCE(SUM(ca.size_bytes), 0) AS total_bytes
         FROM chapter_audio ca
         LEFT JOIN tts_stages ts ON ts.id = ca.tts_stage_id
         GROUP BY COALESCE(ts.audio_format, 'unknown')
         ORDER BY total_bytes DESC`,
      ),
      c.env.DB.prepare(
        `SELECT
           ca.novel_id,
           n.title AS novel_title,
           COUNT(*) AS object_count,
           COALESCE(SUM(ca.size_bytes), 0) AS total_bytes
         FROM chapter_audio ca
         JOIN novels n ON n.id = ca.novel_id
         GROUP BY ca.novel_id
         ORDER BY total_bytes DESC
         LIMIT 10`,
      ),
      c.env.DB.prepare(
        `SELECT
           COALESCE((SELECT SUM(LENGTH(CAST(raw_content AS BLOB))) FROM chapters), 0) AS chapters_text_bytes,
           COALESCE((SELECT SUM(LENGTH(CAST(output_content AS BLOB))) FROM ai_artifact_cache), 0) AS ai_cache_bytes,
           (SELECT COUNT(*) FROM novels) AS novels,
           (SELECT COUNT(*) FROM chapters) AS chapters,
           (SELECT COUNT(*) FROM chapter_audio) AS chapter_audio,
           (SELECT COUNT(*) FROM chapter_receipts) AS chapter_receipts,
           (SELECT COUNT(*) FROM chapter_failures) AS chapter_failures,
           (SELECT COUNT(*) FROM ai_artifact_cache) AS ai_artifact_cache,
           (SELECT COUNT(*) FROM ai_usage_events) AS ai_usage_events,
           (SELECT COUNT(*) FROM pipelines) AS pipelines,
           (SELECT COUNT(*) FROM novel_cursors) AS cursors,
           (SELECT COUNT(*) FROM auth_tokens) AS auth_tokens`,
      ),
    ]),
  ]);

  const [r2TotalsRes, byFormatRes, topNovelsRes, d1StatsRes] = batchResults;

  const r2Row = r2TotalsRes.results[0] as
    | {
        total_bytes: number;
        object_count: number;
        expiring_7d_count: number | null;
        expiring_7d_bytes: number;
        expired_pending_count: number | null;
      }
    | undefined;

  const d1Row = d1StatsRes.results[0] as
    | {
        chapters_text_bytes: number;
        ai_cache_bytes: number;
        novels: number;
        chapters: number;
        chapter_audio: number;
        chapter_receipts: number;
        chapter_failures: number;
        ai_artifact_cache: number;
        ai_usage_events: number;
        pipelines: number;
        cursors: number;
        auth_tokens: number;
      }
    | undefined;

  return c.json({
    r2: {
      total_bytes: Number(r2Row?.total_bytes ?? 0),
      object_count: Number(r2Row?.object_count ?? 0),
      expiring_7d_count: Number(r2Row?.expiring_7d_count ?? 0),
      expiring_7d_bytes: Number(r2Row?.expiring_7d_bytes ?? 0),
      expired_pending_count: Number(r2Row?.expired_pending_count ?? 0),
      by_format: (
        byFormatRes.results as Array<{
          audio_format: string;
          object_count: number;
          total_bytes: number;
        }>
      ).map((r) => ({
        audio_format: r.audio_format,
        object_count: Number(r.object_count),
        total_bytes: Number(r.total_bytes),
      })),
      top_novels: (
        topNovelsRes.results as Array<{
          novel_id: string;
          novel_title: string;
          object_count: number;
          total_bytes: number;
        }>
      ).map((r) => ({
        novel_id: r.novel_id,
        novel_title: r.novel_title,
        object_count: Number(r.object_count),
        total_bytes: Number(r.total_bytes),
      })),
    },
    d1: {
      file_size_bytes: d1FileSizeBytes,
      chapters_text_bytes: Number(d1Row?.chapters_text_bytes ?? 0),
      ai_cache_bytes: Number(d1Row?.ai_cache_bytes ?? 0),
      row_counts: {
        novels: Number(d1Row?.novels ?? 0),
        chapters: Number(d1Row?.chapters ?? 0),
        chapter_audio: Number(d1Row?.chapter_audio ?? 0),
        chapter_receipts: Number(d1Row?.chapter_receipts ?? 0),
        chapter_failures: Number(d1Row?.chapter_failures ?? 0),
        ai_artifact_cache: Number(d1Row?.ai_artifact_cache ?? 0),
        ai_usage_events: Number(d1Row?.ai_usage_events ?? 0),
        pipelines: Number(d1Row?.pipelines ?? 0),
        cursors: Number(d1Row?.cursors ?? 0),
        auth_tokens: Number(d1Row?.auth_tokens ?? 0),
      },
    },
  });
});

cloudRoutes.post("/storage/purge-expired", async (c) => {
  const nowSec = unixNow();
  const cleanup = await purgeExpiredArtifacts(c.env.DB, c.env.BUCKET, nowSec);

  logEvent("cloud_storage_purged", {
    expiredAudioPurged: cleanup.expiredAudioPurged,
    expiredPairingCodesPurged: cleanup.expiredPairingCodesPurged,
    aiEventsPruned: cleanup.aiEventsPruned,
    actor: c.get("auth").name,
  });

  return c.json({
    expired_audio_purged: cleanup.expiredAudioPurged,
    expired_pairing_codes_purged: cleanup.expiredPairingCodesPurged,
    ai_events_pruned: cleanup.aiEventsPruned,
  });
});

cloudRoutes.get("/activity", validateQuery(activityQuerySchema), async (c) => {
  const { limit } = c.req.valid("query");

  const res = await c.env.DB.prepare(
    `SELECT
       cr.novel_id,
       n.title AS novel_title,
       cr.pipeline_id,
       p.name AS pipeline_name,
       cr.chapter_number,
       ch.chapter_title,
       COALESCE(wn.name, at.name) AS worker_name,
       cr.processing_duration_ms AS duration_ms,
       ca.size_bytes AS audio_size_bytes,
       CASE WHEN cr.failure_id IS NOT NULL THEN 1 ELSE 0 END AS failed,
       cr.completed_at
     FROM chapter_receipts cr
     JOIN novels n ON n.id = cr.novel_id
     JOIN pipelines p ON p.id = cr.pipeline_id
     LEFT JOIN chapters ch
       ON ch.novel_id = cr.novel_id AND ch.chapter_number = cr.chapter_number
     LEFT JOIN chapter_audio ca ON ca.id = cr.audio_id
     LEFT JOIN worker_nodes wn ON wn.token_id = cr.worker_token_id
     LEFT JOIN auth_tokens at ON at.id = cr.worker_token_id
     ORDER BY cr.completed_at DESC, cr.chapter_number DESC
     LIMIT ?`,
  )
    .bind(limit)
    .all<{
      novel_id: string;
      novel_title: string;
      pipeline_id: string;
      pipeline_name: string;
      chapter_number: number;
      chapter_title: string | null;
      worker_name: string | null;
      duration_ms: number | null;
      audio_size_bytes: number | null;
      failed: number;
      completed_at: number;
    }>();

  return c.json({
    items: res.results.map((row) => ({
      novel_id: row.novel_id,
      novel_title: row.novel_title,
      pipeline_id: row.pipeline_id,
      pipeline_name: row.pipeline_name,
      chapter_number: Number(row.chapter_number),
      chapter_title: row.chapter_title,
      worker_name: row.worker_name,
      duration_ms: row.duration_ms === null ? null : Number(row.duration_ms),
      audio_size_bytes: row.audio_size_bytes === null ? null : Number(row.audio_size_bytes),
      failed: Boolean(row.failed),
      completed_at: Number(row.completed_at),
    })),
  });
});
