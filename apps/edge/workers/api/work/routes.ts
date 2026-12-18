import { Hono } from "hono";
import type { Context } from "hono";
import { defineMiddleware } from "hono/handler";
import { z } from "zod";
import { requireAnyRole, type AppEnv } from "../auth/middleware";
import { logError, logEvent, unixNow } from "../utils";
import {
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullableTrimmedString,
  validateJson,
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

type WorkEnv = {
  Bindings: ApiEnv;
  Variables: AppEnv["Variables"] & {
    queueConfig: QueueProxyConfig;
  };
};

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

const queueConfigSchema = z.object({
  CF_ACCOUNT_ID: nonEmptyTrimmedString(),
  CF_QUEUE_ID: nonEmptyTrimmedString(),
  CF_QUEUE_API_TOKEN: nonEmptyTrimmedString(),
});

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

const completeWorkSchema = workLeaseBaseSchema.extend({
  audio_id: nullishDefault(nonEmptyTrimmedString(), null),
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
});

function requireQueueConfig() {
  return defineMiddleware<WorkEnv>(async (c, next) => {
    const parsed = queueConfigSchema.safeParse(c.env);
    if (!parsed.success) {
      return c.json(
        {
          error:
            "Queue pull proxy is not configured (set CF_ACCOUNT_ID, CF_QUEUE_ID, and CF_QUEUE_API_TOKEN)",
        },
        503,
      );
    }

    c.set("queueConfig", {
      accountId: parsed.data.CF_ACCOUNT_ID,
      queueId: parsed.data.CF_QUEUE_ID,
      apiToken: parsed.data.CF_QUEUE_API_TOKEN,
    });
    await next();
  });
}

async function callCloudflareQueueApi<T>(
  config: QueueProxyConfig,
  action: "pull" | "ack",
  payload: Record<string, unknown>,
): Promise<{ ok: true; result: T } | { ok: false; status: 502; error: string }> {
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
  c: Context<WorkEnv>,
  params: {
    novelId: string;
    pipelineId: string;
    chapterNumber: number;
    leaseId: string;
    audioId: string | null;
    failureId: string | null;
    nowSec: number;
    preStatements?: D1PreparedStatement[];
  },
): Promise<{ ok: true; feed: FeedResult | null } | { ok: false; status: 502; error: string }> {
  const {
    novelId,
    pipelineId,
    chapterNumber,
    leaseId,
    audioId,
    failureId,
    nowSec,
    preStatements = [],
  } = params;

  const receiptStmt =
    failureId === null
      ? c.env.DB.prepare(
          `INSERT INTO chapter_receipts (novel_id, pipeline_id, chapter_number, audio_id, failure_id, completed_at)
           VALUES (?, ?, ?, ?, NULL, ?)
           ON CONFLICT(novel_id, pipeline_id, chapter_number) DO UPDATE SET
             audio_id = excluded.audio_id,
             failure_id = NULL,
             completed_at = excluded.completed_at`,
        ).bind(novelId, pipelineId, chapterNumber, audioId, nowSec)
      : c.env.DB.prepare(
          `INSERT INTO chapter_receipts (novel_id, pipeline_id, chapter_number, audio_id, failure_id, completed_at)
           VALUES (?, ?, ?, NULL, ?, ?)
           ON CONFLICT(novel_id, pipeline_id, chapter_number) DO NOTHING`,
        ).bind(novelId, pipelineId, chapterNumber, failureId, nowSec);

  await c.env.DB.batch([
    ...preStatements,
    receiptStmt,
    c.env.DB.prepare(
      `DELETE FROM chapter_dispatches
       WHERE novel_id = ? AND pipeline_id = ? AND chapter_number = ?`,
    ).bind(novelId, pipelineId, chapterNumber),
  ]);

  const ackOutcome = await callCloudflareQueueApi(c.get("queueConfig"), "ack", {
    acks: [{ lease_id: leaseId }],
  });
  if (!ackOutcome.ok) {
    return ackOutcome;
  }

  const feed = await triggerFeederBestEffort(c.env.DB, c.env.WORK_QUEUE, nowSec);
  return { ok: true, feed };
}

export const workRoutes = new Hono<WorkEnv>();

workRoutes.use("*", requireAnyRole, requireQueueConfig());

workRoutes.post("/pull", validateJson(pullWorkSchema, { allowEmpty: true }), async (c) => {
  const { batch_size, visibility_timeout_ms } = c.req.valid("json");

  const outcome = await callCloudflareQueueApi<CfPullResult>(c.get("queueConfig"), "pull", {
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
  } = c.req.valid("json");

  const checkStmts: D1PreparedStatement[] = [
    c.env.DB.prepare(
      "SELECT id FROM chapters WHERE novel_id = ? AND chapter_number = ? LIMIT 1",
    ).bind(novelId, chapterNumber),
    c.env.DB.prepare("SELECT id FROM pipelines WHERE id = ? LIMIT 1").bind(pipelineId),
  ];
  if (audioId !== null) {
    checkStmts.push(
      c.env.DB.prepare(
        `SELECT id FROM chapter_audio
         WHERE id = ? AND novel_id = ? AND pipeline_id = ? AND chapter_number = ?
         LIMIT 1`,
      ).bind(audioId, novelId, pipelineId, chapterNumber),
    );
  }

  const checkResults = await c.env.DB.batch(checkStmts);
  const [chapterRes, pipelineRes, audioRes] = checkResults;

  if (chapterRes.results.length === 0) {
    return c.json({ error: "Chapter not found" }, 404);
  }
  if (pipelineRes.results.length === 0) {
    return c.json({ error: "Pipeline not found" }, 404);
  }
  if (audioId !== null && audioRes.results.length === 0) {
    return c.json({ error: "Chapter audio not found" }, 404);
  }

  const nowSec = unixNow();
  const finalized = await finalizeReceiptAndAck(c, {
    novelId,
    pipelineId,
    chapterNumber,
    leaseId,
    audioId,
    failureId: null,
    nowSec,
  });
  if (!finalized.ok) {
    return c.json({ error: finalized.error }, finalized.status);
  }

  logEvent("work_completed", {
    novelId,
    pipelineId,
    chapterNumber,
    audioId,
    dispatchedCount: finalized.feed?.dispatched.length ?? 0,
    actor: c.get("auth").name,
  });

  return c.json({
    receipt: {
      novel_id: novelId,
      pipeline_id: pipelineId,
      chapter_number: chapterNumber,
      audio_id: audioId,
      completed_at: nowSec,
    },
    acked: true,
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
  } = c.req.valid("json");

  const isPermanent = permanent || attempts >= MAX_ATTEMPTS;
  const auth = c.get("auth");

  if (!isPermanent) {
    const retryOutcome = await callCloudflareQueueApi(c.get("queueConfig"), "ack", {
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
      actor: auth.name,
    });

    return c.json({
      action: "retried",
      acked: true,
      retry_delay_seconds: retryDelaySeconds,
    });
  }

  const [chapterRes, pipelineRes, existingFailureRes] = await c.env.DB.batch([
    c.env.DB.prepare(
      "SELECT id FROM chapters WHERE novel_id = ? AND chapter_number = ? LIMIT 1",
    ).bind(novelId, chapterNumber),
    c.env.DB.prepare("SELECT id FROM pipelines WHERE id = ? LIMIT 1").bind(pipelineId),
    c.env.DB.prepare(
      "SELECT id FROM chapter_failures WHERE novel_id = ? AND pipeline_id = ? AND chapter_number = ? LIMIT 1",
    ).bind(novelId, pipelineId, chapterNumber),
  ]);

  if (chapterRes.results.length === 0) {
    return c.json({ error: "Chapter not found" }, 404);
  }
  if (pipelineRes.results.length === 0) {
    return c.json({ error: "Pipeline not found" }, 404);
  }

  const nowSec = unixNow();
  const existingFailure = existingFailureRes.results[0] as { id: string } | undefined;
  const failureId = existingFailure?.id ?? crypto.randomUUID();

  const failureStmt = existingFailure
    ? c.env.DB.prepare(
        `UPDATE chapter_failures
         SET failed_stage_type = ?, failed_step_order = ?, error_message = ?,
             attempt_count = ?, created_at = ?
         WHERE id = ?`,
      ).bind(failedStageType, failedStepOrder, errorMessage, attempts, nowSec, failureId)
    : c.env.DB.prepare(
        `INSERT INTO chapter_failures (
           id, novel_id, pipeline_id, chapter_number,
           failed_stage_type, failed_step_order, error_message, attempt_count, created_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      ).bind(
        failureId,
        novelId,
        pipelineId,
        chapterNumber,
        failedStageType,
        failedStepOrder,
        errorMessage,
        attempts,
        nowSec,
      );

  const finalized = await finalizeReceiptAndAck(c, {
    novelId,
    pipelineId,
    chapterNumber,
    leaseId,
    audioId: null,
    failureId,
    nowSec,
    preStatements: [failureStmt],
  });
  if (!finalized.ok) {
    return c.json({ error: finalized.error }, finalized.status);
  }

  logEvent("work_failed_permanently", {
    failureId,
    novelId,
    pipelineId,
    chapterNumber,
    attempts,
    failedStageType,
    failedStepOrder,
    dispatchedCount: finalized.feed?.dispatched.length ?? 0,
    actor: auth.name,
  });

  return c.json({
    action: "recorded_failure",
    failure_id: failureId,
    acked: true,
    feed: finalized.feed,
  });
});
