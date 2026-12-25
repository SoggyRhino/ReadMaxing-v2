import { logWarn } from "../utils";

export type CloudRange = "24h" | "7d" | "30d";

export interface UsageDataPoint {
  ts: number;
  value: number;
  secondary: number | null;
}

export interface UsageMetricSeries {
  total: number;
  unit: string;
  secondary_label: string | null;
  secondary_value: string | null;
  points: UsageDataPoint[];
}

export interface CloudUsagePayload {
  range: CloudRange;
  bucket_interval: "hour" | "day";
  source: "cloudflare_graphql" | "d1_fallback";
  analytics_configured: boolean;
  warning: string | null;
  series: {
    workers: UsageMetricSeries;
    d1_writes: UsageMetricSeries;
    d1_reads: UsageMetricSeries;
    queues: UsageMetricSeries;
    r2_ops: UsageMetricSeries;
  };
}

const ANALYTICS_TIMEOUT_MS = 10_000;
const ANALYTICS_CACHE_TTL_SECONDS = 60;

const R2_CLASS_A_ACTIONS = new Set([
  "ListBuckets",
  "PutBucket",
  "ListObjects",
  "ListObjectsV2",
  "PutObject",
  "CopyObject",
  "CompleteMultipartUpload",
  "CreateMultipartUpload",
  "LifecycleStorageTierTransition",
  "ListMultipartUploads",
  "UploadPart",
  "UploadPartCopy",
  "ListParts",
  "PutBucketEncryption",
  "PutBucketCors",
  "PutBucketLifecycleConfiguration",
  "DeleteBucketCors",
]);

export function rangeToSeconds(range: CloudRange): number {
  switch (range) {
    case "24h":
      return 24 * 3600;
    case "7d":
      return 7 * 86_400;
    case "30d":
      return 30 * 86_400;
  }
}

interface BucketSpec {
  bucketInterval: "hour" | "day";
  bucketSec: number;
  bucketCount: number;
  startSec: number;
  endSec: number;
  timestamps: number[];
}

function buildBucketSpec(range: CloudRange, nowSec: number): BucketSpec {
  const bucketInterval = range === "24h" ? "hour" : "day";
  const bucketSec = bucketInterval === "hour" ? 3600 : 86_400;
  const bucketCount = range === "24h" ? 24 : range === "7d" ? 7 : 30;
  const currentBucket = Math.floor(nowSec / bucketSec) * bucketSec;
  const startSec = currentBucket - (bucketCount - 1) * bucketSec;
  const endSec = currentBucket + bucketSec;

  const timestamps: number[] = [];
  for (let i = 0; i < bucketCount; i++) {
    timestamps.push(startSec + i * bucketSec);
  }
  return { bucketInterval, bucketSec, bucketCount, startSec, endSec, timestamps };
}

function parseBucketTimestamp(raw: string | undefined, bucketSec: number): number | null {
  if (!raw) return null;
  const iso = raw.includes("T") ? raw : `${raw}T00:00:00Z`;
  const parsedMs = Date.parse(iso);
  if (Number.isNaN(parsedMs)) return null;
  return Math.floor(parsedMs / 1000 / bucketSec) * bucketSec;
}

function formatCompactNumber(value: number): string {
  if (value >= 1_000_000) return `${(value / 1_000_000).toFixed(1)}M`;
  if (value >= 1_000) return `${(value / 1_000).toFixed(1)}k`;
  return String(Math.round(value));
}

interface GraphQlWorkersRow {
  dimensions?: { datetimeHour?: string; date?: string };
  sum?: { requests?: number; errors?: number; subrequests?: number };
  quantiles?: { cpuTimeP50?: number; cpuTimeP99?: number };
}

interface GraphQlD1Row {
  dimensions?: { datetimeHour?: string; date?: string };
  sum?: { rowsRead?: number; rowsWritten?: number; readQueries?: number; writeQueries?: number };
}

interface GraphQlQueueOpsRow {
  dimensions?: { datetimeHour?: string; date?: string };
  sum?: { billableOperations?: number };
}

interface GraphQlQueueBacklogRow {
  avg?: { messages?: number; bytes?: number };
}

interface GraphQlR2Row {
  dimensions?: { datetimeHour?: string; date?: string; actionType?: string };
  sum?: { requests?: number };
}

interface GraphQlResponse {
  data?: {
    viewer?: {
      accounts?: Array<{
        workersInvocationsAdaptive?: GraphQlWorkersRow[];
        d1AnalyticsAdaptiveGroups?: GraphQlD1Row[];
        queueMessageOperationsAdaptiveGroups?: GraphQlQueueOpsRow[];
        queuesBacklogAdaptiveGroups?: GraphQlQueueBacklogRow[];
        r2OperationsAdaptiveGroups?: GraphQlR2Row[];
      }>;
    };
  };
  errors?: Array<{ message?: string }>;
}

function buildGraphQlQuery(includeQueues: boolean, isHourly: boolean): string {
  const timeDim = isHourly ? "datetimeHour" : "date";
  const timeFilter = isHourly
    ? "datetime_geq: $since, datetime_lt: $until"
    : "date_geq: $sinceDate, date_lt: $untilDate";
  const workersFilter = isHourly
    ? "datetime_geq: $since, datetime_lt: $until, scriptName_in: $scriptNames"
    : "date_geq: $sinceDate, date_lt: $untilDate, scriptName_in: $scriptNames";

  const queueBlocks = includeQueues
    ? `
        queueMessageOperationsAdaptiveGroups(
          limit: 1000
          filter: { ${timeFilter}, queueId: $queueId }
          orderBy: [${timeDim}_ASC]
        ) {
          dimensions { ${timeDim} }
          sum { billableOperations }
        }
        queuesBacklogAdaptiveGroups(
          limit: 100
          filter: { ${timeFilter}, queueId: $queueId }
        ) {
          avg { messages bytes }
        }`
    : "";

  return `
    query CloudUsage(
      $accountTag: string!
      $since: Time!
      $until: Time!
      $sinceDate: Date!
      $untilDate: Date!
      $scriptNames: [string!]!
      $databaseId: string!
      $bucketName: string!
      ${includeQueues ? "$queueId: string!" : ""}
    ) {
      viewer {
        accounts(filter: { accountTag: $accountTag }) {
          workersInvocationsAdaptive(
            limit: 1000
            filter: { ${workersFilter} }
            orderBy: [${timeDim}_ASC]
          ) {
            dimensions { ${timeDim} }
            sum { requests errors subrequests }
            quantiles { cpuTimeP50 cpuTimeP99 }
          }
          d1AnalyticsAdaptiveGroups(
            limit: 1000
            filter: { ${timeFilter}, databaseId: $databaseId }
            orderBy: [${timeDim}_ASC]
          ) {
            dimensions { ${timeDim} }
            sum { rowsRead rowsWritten readQueries writeQueries }
          }
          ${queueBlocks}
          r2OperationsAdaptiveGroups(
            limit: 2000
            filter: { ${timeFilter}, bucketName: $bucketName }
            orderBy: [${timeDim}_ASC]
          ) {
            dimensions { ${timeDim} actionType }
            sum { requests }
          }
        }
      }
    }
  `;
}

export async function buildD1FallbackUsage(
  db: D1Database,
  range: CloudRange,
  nowSec: number,
  options: { analyticsConfigured: boolean; warning: string | null },
): Promise<CloudUsagePayload> {
  const spec = buildBucketSpec(range, nowSec);

  const [receiptsRes, aiRes, audioRes, dispatchesRes] = await db.batch([
    db
      .prepare(
        `SELECT
           CAST(completed_at / ? AS INTEGER) * ? AS bucket_ts,
           COUNT(*) AS total,
           SUM(CASE WHEN failure_id IS NOT NULL THEN 1 ELSE 0 END) AS failed
         FROM chapter_receipts
         WHERE completed_at >= ?
         GROUP BY bucket_ts`,
      )
      .bind(spec.bucketSec, spec.bucketSec, spec.startSec),
    db
      .prepare(
        `SELECT
           CAST(created_at / ? AS INTEGER) * ? AS bucket_ts,
           COUNT(*) AS total,
           SUM(CASE WHEN cached = 1 THEN 1 ELSE 0 END) AS cached_count,
           SUM(CASE WHEN status = 'error' THEN 1 ELSE 0 END) AS error_count
         FROM ai_usage_events
         WHERE created_at >= ?
         GROUP BY bucket_ts`,
      )
      .bind(spec.bucketSec, spec.bucketSec, spec.startSec),
    db
      .prepare(
        `SELECT
           CAST(created_at / ? AS INTEGER) * ? AS bucket_ts,
           COUNT(*) AS total
         FROM chapter_audio
         WHERE created_at >= ?
         GROUP BY bucket_ts`,
      )
      .bind(spec.bucketSec, spec.bucketSec, spec.startSec),
    db
      .prepare(
        `SELECT
           CAST(dispatched_at / ? AS INTEGER) * ? AS bucket_ts,
           COUNT(*) AS total
         FROM chapter_dispatches
         WHERE dispatched_at >= ?
         GROUP BY bucket_ts`,
      )
      .bind(spec.bucketSec, spec.bucketSec, spec.startSec),
  ]);

  const receiptsByBucket = new Map<number, { total: number; failed: number }>();
  for (const row of receiptsRes.results as Array<{ bucket_ts: number; total: number; failed: number }>) {
    receiptsByBucket.set(Number(row.bucket_ts), {
      total: Number(row.total ?? 0),
      failed: Number(row.failed ?? 0),
    });
  }

  const aiByBucket = new Map<number, { total: number; cached: number; errors: number }>();
  for (const row of aiRes.results as Array<{
    bucket_ts: number;
    total: number;
    cached_count: number;
    error_count: number;
  }>) {
    aiByBucket.set(Number(row.bucket_ts), {
      total: Number(row.total ?? 0),
      cached: Number(row.cached_count ?? 0),
      errors: Number(row.error_count ?? 0),
    });
  }

  const audioByBucket = new Map<number, number>();
  for (const row of audioRes.results as Array<{ bucket_ts: number; total: number }>) {
    audioByBucket.set(Number(row.bucket_ts), Number(row.total ?? 0));
  }

  const dispatchesByBucket = new Map<number, number>();
  for (const row of dispatchesRes.results as Array<{ bucket_ts: number; total: number }>) {
    dispatchesByBucket.set(Number(row.bucket_ts), Number(row.total ?? 0));
  }

  const workersPoints: UsageDataPoint[] = [];
  const d1WritesPoints: UsageDataPoint[] = [];
  const d1ReadsPoints: UsageDataPoint[] = [];
  const queuesPoints: UsageDataPoint[] = [];
  const r2OpsPoints: UsageDataPoint[] = [];

  let workersTotal = 0;
  let workersErrors = 0;
  let d1WritesTotal = 0;
  let d1ReadsTotal = 0;
  let queuesTotal = 0;
  let r2OpsTotal = 0;

  for (const ts of spec.timestamps) {
    const rec = receiptsByBucket.get(ts) ?? { total: 0, failed: 0 };
    const ai = aiByBucket.get(ts) ?? { total: 0, cached: 0, errors: 0 };
    const aud = audioByBucket.get(ts) ?? 0;
    const disp = dispatchesByBucket.get(ts) ?? 0;

    const wVal = rec.total + ai.total + aud;
    const wErr = rec.failed + ai.errors;
    workersTotal += wVal;
    workersErrors += wErr;
    workersPoints.push({ ts, value: wVal, secondary: wErr });

    const writeVal = rec.total + ai.total + aud;
    d1WritesTotal += writeVal;
    d1WritesPoints.push({ ts, value: writeVal, secondary: null });

    const readVal = rec.total + ai.cached + ai.total;
    d1ReadsTotal += readVal;
    d1ReadsPoints.push({ ts, value: readVal, secondary: null });

    const qVal = rec.total + disp;
    queuesTotal += qVal;
    queuesPoints.push({ ts, value: qVal, secondary: null });

    r2OpsTotal += aud;
    r2OpsPoints.push({ ts, value: aud, secondary: null });
  }

  return {
    range,
    bucket_interval: spec.bucketInterval,
    source: "d1_fallback",
    analytics_configured: options.analyticsConfigured,
    warning: options.warning,
    series: {
      workers: {
        total: workersTotal,
        unit: "events",
        secondary_label: "errors",
        secondary_value: `${workersErrors} errors · D1 estimate`,
        points: workersPoints,
      },
      d1_writes: {
        total: d1WritesTotal,
        unit: "writes",
        secondary_label: "source",
        secondary_value: "D1 activity estimate",
        points: d1WritesPoints,
      },
      d1_reads: {
        total: d1ReadsTotal,
        unit: "reads",
        secondary_label: "source",
        secondary_value: "D1 activity estimate",
        points: d1ReadsPoints,
      },
      queues: {
        total: queuesTotal,
        unit: "jobs",
        secondary_label: "source",
        secondary_value: "Receipts & dispatches",
        points: queuesPoints,
      },
      r2_ops: {
        total: r2OpsTotal,
        unit: "uploads",
        secondary_label: "source",
        secondary_value: "Audio objects stored",
        points: r2OpsPoints,
      },
    },
  };
}

export async function fetchCloudUsage(
  env: ApiEnv,
  range: CloudRange,
  nowSec: number,
  options: { refresh?: boolean } = {},
): Promise<CloudUsagePayload> {
  const analyticsToken = env.CF_ANALYTICS_API_TOKEN?.trim();
  const accountId = env.CF_ACCOUNT_ID?.trim();
  const analyticsConfigured = Boolean(analyticsToken && accountId);

  if (!analyticsConfigured) {
    return buildD1FallbackUsage(env.DB, range, nowSec, {
      analyticsConfigured: false,
      warning: "CF_ANALYTICS_API_TOKEN or CF_ACCOUNT_ID is not configured; showing D1 activity fallback.",
    });
  }

  const cacheKey = new Request(`https://readmaxing-internal.cache/cloud/usage?range=${range}`);
  if (!options.refresh) {
    try {
      const cached = await caches.default.match(cacheKey);
      if (cached) {
        return (await cached.json()) as CloudUsagePayload;
      }
    } catch {
      // Cache API unavailable or failed — continue to live fetch.
    }
  }

  const spec = buildBucketSpec(range, nowSec);
  const isHourly = spec.bucketInterval === "hour";
  const queueId = env.CF_QUEUE_ID?.trim() || "";
  const includeQueues = queueId.length > 0;
  const scriptNames = (env.CF_WORKER_SCRIPTS ?? "readmaxing-edge,readmaxing-cron-feeder")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  const databaseId = env.CF_D1_DATABASE_ID?.trim() || "cdf09c41-a885-45b9-be4f-18e5fe121973";
  const bucketName = env.CF_R2_BUCKET_NAME?.trim() || "readmaxing-data";

  const sinceIso = new Date(spec.startSec * 1000).toISOString();
  const untilIso = new Date(spec.endSec * 1000).toISOString();
  const sinceDate = sinceIso.slice(0, 10);
  const untilDate = untilIso.slice(0, 10);

  const query = buildGraphQlQuery(includeQueues, isHourly);
  const variables: Record<string, unknown> = {
    accountTag: accountId,
    since: sinceIso,
    until: untilIso,
    sinceDate,
    untilDate,
    scriptNames,
    databaseId,
    bucketName,
    ...(includeQueues ? { queueId } : {}),
  };

  let resp: Response;
  try {
    resp = await fetch("https://api.cloudflare.com/client/v4/graphql", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${analyticsToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ query, variables }),
      signal: AbortSignal.timeout(ANALYTICS_TIMEOUT_MS),
    });
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    logWarn("cloud_analytics_graphql_fetch_failed", { range, error: message });
    return buildD1FallbackUsage(env.DB, range, nowSec, {
      analyticsConfigured: true,
      warning: `Cloudflare Analytics request failed: ${message}`,
    });
  }

  let parsed: GraphQlResponse | null = null;
  try {
    parsed = (await resp.json()) as GraphQlResponse;
  } catch {
    parsed = null;
  }

  if (!resp.ok || !parsed || (parsed.errors && parsed.errors.length > 0 && !parsed.data)) {
    const errMsg =
      parsed?.errors
        ?.map((e) => e.message)
        .filter(Boolean)
        .join("; ") || `HTTP ${resp.status}`;
    logWarn("cloud_analytics_graphql_error", { range, status: resp.status, error: errMsg });
    return buildD1FallbackUsage(env.DB, range, nowSec, {
      analyticsConfigured: true,
      warning: `Cloudflare Analytics error: ${errMsg}`,
    });
  }

  const account = parsed.data?.viewer?.accounts?.[0];
  if (!account) {
    return buildD1FallbackUsage(env.DB, range, nowSec, {
      analyticsConfigured: true,
      warning: "Cloudflare Analytics returned no account data.",
    });
  }

  const partialWarning =
    parsed.errors && parsed.errors.length > 0
      ? parsed.errors
          .map((e) => e.message)
          .filter(Boolean)
          .join("; ")
      : null;

  // Aggregate Workers invocations
  const workersMap = new Map<number, { requests: number; errors: number }>();
  const cpuP50Samples: number[] = [];
  const cpuP99Samples: number[] = [];
  let totalErrors = 0;

  for (const row of account.workersInvocationsAdaptive ?? []) {
    const rawTs = isHourly ? row.dimensions?.datetimeHour : row.dimensions?.date;
    const ts = parseBucketTimestamp(rawTs, spec.bucketSec);
    if (ts === null) continue;
    const reqs = Number(row.sum?.requests ?? 0);
    const errs = Number(row.sum?.errors ?? 0);
    totalErrors += errs;
    const existing = workersMap.get(ts) ?? { requests: 0, errors: 0 };
    workersMap.set(ts, { requests: existing.requests + reqs, errors: existing.errors + errs });
    if (typeof row.quantiles?.cpuTimeP50 === "number") {
      cpuP50Samples.push(row.quantiles.cpuTimeP50);
    }
    if (typeof row.quantiles?.cpuTimeP99 === "number") {
      cpuP99Samples.push(row.quantiles.cpuTimeP99);
    }
  }

  // Aggregate D1 analytics
  const d1WriteMap = new Map<number, { rows: number; queries: number }>();
  const d1ReadMap = new Map<number, { rows: number; queries: number }>();
  let totalWriteQueries = 0;
  let totalReadQueries = 0;

  for (const row of account.d1AnalyticsAdaptiveGroups ?? []) {
    const rawTs = isHourly ? row.dimensions?.datetimeHour : row.dimensions?.date;
    const ts = parseBucketTimestamp(rawTs, spec.bucketSec);
    if (ts === null) continue;
    const rowsWritten = Number(row.sum?.rowsWritten ?? 0);
    const rowsRead = Number(row.sum?.rowsRead ?? 0);
    const writeQueries = Number(row.sum?.writeQueries ?? 0);
    const readQueries = Number(row.sum?.readQueries ?? 0);
    totalWriteQueries += writeQueries;
    totalReadQueries += readQueries;

    const prevW = d1WriteMap.get(ts) ?? { rows: 0, queries: 0 };
    d1WriteMap.set(ts, { rows: prevW.rows + rowsWritten, queries: prevW.queries + writeQueries });

    const prevR = d1ReadMap.get(ts) ?? { rows: 0, queries: 0 };
    d1ReadMap.set(ts, { rows: prevR.rows + rowsRead, queries: prevR.queries + readQueries });
  }

  // Aggregate Queues
  const queuesMap = new Map<number, number>();
  for (const row of account.queueMessageOperationsAdaptiveGroups ?? []) {
    const rawTs = isHourly ? row.dimensions?.datetimeHour : row.dimensions?.date;
    const ts = parseBucketTimestamp(rawTs, spec.bucketSec);
    if (ts === null) continue;
    const ops = Number(row.sum?.billableOperations ?? 0);
    queuesMap.set(ts, (queuesMap.get(ts) ?? 0) + ops);
  }
  const backlogRows = account.queuesBacklogAdaptiveGroups ?? [];
  const avgBacklogMsgs =
    backlogRows.length > 0
      ? Math.round(
          backlogRows.reduce((acc, r) => acc + Number(r.avg?.messages ?? 0), 0) / backlogRows.length,
        )
      : 0;

  // Aggregate R2 operations
  const r2Map = new Map<number, { total: number; classA: number; classB: number }>();
  let totalClassA = 0;
  let totalClassB = 0;

  for (const row of account.r2OperationsAdaptiveGroups ?? []) {
    const rawTs = isHourly ? row.dimensions?.datetimeHour : row.dimensions?.date;
    const ts = parseBucketTimestamp(rawTs, spec.bucketSec);
    if (ts === null) continue;
    const reqs = Number(row.sum?.requests ?? 0);
    const actionType = row.dimensions?.actionType ?? "";
    const isClassA = R2_CLASS_A_ACTIONS.has(actionType);
    if (isClassA) {
      totalClassA += reqs;
    } else {
      totalClassB += reqs;
    }
    const prev = r2Map.get(ts) ?? { total: 0, classA: 0, classB: 0 };
    r2Map.set(ts, {
      total: prev.total + reqs,
      classA: prev.classA + (isClassA ? reqs : 0),
      classB: prev.classB + (isClassA ? 0 : reqs),
    });
  }

  const workersPoints = spec.timestamps.map((ts) => {
    const item = workersMap.get(ts);
    return { ts, value: item?.requests ?? 0, secondary: item?.errors ?? 0 };
  });
  const d1WritesPoints = spec.timestamps.map((ts) => {
    const item = d1WriteMap.get(ts);
    return { ts, value: item?.rows ?? 0, secondary: item?.queries ?? 0 };
  });
  const d1ReadsPoints = spec.timestamps.map((ts) => {
    const item = d1ReadMap.get(ts);
    return { ts, value: item?.rows ?? 0, secondary: item?.queries ?? 0 };
  });
  const queuesPoints = spec.timestamps.map((ts) => ({
    ts,
    value: queuesMap.get(ts) ?? 0,
    secondary: null,
  }));
  const r2Points = spec.timestamps.map((ts) => {
    const item = r2Map.get(ts);
    return { ts, value: item?.total ?? 0, secondary: item?.classA ?? 0 };
  });

  const avgP50Ms =
    cpuP50Samples.length > 0
      ? cpuP50Samples.reduce((a, b) => a + b, 0) / cpuP50Samples.length / 1000
      : null;
  const maxP99Ms = cpuP99Samples.length > 0 ? Math.max(...cpuP99Samples) / 1000 : null;
  const cpuSummaryParts = [`${formatCompactNumber(totalErrors)} errors`];
  if (avgP50Ms !== null) cpuSummaryParts.push(`p50 ${avgP50Ms.toFixed(1)}ms`);
  if (maxP99Ms !== null) cpuSummaryParts.push(`p99 ${maxP99Ms.toFixed(1)}ms`);

  const payload: CloudUsagePayload = {
    range,
    bucket_interval: spec.bucketInterval,
    source: "cloudflare_graphql",
    analytics_configured: true,
    warning: partialWarning,
    series: {
      workers: {
        total: workersPoints.reduce((acc, p) => acc + p.value, 0),
        unit: "requests",
        secondary_label: "errors",
        secondary_value: cpuSummaryParts.join(" · "),
        points: workersPoints,
      },
      d1_writes: {
        total: d1WritesPoints.reduce((acc, p) => acc + p.value, 0),
        unit: "rows written",
        secondary_label: "queries",
        secondary_value: `${formatCompactNumber(totalWriteQueries)} write queries`,
        points: d1WritesPoints,
      },
      d1_reads: {
        total: d1ReadsPoints.reduce((acc, p) => acc + p.value, 0),
        unit: "rows read",
        secondary_label: "queries",
        secondary_value: `${formatCompactNumber(totalReadQueries)} read queries`,
        points: d1ReadsPoints,
      },
      queues: {
        total: queuesPoints.reduce((acc, p) => acc + p.value, 0),
        unit: "ops",
        secondary_label: "backlog",
        secondary_value: includeQueues
          ? `Avg backlog: ${avgBacklogMsgs} msgs`
          : "CF_QUEUE_ID not configured",
        points: queuesPoints,
      },
      r2_ops: {
        total: r2Points.reduce((acc, p) => acc + p.value, 0),
        unit: "ops",
        secondary_label: "class_a",
        secondary_value: `Class A: ${formatCompactNumber(totalClassA)} · Class B: ${formatCompactNumber(totalClassB)}`,
        points: r2Points,
      },
    },
  };

  try {
    await caches.default.put(
      cacheKey,
      new Response(JSON.stringify(payload), {
        headers: {
          "Content-Type": "application/json",
          "Cache-Control": `public, max-age=${ANALYTICS_CACHE_TTL_SECONDS}`,
        },
      }),
    );
  } catch {
    // Ignore cache write errors in local/test runtimes.
  }

  return payload;
}

export async function fetchD1FileSizeBytes(env: ApiEnv): Promise<number | null> {
  const analyticsToken = env.CF_ANALYTICS_API_TOKEN?.trim();
  const accountId = env.CF_ACCOUNT_ID?.trim();
  const databaseId = env.CF_D1_DATABASE_ID?.trim();

  if (!analyticsToken || !accountId || !databaseId) {
    return null;
  }

  const url = `https://api.cloudflare.com/client/v4/accounts/${encodeURIComponent(accountId)}/d1/database/${encodeURIComponent(databaseId)}`;
  try {
    const resp = await fetch(url, {
      headers: { Authorization: `Bearer ${analyticsToken}` },
      signal: AbortSignal.timeout(ANALYTICS_TIMEOUT_MS),
    });
    if (!resp.ok) return null;
    const parsed = (await resp.json()) as {
      success?: boolean;
      result?: { file_size?: number };
    };
    return typeof parsed.result?.file_size === "number" ? parsed.result.file_size : null;
  } catch {
    return null;
  }
}
