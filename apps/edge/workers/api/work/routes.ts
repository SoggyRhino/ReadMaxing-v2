import { Hono } from "hono";
import { defineMiddleware } from "hono/handler";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../auth/middleware";
import { assertEntitiesExist, type EntityCheck } from "../db";
import { paginateQuery, paginationQueryFields, toPaginationParams } from "../pagination";
import { logError, logEvent, logWarn, unixNow } from "../utils";
import {
  booleanQuerySchema,
  idParam,
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullableTrimmedString,
  positiveIntStringSchema,
  trimmedEnum,
  validateJson,
  validateQuery,
} from "../validation";
import { runWindowFeeder, type FeedResult } from "../../../shared/window-feeder";

const DEFAULT_BATCH_SIZE = 1;
const MAX_BATCH_SIZE = 10;
const DEFAULT_VISIBILITY_TIMEOUT_MS = 300_000;
const MIN_VISIBILITY_TIMEOUT_MS = 10_000;
const MAX_VISIBILITY_TIMEOUT_MS = 43_200_000;
const MAX_ATTEMPTS = 3;
const DEFAULT_RETRY_DELAY_SECONDS = 30;
const MAX_RETRY_DELAY_SECONDS = 43_200;
const MAX_ERROR_MESSAGE_LENGTH = 2000;
const MAX_STAGE_TYPE_LENGTH = 64;
const QUEUE_API_TIMEOUT_MS = 15_000;

interface QueueProxyConfig {
  accountId: string;
  queueId: string;
  apiToken: string;
}

const QUEUE_NOT_CONFIGURED_ERROR =
  "Queue pull proxy is not configured (set CF_ACCOUNT_ID, CF_QUEUE_ID, and CF_QUEUE_API_TOKEN)";

function getQueueConfig(env: ApiEnv): QueueProxyConfig | null {
  const accountId = env.CF_ACCOUNT_ID?.trim();
  const queueId = env.CF_QUEUE_ID?.trim();
  const apiToken = env.CF_QUEUE_API_TOKEN?.trim();
  return accountId && queueId && apiToken ? { accountId, queueId, apiToken } : null;
}

interface CfQueueMessage {
  id: string;
  lease_id: string;
  attempts: number;
  timestamp_ms: number;
  body: unknown;
}

interface CfPullResult {
  message_backlog_count?: number;
  messages?: CfQueueMessage[];
}

interface CfApiEnvelope<T> {
  success?: boolean;
  result?: T;
  errors?: Array<{ code?: number; message?: string }>;
}

const pullWorkSchema = z.object({
  batch_size: nullishDefault(z.int().min(1).max(MAX_BATCH_SIZE), DEFAULT_BATCH_SIZE),
  visibility_timeout_ms: nullishDefault(
    z.int().min(MIN_VISIBILITY_TIMEOUT_MS).max(MAX_VISIBILITY_TIMEOUT_MS),
    DEFAULT_VISIBILITY_TIMEOUT_MS,
  ),
});

const workLeaseBaseSchema = z.object({
  lease_id: nonEmptyTrimmedString(),
  novel_id: nonEmptyTrimmedString(),
  pipeline_id: nonEmptyTrimmedString(),
  chapter_number: z.int().min(1),
});

const MAX_DURATION_MS = 86_400_000;
const MAX_STAGE_TIMING_KEYS = 32;

const completeWorkSchema = workLeaseBaseSchema.extend({
  audio_id: nullishDefault(nonEmptyTrimmedString(), null),
  duration_ms: z.int().min(0).max(MAX_DURATION_MS).nullish().transform((v) => v ?? null),
  stage_timings: z
    .record(nonEmptyTrimmedString(MAX_STAGE_TYPE_LENGTH), z.int().min(0).max(MAX_DURATION_MS))
    .refine((obj) => Object.keys(obj).length <= MAX_STAGE_TIMING_KEYS, "Too many stage timing entries")
    .nullish()
    .transform((v) => v ?? null),
});

const failWorkSchema = workLeaseBaseSchema.extend({
  error_message: nonEmptyTrimmedString().transform((msg) => msg.slice(0, MAX_ERROR_MESSAGE_LENGTH)),
  failed_stage_type: optionalNullableTrimmedString(MAX_STAGE_TYPE_LENGTH).transform((v) =>
    v ? v.toUpperCase() : null,
  ),
  failed_step_order: nullishDefault(z.int().min(1), null),
  attempts: nullishDefault(z.int().min(1), 1),
  permanent: nullishDefault(z.boolean(), false),
  retry_delay_seconds: nullishDefault(
    z.int().min(0).max(MAX_RETRY_DELAY_SECONDS),
    DEFAULT_RETRY_DELAY_SECONDS,
  ),
  duration_ms: z.int().min(0).max(MAX_DURATION_MS).nullish().transform((v) => v ?? null),
});

const heartbeatCurrentJobSchema = z.object({
  novel_id: nonEmptyTrimmedString(),
  pipeline_id: nonEmptyTrimmedString(),
  chapter_number: z.int().min(1),
  stage_type: optionalNullableTrimmedString(MAX_STAGE_TYPE_LENGTH).transform((v) =>
    v ? v.toUpperCase() : null,
  ),
  started_at: z.int().min(0).nullish().transform((v) => v ?? null),
});

const heartbeatSchema = z.object({
  state: trimmedEnum(["IDLE", "PROCESSING", "DRAINING", "STOPPED"], "upper"),
  started_at: z.int().min(0),
  hostname: optionalNullableTrimmedString(200),
  platform: optionalNullableTrimmedString(100),
  arch: optionalNullableTrimmedString(100),
  python_version: optionalNullableTrimmedString(64),
  worker_version: optionalNullableTrimmedString(64),
  cpu_cores: z.int().min(1).max(1024).nullish().transform((v) => v ?? null),
  cpu_percent: z.number().min(0).max(100).nullish().transform((v) => v ?? null),
  memory_used_mb: z.int().min(0).nullish().transform((v) => v ?? null),
  memory_total_mb: z.int().min(0).nullish().transform((v) => v ?? null),
  loaded_models: z
    .array(nonEmptyTrimmedString(200))
    .max(32)
    .nullish()
    .transform((v) => v ?? []),
  current_job: heartbeatCurrentJobSchema.nullish().transform((v) => v ?? null),
});

interface FailureRow {
  id: string;
  novel_id: string;
  novel_title: string;
  pipeline_id: string;
  pipeline_name: string;
  chapter_number: number;
  chapter_title: string | null;
  failed_stage_type: string | null;
  failed_step_order: number | null;
  error_message: string;
  attempt_count: number;
  created_at: number;
}

const listFailuresQuerySchema = z
  .object({
    ...paginationQueryFields,
    novel_id: nonEmptyTrimmedString().optional(),
    pipeline_id: nonEmptyTrimmedString().optional(),
  })
  .transform(({ page, limit, novel_id, pipeline_id }) => ({
    pagination: toPaginationParams({ page, limit }),
    novelId: novel_id ?? null,
    pipelineId: pipeline_id ?? null,
  }));

const deleteFailuresQuerySchema = z
  .object({
    novel_id: nonEmptyTrimmedString().optional(),
    pipeline_id: nonEmptyTrimmedString().optional(),
    chapter_number: positiveIntStringSchema.optional(),
    trigger: booleanQuerySchema,
  })
  .refine(
    (q) => q.novel_id !== undefined || q.pipeline_id !== undefined,
    "At least one of 'novel_id' or 'pipeline_id' is required",
  );

const triggerQuerySchema = z.object({
  trigger: booleanQuerySchema,
});

function formatFailure(row: FailureRow) {
  return {
    id: row.id,
    novel_id: row.novel_id,
    novel_title: row.novel_title,
    pipeline_id: row.pipeline_id,
    pipeline_name: row.pipeline_name,
    chapter_number: Number(row.chapter_number),
    chapter_title: row.chapter_title,
    failed_stage_type: row.failed_stage_type,
    failed_step_order: row.failed_step_order === null ? null : Number(row.failed_step_order),
    error_message: row.error_message,
    attempt_count: Number(row.attempt_count),
    created_at: Number(row.created_at),
  };
}

const requireQueueProxyConfig = defineMiddleware<AppEnv>(async (c, next) => {
  if (!getQueueConfig(c.env)) {
    return c.json({ error: QUEUE_NOT_CONFIGURED_ERROR }, 503);
  }
  await next();
});

async function callCloudflareQueueApi<T>(
  env: ApiEnv,
  action: "pull" | "ack",
  payload: Record<string, unknown>,
): Promise<{ ok: true; result: T } | { ok: false; status: 502 | 503; error: string }> {
  const config = getQueueConfig(env);
  if (!config) {
    return { ok: false, status: 503, error: QUEUE_NOT_CONFIGURED_ERROR };
  }

  const url = `https://api.cloudflare.com/client/v4/accounts/${encodeURIComponent(config.accountId)}/queues/${encodeURIComponent(config.queueId)}/messages/${action}`;

  let resp: Response;
  try {
    resp = await fetch(url, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${config.apiToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify(payload),
      signal: AbortSignal.timeout(QUEUE_API_TIMEOUT_MS),
    });
  } catch (err) {
    return {
      ok: false,
      status: 502,
      error: `Cloudflare Queues request failed: ${err instanceof Error ? err.message : String(err)}`,
    };
  }

  let parsed: CfApiEnvelope<T> | null = null;
  try {
    parsed = (await resp.json()) as CfApiEnvelope<T>;
  } catch {
    parsed = null;
  }

  if (!resp.ok || !parsed || parsed.success === false) {
    const upstreamMsg =
      parsed?.errors
        ?.map((e) => e.message)
        .filter((m): m is string => Boolean(m))
        .join("; ") || `HTTP ${resp.status}`;
    return {
      ok: false,
      status: 502,
      error: `Cloudflare Queues ${action} failed: ${upstreamMsg}`,
    };
  }

  return { ok: true, result: (parsed.result ?? {}) as T };
}

function normalizeMessageBody(body: unknown): unknown {
  if (typeof body !== "string") return body;
  try {
    return JSON.parse(body);
  } catch {
    return body;
  }
}

async function triggerFeederBestEffort(
  db: D1Database,
  workQueue: Queue,
  nowSec: number,
): Promise<FeedResult | null> {
  try {
    return await runWindowFeeder(db, workQueue, { nowSec });
  } catch (err) {
    logError("work_feeder_trigger_failed", {
      error: err instanceof Error ? err.message : String(err),
    });
    return null;
  }
}

async function finalizeReceiptAndAck(
  env: ApiEnv,
  params: {
    novelId: string;
    pipelineId: string;
    chapterNumber: number;
    leaseId: string;
    audioId: string | null;
    failureId: string | null;
    nowSec: number;
    workerTokenId?: string | null;
    workerName?: string;
    durationMs?: number | null;
    stageTimingsJson?: string | null;
    preStatements?: D1PreparedStatement[];
  },
): Promise<{
  ok: true;
  acked: boolean;
  ackError: string | null;
  feed: FeedResult | null;
}> {
  const {
    novelId,
    pipelineId,
    chapterNumber,
    leaseId,
    audioId,
    failureId,
    nowSec,
    workerTokenId = null,
    workerName = "worker",
    durationMs = null,
    stageTimingsJson = null,
    preStatements = [],
  } = params;

  const receiptStmt =
    failureId === null
      ? env.DB.prepare(
          `INSERT INTO chapter_receipts (
             novel_id, pipeline_id, chapter_number, audio_id, failure_id,
             completed_at, worker_token_id, processing_duration_ms, stage_timings_json
           )
           VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?)
           ON CONFLICT(novel_id, pipeline_id, chapter_number) DO UPDATE SET
             audio_id = excluded.audio_id,
             failure_id = NULL,
             completed_at = excluded.completed_at,
             worker_token_id = excluded.worker_token_id,
             processing_duration_ms = excluded.processing_duration_ms,
             stage_timings_json = excluded.stage_timings_json`,
        ).bind(
          novelId,
          pipelineId,
          chapterNumber,
          audioId,
          nowSec,
          workerTokenId,
          durationMs,
          stageTimingsJson,
        )
      : env.DB.prepare(
          `INSERT INTO chapter_receipts (
             novel_id, pipeline_id, chapter_number, audio_id, failure_id,
             completed_at, worker_token_id, processing_duration_ms, stage_timings_json
           )
           VALUES (?, ?, ?, NULL, ?, ?, ?, ?, NULL)
           ON CONFLICT(novel_id, pipeline_id, chapter_number) DO NOTHING`,
        ).bind(
          novelId,
          pipelineId,
          chapterNumber,
          failureId,
          nowSec,
          workerTokenId,
          durationMs,
        );

  const workerStatsStmts: D1PreparedStatement[] = [];
  if (workerTokenId !== null) {
    if (failureId === null) {
      workerStatsStmts.push(
        env.DB.prepare(
          `INSERT INTO worker_nodes (
             token_id, name, state, started_at, last_heartbeat_at,
             chapters_completed, chapters_failed, total_processing_ms,
             last_chapter_duration_ms, last_completed_at, created_at, updated_at
           )
           VALUES (?, ?, 'IDLE', ?, ?, 1, 0, COALESCE(?, 0), ?, ?, ?, ?)
           ON CONFLICT(token_id) DO UPDATE SET
             chapters_completed = worker_nodes.chapters_completed + 1,
             total_processing_ms = worker_nodes.total_processing_ms + COALESCE(excluded.last_chapter_duration_ms, 0),
             last_chapter_duration_ms = COALESCE(excluded.last_chapter_duration_ms, worker_nodes.last_chapter_duration_ms),
             last_completed_at = excluded.last_completed_at,
             current_novel_id = NULL,
             current_pipeline_id = NULL,
             current_chapter_number = NULL,
             current_stage_type = NULL,
             current_job_started_at = NULL,
             updated_at = excluded.updated_at`,
        ).bind(
          workerTokenId,
          workerName,
          nowSec,
          nowSec,
          durationMs,
          durationMs,
          nowSec,
          nowSec,
          nowSec,
        ),
      );
    } else {
      workerStatsStmts.push(
        env.DB.prepare(
          `INSERT INTO worker_nodes (
             token_id, name, state, started_at, last_heartbeat_at,
             chapters_completed, chapters_failed, total_processing_ms,
             created_at, updated_at
           )
           VALUES (?, ?, 'IDLE', ?, ?, 0, 1, 0, ?, ?)
           ON CONFLICT(token_id) DO UPDATE SET
             chapters_failed = worker_nodes.chapters_failed + 1,
             current_novel_id = NULL,
             current_pipeline_id = NULL,
             current_chapter_number = NULL,
             current_stage_type = NULL,
             current_job_started_at = NULL,
             updated_at = excluded.updated_at`,
        ).bind(workerTokenId, workerName, nowSec, nowSec, nowSec, nowSec),
      );
    }
  }

  await env.DB.batch([
    ...preStatements,
    receiptStmt,
    env.DB.prepare(
      `DELETE FROM chapter_dispatches
       WHERE novel_id = ? AND pipeline_id = ? AND chapter_number = ?`,
    ).bind(novelId, pipelineId, chapterNumber),
    ...workerStatsStmts,
  ]);

  const ackOutcome = await callCloudflareQueueApi(env, "ack", {
    acks: [{ lease_id: leaseId }],
  });
  if (!ackOutcome.ok) {
    logWarn("work_ack_failed_after_commit", {
      novelId,
      pipelineId,
      chapterNumber,
      leaseId,
      audioId,
      failureId,
      error: ackOutcome.error,
    });
    const feed = await triggerFeederBestEffort(env.DB, env.WORK_QUEUE, nowSec);
    return { ok: true, acked: false, ackError: ackOutcome.error, feed };
  }

  const feed = await triggerFeederBestEffort(env.DB, env.WORK_QUEUE, nowSec);
  return { ok: true, acked: true, ackError: null, feed };
}

export const workRoutes = new Hono<AppEnv>();

workRoutes.use("*", requireAnyRole);
workRoutes.use("/pull", requireQueueProxyConfig);
workRoutes.use("/complete", requireQueueProxyConfig);
workRoutes.use("/fail", requireQueueProxyConfig);

workRoutes.post("/heartbeat", validateJson(heartbeatSchema), async (c) => {
  const auth = c.get("auth");
  if (!auth.tokenId) {
    return c.json({ error: "Heartbeat requires a device auth token" }, 400);
  }

  const body = c.req.valid("json");
  const nowSec = unixNow();
  const job = body.current_job;

  await c.env.DB.prepare(
    `INSERT INTO worker_nodes (
       token_id, name, hostname, platform, arch, python_version, worker_version,
       cpu_cores, cpu_percent, memory_used_mb, memory_total_mb, loaded_models_json,
       state, started_at, last_heartbeat_at,
       current_novel_id, current_pipeline_id, current_chapter_number,
       current_stage_type, current_job_started_at,
       created_at, updated_at
     )
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(token_id) DO UPDATE SET
       name = excluded.name,
       hostname = excluded.hostname,
       platform = excluded.platform,
       arch = excluded.arch,
       python_version = excluded.python_version,
       worker_version = excluded.worker_version,
       cpu_cores = excluded.cpu_cores,
       cpu_percent = excluded.cpu_percent,
       memory_used_mb = excluded.memory_used_mb,
       memory_total_mb = excluded.memory_total_mb,
       loaded_models_json = excluded.loaded_models_json,
       state = excluded.state,
       started_at = excluded.started_at,
       last_heartbeat_at = excluded.last_heartbeat_at,
       current_novel_id = excluded.current_novel_id,
       current_pipeline_id = excluded.current_pipeline_id,
       current_chapter_number = excluded.current_chapter_number,
       current_stage_type = excluded.current_stage_type,
       current_job_started_at = excluded.current_job_started_at,
       updated_at = excluded.updated_at`,
  )
    .bind(
      auth.tokenId,
      auth.name,
      body.hostname,
      body.platform,
      body.arch,
      body.python_version,
      body.worker_version,
      body.cpu_cores,
      body.cpu_percent,
      body.memory_used_mb,
      body.memory_total_mb,
      JSON.stringify(body.loaded_models),
      body.state,
      body.started_at,
      nowSec,
      job?.novel_id ?? null,
      job?.pipeline_id ?? null,
      job?.chapter_number ?? null,
      job?.stage_type ?? null,
      job?.started_at ?? null,
      nowSec,
      nowSec,
    )
    .run();

  return c.json({
    ok: true,
    token_id: auth.tokenId,
    server_time: nowSec,
  });
});

workRoutes.post("/pull", validateJson(pullWorkSchema, { allowEmpty: true }), async (c) => {
  const { batch_size, visibility_timeout_ms } = c.req.valid("json");

  const outcome = await callCloudflareQueueApi<CfPullResult>(c.env, "pull", {
    batch_size,
    visibility_timeout_ms,
  });

  if (!outcome.ok) {
    return c.json({ error: outcome.error }, outcome.status);
  }

  const rawMessages = Array.isArray(outcome.result.messages) ? outcome.result.messages : [];
  const messages = rawMessages.map((msg) => ({
    id: msg.id,
    lease_id: msg.lease_id,
    attempts: Number(msg.attempts ?? 1),
    timestamp_ms: Number(msg.timestamp_ms ?? 0),
    body: normalizeMessageBody(msg.body),
  }));

  return c.json({
    messages,
    message_backlog_count: Number(outcome.result.message_backlog_count ?? 0),
  });
});

workRoutes.post("/complete", validateJson(completeWorkSchema), async (c) => {
  const {
    lease_id: leaseId,
    novel_id: novelId,
    pipeline_id: pipelineId,
    chapter_number: chapterNumber,
    audio_id: audioId,
    duration_ms: durationMs,
    stage_timings: stageTimings,
  } = c.req.valid("json");

  const checks: EntityCheck[] = [
    {
      statement: c.env.DB.prepare(
        "SELECT id FROM chapters WHERE novel_id = ? AND chapter_number = ? LIMIT 1",
      ).bind(novelId, chapterNumber),
      error: "Chapter not found",
    },
    {
      statement: c.env.DB.prepare("SELECT id FROM pipelines WHERE id = ? LIMIT 1").bind(pipelineId),
      error: "Pipeline not found",
    },
  ];
  if (audioId !== null) {
    checks.push({
      statement: c.env.DB.prepare(
        `SELECT id FROM chapter_audio
         WHERE id = ? AND novel_id = ? AND pipeline_id = ? AND chapter_number = ?
         LIMIT 1`,
      ).bind(audioId, novelId, pipelineId, chapterNumber),
      error: "Chapter audio not found",
    });
  }

  const existence = await assertEntitiesExist(c.env.DB, checks);
  if (!existence.ok) {
    return c.json({ error: existence.error }, existence.status);
  }

  const auth = c.get("auth");
  const nowSec = unixNow();
  const finalized = await finalizeReceiptAndAck(c.env, {
    novelId,
    pipelineId,
    chapterNumber,
    leaseId,
    audioId,
    failureId: null,
    nowSec,
    workerTokenId: auth.tokenId,
    workerName: auth.name,
    durationMs,
    stageTimingsJson: stageTimings ? JSON.stringify(stageTimings) : null,
  });

  logEvent("work_completed", {
    novelId,
    pipelineId,
    chapterNumber,
    audioId,
    durationMs,
    acked: finalized.acked,
    dispatchedCount: finalized.feed?.dispatched.length ?? 0,
    actor: auth.name,
  });

  return c.json({
    receipt: {
      novel_id: novelId,
      pipeline_id: pipelineId,
      chapter_number: chapterNumber,
      audio_id: audioId,
      completed_at: nowSec,
    },
    persisted: true,
    acked: finalized.acked,
    ...(finalized.ackError ? { ack_error: finalized.ackError } : {}),
    feed: finalized.feed,
  });
});

workRoutes.post("/fail", validateJson(failWorkSchema), async (c) => {
  const {
    lease_id: leaseId,
    novel_id: novelId,
    pipeline_id: pipelineId,
    chapter_number: chapterNumber,
    error_message: errorMessage,
    failed_stage_type: failedStageType,
    failed_step_order: failedStepOrder,
    attempts,
    permanent,
    retry_delay_seconds: retryDelaySeconds,
    duration_ms: durationMs,
  } = c.req.valid("json");

  const isPermanent = permanent || attempts >= MAX_ATTEMPTS;
  const auth = c.get("auth");

  if (!isPermanent) {
    const retryOutcome = await callCloudflareQueueApi(c.env, "ack", {
      retries: [{ lease_id: leaseId, delay_seconds: retryDelaySeconds }],
    });
    if (!retryOutcome.ok) {
      return c.json({ error: retryOutcome.error }, retryOutcome.status);
    }

    logEvent("work_retried", {
      novelId,
      pipelineId,
      chapterNumber,
      attempts,
      failedStageType,
      failedStepOrder,
      retryDelaySeconds,
      durationMs,
      actor: auth.name,
    });

    return c.json({
      action: "retried",
      acked: true,
      retry_delay_seconds: retryDelaySeconds,
    });
  }

  const existence = await assertEntitiesExist(c.env.DB, [
    {
      statement: c.env.DB.prepare(
        "SELECT id FROM chapters WHERE novel_id = ? AND chapter_number = ? LIMIT 1",
      ).bind(novelId, chapterNumber),
      error: "Chapter not found",
    },
    {
      statement: c.env.DB.prepare("SELECT id FROM pipelines WHERE id = ? LIMIT 1").bind(pipelineId),
      error: "Pipeline not found",
    },
  ]);
  if (!existence.ok) {
    return c.json({ error: existence.error }, existence.status);
  }

  const nowSec = unixNow();
  const candidateFailureId = crypto.randomUUID();
  const upsertedFailure = await c.env.DB.prepare(
    `INSERT INTO chapter_failures (
       id, novel_id, pipeline_id, chapter_number,
       failed_stage_type, failed_step_order, error_message, attempt_count, created_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(novel_id, pipeline_id, chapter_number) DO UPDATE SET
       failed_stage_type = excluded.failed_stage_type,
       failed_step_order = excluded.failed_step_order,
       error_message = excluded.error_message,
       attempt_count = excluded.attempt_count,
       created_at = excluded.created_at
     RETURNING id`,
  )
    .bind(
      candidateFailureId,
      novelId,
      pipelineId,
      chapterNumber,
      failedStageType,
      failedStepOrder,
      errorMessage,
      attempts,
      nowSec,
    )
    .first<{ id: string }>();
  const failureId = upsertedFailure?.id ?? candidateFailureId;

  const finalized = await finalizeReceiptAndAck(c.env, {
    novelId,
    pipelineId,
    chapterNumber,
    leaseId,
    audioId: null,
    failureId,
    nowSec,
    workerTokenId: auth.tokenId,
    workerName: auth.name,
    durationMs,
  });

  logEvent("work_failed_permanently", {
    failureId,
    novelId,
    pipelineId,
    chapterNumber,
    attempts,
    failedStageType,
    failedStepOrder,
    durationMs,
    acked: finalized.acked,
    dispatchedCount: finalized.feed?.dispatched.length ?? 0,
    actor: auth.name,
  });

  return c.json({
    action: "recorded_failure",
    failure_id: failureId,
    persisted: true,
    acked: finalized.acked,
    ...(finalized.ackError ? { ack_error: finalized.ackError } : {}),
    feed: finalized.feed,
  });
});

workRoutes.get("/failures", validateQuery(listFailuresQuerySchema), async (c) => {
  const { pagination, novelId, pipelineId } = c.req.valid("query");

  const conditions: string[] = [];
  const params: string[] = [];
  if (novelId !== null) {
    conditions.push("f.novel_id = ?");
    params.push(novelId);
  }
  if (pipelineId !== null) {
    conditions.push("f.pipeline_id = ?");
    params.push(pipelineId);
  }
  const whereClause = conditions.length > 0 ? `WHERE ${conditions.join(" AND ")}` : "";

  const { items: failures, pagination: meta } = await paginateQuery<
    FailureRow,
    ReturnType<typeof formatFailure>
  >(c.env.DB, {
    countStmt: c.env.DB.prepare(
      `SELECT COUNT(*) AS total FROM chapter_failures f ${whereClause}`,
    ).bind(...params),
    itemsStmt: c.env.DB.prepare(
      `SELECT
         f.id,
         f.novel_id,
         n.title AS novel_title,
         f.pipeline_id,
         p.name AS pipeline_name,
         f.chapter_number,
         ch.chapter_title,
         f.failed_stage_type,
         f.failed_step_order,
         f.error_message,
         f.attempt_count,
         f.created_at
       FROM chapter_failures f
       JOIN novels n ON n.id = f.novel_id
       JOIN pipelines p ON p.id = f.pipeline_id
       LEFT JOIN chapters ch
         ON ch.novel_id = f.novel_id AND ch.chapter_number = f.chapter_number
       ${whereClause}
       ORDER BY f.created_at DESC, f.id ASC
       LIMIT ? OFFSET ?`,
    ).bind(...params, pagination.limit, pagination.offset),
    pagination,
    map: formatFailure,
  });

  return c.json({
    failures,
    pagination: meta,
  });
});

workRoutes.delete(
  "/failures",
  requireAdmin,
  validateQuery(deleteFailuresQuerySchema),
  async (c) => {
    const {
      novel_id: novelId,
      pipeline_id: pipelineId,
      chapter_number: chapterNumber,
      trigger,
    } = c.req.valid("query");

    const conditions: string[] = [];
    const params: Array<string | number> = [];
    if (novelId !== undefined) {
      conditions.push("novel_id = ?");
      params.push(novelId);
    }
    if (pipelineId !== undefined) {
      conditions.push("pipeline_id = ?");
      params.push(pipelineId);
    }
    if (chapterNumber !== undefined) {
      conditions.push("chapter_number = ?");
      params.push(chapterNumber);
    }
    const whereClause = conditions.join(" AND ");
    const existsConditions = conditions.map((cond) => `cf.${cond}`).join(" AND ");

    const [, deleteFailuresRes] = await c.env.DB.batch([
      c.env.DB.prepare(
        `DELETE FROM chapter_dispatches
         WHERE EXISTS (
           SELECT 1 FROM chapter_failures cf
           WHERE cf.novel_id = chapter_dispatches.novel_id
             AND cf.pipeline_id = chapter_dispatches.pipeline_id
             AND cf.chapter_number = chapter_dispatches.chapter_number
             AND ${existsConditions}
         )`,
      ).bind(...params),
      c.env.DB.prepare(`DELETE FROM chapter_failures WHERE ${whereClause} RETURNING id`).bind(
        ...params,
      ),
    ]);

    const deletedCount = deleteFailuresRes.results.length;
    const feed = trigger
      ? await triggerFeederBestEffort(c.env.DB, c.env.WORK_QUEUE, unixNow())
      : null;

    logEvent("work_failures_cleared", {
      novelId: novelId ?? null,
      pipelineId: pipelineId ?? null,
      chapterNumber: chapterNumber ?? null,
      deletedCount,
      dispatchedCount: feed?.dispatched.length ?? 0,
      actor: c.get("auth").name,
    });

    return c.json({
      deleted: deletedCount,
      novel_id: novelId ?? null,
      pipeline_id: pipelineId ?? null,
      chapter_number: chapterNumber ?? null,
      feed,
    });
  },
);

workRoutes.delete(
  "/failures/:id",
  requireAdmin,
  idParam("Failure not found"),
  validateQuery(triggerQuerySchema),
  async (c) => {
    const failureId = c.get("resourceId");
    const { trigger } = c.req.valid("query");

    const existing = await c.env.DB.prepare(
      `SELECT id, novel_id, pipeline_id, chapter_number
       FROM chapter_failures
       WHERE id = ?
       LIMIT 1`,
    )
      .bind(failureId)
      .first<{ id: string; novel_id: string; pipeline_id: string; chapter_number: number }>();

    if (!existing) {
      return c.json({ error: "Failure not found" }, 404);
    }

    await c.env.DB.batch([
      c.env.DB.prepare(
        `DELETE FROM chapter_dispatches
         WHERE novel_id = ? AND pipeline_id = ? AND chapter_number = ?`,
      ).bind(existing.novel_id, existing.pipeline_id, existing.chapter_number),
      c.env.DB.prepare("DELETE FROM chapter_failures WHERE id = ?").bind(failureId),
    ]);

    const feed = trigger
      ? await triggerFeederBestEffort(c.env.DB, c.env.WORK_QUEUE, unixNow())
      : null;

    logEvent("work_failure_cleared", {
      failureId,
      novelId: existing.novel_id,
      pipelineId: existing.pipeline_id,
      chapterNumber: Number(existing.chapter_number),
      dispatchedCount: feed?.dispatched.length ?? 0,
      actor: c.get("auth").name,
    });

    return c.json({
      deleted: true,
      id: failureId,
      novel_id: existing.novel_id,
      pipeline_id: existing.pipeline_id,
      chapter_number: Number(existing.chapter_number),
      feed,
    });
  },
);
