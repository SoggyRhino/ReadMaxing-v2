import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../auth/middleware";
import { isUniqueConstraintError, logEvent, unixNow } from "../utils";
import {
  idParam,
  nonEmptyTrimmedString,
  nullishDefault,
  trimmedEnum,
  validateJson,
} from "../validation";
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

const createStatusSchema = trimmedEnum(["ACTIVE", "PENDING", "STOPPED"], "upper");
const allStatusSchema = trimmedEnum(["ACTIVE", "PENDING", "STOPPED", "COMPLETED"], "upper");
const prioritySchema = z.int().min(MIN_PRIORITY).max(MAX_PRIORITY);
const windowSizeSchema = z.int().min(1).max(MAX_WINDOW_SIZE);

const createCursorSchema = z.object({
  novel_id: nonEmptyTrimmedString(),
  pipeline_id: nonEmptyTrimmedString(),
  status: nullishDefault(createStatusSchema, "PENDING"),
  priority: nullishDefault(prioritySchema, 0),
  seek_chapter: nullishDefault(z.int(), null),
  loop_to_start: nullishDefault(z.boolean(), false),
  auto_advance: nullishDefault(z.boolean(), true),
  window_size: nullishDefault(windowSizeSchema, null),
  trigger: z.boolean().nullish(),
});

const patchCursorSchema = z
  .object({
    status: allStatusSchema.optional(),
    priority: prioritySchema.optional(),
    seek_chapter: z.int().optional(),
    loop_to_start: z.boolean().optional(),
    auto_advance: z.boolean().optional(),
    window_size: windowSizeSchema.nullable().optional(),
    trigger: z.boolean().nullish(),
  })
  .refine(
    (data) =>
      data.status !== undefined ||
      data.priority !== undefined ||
      data.seek_chapter !== undefined ||
      data.loop_to_start !== undefined ||
      data.auto_advance !== undefined ||
      data.window_size !== undefined,
    "At least one field ('status', 'priority', 'seek_chapter', 'loop_to_start', 'auto_advance', 'window_size') is required",
  );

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
    COALESCE(ch.total_chapters, 0) AS total_chapters,
    ch.min_chapter AS min_chapter,
    ch.max_chapter AS max_chapter,
    COALESCE(r.completed_chapters, 0) AS completed_chapters,
    COALESCE(inf.in_flight_chapters, 0) AS in_flight_chapters
  FROM novel_cursors c
  JOIN novels n ON n.id = c.novel_id
  JOIN pipelines p ON p.id = c.pipeline_id
  LEFT JOIN (
    SELECT novel_id,
           COUNT(*) AS total_chapters,
           MIN(chapter_number) AS min_chapter,
           MAX(chapter_number) AS max_chapter
    FROM chapters
    GROUP BY novel_id
  ) ch ON ch.novel_id = c.novel_id
  LEFT JOIN (
    SELECT novel_id, pipeline_id, COUNT(*) AS completed_chapters
    FROM chapter_receipts
    GROUP BY novel_id, pipeline_id
  ) r ON r.novel_id = c.novel_id AND r.pipeline_id = c.pipeline_id
  LEFT JOIN (
    SELECT d.novel_id, d.pipeline_id, COUNT(*) AS in_flight_chapters
    FROM chapter_dispatches d
    LEFT JOIN chapter_receipts cr
      ON cr.novel_id = d.novel_id
     AND cr.pipeline_id = d.pipeline_id
     AND cr.chapter_number = d.chapter_number
    WHERE cr.novel_id IS NULL
    GROUP BY d.novel_id, d.pipeline_id
  ) inf ON inf.novel_id = c.novel_id AND inf.pipeline_id = c.pipeline_id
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
    .prepare(
      `SELECT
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
          LEFT JOIN chapter_receipts cr
            ON cr.novel_id = d.novel_id
           AND cr.pipeline_id = d.pipeline_id
           AND cr.chapter_number = d.chapter_number
          WHERE d.novel_id = c.novel_id
            AND d.pipeline_id = c.pipeline_id
            AND cr.novel_id IS NULL) AS in_flight_chapters
       FROM novel_cursors c
       JOIN novels n ON n.id = c.novel_id
       JOIN pipelines p ON p.id = c.pipeline_id
       WHERE c.id = ?
       LIMIT 1`,
    )
    .bind(cursorId)
    .first<EnrichedCursorRow>();
  return row ? formatCursor(row) : null;
}

function isSeekInRange(seek: number, minChapter: number, maxChapter: number): boolean {
  return seek >= minChapter && seek <= maxChapter;
}

export const cursorRoutes = new Hono<AppEnv>();

cursorRoutes.post("/trigger", requireAnyRole, async (c) => {
  const feed = await runWindowFeeder(c.env.DB, c.env.WORK_QUEUE);
  logEvent("cursor_feeder_triggered", {
    activeCursorId: feed.active_cursor_id,
    promotedCursorId: feed.promoted_cursor_id,
    dispatchedCount: feed.dispatched.length,
    inFlight: feed.in_flight,
    actor: c.get("auth").name,
  });
  return c.json({ feed });
});

cursorRoutes.get("/", requireAnyRole, async (c) => {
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

cursorRoutes.get("/:id", requireAnyRole, idParam("Cursor not found"), async (c) => {
  const cursorId = c.get("resourceId");

  const cursor = await fetchCursorById(c.env.DB, cursorId);
  if (!cursor) {
    return c.json({ error: "Cursor not found" }, 404);
  }

  return c.json(cursor);
});

cursorRoutes.post("/", requireAdmin, validateJson(createCursorSchema), async (c) => {
  const {
    novel_id: novelId,
    pipeline_id: pipelineId,
    status,
    priority,
    seek_chapter: requestedSeek,
    loop_to_start: loopToStart,
    auto_advance: autoAdvance,
    window_size: windowSize,
    trigger: requestedTrigger,
  } = c.req.valid("json");

  const trigger = requestedTrigger ?? status === "ACTIVE";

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
  const seekChapter = requestedSeek ?? minChapter;
  if (!isSeekInRange(seekChapter, minChapter, maxChapter)) {
    return c.json(
      { error: `Field 'seek_chapter' must be an integer between ${minChapter} and ${maxChapter}` },
      400,
    );
  }

  const cursorId = crypto.randomUUID();
  const nowSec = unixNow();

  const stmts: D1PreparedStatement[] = [];
  if (status === "ACTIVE") {
    stmts.push(
      c.env.DB.prepare(
        `UPDATE novel_cursors
         SET status = 'PENDING', updated_at = ?
         WHERE status = 'ACTIVE'
           AND (SELECT COUNT(*) FROM novel_cursors) < ?`,
      ).bind(nowSec, MAX_CURSORS),
    );
  }
  stmts.push(
    c.env.DB.prepare(
      `INSERT INTO novel_cursors (
         id, novel_id, pipeline_id, status, priority, seek_chapter,
         loop_to_start, auto_advance, window_size, created_at, updated_at
       )
       SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
       WHERE (SELECT COUNT(*) FROM novel_cursors) < ?`,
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
      MAX_CURSORS,
    ),
  );

  let batchResults: D1Result[];
  try {
    batchResults = await c.env.DB.batch(stmts);
  } catch (err) {
    if (isUniqueConstraintError(err)) {
      return c.json(
        { error: "A cursor already exists for this novel and pipeline" },
        409,
      );
    }
    throw err;
  }

  const insertRes = batchResults[batchResults.length - 1];
  if (Number(insertRes.meta?.changes ?? 0) === 0) {
    return c.json(
      { error: `Cursor limit reached (max ${MAX_CURSORS}). Delete an existing cursor first.` },
      409,
    );
  }

  let feed: FeedResult | null = null;
  if (trigger) {
    feed = await runWindowFeeder(c.env.DB, c.env.WORK_QUEUE, { nowSec });
  }

  const created = await fetchCursorById(c.env.DB, cursorId);

  logEvent("cursor_created", {
    cursorId,
    novelId,
    pipelineId,
    status,
    seekChapter,
    dispatchedCount: feed?.dispatched.length ?? 0,
    actor: c.get("auth").name,
  });

  return c.json({ cursor: created, feed }, 201);
});

cursorRoutes.patch(
  "/:id",
  requireAdmin,
  idParam("Cursor not found"),
  validateJson(patchCursorSchema),
  async (c) => {
    const cursorId = c.get("resourceId");

  const patch = c.req.valid("json");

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

  let nextStatus: CursorStatus = patch.status ?? existing.status;
  let nextSeek = Number(existing.seek_chapter);

  if (patch.seek_chapter !== undefined) {
    const minChapter = existing.min_chapter === null ? 1 : Number(existing.min_chapter);
    const maxChapter = existing.max_chapter === null ? minChapter : Number(existing.max_chapter);
    if (!isSeekInRange(patch.seek_chapter, minChapter, maxChapter)) {
      return c.json(
        { error: `Field 'seek_chapter' must be an integer between ${minChapter} and ${maxChapter}` },
        400,
      );
    }
    nextSeek = patch.seek_chapter;
    if (patch.status === undefined && existing.status === "COMPLETED") {
      nextStatus = "PENDING";
    }
  }

  const nextPriority = patch.priority ?? Number(existing.priority);
  const nextLoop = patch.loop_to_start ?? Boolean(existing.loop_to_start);
  const nextAutoAdvance = patch.auto_advance ?? Boolean(existing.auto_advance);
  const nextWindowSize =
    patch.window_size !== undefined
      ? patch.window_size
      : existing.window_size === null
        ? null
        : Number(existing.window_size);

  const shouldTrigger =
    patch.trigger ??
    (nextStatus === "ACTIVE" &&
      (existing.status !== "ACTIVE" ||
        patch.seek_chapter !== undefined ||
        patch.loop_to_start !== undefined ||
        patch.window_size !== undefined));

  const nowSec = unixNow();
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

  logEvent("cursor_updated", {
    cursorId,
    status: updated?.status ?? nextStatus,
    seekChapter: updated?.seek_chapter ?? nextSeek,
    dispatchedCount: feed?.dispatched.length ?? 0,
    actor: c.get("auth").name,
  });

  return c.json({ cursor: updated, feed });
});

cursorRoutes.delete("/:id", requireAdmin, idParam("Cursor not found"), async (c) => {
  const cursorId = c.get("resourceId");

  const existing = await c.env.DB.prepare(
    "SELECT novel_id, pipeline_id FROM novel_cursors WHERE id = ? LIMIT 1",
  )
    .bind(cursorId)
    .first<{ novel_id: string; pipeline_id: string }>();

  if (!existing) {
    return c.json({ error: "Cursor not found" }, 404);
  }

  await c.env.DB.batch([
    c.env.DB.prepare("DELETE FROM novel_cursors WHERE id = ?").bind(cursorId),
    c.env.DB.prepare(
      "DELETE FROM chapter_dispatches WHERE novel_id = ? AND pipeline_id = ?",
    ).bind(existing.novel_id, existing.pipeline_id),
  ]);

  logEvent("cursor_deleted", {
    cursorId,
    actor: c.get("auth").name,
  });

  return c.json({ deleted: true, id: cursorId });
});
