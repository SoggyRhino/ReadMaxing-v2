import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../../auth/middleware";
import { chunkedInQuery, chunkedInsert } from "../../db";
import {
  buildPaginationMeta,
  paginationQueryFields,
  toPaginationParams,
} from "../../pagination";
import { isUniqueConstraintError, logEvent, unixNow } from "../../utils";
import {
  booleanQuerySchema,
  idParam,
  nullishDefault,
  optionalNullableTrimmedString,
  positiveIntStringSchema,
  validateJson,
  validateParam,
  validateQuery,
} from "../../validation";
import { chapterAudioRoutes } from "../audio/routes";

const MAX_CHAPTER_TITLE_LENGTH = 500;

export interface ValidatedChapterInput {
  chapter_number: number;
  chapter_title: string | null;
  raw_content: string;
}

export const chapterInputSchema = z.object({
  chapter_number: nullishDefault(z.int().min(1), null),
  chapter_title: optionalNullableTrimmedString(MAX_CHAPTER_TITLE_LENGTH),
  raw_content: z.string(),
});

export type ChapterInput = z.output<typeof chapterInputSchema>;

export function resolveChapterNumbers(
  chapters: readonly ChapterInput[],
  startNumber: number,
):
  | { ok: true; chapters: ValidatedChapterInput[] }
  | { ok: false; index: number; chapterNumber: number } {
  const seen = new Set<number>();
  const resolved: ValidatedChapterInput[] = [];

  for (let idx = 0; idx < chapters.length; idx++) {
    const ch = chapters[idx];
    const chapterNumber = ch.chapter_number ?? startNumber + idx;
    if (seen.has(chapterNumber)) {
      return { ok: false, index: idx, chapterNumber };
    }
    seen.add(chapterNumber);
    resolved.push({
      chapter_number: chapterNumber,
      chapter_title: ch.chapter_title,
      raw_content: ch.raw_content,
    });
  }

  return { ok: true, chapters: resolved };
}

const uploadChaptersSchema = z.object({
  chapters: z.array(chapterInputSchema).min(1, "Must be a non-empty array"),
});

interface ChapterSummaryRow {
  id: string;
  novel_id: string;
  chapter_number: number;
  chapter_title: string | null;
  created_at: number;
}

interface ChapterFullRow extends ChapterSummaryRow {
  raw_content: string;
}

interface CountRow {
  total: number;
}

interface ChapterBoundsRow {
  total: number;
  max_chapter: number | null;
}

const listChaptersQuerySchema = z
  .object({
    ...paginationQueryFields,
    include_content: booleanQuerySchema,
  })
  .transform(({ page, limit, include_content }) => ({
    ...toPaginationParams({ page, limit }),
    includeContent: include_content,
  }));

const chapterNumberParamSchema = z.object({
  chapterNumber: positiveIntStringSchema,
});

export const chapterRoutes = new Hono<AppEnv>();

chapterRoutes.use("*", requireAnyRole, idParam("Novel not found"));

chapterRoutes.post("/", requireAdmin, validateJson(uploadChaptersSchema), async (c) => {
  const novelId = c.get("resourceId");
  const { chapters: rawChapters } = c.req.valid("json");

  const [novelRes, boundsRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT id FROM novels WHERE id = ? LIMIT 1").bind(novelId),
    c.env.DB.prepare(
      "SELECT COUNT(*) AS total, MAX(chapter_number) AS max_chapter FROM chapters WHERE novel_id = ?",
    ).bind(novelId),
  ]);

  if (novelRes.results.length === 0) {
    return c.json({ error: "Novel not found" }, 404);
  }

  const bounds = boundsRes.results[0] as ChapterBoundsRow | undefined;
  const existingCount = Number(bounds?.total ?? 0);
  const startNumber = bounds?.max_chapter === null || bounds?.max_chapter === undefined
    ? 1
    : Number(bounds.max_chapter) + 1;

  const resolved = resolveChapterNumbers(rawChapters, startNumber);
  if (!resolved.ok) {
    return c.json(
      {
        error: `Field 'chapters[${resolved.index}].chapter_number': Duplicate chapter_number: ${resolved.chapterNumber}`,
      },
      400,
    );
  }

  const requestedNumbers = resolved.chapters.map((ch) => ch.chapter_number);
  const conflicts = await chunkedInQuery<{ chapter_number: number }>(c.env.DB, {
    buildSql: (placeholders) =>
      `SELECT chapter_number FROM chapters WHERE novel_id = ? AND chapter_number IN (${placeholders}) ORDER BY chapter_number ASC`,
    fixedParams: [novelId],
    values: requestedNumbers,
  });

  if (conflicts.length > 0) {
    const conflictingNumbers = conflicts.map((row) => Number(row.chapter_number));
    return c.json(
      {
        error: `Chapter numbers already exist: ${conflictingNumbers.join(", ")}`,
        conflicting_chapters: conflictingNumbers,
      },
      409,
    );
  }

  const nowSec = unixNow();
  try {
    await chunkedInsert(c.env.DB, {
      table: "chapters",
      columns: ["id", "novel_id", "chapter_number", "chapter_title", "raw_content", "created_at"],
      rows: resolved.chapters.map((ch) => [
        crypto.randomUUID(),
        novelId,
        ch.chapter_number,
        ch.chapter_title,
        ch.raw_content,
        nowSec,
      ]),
    });
  } catch (err) {
    if (isUniqueConstraintError(err)) {
      return c.json({ error: "One or more chapter numbers already exist" }, 409);
    }
    throw err;
  }

  const chapterCount = existingCount + resolved.chapters.length;
  logEvent("chapters_uploaded", {
    novelId,
    insertedCount: resolved.chapters.length,
    chapterCount,
    actor: c.get("auth").name,
  });

  return c.json(
    {
      novel_id: novelId,
      inserted_count: resolved.chapters.length,
      chapter_count: chapterCount,
    },
    201,
  );
});

chapterRoutes.get("/", validateQuery(listChaptersQuerySchema), async (c) => {
  const novelId = c.get("resourceId");

  const { page, limit, offset, includeContent } = c.req.valid("query");
  const selectColumns = includeContent
    ? "id, novel_id, chapter_number, chapter_title, raw_content, created_at"
    : "id, novel_id, chapter_number, chapter_title, created_at";

  const [novelRes, countRes, chaptersRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT id FROM novels WHERE id = ? LIMIT 1").bind(novelId),
    c.env.DB.prepare("SELECT COUNT(*) AS total FROM chapters WHERE novel_id = ?").bind(novelId),
    c.env.DB.prepare(
      `SELECT ${selectColumns}
       FROM chapters
       WHERE novel_id = ?
       ORDER BY chapter_number ASC
       LIMIT ? OFFSET ?`,
    ).bind(novelId, limit, offset),
  ]);

  if (novelRes.results.length === 0) {
    return c.json({ error: "Novel not found" }, 404);
  }

  const total = Number(((countRes.results[0] as CountRow | undefined)?.total) ?? 0);
  const chapters = includeContent
    ? (chaptersRes.results as ChapterFullRow[])
    : (chaptersRes.results as ChapterSummaryRow[]);

  return c.json({
    novel_id: novelId,
    chapters,
    pagination: buildPaginationMeta(page, limit, total),
  });
});

chapterRoutes.get("/:chapterNumber", validateParam(chapterNumberParamSchema), async (c) => {
  const novelId = c.get("resourceId");

  const { chapterNumber } = c.req.valid("param");

  const chapter = await c.env.DB.prepare(
    `SELECT id, novel_id, chapter_number, chapter_title, raw_content, created_at
     FROM chapters
     WHERE novel_id = ? AND chapter_number = ?
     LIMIT 1`,
  )
    .bind(novelId, chapterNumber)
    .first<ChapterFullRow>();

  if (!chapter) {
    return c.json({ error: "Chapter not found" }, 404);
  }

  return c.json(chapter);
});

chapterRoutes.route("/:chapterNumber/audio", chapterAudioRoutes);
