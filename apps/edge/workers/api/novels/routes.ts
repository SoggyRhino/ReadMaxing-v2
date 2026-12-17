import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../auth/middleware";
import { paginateQuery, validatePagination } from "../pagination";
import { logEvent, safeJsonParse, trimmedParam, unixNow } from "../utils";
import {
  jsonObjectSchema,
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullableTrimmedString,
  validateJson,
} from "../validation";
import { chapterRoutes } from "./chapters/routes";
import { novelAudioRoutes } from "./audio/routes";
import { novelDownloadRoutes } from "./download/routes";

const MAX_TITLE_LENGTH = 500;
const MAX_AUTHOR_LENGTH = 300;
const MAX_CHAPTER_TITLE_LENGTH = 500;

// D1 allows up to 100 bound parameters per SQL statement.
// Each chapter row binds 6 values: (id, novel_id, chapter_number, chapter_title, raw_content, created_at).
const CHAPTERS_PER_INSERT = 15;
const MAX_STATEMENTS_PER_BATCH = 100;

interface NovelRow {
  id: string;
  title: string;
  author: string | null;
  metadata_json: string | null;
  created_at: number;
  chapter_count: number;
}

interface ValidatedChapterInput {
  chapter_number: number;
  chapter_title: string | null;
  raw_content: string;
}

const chapterInputSchema = z.object({
  chapter_number: nullishDefault(z.int().min(1), null),
  chapter_title: optionalNullableTrimmedString(MAX_CHAPTER_TITLE_LENGTH),
  raw_content: z.string(),
});

const createNovelSchema = z
  .object({
    title: nonEmptyTrimmedString(MAX_TITLE_LENGTH),
    author: optionalNullableTrimmedString(MAX_AUTHOR_LENGTH),
    metadata: nullishDefault(jsonObjectSchema, null),
    chapters: z.array(chapterInputSchema).min(1, "Must be a non-empty array"),
  })
  .superRefine((data, ctx) => {
    const seen = new Set<number>();
    data.chapters.forEach((ch, idx) => {
      const chapterNumber = ch.chapter_number ?? idx + 1;
      if (seen.has(chapterNumber)) {
        ctx.addIssue({
          code: "custom",
          path: ["chapters", idx, "chapter_number"],
          message: `Duplicate chapter_number: ${chapterNumber}`,
        });
      }
      seen.add(chapterNumber);
    });
  })
  .transform((data) => ({
    ...data,
    chapters: data.chapters.map<ValidatedChapterInput>((ch, idx) => ({
      chapter_number: ch.chapter_number ?? idx + 1,
      chapter_title: ch.chapter_title,
      raw_content: ch.raw_content,
    })),
  }));

function formatNovel(row: NovelRow) {
  return {
    id: row.id,
    title: row.title,
    author: row.author,
    metadata: safeJsonParse<unknown>(row.metadata_json, null),
    chapter_count: Number(row.chapter_count),
    created_at: row.created_at,
  };
}

function buildChapterInsertStatements(
  db: D1Database,
  novelId: string,
  chapters: readonly ValidatedChapterInput[],
  createdAt: number,
): D1PreparedStatement[] {
  const statements: D1PreparedStatement[] = [];

  for (let i = 0; i < chapters.length; i += CHAPTERS_PER_INSERT) {
    const chunk = chapters.slice(i, i + CHAPTERS_PER_INSERT);
    const placeholders = chunk.map(() => "(?, ?, ?, ?, ?, ?)").join(", ");
    const params: Array<string | number | null> = [];

    for (const ch of chunk) {
      params.push(
        crypto.randomUUID(),
        novelId,
        ch.chapter_number,
        ch.chapter_title,
        ch.raw_content,
        createdAt,
      );
    }

    statements.push(
      db
        .prepare(
          `INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at)
           VALUES ${placeholders}`,
        )
        .bind(...params),
    );
  }

  return statements;
}

export const novelRoutes = new Hono<AppEnv>();

novelRoutes.post("/", requireAdmin, validateJson(createNovelSchema), async (c) => {
  const { title, author, metadata, chapters: validatedChapters } = c.req.valid("json");
  const metadataJson = metadata ? JSON.stringify(metadata) : null;
  const novelId = crypto.randomUUID();
  const nowSec = unixNow();

  const insertNovelStmt = c.env.DB.prepare(
    `INSERT INTO novels (id, title, author, metadata_json, created_at)
     VALUES (?, ?, ?, ?, ?)`,
  ).bind(novelId, title, author, metadataJson, nowSec);

  const chapterStmts = buildChapterInsertStatements(c.env.DB, novelId, validatedChapters, nowSec);
  const allStmts = [insertNovelStmt, ...chapterStmts];

  if (allStmts.length <= MAX_STATEMENTS_PER_BATCH) {
    await c.env.DB.batch(allStmts);
  } else {
    // Execute in chunks with compensating cleanup if a later chunk fails.
    try {
      for (let i = 0; i < allStmts.length; i += MAX_STATEMENTS_PER_BATCH) {
        await c.env.DB.batch(allStmts.slice(i, i + MAX_STATEMENTS_PER_BATCH));
      }
    } catch (err) {
      await c.env.DB.prepare("DELETE FROM novels WHERE id = ?")
        .bind(novelId)
        .run()
        .catch(() => {
          // Best-effort cleanup; original error is rethrown below.
        });
      throw err;
    }
  }

  logEvent("novel_created", {
    novelId,
    title,
    chapterCount: validatedChapters.length,
    actor: c.get("auth").name,
  });

  return c.json(
    {
      id: novelId,
      title,
      author,
      metadata,
      chapter_count: validatedChapters.length,
      created_at: nowSec,
    },
    201,
  );
});

novelRoutes.get("/", requireAnyRole, validatePagination, async (c) => {
  const pagination = c.req.valid("query");
  const { items: novels, pagination: meta } = await paginateQuery<NovelRow, ReturnType<typeof formatNovel>>(
    c.env.DB,
    {
      countStmt: c.env.DB.prepare("SELECT COUNT(*) AS total FROM novels"),
      itemsStmt: c.env.DB.prepare(
        `SELECT n.id, n.title, n.author, n.metadata_json, n.created_at,
                COUNT(c.id) AS chapter_count
         FROM novels n
         LEFT JOIN chapters c ON c.novel_id = n.id
         GROUP BY n.id
         ORDER BY n.created_at DESC, n.id ASC
         LIMIT ? OFFSET ?`,
      ).bind(pagination.limit, pagination.offset),
      pagination,
      map: formatNovel,
    },
  );

  return c.json({
    novels,
    pagination: meta,
  });
});

novelRoutes.get("/:id", requireAnyRole, async (c) => {
  const novelId = trimmedParam(c, "id");
  if (!novelId) {
    return c.json({ error: "Novel not found" }, 404);
  }

  const row = await c.env.DB.prepare(
    `SELECT n.id, n.title, n.author, n.metadata_json, n.created_at,
            COUNT(c.id) AS chapter_count
     FROM novels n
     LEFT JOIN chapters c ON c.novel_id = n.id
     WHERE n.id = ?
     GROUP BY n.id
     LIMIT 1`,
  )
    .bind(novelId)
    .first<NovelRow>();

  if (!row) {
    return c.json({ error: "Novel not found" }, 404);
  }

  return c.json(formatNovel(row));
});

novelRoutes.route("/:id/chapters", chapterRoutes);
novelRoutes.route("/:id/audio", novelAudioRoutes);
novelRoutes.route("/:id/download", novelDownloadRoutes);
