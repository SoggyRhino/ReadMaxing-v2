import { Hono } from "hono";
import { requireAuth, type AppEnv } from "../../auth/middleware";
import { buildPaginationMeta, parsePagination, parsePositiveInt } from "../../pagination";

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

function parseIncludeContent(
  raw: string | undefined,
): { ok: true; value: boolean } | { ok: false; error: string } {
  if (raw === undefined) return { ok: true, value: false };
  const normalized = raw.trim().toLowerCase();
  if (normalized === "true" || normalized === "1") return { ok: true, value: true };
  if (normalized === "false" || normalized === "0") return { ok: true, value: false };
  return { ok: false, error: "Query parameter 'include_content' must be 'true' or 'false'" };
}

export const chapterRoutes = new Hono<AppEnv>();

chapterRoutes.get("/", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const novelId = (c.req.param("id") ?? "").trim();
  if (novelId.length === 0) {
    return c.json({ error: "Novel not found" }, 404);
  }

  const pagination = parsePagination(c);
  if (!pagination.ok) {
    return c.json({ error: pagination.error }, 400);
  }

  const includeContent = parseIncludeContent(c.req.query("include_content"));
  if (!includeContent.ok) {
    return c.json({ error: includeContent.error }, 400);
  }

  const { page, limit, offset } = pagination.value;
  const selectColumns = includeContent.value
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
  const chapters = includeContent.value
    ? (chaptersRes.results as ChapterFullRow[])
    : (chaptersRes.results as ChapterSummaryRow[]);

  return c.json({
    novel_id: novelId,
    chapters,
    pagination: buildPaginationMeta(page, limit, total),
  });
});

chapterRoutes.get("/:chapterNumber", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const novelId = (c.req.param("id") ?? "").trim();
  if (novelId.length === 0) {
    return c.json({ error: "Novel not found" }, 404);
  }

  const chapterNumber = parsePositiveInt(c.req.param("chapterNumber"));
  if (chapterNumber === null) {
    return c.json({ error: "Path parameter 'chapterNumber' must be a positive integer" }, 400);
  }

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
