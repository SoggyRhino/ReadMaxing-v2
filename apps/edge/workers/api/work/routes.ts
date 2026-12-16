import { Hono } from "hono";
import type { Context } from "hono";
import { requireAuth, type AppEnv } from "../auth/middleware";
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

const STAGE_TYPES: ReadonlySet<string> = new Set(["REGEX", "AI", "TTS"]);

interface QueueProxyConfig {
  accountId: string;
  queueId: string;
  apiToken: string;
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

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

async function parseJsonObject(
  c: Context<AppEnv>,
  { allowEmpty = false }: { allowEmpty?: boolean } = {},
): Promise<Record<string, unknown> | null> {
  const raw = await c.req.text();
  if (raw.trim().length === 0) {
    return allowEmpty ? {} : null;
  }
  try {
    const parsed: unknown = JSON.parse(raw);
    return isPlainObject(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

function getQueueConfig(env: ApiEnv): QueueProxyConfig | null {
  const accountId = env.CF_ACCOUNT_ID?.trim() ?? "";
  const queueId = env.CF_QUEUE_ID?.trim() ?? "";
  const apiToken = env.CF_QUEUE_API_TOKEN?.trim() ?? "";
  if (!accountId || !queueId || !apiToken) {
    return null;
  }
  return { accountId, queueId, apiToken };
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
    console.error(
      JSON.stringify({
        worker: "readmaxing-edge",
        event: "work_feeder_trigger_failed",
        error: err instanceof Error ? err.message : String(err),
      }),
    );
    return null;
  }
}

export const workRoutes = new Hono<AppEnv>();

workRoutes.post("/pull", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const queueConfig = getQueueConfig(c.env);
  if (!queueConfig) {
    return c.json(
      {
        error:
          "Queue pull proxy is not configured (set CF_ACCOUNT_ID, CF_QUEUE_ID, and CF_QUEUE_API_TOKEN)",
      },
      503,
    );
  }

  const body = await parseJsonObject(c, { allowEmpty: true });
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  let batchSize = DEFAULT_BATCH_SIZE;
  if (body.batch_size !== undefined && body.batch_size !== null) {
    if (
      typeof body.batch_size !== "number" ||
      !Number.isSafeInteger(body.batch_size) ||
      body.batch_size < 1 ||
      body.batch_size > MAX_BATCH_SIZE
    ) {
      return c.json(
        { error: `Field 'batch_size' must be an integer between 1 and ${MAX_BATCH_SIZE}` },
        400,
      );
    }
    batchSize = body.batch_size;
  }

  let visibilityTimeoutMs = DEFAULT_VISIBILITY_TIMEOUT_MS;
  if (body.visibility_timeout_ms !== undefined && body.visibility_timeout_ms !== null) {
    if (
      typeof body.visibility_timeout_ms !== "number" ||
      !Number.isSafeInteger(body.visibility_timeout_ms) ||
      body.visibility_timeout_ms < MIN_VISIBILITY_TIMEOUT_MS ||
      body.visibility_timeout_ms > MAX_VISIBILITY_TIMEOUT_MS
    ) {
      return c.json(
        {
          error: `Field 'visibility_timeout_ms' must be an integer between ${MIN_VISIBILITY_TIMEOUT_MS} and ${MAX_VISIBILITY_TIMEOUT_MS}`,
        },
        400,
      );
    }
    visibilityTimeoutMs = body.visibility_timeout_ms;
  }

  const outcome = await callCloudflareQueueApi<CfPullResult>(queueConfig, "pull", {
    batch_size: batchSize,
    visibility_timeout_ms: visibilityTimeoutMs,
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

workRoutes.post("/complete", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const queueConfig = getQueueConfig(c.env);
  if (!queueConfig) {
    return c.json(
      {
        error:
          "Queue pull proxy is not configured (set CF_ACCOUNT_ID, CF_QUEUE_ID, and CF_QUEUE_API_TOKEN)",
      },
      503,
    );
  }

  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (typeof body.lease_id !== "string" || body.lease_id.trim().length === 0) {
    return c.json({ error: "Field 'lease_id' is required" }, 400);
  }
  const leaseId = body.lease_id.trim();

  if (typeof body.novel_id !== "string" || body.novel_id.trim().length === 0) {
    return c.json({ error: "Field 'novel_id' is required" }, 400);
  }
  const novelId = body.novel_id.trim();

  if (typeof body.pipeline_id !== "string" || body.pipeline_id.trim().length === 0) {
    return c.json({ error: "Field 'pipeline_id' is required" }, 400);
  }
  const pipelineId = body.pipeline_id.trim();

  if (
    typeof body.chapter_number !== "number" ||
    !Number.isSafeInteger(body.chapter_number) ||
    body.chapter_number < 1
  ) {
    return c.json({ error: "Field 'chapter_number' must be a positive integer" }, 400);
  }
  const chapterNumber = body.chapter_number;

  const [chapterRes, pipelineRes] = await c.env.DB.batch([
    c.env.DB.prepare(
      "SELECT id FROM chapters WHERE novel_id = ? AND chapter_number = ? LIMIT 1",
    ).bind(novelId, chapterNumber),
    c.env.DB.prepare("SELECT id FROM pipelines WHERE id = ? LIMIT 1").bind(pipelineId),
  ]);

  if (chapterRes.results.length === 0) {
    return c.json({ error: "Chapter not found" }, 404);
  }
  if (pipelineRes.results.length === 0) {
    return c.json({ error: "Pipeline not found" }, 404);
  }

  const nowSec = Math.floor(Date.now() / 1000);

  await c.env.DB.batch([
    c.env.DB.prepare(
      `INSERT INTO chapter_receipts (novel_id, pipeline_id, chapter_number, audio_id, failure_id, completed_at)
       VALUES (?, ?, ?, NULL, NULL, ?)
       ON CONFLICT(novel_id, pipeline_id, chapter_number) DO NOTHING`,
    ).bind(novelId, pipelineId, chapterNumber, nowSec),
    c.env.DB.prepare(
      `DELETE FROM chapter_dispatches
       WHERE novel_id = ? AND pipeline_id = ? AND chapter_number = ?`,
    ).bind(novelId, pipelineId, chapterNumber),
  ]);

  const ackOutcome = await callCloudflareQueueApi(queueConfig, "ack", {
    acks: [{ lease_id: leaseId }],
  });
  if (!ackOutcome.ok) {
    return c.json({ error: ackOutcome.error }, ackOutcome.status);
  }

  const feed = await triggerFeederBestEffort(c.env.DB, c.env.WORK_QUEUE, nowSec);

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "work_completed",
      novelId,
      pipelineId,
      chapterNumber,
      dispatchedCount: feed?.dispatched.length ?? 0,
      actor: auth.name,
    }),
  );

  return c.json({
    receipt: {
      novel_id: novelId,
      pipeline_id: pipelineId,
      chapter_number: chapterNumber,
      completed_at: nowSec,
    },
    acked: true,
    feed,
  });
});

workRoutes.post("/fail", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const queueConfig = getQueueConfig(c.env);
  if (!queueConfig) {
    return c.json(
      {
        error:
          "Queue pull proxy is not configured (set CF_ACCOUNT_ID, CF_QUEUE_ID, and CF_QUEUE_API_TOKEN)",
      },
      503,
    );
  }

  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (typeof body.lease_id !== "string" || body.lease_id.trim().length === 0) {
    return c.json({ error: "Field 'lease_id' is required" }, 400);
  }
  const leaseId = body.lease_id.trim();

  if (typeof body.novel_id !== "string" || body.novel_id.trim().length === 0) {
    return c.json({ error: "Field 'novel_id' is required" }, 400);
  }
  const novelId = body.novel_id.trim();

  if (typeof body.pipeline_id !== "string" || body.pipeline_id.trim().length === 0) {
    return c.json({ error: "Field 'pipeline_id' is required" }, 400);
  }
  const pipelineId = body.pipeline_id.trim();

  if (
    typeof body.chapter_number !== "number" ||
    !Number.isSafeInteger(body.chapter_number) ||
    body.chapter_number < 1
  ) {
    return c.json({ error: "Field 'chapter_number' must be a positive integer" }, 400);
  }
  const chapterNumber = body.chapter_number;

  if (typeof body.error_message !== "string" || body.error_message.trim().length === 0) {
    return c.json({ error: "Field 'error_message' is required" }, 400);
  }
  const errorMessage = body.error_message.trim().slice(0, MAX_ERROR_MESSAGE_LENGTH);

  let failedStageType: string | null = null;
  if (body.failed_stage_type !== undefined && body.failed_stage_type !== null) {
    if (typeof body.failed_stage_type !== "string") {
      return c.json({ error: "Field 'failed_stage_type' must be 'REGEX', 'AI', or 'TTS'" }, 400);
    }
    const normalized = body.failed_stage_type.trim().toUpperCase();
    if (!STAGE_TYPES.has(normalized)) {
      return c.json({ error: "Field 'failed_stage_type' must be 'REGEX', 'AI', or 'TTS'" }, 400);
    }
    failedStageType = normalized;
  }

  let failedStepOrder: number | null = null;
  if (body.failed_step_order !== undefined && body.failed_step_order !== null) {
    if (
      typeof body.failed_step_order !== "number" ||
      !Number.isSafeInteger(body.failed_step_order) ||
      body.failed_step_order < 1
    ) {
      return c.json({ error: "Field 'failed_step_order' must be a positive integer" }, 400);
    }
    failedStepOrder = body.failed_step_order;
  }

  let attempts = 1;
  if (body.attempts !== undefined && body.attempts !== null) {
    if (
      typeof body.attempts !== "number" ||
      !Number.isSafeInteger(body.attempts) ||
      body.attempts < 1
    ) {
      return c.json({ error: "Field 'attempts' must be a positive integer" }, 400);
    }
    attempts = body.attempts;
  }

  let permanent = false;
  if (body.permanent !== undefined && body.permanent !== null) {
    if (typeof body.permanent !== "boolean") {
      return c.json({ error: "Field 'permanent' must be a boolean" }, 400);
    }
    permanent = body.permanent;
  }

  let retryDelaySeconds = DEFAULT_RETRY_DELAY_SECONDS;
  if (body.retry_delay_seconds !== undefined && body.retry_delay_seconds !== null) {
    if (
      typeof body.retry_delay_seconds !== "number" ||
      !Number.isSafeInteger(body.retry_delay_seconds) ||
      body.retry_delay_seconds < 0 ||
      body.retry_delay_seconds > MAX_RETRY_DELAY_SECONDS
    ) {
      return c.json(
        {
          error: `Field 'retry_delay_seconds' must be an integer between 0 and ${MAX_RETRY_DELAY_SECONDS}`,
        },
        400,
      );
    }
    retryDelaySeconds = body.retry_delay_seconds;
  }

  const isPermanent = permanent || attempts >= MAX_ATTEMPTS;
  const auth = c.get("auth");

  if (!isPermanent) {
    const retryOutcome = await callCloudflareQueueApi(queueConfig, "ack", {
      retries: [{ lease_id: leaseId, delay_seconds: retryDelaySeconds }],
    });
    if (!retryOutcome.ok) {
      return c.json({ error: retryOutcome.error }, retryOutcome.status);
    }

    console.log(
      JSON.stringify({
        worker: "readmaxing-edge",
        event: "work_retried",
        novelId,
        pipelineId,
        chapterNumber,
        attempts,
        failedStageType,
        failedStepOrder,
        retryDelaySeconds,
        actor: auth.name,
      }),
    );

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

  const nowSec = Math.floor(Date.now() / 1000);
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

  await c.env.DB.batch([
    failureStmt,
    c.env.DB.prepare(
      `INSERT INTO chapter_receipts (novel_id, pipeline_id, chapter_number, audio_id, failure_id, completed_at)
       VALUES (?, ?, ?, NULL, ?, ?)
       ON CONFLICT(novel_id, pipeline_id, chapter_number) DO NOTHING`,
    ).bind(novelId, pipelineId, chapterNumber, failureId, nowSec),
    c.env.DB.prepare(
      `DELETE FROM chapter_dispatches
       WHERE novel_id = ? AND pipeline_id = ? AND chapter_number = ?`,
    ).bind(novelId, pipelineId, chapterNumber),
  ]);

  const ackOutcome = await callCloudflareQueueApi(queueConfig, "ack", {
    acks: [{ lease_id: leaseId }],
  });
  if (!ackOutcome.ok) {
    return c.json({ error: ackOutcome.error }, ackOutcome.status);
  }

  const feed = await triggerFeederBestEffort(c.env.DB, c.env.WORK_QUEUE, nowSec);

  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "work_failed_permanently",
      failureId,
      novelId,
      pipelineId,
      chapterNumber,
      attempts,
      failedStageType,
      failedStepOrder,
      dispatchedCount: feed?.dispatched.length ?? 0,
      actor: auth.name,
    }),
  );

  return c.json({
    action: "recorded_failure",
    failure_id: failureId,
    acked: true,
    feed,
  });
});
