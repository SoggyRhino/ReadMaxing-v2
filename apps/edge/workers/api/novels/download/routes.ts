import { Hono } from "hono";
import { z } from "zod";
import { renderPromptTemplate } from "../../ai/run/routes";
import { sha256Hex } from "../../auth/crypto";
import { requireAnyRole, type AppEnv } from "../../auth/middleware";
import {
  buildPaginationMeta,
  DEFAULT_PAGE,
  MAX_LIMIT,
  paginationQueryFields,
} from "../../pagination";
import type { RegexRule } from "../../stages/regex/routes";
import { logEvent, parseJsonArray, safeJsonParse, trimmedParam } from "../../utils";
import {
  nonEmptyTrimmedString,
  positiveIntStringSchema,
  validateParam,
  validateQuery,
} from "../../validation";

const DEFAULT_DOWNLOAD_LIMIT = 50;
// D1 allows at most 100 bound parameters per query (1 for ai_stage_id + up to 90 hashes).
const CACHE_LOOKUP_CHUNK_SIZE = 90;
const SUPPORTED_REGEX_FLAGS = new Set(["i", "m", "s"]);

interface NovelRow {
  id: string;
  title: string;
  author: string | null;
  metadata_json: string | null;
  created_at: number;
  chapter_count: number;
}

interface ChapterRow {
  id: string;
  novel_id: string;
  chapter_number: number;
  chapter_title: string | null;
  raw_content: string;
  created_at: number;
}

interface PipelineRow {
  id: string;
  name: string;
}

interface PipelineTextStepRow {
  step_order: number;
  stage_type: "REGEX" | "AI";
  stage_id: string;
  stage_name: string | null;
  regex_rules_json: string | null;
  ai_user_prompt_template: string | null;
}

interface CacheHitRow {
  input_hash: string;
  output_content: string;
}

interface CountRow {
  total: number;
}

interface ResolvedChapter {
  id: string;
  chapter_number: number;
  chapter_title: string | null;
  content: string;
  processed: boolean;
  missing_ai_stage_id: string | null;
  created_at: number;
}

class RegexStageError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "RegexStageError";
  }
}

const downloadNovelQuerySchema = z
  .object({
    ...paginationQueryFields,
    pipeline_id: nonEmptyTrimmedString().optional(),
    from_chapter: positiveIntStringSchema.optional(),
    to_chapter: positiveIntStringSchema.optional(),
  })
  .superRefine((data, ctx) => {
    if (
      data.from_chapter !== undefined &&
      data.to_chapter !== undefined &&
      data.from_chapter > data.to_chapter
    ) {
      ctx.addIssue({
        code: "custom",
        path: ["to_chapter"],
        message: "Must be greater than or equal to 'from_chapter'",
      });
    }
  })
  .transform(({ page, limit, pipeline_id, from_chapter, to_chapter }) => {
    const resolvedPage = page ?? DEFAULT_PAGE;
    const resolvedLimit = Math.min(limit ?? DEFAULT_DOWNLOAD_LIMIT, MAX_LIMIT);
    return {
      page: resolvedPage,
      limit: resolvedLimit,
      offset: (resolvedPage - 1) * resolvedLimit,
      pipelineId: pipeline_id ?? null,
      fromChapter: from_chapter ?? null,
      toChapter: to_chapter ?? null,
    };
  });

const downloadChapterParamSchema = z.object({
  chapterNumber: positiveIntStringSchema,
});

const downloadChapterQuerySchema = z.object({
  pipeline_id: nonEmptyTrimmedString().optional(),
});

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

function buildJsRegexFlags(rawFlags: string): string {
  const flags = new Set<string>(["g"]);
  for (const ch of rawFlags) {
    if (/\s/.test(ch)) continue;
    const lower = ch.toLowerCase();
    if (!SUPPORTED_REGEX_FLAGS.has(lower)) {
      throw new RegexStageError(
        `Unsupported regex flag '${ch}' (supported flags: i, m, s)`,
      );
    }
    flags.add(lower);
  }
  return [...flags].join("");
}

function applyJsStyleReplacement(template: string, args: unknown[]): string {
  // Callback args from String.prototype.replace: [match, p1, p2, ..., offset, wholeString, groups?]
  let groupCount = 0;
  for (let i = 1; i < args.length; i++) {
    if (typeof args[i] === "number") {
      groupCount = i - 1;
      break;
    }
  }

  let out = "";
  for (let i = 0; i < template.length; i++) {
    if (template[i] === "$" && i + 1 < template.length) {
      const next = template[i + 1];
      if (next === "$") {
        out += "$";
        i++;
        continue;
      }
      if (next >= "0" && next <= "9") {
        let j = i + 1;
        while (j < template.length && template[j] >= "0" && template[j] <= "9") {
          j++;
        }
        const idx = Number(template.slice(i + 1, j));
        if (idx <= groupCount) {
          const val = args[idx];
          out += typeof val === "string" ? val : "";
        } else {
          out += `$${idx}`;
        }
        i = j - 1;
        continue;
      }
    }
    out += template[i];
  }
  return out;
}

function compileRegexStage(
  step: PipelineTextStepRow,
): Array<{ regex: RegExp; replacement: string }> {
  const rules = parseJsonArray<RegexRule>(step.regex_rules_json);
  const stageName = step.stage_name ?? step.stage_id;

  return rules.map((rule, index) => {
    try {
      const flags = buildJsRegexFlags(rule.flags ?? "m");
      return {
        regex: new RegExp(rule.pattern, flags),
        replacement: rule.replacement ?? "",
      };
    } catch (err) {
      const detail = err instanceof Error ? err.message : String(err);
      throw new RegexStageError(
        `Invalid regex in rule #${index + 1} of stage '${stageName}': ${detail}`,
      );
    }
  });
}

async function lookupCachedAiOutputs(
  db: D1Database,
  aiStageId: string,
  hashes: readonly string[],
): Promise<Map<string, string>> {
  const uniqueHashes = [...new Set(hashes)];
  const hits = new Map<string, string>();
  if (uniqueHashes.length === 0) return hits;

  const stmts: D1PreparedStatement[] = [];
  for (let i = 0; i < uniqueHashes.length; i += CACHE_LOOKUP_CHUNK_SIZE) {
    const chunk = uniqueHashes.slice(i, i + CACHE_LOOKUP_CHUNK_SIZE);
    const placeholders = chunk.map(() => "?").join(", ");
    stmts.push(
      db
        .prepare(
          `SELECT input_hash, output_content
           FROM ai_artifact_cache
           WHERE ai_stage_id = ? AND input_hash IN (${placeholders})`,
        )
        .bind(aiStageId, ...chunk),
    );
  }

  const results = await db.batch(stmts);
  for (const res of results) {
    for (const row of res.results as CacheHitRow[]) {
      hits.set(row.input_hash, row.output_content);
    }
  }
  return hits;
}

async function applyPipelineTextSteps(
  db: D1Database,
  chapters: readonly ChapterRow[],
  steps: readonly PipelineTextStepRow[],
): Promise<ResolvedChapter[]> {
  const states: ResolvedChapter[] = chapters.map((ch) => ({
    id: ch.id,
    chapter_number: Number(ch.chapter_number),
    chapter_title: ch.chapter_title,
    content: ch.raw_content,
    processed: true,
    missing_ai_stage_id: null,
    created_at: ch.created_at,
  }));

  if (steps.length === 0 || states.length === 0) {
    return states;
  }

  for (const step of steps) {
    if (step.stage_type === "REGEX") {
      const compiled = compileRegexStage(step);
      for (const state of states) {
        if (!state.processed) continue;
        let text = state.content;
        for (const { regex, replacement } of compiled) {
          text = text.replace(regex, (...args) => applyJsStyleReplacement(replacement, args));
        }
        state.content = text;
      }
    } else if (step.stage_type === "AI") {
      const template = step.ai_user_prompt_template ?? "";
      const activeIndices: number[] = [];
      for (let i = 0; i < states.length; i++) {
        if (states[i].processed) {
          activeIndices.push(i);
        }
      }
      if (activeIndices.length === 0) continue;

      const hashes = await Promise.all(
        activeIndices.map((idx) => {
          const state = states[idx];
          const prompt = renderPromptTemplate(template, state.content, state.chapter_title);
          return sha256Hex(prompt);
        }),
      );

      const cacheHits = await lookupCachedAiOutputs(db, step.stage_id, hashes);
      for (let i = 0; i < activeIndices.length; i++) {
        const state = states[activeIndices[i]];
        const cached = cacheHits.get(hashes[i]);
        if (cached !== undefined) {
          state.content = cached;
        } else {
          state.processed = false;
          state.missing_ai_stage_id = step.stage_id;
        }
      }
    }
  }

  return states;
}

function buildPipelineTextStepsQuery(db: D1Database, pipelineId: string): D1PreparedStatement {
  return db
    .prepare(
      `SELECT
         ps.step_order,
         ps.stage_type,
         COALESCE(ps.ai_stage_id, ps.regex_stage_id) AS stage_id,
         COALESCE(a.name, r.name) AS stage_name,
         r.rules_json AS regex_rules_json,
         a.user_prompt_template AS ai_user_prompt_template
       FROM pipeline_steps ps
       LEFT JOIN ai_stages a ON a.id = ps.ai_stage_id
       LEFT JOIN regex_stages r ON r.id = ps.regex_stage_id
       WHERE ps.pipeline_id = ? AND ps.stage_type IN ('REGEX', 'AI')
       ORDER BY ps.step_order ASC`,
    )
    .bind(pipelineId);
}

export const novelDownloadRoutes = new Hono<AppEnv>();

novelDownloadRoutes.use("*", requireAnyRole);

novelDownloadRoutes.get("/", validateQuery(downloadNovelQuerySchema), async (c) => {
  const novelId = trimmedParam(c, "id");
  if (!novelId) {
    return c.json({ error: "Novel not found" }, 404);
  }

  const { page, limit, offset, pipelineId, fromChapter, toChapter } = c.req.valid("query");

  const chapterConditions = ["novel_id = ?"];
  const chapterParams: Array<string | number> = [novelId];
  if (fromChapter !== null) {
    chapterConditions.push("chapter_number >= ?");
    chapterParams.push(fromChapter);
  }
  if (toChapter !== null) {
    chapterConditions.push("chapter_number <= ?");
    chapterParams.push(toChapter);
  }
  const whereClause = chapterConditions.join(" AND ");

  const stmts: D1PreparedStatement[] = [
    c.env.DB.prepare(
      `SELECT n.id, n.title, n.author, n.metadata_json, n.created_at,
              COUNT(c.id) AS chapter_count
       FROM novels n
       LEFT JOIN chapters c ON c.novel_id = n.id
       WHERE n.id = ?
       GROUP BY n.id
       LIMIT 1`,
    ).bind(novelId),
    c.env.DB.prepare(`SELECT COUNT(*) AS total FROM chapters WHERE ${whereClause}`).bind(
      ...chapterParams,
    ),
    c.env.DB.prepare(
      `SELECT id, novel_id, chapter_number, chapter_title, raw_content, created_at
       FROM chapters
       WHERE ${whereClause}
       ORDER BY chapter_number ASC
       LIMIT ? OFFSET ?`,
    ).bind(...chapterParams, limit, offset),
  ];

  if (pipelineId !== null) {
    stmts.push(
      c.env.DB.prepare("SELECT id, name FROM pipelines WHERE id = ? LIMIT 1").bind(pipelineId),
      buildPipelineTextStepsQuery(c.env.DB, pipelineId),
    );
  }

  const batchRes = await c.env.DB.batch(stmts);
  const novelRow = batchRes[0].results[0] as NovelRow | undefined;
  if (!novelRow) {
    return c.json({ error: "Novel not found" }, 404);
  }

  let pipelineMeta: { id: string; name: string; text_step_count: number } | null = null;
  let textSteps: PipelineTextStepRow[] = [];
  if (pipelineId !== null) {
    const pipelineRow = batchRes[3].results[0] as PipelineRow | undefined;
    if (!pipelineRow) {
      return c.json({ error: "Pipeline not found" }, 404);
    }
    textSteps = batchRes[4].results as PipelineTextStepRow[];
    pipelineMeta = {
      id: pipelineRow.id,
      name: pipelineRow.name,
      text_step_count: textSteps.length,
    };
  }

  const total = Number(((batchRes[1].results[0] as CountRow | undefined)?.total) ?? 0);
  const rawChapters = batchRes[2].results as ChapterRow[];

  let chapters: ResolvedChapter[];
  try {
    chapters = await applyPipelineTextSteps(c.env.DB, rawChapters, textSteps);
  } catch (err) {
    if (err instanceof RegexStageError) {
      return c.json({ error: err.message }, 422);
    }
    throw err;
  }

  const processedChapters = chapters.filter((ch) => ch.processed).length;
  const uncachedChapters = chapters.length - processedChapters;

  logEvent("novel_downloaded", {
    novelId,
    pipelineId,
    page,
    limit,
    chapterCount: chapters.length,
    processedChapters,
    uncachedChapters,
    actor: c.get("auth").name,
  });

  return c.json({
    novel: formatNovel(novelRow),
    pipeline: pipelineMeta,
    chapters,
    stats: {
      total_chapters: chapters.length,
      processed_chapters: processedChapters,
      uncached_chapters: uncachedChapters,
    },
    pagination: buildPaginationMeta(page, limit, total),
  });
});

novelDownloadRoutes.get(
  "/chapters/:chapterNumber",
  validateParam(downloadChapterParamSchema),
  validateQuery(downloadChapterQuerySchema),
  async (c) => {
    const novelId = trimmedParam(c, "id");
    if (!novelId) {
      return c.json({ error: "Novel not found" }, 404);
    }

    const { chapterNumber } = c.req.valid("param");
    const { pipeline_id: pipelineId = null } = c.req.valid("query");

    const stmts: D1PreparedStatement[] = [
      c.env.DB.prepare("SELECT id FROM novels WHERE id = ? LIMIT 1").bind(novelId),
      c.env.DB.prepare(
        `SELECT id, novel_id, chapter_number, chapter_title, raw_content, created_at
         FROM chapters
         WHERE novel_id = ? AND chapter_number = ?
         LIMIT 1`,
      ).bind(novelId, chapterNumber),
    ];

    if (pipelineId !== null) {
      stmts.push(
        c.env.DB.prepare("SELECT id, name FROM pipelines WHERE id = ? LIMIT 1").bind(pipelineId),
        buildPipelineTextStepsQuery(c.env.DB, pipelineId),
      );
    }

    const batchRes = await c.env.DB.batch(stmts);
    if (batchRes[0].results.length === 0) {
      return c.json({ error: "Novel not found" }, 404);
    }

    const chapterRow = batchRes[1].results[0] as ChapterRow | undefined;
    if (!chapterRow) {
      return c.json({ error: "Chapter not found" }, 404);
    }

    let pipelineMeta: { id: string; name: string; text_step_count: number } | null = null;
    let textSteps: PipelineTextStepRow[] = [];
    if (pipelineId !== null) {
      const pipelineRow = batchRes[2].results[0] as PipelineRow | undefined;
      if (!pipelineRow) {
        return c.json({ error: "Pipeline not found" }, 404);
      }
      textSteps = batchRes[3].results as PipelineTextStepRow[];
      pipelineMeta = {
        id: pipelineRow.id,
        name: pipelineRow.name,
        text_step_count: textSteps.length,
      };
    }

    let resolved: ResolvedChapter[];
    try {
      resolved = await applyPipelineTextSteps(c.env.DB, [chapterRow], textSteps);
    } catch (err) {
      if (err instanceof RegexStageError) {
        return c.json({ error: err.message }, 422);
      }
      throw err;
    }

    return c.json({
      novel_id: novelId,
      pipeline: pipelineMeta,
      chapter: resolved[0],
    });
  },
);
