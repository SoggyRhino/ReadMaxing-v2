import { Hono } from "hono";
import type { Context } from "hono";
import { requireAuth, type AppEnv } from "../auth/middleware";
import {
  DEFAULT_MAX_IN_FLIGHT,
  MAX_CURSORS,
  MAX_WINDOW_SIZE,
  runWindowFeeder,
  type CursorStatus,
  type FeedResult,
} from "../../../shared/window-feeder";

const MIN_PRIORITY = -1000;
const MAX_PRIORITY = 1000;

const CREATE_STATUSES: ReadonlySet<CursorStatus> = new Set(["ACTIVE", "PENDING", "STOPPED"]);
const ALL_STATUSES: ReadonlySet<CursorStatus> = new Set([
  "ACTIVE",
  "PENDING",
  "STOPPED",
  "COMPLETED",
]);

interface EnrichedCursorRow {
  id: string;
  novel_id: string;
  pipeline_id: string;
  status: CursorStatus;
  priority: number;
  seek_chapter: number;
  loop_to_start: number;
  auto_advance: number;
  window_size: number | null;
  created_at: number;
  updated_at: number;
  novel_title: string;
  novel_author: string | null;
  pipeline_name: string;
  total_chapters: number;
  min_chapter: number | null;
  max_chapter: number | null;
  completed_chapters: number;
  in_flight_chapters: number;
}

interface NovelBoundsRow {
  id: string;
  total_chapters: number;
  min_chapter: number | null;
  max_chapter: number | null;
}

interface ExistingCursorWithBoundsRow {
  id: string;
  novel_id: string;
  pipeline_id: string;
  status: CursorStatus;
  priority: number;
  seek_chapter: number;
  loop_to_start: number;
  auto_advance: number;
  window_size: number | null;
  min_chapter: number | null;
  max_chapter: number | null;
}

interface CountRow {
  count: number;
}

const ENRICHED_CURSOR_SELECT = `
  SELECT
    c.id,
    c.novel_id,
    c.pipeline_id,
    c.status,
    c.priority,
    c.seek_chapter,
    c.loop_to_start,
    c.auto_advance,
    c.window_size,
    c.created_at,
    c.updated_at,
    n.title AS novel_title,
    n.author AS novel_author,
    p.name AS pipeline_name,
    (SELECT COUNT(*) FROM chapters ch WHERE ch.novel_id = c.novel_id) AS total_chapters,
    (SELECT MIN(ch.chapter_number) FROM chapters ch WHERE ch.novel_id = c.novel_id) AS min_chapter,
    (SELECT MAX(ch.chapter_number) FROM chapters ch WHERE ch.novel_id = c.novel_id) AS max_chapter,
    (SELECT COUNT(*) FROM chapter_receipts r
      WHERE r.novel_id = c.novel_id AND r.pipeline_id = c.pipeline_id) AS completed_chapters,
    (SELECT COUNT(*) FROM chapter_dispatches d
      WHERE d.novel_id = c.novel_id AND d.pipeline_id = c.pipeline_id
        AND NOT EXISTS (
          SELECT 1 FROM chapter_receipts r
          WHERE r.novel_id = d.novel_id
            AND r.pipeline_id = d.pipeline_id
            AND r.chapter_number = d.chapter_number
        )) AS in_flight_chapters
  FROM novel_cursors c
  JOIN novels n ON n.id = c.novel_id
  JOIN pipelines p ON p.id = c.pipeline_id
`;

const CURSOR_ORDER_BY = `
  ORDER BY
    CASE c.status
      WHEN 'ACTIVE' THEN 0
      WHEN 'PENDING' THEN 1
      WHEN 'STOPPED' THEN 2
      WHEN 'COMPLETED' THEN 3
      ELSE 4
    END ASC,
    c.priority DESC,
    c.created_at ASC
`;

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

function parseStatus(input: unknown, allowed: ReadonlySet<CursorStatus>): CursorStatus | null {
  if (typeof input !== "string") return null;
  const normalized = input.trim().toUpperCase() as CursorStatus;
  return allowed.has(normalized) ? normalized : null;
}

function formatCursor(row: EnrichedCursorRow) {
  return {
    id: row.id,
    novel_id: row.novel_id,
    novel_title: row.novel_title,
    novel_author: row.novel_author,
    pipeline_id: row.pipeline_id,
    pipeline_name: row.pipeline_name,
    status: row.status,
    priority: Number(row.priority),
    seek_chapter: Number(row.seek_chapter),
    loop_to_start: Boolean(row.loop_to_start),
    auto_advance: Boolean(row.auto_advance),
    window_size: row.window_size === null ? null : Number(row.window_size),
    total_chapters: Number(row.total_chapters),
    min_chapter: row.min_chapter === null ? null : Number(row.min_chapter),
    max_chapter: row.max_chapter === null ? null : Number(row.max_chapter),
    completed_chapters: Number(row.completed_chapters),
    in_flight_chapters: Number(row.in_flight_chapters),
    created_at: Number(row.created_at),
    updated_at: Number(row.updated_at),
  };
}

async function fetchCursorById(db: D1Database, cursorId: string) {
  const row = await db
    .prepare(`${ENRICHED_CURSOR_SELECT} WHERE c.id = ? LIMIT 1`)
    .bind(cursorId)
    .first<EnrichedCursorRow>();
  return row ? formatCursor(row) : null;
}

export const cursorRoutes = new Hono<AppEnv>();

cursorRoutes.post("/trigger", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const feed = await runWindowFeeder(c.env.DB, c.env.WORK_QUEUE);
  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "cursor_feeder_triggered",
      activeCursorId: feed.active_cursor_id,
      promotedCursorId: feed.promoted_cursor_id,
      dispatchedCount: feed.dispatched.length,
      inFlight: feed.in_flight,
      actor: auth.name,
    }),
  );
  return c.json({ feed });
});

cursorRoutes.get("/", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const [cursorsRes, inFlightRes] = await c.env.DB.batch([
    c.env.DB.prepare(`${ENRICHED_CURSOR_SELECT} ${CURSOR_ORDER_BY}`),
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
  ]);

  const cursors = (cursorsRes.results as EnrichedCursorRow[]).map(formatCursor);
  const inFlight = Number(((inFlightRes.results[0] as CountRow | undefined)?.count) ?? 0);

  return c.json({
    cursors,
    max_cursors: MAX_CURSORS,
    default_window_size: DEFAULT_MAX_IN_FLIGHT,
    in_flight: inFlight,
  });
});

cursorRoutes.get("/:id", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const cursorId = c.req.param("id").trim();
  if (cursorId.length === 0) {
    return c.json({ error: "Cursor not found" }, 404);
  }

  const cursor = await fetchCursorById(c.env.DB, cursorId);
  if (!cursor) {
    return c.json({ error: "Cursor not found" }, 404);
  }

  return c.json(cursor);
});

cursorRoutes.post("/", requireAuth({ roles: ["ADMIN"] }), async (c) => {
  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (typeof body.novel_id !== "string" || body.novel_id.trim().length === 0) {
    return c.json({ error: "Field 'novel_id' is required" }, 400);
  }
  const novelId = body.novel_id.trim();

  if (typeof body.pipeline_id !== "string" || body.pipeline_id.trim().length === 0) {
    return c.json({ error: "Field 'pipeline_id' is required" }, 400);
  }
  const pipelineId = body.pipeline_id.trim();

  let status: CursorStatus = "PENDING";
  if (body.status !== undefined && body.status !== null) {
    const parsedStatus = parseStatus(body.status, CREATE_STATUSES);
    if (!parsedStatus) {
      return c.json({ error: "Field 'status' must be 'ACTIVE', 'PENDING', or 'STOPPED'" }, 400);
    }
    status = parsedStatus;
  }

  let priority = 0;
  if (body.priority !== undefined && body.priority !== null) {
    if (
      typeof body.priority !== "number" ||
      !Number.isSafeInteger(body.priority) ||
      body.priority < MIN_PRIORITY ||
      body.priority > MAX_PRIORITY
    ) {
      return c.json(
        { error: `Field 'priority' must be an integer between ${MIN_PRIORITY} and ${MAX_PRIORITY}` },
        400,
      );
    }
    priority = body.priority;
  }

  let loopToStart = false;
  if (body.loop_to_start !== undefined && body.loop_to_start !== null) {
    if (typeof body.loop_to_start !== "boolean") {
      return c.json({ error: "Field 'loop_to_start' must be a boolean" }, 400);
    }
    loopToStart = body.loop_to_start;
  }

  let autoAdvance = true;
  if (body.auto_advance !== undefined && body.auto_advance !== null) {
    if (typeof body.auto_advance !== "boolean") {
      return c.json({ error: "Field 'auto_advance' must be a boolean" }, 400);
    }
    autoAdvance = body.auto_advance;
  }

  let windowSize: number | null = null;
  if (body.window_size !== undefined && body.window_size !== null) {
    if (
      typeof body.window_size !== "number" ||
      !Number.isSafeInteger(body.window_size) ||
      body.window_size < 1 ||
      body.window_size > MAX_WINDOW_SIZE
    ) {
      return c.json(
        { error: `Field 'window_size' must be an integer between 1 and ${MAX_WINDOW_SIZE}` },
        400,
      );
    }
    windowSize = body.window_size;
  }

  let trigger = status === "ACTIVE";
  if (body.trigger !== undefined && body.trigger !== null) {
    if (typeof body.trigger !== "boolean") {
      return c.json({ error: "Field 'trigger' must be a boolean" }, 400);
    }
    trigger = body.trigger;
  }

  const [countRes, duplicateRes, novelRes, pipelineRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT COUNT(*) AS count FROM novel_cursors"),
    c.env.DB.prepare(
      "SELECT id FROM novel_cursors WHERE novel_id = ? AND pipeline_id = ? LIMIT 1",
    ).bind(novelId, pipelineId),
    c.env.DB.prepare(
      `SELECT n.id,
              COUNT(ch.id) AS total_chapters,
              MIN(ch.chapter_number) AS min_chapter,
              MAX(ch.chapter_number) AS max_chapter
       FROM novels n
       LEFT JOIN chapters ch ON ch.novel_id = n.id
       WHERE n.id = ?
       GROUP BY n.id
       LIMIT 1`,
    ).bind(novelId),
    c.env.DB.prepare("SELECT id FROM pipelines WHERE id = ? LIMIT 1").bind(pipelineId),
  ]);

  const existingDuplicate = duplicateRes.results[0] as { id: string } | undefined;
  if (existingDuplicate) {
    return c.json(
      {
        error: "A cursor already exists for this novel and pipeline",
        existing_cursor_id: existingDuplicate.id,
      },
      409,
    );
  }

  const cursorCount = Number(((countRes.results[0] as CountRow | undefined)?.count) ?? 0);
  if (cursorCount >= MAX_CURSORS) {
    return c.json(
      { error: `Cursor limit reached (max ${MAX_CURSORS}). Delete an existing cursor first.` },
      409,
    );
  }

  const novelBounds = novelRes.results[0] as NovelBoundsRow | undefined;
  if (!novelBounds) {
    return c.json({ error: `Unknown novel '${novelId}'` }, 400);
  }
  if (
    Number(novelBounds.total_chapters) === 0 ||
    novelBounds.min_chapter === null ||
    novelBounds.max_chapter === null
  ) {
    return c.json({ error: "Novel has no chapters" }, 400);
  }

  if (pipelineRes.results.length === 0) {
    return c.json({ error: `Unknown pipeline '${pipelineId}'` }, 400);
  }

  const minChapter = Number(novelBounds.min_chapter);
  const maxChapter = Number(novelBounds.max_chapter);
  let seekChapter = minChapter;
  if (body.seek_chapter !== undefined && body.seek_chapter !== null) {
    if (
      typeof body.seek_chapter !== "number" ||
      !Number.isSafeInteger(body.seek_chapter) ||
      body.seek_chapter < minChapter ||
      body.seek_chapter > maxChapter
    ) {
      return c.json(
        { error: `Field 'seek_chapter' must be an integer between ${minChapter} and ${maxChapter}` },
        400,
      );
    }
    seekChapter = body.seek_chapter;
  }

  const cursorId = crypto.randomUUID();
  const nowSec = Math.floor(Date.now() / 1000);

  const stmts: D1PreparedStatement[] = [];
  if (status === "ACTIVE") {
    stmts.push(
      c.env.DB.prepare(
        "UPDATE novel_cursors SET status = 'PENDING', updated_at = ? WHERE status = 'ACTIVE'",
      ).bind(nowSec),
    );
  }
  stmts.push(
    c.env.DB.prepare(
      `INSERT INTO novel_cursors (
         id, novel_id, pipeline_id, status, priority, seek_chapter,
         loop_to_start, auto_advance, window_size, created_at, updated_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    ).bind(
      cursorId,
      novelId,
      pipelineId,
      status,
      priority,
      seekChapter,
      loopToStart ? 1 : 0,
      autoAdvance ? 1 : 0,
      windowSize,
      nowSec,
      nowSec,
    ),
  );

  await c.env.DB.batch(stmts);

  let feed: FeedResult | null = null;
  if (trigger) {
    feed = await runWindowFeeder(c.env.DB, c.env.WORK_QUEUE, { nowSec });
  }

  const created = await fetchCursorById(c.env.DB, cursorId);

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "cursor_created",
      cursorId,
      novelId,
      pipelineId,
      status,
      seekChapter,
      dispatchedCount: feed?.dispatched.length ?? 0,
      actor: auth.name,
    }),
  );

  return c.json({ cursor: created, feed }, 201);
});

cursorRoutes.patch("/:id", requireAuth({ roles: ["ADMIN"] }), async (c) => {
  const cursorId = c.req.param("id").trim();
  if (cursorId.length === 0) {
    return c.json({ error: "Cursor not found" }, 404);
  }

  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  const hasStatus = "status" in body && body.status !== undefined;
  const hasPriority = "priority" in body && body.priority !== undefined;
  const hasSeek = "seek_chapter" in body && body.seek_chapter !== undefined;
  const hasLoop = "loop_to_start" in body && body.loop_to_start !== undefined;
  const hasAutoAdvance = "auto_advance" in body && body.auto_advance !== undefined;
  const hasWindowSize = "window_size" in body && body.window_size !== undefined;

  if (!hasStatus && !hasPriority && !hasSeek && !hasLoop && !hasAutoAdvance && !hasWindowSize) {
    return c.json(
      {
        error:
          "At least one field ('status', 'priority', 'seek_chapter', 'loop_to_start', 'auto_advance', 'window_size') is required",
      },
      400,
    );
  }

  const existing = await c.env.DB.prepare(
    `SELECT c.id, c.novel_id, c.pipeline_id, c.status, c.priority, c.seek_chapter,
            c.loop_to_start, c.auto_advance, c.window_size,
            MIN(ch.chapter_number) AS min_chapter,
            MAX(ch.chapter_number) AS max_chapter
     FROM novel_cursors c
     LEFT JOIN chapters ch ON ch.novel_id = c.novel_id
     WHERE c.id = ?
     GROUP BY c.id
     LIMIT 1`,
  )
    .bind(cursorId)
    .first<ExistingCursorWithBoundsRow>();

  if (!existing) {
    return c.json({ error: "Cursor not found" }, 404);
  }

  let nextStatus: CursorStatus = existing.status;
  if (hasStatus) {
    const parsedStatus = parseStatus(body.status, ALL_STATUSES);
    if (!parsedStatus) {
      return c.json(
        { error: "Field 'status' must be 'ACTIVE', 'PENDING', 'STOPPED', or 'COMPLETED'" },
        400,
      );
    }
    nextStatus = parsedStatus;
  }

  let nextPriority = Number(existing.priority);
  if (hasPriority) {
    if (
      typeof body.priority !== "number" ||
      !Number.isSafeInteger(body.priority) ||
      body.priority < MIN_PRIORITY ||
      body.priority > MAX_PRIORITY
    ) {
      return c.json(
        { error: `Field 'priority' must be an integer between ${MIN_PRIORITY} and ${MAX_PRIORITY}` },
        400,
      );
    }
    nextPriority = body.priority;
  }

  let nextSeek = Number(existing.seek_chapter);
  if (hasSeek) {
    const minChapter = existing.min_chapter === null ? 1 : Number(existing.min_chapter);
    const maxChapter = existing.max_chapter === null ? minChapter : Number(existing.max_chapter);
    if (
      typeof body.seek_chapter !== "number" ||
      !Number.isSafeInteger(body.seek_chapter) ||
      body.seek_chapter < minChapter ||
      body.seek_chapter > maxChapter
    ) {
      return c.json(
        { error: `Field 'seek_chapter' must be an integer between ${minChapter} and ${maxChapter}` },
        400,
      );
    }
    nextSeek = body.seek_chapter;
    if (!hasStatus && existing.status === "COMPLETED") {
      nextStatus = "PENDING";
    }
  }

  let nextLoop = Boolean(existing.loop_to_start);
  if (hasLoop) {
    if (typeof body.loop_to_start !== "boolean") {
      return c.json({ error: "Field 'loop_to_start' must be a boolean" }, 400);
    }
    nextLoop = body.loop_to_start;
  }

  let nextAutoAdvance = Boolean(existing.auto_advance);
  if (hasAutoAdvance) {
    if (typeof body.auto_advance !== "boolean") {
      return c.json({ error: "Field 'auto_advance' must be a boolean" }, 400);
    }
    nextAutoAdvance = body.auto_advance;
  }

  let nextWindowSize: number | null =
    existing.window_size === null ? null : Number(existing.window_size);
  if (hasWindowSize) {
    if (body.window_size === null) {
      nextWindowSize = null;
    } else if (
      typeof body.window_size !== "number" ||
      !Number.isSafeInteger(body.window_size) ||
      body.window_size < 1 ||
      body.window_size > MAX_WINDOW_SIZE
    ) {
      return c.json(
        { error: `Field 'window_size' must be null or an integer between 1 and ${MAX_WINDOW_SIZE}` },
        400,
      );
    } else {
      nextWindowSize = body.window_size;
    }
  }

  let shouldTrigger =
    nextStatus === "ACTIVE" &&
    (existing.status !== "ACTIVE" || hasSeek || hasLoop || hasWindowSize);
  if (body.trigger !== undefined && body.trigger !== null) {
    if (typeof body.trigger !== "boolean") {
      return c.json({ error: "Field 'trigger' must be a boolean" }, 400);
    }
    shouldTrigger = body.trigger;
  }

  const nowSec = Math.floor(Date.now() / 1000);
  const stmts: D1PreparedStatement[] = [];
  if (nextStatus === "ACTIVE" && existing.status !== "ACTIVE") {
    stmts.push(
      c.env.DB.prepare(
        "UPDATE novel_cursors SET status = 'PENDING', updated_at = ? WHERE status = 'ACTIVE' AND id != ?",
      ).bind(nowSec, cursorId),
    );
  }
  stmts.push(
    c.env.DB.prepare(
      `UPDATE novel_cursors
       SET status = ?, priority = ?, seek_chapter = ?,
           loop_to_start = ?, auto_advance = ?, window_size = ?, updated_at = ?
       WHERE id = ?`,
    ).bind(
      nextStatus,
      nextPriority,
      nextSeek,
      nextLoop ? 1 : 0,
      nextAutoAdvance ? 1 : 0,
      nextWindowSize,
      nowSec,
      cursorId,
    ),
  );

  await c.env.DB.batch(stmts);

  let feed: FeedResult | null = null;
  if (shouldTrigger) {
    feed = await runWindowFeeder(c.env.DB, c.env.WORK_QUEUE, { nowSec });
  }

  const updated = await fetchCursorById(c.env.DB, cursorId);

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "cursor_updated",
      cursorId,
      status: updated?.status ?? nextStatus,
      seekChapter: updated?.seek_chapter ?? nextSeek,
      dispatchedCount: feed?.dispatched.length ?? 0,
      actor: auth.name,
    }),
  );

  return c.json({ cursor: updated, feed });
});

cursorRoutes.delete("/:id", requireAuth({ roles: ["ADMIN"] }), async (c) => {
  const cursorId = c.req.param("id").trim();
  if (cursorId.length === 0) {
    return c.json({ error: "Cursor not found" }, 404);
  }

  const res = await c.env.DB.prepare("DELETE FROM novel_cursors WHERE id = ?")
    .bind(cursorId)
    .run();

  if ((res.meta?.changes ?? 0) === 0) {
    return c.json({ error: "Cursor not found" }, 404);
  }

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "cursor_deleted",
      cursorId,
      actor: auth.name,
    }),
  );

  return c.json({ deleted: true, id: cursorId });
});
