import { Hono } from "hono";
import { z } from "zod";
import { requireAnyRole, type AppEnv } from "../../auth/middleware";
import {
  buildPaginationMeta,
  paginationQueryFields,
  toPaginationParams,
} from "../../pagination";
import { trimmedParam } from "../../utils";
import {
  booleanQuerySchema,
  positiveIntStringSchema,
  validateParam,
  validateQuery,
} from "../../validation";
import { chapterAudioRoutes } from "../audio/routes";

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

chapterRoutes.use("*", requireAnyRole);

chapterRoutes.get("/", validateQuery(listChaptersQuerySchema), async (c) => {
  const novelId = trimmedParam(c, "id");
  if (!novelId) {
    return c.json({ error: "Novel not found" }, 404);
  }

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
  const novelId = trimmedParam(c, "id");
  if (!novelId) {
    return c.json({ error: "Novel not found" }, 404);
  }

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
