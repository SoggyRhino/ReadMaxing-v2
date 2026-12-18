import type { WorkQueueMessage } from "./types";

export const MAX_CURSORS = 10;
export const MAX_WINDOW_SIZE = 500;
export const MAX_QUEUE_BATCH_SIZE = 100;
export const DEFAULT_MAX_IN_FLIGHT = 25;
export const DEFAULT_DISPATCH_BATCH_SIZE = 10;
export const DEFAULT_DISPATCH_TTL_SEC = 3600;

const DISPATCHES_PER_INSERT = 20;

export type CursorStatus = "ACTIVE" | "PENDING" | "STOPPED" | "COMPLETED";

export interface WindowFeederOptions {
  maxInFlight?: number;
  dispatchBatchSize?: number;
  dispatchTtlSec?: number;
  nowSec?: number;
}

export interface FeedResult {
  active_cursor_id: string | null;
  active_cursor_status: CursorStatus | null;
  seek_chapter: number | null;
  promoted_cursor_id: string | null;
  dispatched: WorkQueueMessage[];
  in_flight: number;
  window_size: number;
}

interface ActiveCursorRow {
  id: string;
  novel_id: string;
  pipeline_id: string;
  status: CursorStatus;
  priority: number;
  seek_chapter: number;
  loop_to_start: number;
  auto_advance: number;
  window_size: number | null;
}

interface NextChapterRow {
  next_chapter: number | null;
}

interface ChapterNumberRow {
  chapter_number: number;
}

interface CountRow {
  count: number;
}

function parsePositiveConfig(value: number | undefined, fallback: number): number {
  if (typeof value === "number" && Number.isSafeInteger(value) && value >= 1) {
    return value;
  }
  return fallback;
}

async function countInFlight(db: D1Database): Promise<number> {
  const row = await db
    .prepare("SELECT COUNT(*) AS count FROM chapter_dispatches")
    .first<CountRow>();
  return Number(row?.count ?? 0);
}

async function claimDispatches(
  db: D1Database,
  messages: readonly WorkQueueMessage[],
  dispatchedAt: number,
): Promise<WorkQueueMessage[]> {
  if (messages.length === 0) return [];
  const statements: D1PreparedStatement[] = [];
  for (let i = 0; i < messages.length; i += DISPATCHES_PER_INSERT) {
    const chunk = messages.slice(i, i + DISPATCHES_PER_INSERT);
    const placeholders = chunk.map(() => "(?, ?, ?, ?)").join(", ");
    const params: Array<string | number> = [];
    for (const msg of chunk) {
      params.push(msg.novel_id, msg.pipeline_id, msg.chapter_number, dispatchedAt);
    }
    statements.push(
      db
        .prepare(
          `INSERT OR IGNORE INTO chapter_dispatches (novel_id, pipeline_id, chapter_number, dispatched_at)
           VALUES ${placeholders}
           RETURNING novel_id, pipeline_id, chapter_number`,
        )
        .bind(...params),
    );
  }

  const results = await db.batch<WorkQueueMessage>(statements);
  const claimed: WorkQueueMessage[] = [];
  for (const res of results) {
    for (const row of res.results ?? []) {
      claimed.push({
        novel_id: String(row.novel_id),
        pipeline_id: String(row.pipeline_id),
        chapter_number: Number(row.chapter_number),
      });
    }
  }
  return claimed;
}

async function releaseDispatches(
  db: D1Database,
  messages: readonly WorkQueueMessage[],
): Promise<void> {
  if (messages.length === 0) return;
  const statements: D1PreparedStatement[] = [];
  for (let i = 0; i < messages.length; i += DISPATCHES_PER_INSERT) {
    const chunk = messages.slice(i, i + DISPATCHES_PER_INSERT);
    const clauses = chunk
      .map(() => "(novel_id = ? AND pipeline_id = ? AND chapter_number = ?)")
      .join(" OR ");
    const params: Array<string | number> = [];
    for (const msg of chunk) {
      params.push(msg.novel_id, msg.pipeline_id, msg.chapter_number);
    }
    statements.push(
      db.prepare(`DELETE FROM chapter_dispatches WHERE ${clauses}`).bind(...params),
    );
  }
  await db.batch(statements);
}

export async function runWindowFeeder(
  db: D1Database,
  workQueue: Queue<WorkQueueMessage>,
  options: WindowFeederOptions = {},
): Promise<FeedResult> {
  const defaultMaxInFlight = parsePositiveConfig(options.maxInFlight, DEFAULT_MAX_IN_FLIGHT);
  const defaultDispatchBatchSize = parsePositiveConfig(
    options.dispatchBatchSize,
    DEFAULT_DISPATCH_BATCH_SIZE,
  );
  const dispatchTtlSec = parsePositiveConfig(options.dispatchTtlSec, DEFAULT_DISPATCH_TTL_SEC);
  const nowSec = options.nowSec ?? Math.floor(Date.now() / 1000);
  const staleCutoff = nowSec - dispatchTtlSec;

  await db
    .prepare(
      `DELETE FROM chapter_dispatches
       WHERE dispatched_at <= ?
          OR EXISTS (
            SELECT 1 FROM chapter_receipts r
            WHERE r.novel_id = chapter_dispatches.novel_id
              AND r.pipeline_id = chapter_dispatches.pipeline_id
              AND r.chapter_number = chapter_dispatches.chapter_number
          )`,
    )
    .bind(staleCutoff)
    .run();

  let activeCursor: ActiveCursorRow | null = null;
  let promotedCursorId: string | null = null;

  for (let hop = 0; hop <= MAX_CURSORS; hop++) {
    const current = await db
      .prepare(
        `SELECT id, novel_id, pipeline_id, status, priority, seek_chapter,
                loop_to_start, auto_advance, window_size
         FROM novel_cursors
         WHERE status = 'ACTIVE'
         LIMIT 1`,
      )
      .first<ActiveCursorRow>();

    if (!current) {
      const inFlight = await countInFlight(db);
      return {
        active_cursor_id: null,
        active_cursor_status: null,
        seek_chapter: null,
        promoted_cursor_id: promotedCursorId,
        dispatched: [],
        in_flight: inFlight,
        window_size: defaultMaxInFlight,
      };
    }

    const forwardRow = await db
      .prepare(
        `SELECT MIN(ch.chapter_number) AS next_chapter
         FROM chapters ch
         LEFT JOIN chapter_receipts r
           ON r.novel_id = ch.novel_id
          AND r.pipeline_id = ?
          AND r.chapter_number = ch.chapter_number
         WHERE ch.novel_id = ?
           AND ch.chapter_number >= ?
           AND r.chapter_number IS NULL`,
      )
      .bind(current.pipeline_id, current.novel_id, current.seek_chapter)
      .first<NextChapterRow>();

    const nextForward =
      forwardRow?.next_chapter !== null && forwardRow?.next_chapter !== undefined
        ? Number(forwardRow.next_chapter)
        : null;

    if (nextForward !== null) {
      if (nextForward !== current.seek_chapter) {
        await db
          .prepare("UPDATE novel_cursors SET seek_chapter = ?, updated_at = ? WHERE id = ?")
          .bind(nextForward, nowSec, current.id)
          .run();
        current.seek_chapter = nextForward;
      }
      activeCursor = current;
      break;
    }

    if (current.loop_to_start === 1) {
      const wrappedRow = await db
        .prepare(
          `SELECT MIN(ch.chapter_number) AS next_chapter
           FROM chapters ch
           LEFT JOIN chapter_receipts r
             ON r.novel_id = ch.novel_id
            AND r.pipeline_id = ?
            AND r.chapter_number = ch.chapter_number
           WHERE ch.novel_id = ?
             AND ch.chapter_number < ?
             AND r.chapter_number IS NULL`,
        )
        .bind(current.pipeline_id, current.novel_id, current.seek_chapter)
        .first<NextChapterRow>();

      const nextWrapped =
        wrappedRow?.next_chapter !== null && wrappedRow?.next_chapter !== undefined
          ? Number(wrappedRow.next_chapter)
          : null;

      if (nextWrapped !== null) {
        await db
          .prepare("UPDATE novel_cursors SET seek_chapter = ?, updated_at = ? WHERE id = ?")
          .bind(nextWrapped, nowSec, current.id)
          .run();
        current.seek_chapter = nextWrapped;
        activeCursor = current;
        break;
      }
    }

    const nextPending =
      current.auto_advance === 1
        ? await db
            .prepare(
              `SELECT id
               FROM novel_cursors
               WHERE status = 'PENDING'
               ORDER BY priority DESC, created_at ASC
               LIMIT 1`,
            )
            .first<{ id: string }>()
        : null;

    const transitionStmts: D1PreparedStatement[] = [
      db
        .prepare("UPDATE novel_cursors SET status = 'COMPLETED', updated_at = ? WHERE id = ?")
        .bind(nowSec, current.id),
    ];
    if (nextPending) {
      transitionStmts.push(
        db
          .prepare("UPDATE novel_cursors SET status = 'ACTIVE', updated_at = ? WHERE id = ?")
          .bind(nowSec, nextPending.id),
      );
    }
    await db.batch(transitionStmts);

    if (nextPending) {
      promotedCursorId = nextPending.id;
      continue;
    }

    const inFlight = await countInFlight(db);
    return {
      active_cursor_id: current.id,
      active_cursor_status: "COMPLETED",
      seek_chapter: current.seek_chapter,
      promoted_cursor_id: promotedCursorId,
      dispatched: [],
      in_flight: inFlight,
      window_size: current.window_size ?? defaultMaxInFlight,
    };
  }

  if (!activeCursor) {
    const inFlight = await countInFlight(db);
    return {
      active_cursor_id: null,
      active_cursor_status: null,
      seek_chapter: null,
      promoted_cursor_id: promotedCursorId,
      dispatched: [],
      in_flight: inFlight,
      window_size: defaultMaxInFlight,
    };
  }

  let inFlight = await countInFlight(db);
  const effectiveWindow = activeCursor.window_size ?? defaultMaxInFlight;
  const availableSlots = Math.max(0, effectiveWindow - inFlight);

  if (availableSlots === 0) {
    return {
      active_cursor_id: activeCursor.id,
      active_cursor_status: "ACTIVE",
      seek_chapter: activeCursor.seek_chapter,
      promoted_cursor_id: promotedCursorId,
      dispatched: [],
      in_flight: inFlight,
      window_size: effectiveWindow,
    };
  }

  const batchLimit = Math.min(
    availableSlots,
    MAX_QUEUE_BATCH_SIZE,
    activeCursor.window_size !== null ? MAX_QUEUE_BATCH_SIZE : defaultDispatchBatchSize,
  );

  const forwardCandidates = await db
    .prepare(
      `SELECT ch.chapter_number
       FROM chapters ch
       LEFT JOIN chapter_receipts r
         ON r.novel_id = ch.novel_id
        AND r.pipeline_id = ?
        AND r.chapter_number = ch.chapter_number
       LEFT JOIN chapter_dispatches d
         ON d.novel_id = ch.novel_id
        AND d.pipeline_id = ?
        AND d.chapter_number = ch.chapter_number
       WHERE ch.novel_id = ?
         AND ch.chapter_number >= ?
         AND r.chapter_number IS NULL
         AND d.chapter_number IS NULL
       ORDER BY ch.chapter_number ASC
       LIMIT ?`,
    )
    .bind(
      activeCursor.pipeline_id,
      activeCursor.pipeline_id,
      activeCursor.novel_id,
      activeCursor.seek_chapter,
      batchLimit,
    )
    .all<ChapterNumberRow>();

  const chapterNumbers = forwardCandidates.results.map((r) => Number(r.chapter_number));

  if (activeCursor.loop_to_start === 1 && chapterNumbers.length < batchLimit) {
    const remaining = batchLimit - chapterNumbers.length;
    const wrappedCandidates = await db
      .prepare(
        `SELECT ch.chapter_number
         FROM chapters ch
         LEFT JOIN chapter_receipts r
           ON r.novel_id = ch.novel_id
          AND r.pipeline_id = ?
          AND r.chapter_number = ch.chapter_number
         LEFT JOIN chapter_dispatches d
           ON d.novel_id = ch.novel_id
          AND d.pipeline_id = ?
          AND d.chapter_number = ch.chapter_number
         WHERE ch.novel_id = ?
           AND ch.chapter_number < ?
           AND r.chapter_number IS NULL
           AND d.chapter_number IS NULL
         ORDER BY ch.chapter_number ASC
         LIMIT ?`,
      )
      .bind(
        activeCursor.pipeline_id,
        activeCursor.pipeline_id,
        activeCursor.novel_id,
        activeCursor.seek_chapter,
        remaining,
      )
      .all<ChapterNumberRow>();

    for (const row of wrappedCandidates.results) {
      chapterNumbers.push(Number(row.chapter_number));
    }
  }

  const messages: WorkQueueMessage[] = chapterNumbers.map((chapter_number) => ({
    novel_id: activeCursor.novel_id,
    pipeline_id: activeCursor.pipeline_id,
    chapter_number,
  }));

  let dispatched: WorkQueueMessage[] = [];
  if (messages.length > 0) {
    const claimed = await claimDispatches(db, messages, nowSec);
    if (claimed.length > 0) {
      try {
        await workQueue.sendBatch(claimed.map((body) => ({ body })));
      } catch (err) {
        try {
          await releaseDispatches(db, claimed);
        } catch {}
        throw err;
      }
      dispatched = claimed;
      inFlight += claimed.length;
    }
  }

  return {
    active_cursor_id: activeCursor.id,
    active_cursor_status: "ACTIVE",
    seek_chapter: activeCursor.seek_chapter,
    promoted_cursor_id: promotedCursorId,
    dispatched,
    in_flight: inFlight,
    window_size: effectiveWindow,
  };
}
