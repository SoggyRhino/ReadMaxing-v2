import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../auth/middleware";
import { chunkedInsert } from "../db";
import { paginateQuery, validatePagination } from "../pagination";
import { logEvent, safeJsonParse, unixNow } from "../utils";
import {
  idParam,
  jsonObjectSchema,
  nonEmptyTrimmedString,
  nullishDefault,
  optionalNullableTrimmedString,
  validateJson,
} from "../validation";
import {
  chapterInputSchema,
  chapterRoutes,
  resolveChapterNumbers,
  type ValidatedChapterInput,
} from "./chapters/routes";
import { novelAudioRoutes } from "./audio/routes";
import { novelDownloadRoutes } from "./download/routes";

const MAX_TITLE_LENGTH = 500;
const MAX_AUTHOR_LENGTH = 300;
const R2_DELETE_BATCH_SIZE = 1000;

export async function deleteR2Objects(bucket: R2Bucket, keys: readonly string[]): Promise<void> {
  for (let i = 0; i < keys.length; i += R2_DELETE_BATCH_SIZE) {
    await bucket.delete(keys.slice(i, i + R2_DELETE_BATCH_SIZE));
  }
}

export interface NovelRow {
  id: string;
  title: string;
  author: string | null;
  metadata_json: string | null;
  created_at: number;
  chapter_count: number;
}

const createNovelSchema = z
  .object({
    title: nonEmptyTrimmedString(MAX_TITLE_LENGTH),
    author: optionalNullableTrimmedString(MAX_AUTHOR_LENGTH),
    metadata: nullishDefault(jsonObjectSchema, null),
    chapters: z.array(chapterInputSchema).min(1, "Must be a non-empty array"),
  })
  .transform((data, ctx) => {
    const resolved = resolveChapterNumbers(data.chapters, 1);
    if (!resolved.ok) {
      ctx.addIssue({
        code: "custom",
        path: ["chapters", resolved.index, "chapter_number"],
        message: `Duplicate chapter_number: ${resolved.chapterNumber}`,
      });
      return z.NEVER;
    }
    return {
      ...data,
      chapters: resolved.chapters as ValidatedChapterInput[],
    };
  });

export function formatNovel(row: NovelRow) {
  return {
    id: row.id,
    title: row.title,
    author: row.author,
    metadata: safeJsonParse<unknown>(row.metadata_json, null),
    chapter_count: Number(row.chapter_count),
    created_at: row.created_at,
  };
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

  await chunkedInsert(c.env.DB, {
    table: "chapters",
    columns: ["id", "novel_id", "chapter_number", "chapter_title", "raw_content", "created_at"],
    rows: validatedChapters.map((ch) => [
      crypto.randomUUID(),
      novelId,
      ch.chapter_number,
      ch.chapter_title,
      ch.raw_content,
      nowSec,
    ]),
    prefixStatements: [insertNovelStmt],
    onBatchError: async () => {
      await c.env.DB.prepare("DELETE FROM novels WHERE id = ?").bind(novelId).run();
    },
  });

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

novelRoutes.get("/:id", requireAnyRole, idParam("Novel not found"), async (c) => {
  const novelId = c.get("resourceId");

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

novelRoutes.delete("/:id", requireAdmin, idParam("Novel not found"), async (c) => {
  const novelId = c.get("resourceId");

  const [novelRes, audioRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT id FROM novels WHERE id = ? LIMIT 1").bind(novelId),
    c.env.DB.prepare("SELECT r2_key FROM chapter_audio WHERE novel_id = ?").bind(novelId),
  ]);

  if (novelRes.results.length === 0) {
    return c.json({ error: "Novel not found" }, 404);
  }

  const r2Keys = (audioRes.results as Array<{ r2_key: string }>).map((row) => row.r2_key);
  if (r2Keys.length > 0) {
    await deleteR2Objects(c.env.BUCKET, r2Keys);
  }

  await c.env.DB.prepare("DELETE FROM novels WHERE id = ?").bind(novelId).run();

  logEvent("novel_deleted", {
    novelId,
    deletedAudioObjects: r2Keys.length,
    actor: c.get("auth").name,
  });

  return c.json({
    deleted: true,
    id: novelId,
    deleted_audio_objects: r2Keys.length,
  });
});

novelRoutes.route("/:id/chapters", chapterRoutes);
novelRoutes.route("/:id/audio", novelAudioRoutes);
novelRoutes.route("/:id/download", novelDownloadRoutes);
