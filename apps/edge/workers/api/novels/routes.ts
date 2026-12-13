import { Hono } from "hono";
import type { Context } from "hono";
import { requireAuth, type AppEnv } from "../auth/middleware";
import { buildPaginationMeta, parsePagination } from "../pagination";
import { chapterRoutes } from "./chapters/routes";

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

interface CountRow {
  total: number;
}

interface ValidatedChapterInput {
  chapter_number: number;
  chapter_title: string | null;
  raw_content: string;
}

async function parseJsonObject(c: Context<AppEnv>): Promise<Record<string, unknown> | null> {
  try {
    const parsed: unknown = await c.req.json();
    if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
      return null;
    }
    return parsed as Record<string, unknown>;
  } catch {
    return null;
  }
}

function parseMetadataJson(raw: string | null): unknown {
  if (raw === null) return null;
  try {
    return JSON.parse(raw);
  } catch {
    return null;
  }
}

function formatNovel(row: NovelRow) {
  return {
    id: row.id,
    title: row.title,
    author: row.author,
    metadata: parseMetadataJson(row.metadata_json),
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

novelRoutes.post("/", requireAuth({ roles: ["ADMIN"] }), async (c) => {
  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (typeof body.title !== "string") {
    return c.json({ error: "Field 'title' is required" }, 400);
  }
  const title = body.title.trim();
  if (title.length === 0 || title.length > MAX_TITLE_LENGTH) {
    return c.json(
      { error: `Field 'title' must be between 1 and ${MAX_TITLE_LENGTH} characters` },
      400,
    );
  }

  let author: string | null = null;
  if (body.author !== undefined && body.author !== null) {
    if (typeof body.author !== "string") {
      return c.json({ error: "Field 'author' must be a string" }, 400);
    }
    const trimmed = body.author.trim();
    if (trimmed.length > MAX_AUTHOR_LENGTH) {
      return c.json(
        { error: `Field 'author' must be at most ${MAX_AUTHOR_LENGTH} characters` },
        400,
      );
    }
    author = trimmed.length > 0 ? trimmed : null;
  }

  let metadata: Record<string, unknown> | null = null;
  let metadataJson: string | null = null;
  if (body.metadata !== undefined && body.metadata !== null) {
    if (typeof body.metadata !== "object" || Array.isArray(body.metadata)) {
      return c.json({ error: "Field 'metadata' must be a JSON object" }, 400);
    }
    metadata = body.metadata as Record<string, unknown>;
    metadataJson = JSON.stringify(metadata);
  }

  if (!Array.isArray(body.chapters) || body.chapters.length === 0) {
    return c.json({ error: "Field 'chapters' must be a non-empty array" }, 400);
  }

  const validatedChapters: ValidatedChapterInput[] = [];
  const seenChapterNumbers = new Set<number>();

  for (let idx = 0; idx < body.chapters.length; idx++) {
    const rawItem: unknown = body.chapters[idx];
    if (typeof rawItem !== "object" || rawItem === null || Array.isArray(rawItem)) {
      return c.json({ error: `chapters[${idx}] must be an object` }, 400);
    }
    const item = rawItem as Record<string, unknown>;

    let chapterNumber = idx + 1;
    if (item.chapter_number !== undefined && item.chapter_number !== null) {
      if (
        typeof item.chapter_number !== "number" ||
        !Number.isSafeInteger(item.chapter_number) ||
        item.chapter_number < 1
      ) {
        return c.json(
          { error: `chapters[${idx}].chapter_number must be a positive integer` },
          400,
        );
      }
      chapterNumber = item.chapter_number;
    }

    if (seenChapterNumbers.has(chapterNumber)) {
      return c.json({ error: `Duplicate chapter_number: ${chapterNumber}` }, 400);
    }
    seenChapterNumbers.add(chapterNumber);

    let chapterTitle: string | null = null;
    if (item.chapter_title !== undefined && item.chapter_title !== null) {
      if (typeof item.chapter_title !== "string") {
        return c.json({ error: `chapters[${idx}].chapter_title must be a string` }, 400);
      }
      const trimmedTitle = item.chapter_title.trim();
      if (trimmedTitle.length > MAX_CHAPTER_TITLE_LENGTH) {
        return c.json(
          {
            error: `chapters[${idx}].chapter_title must be at most ${MAX_CHAPTER_TITLE_LENGTH} characters`,
          },
          400,
        );
      }
      chapterTitle = trimmedTitle.length > 0 ? trimmedTitle : null;
    }

    if (typeof item.raw_content !== "string") {
      return c.json({ error: `chapters[${idx}].raw_content must be a string` }, 400);
    }

    validatedChapters.push({
      chapter_number: chapterNumber,
      chapter_title: chapterTitle,
      raw_content: item.raw_content,
    });
  }

  const novelId = crypto.randomUUID();
  const nowSec = Math.floor(Date.now() / 1000);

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

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "novel_created",
      novelId,
      title,
      chapterCount: validatedChapters.length,
      actor: auth.name,
    }),
  );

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

novelRoutes.get("/", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const pagination = parsePagination(c);
  if (!pagination.ok) {
    return c.json({ error: pagination.error }, 400);
  }
  const { page, limit, offset } = pagination.value;

  const [countRes, novelsRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT COUNT(*) AS total FROM novels"),
    c.env.DB.prepare(
      `SELECT n.id, n.title, n.author, n.metadata_json, n.created_at,
              COUNT(c.id) AS chapter_count
       FROM novels n
       LEFT JOIN chapters c ON c.novel_id = n.id
       GROUP BY n.id
       ORDER BY n.created_at DESC, n.id ASC
       LIMIT ? OFFSET ?`,
    ).bind(limit, offset),
  ]);

  const total = Number(((countRes.results[0] as CountRow | undefined)?.total) ?? 0);
  const novels = (novelsRes.results as NovelRow[]).map(formatNovel);

  return c.json({
    novels,
    pagination: buildPaginationMeta(page, limit, total),
  });
});

novelRoutes.get("/:id", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const novelId = c.req.param("id").trim();
  if (novelId.length === 0) {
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
