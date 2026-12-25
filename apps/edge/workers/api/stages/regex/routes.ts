import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../../auth/middleware";
import { paginateQuery, validatePagination } from "../../pagination";
import { logEvent, unixNow } from "../../utils";
import { idParam, nonEmptyTrimmedString, nullishDefault, validateJson } from "../../validation";
import { formatRegexStage, type RegexRule, type RegexStageRow } from "../formatters";

export type { RegexRule };

const MAX_NAME_LENGTH = 200;
const MAX_FLAGS_LENGTH = 20;
export const MAX_REGEX_RULES = 100;
export const MAX_REGEX_PATTERN_LENGTH = 500;
const DEFAULT_FLAGS = "m";
const SUPPORTED_REGEX_FLAGS = new Set(["i", "m", "s"]);

function readQuantifier(pattern: string, start: number): { end: number; repeating: boolean } | null {
  const ch = pattern[start];
  if (ch === "+" || ch === "*") {
    const end = pattern[start + 1] === "?" ? start + 2 : start + 1;
    return { end, repeating: true };
  }
  if (ch === "?") {
    return { end: start + 1, repeating: false };
  }
  if (ch === "{") {
    const match = /^\{(\d+)(?:,(\d*))?\}\??/.exec(pattern.slice(start));
    if (!match) return null;
    const min = Number(match[1]);
    const max = match[2] === undefined ? min : match[2] === "" ? Infinity : Number(match[2]);
    return { end: start + match[0].length, repeating: max > 1 };
  }
  return null;
}

/**
 * Conservative static ReDoS check rejecting nested repeating quantifiers
 * (e.g. `(a+)+`, `(.*)*`, `(a+){2,}`) and obvious overlapping alternations
 * inside a repeating group (e.g. `(a|a)+`).
 */
export function isUnsafeRegexPattern(pattern: string): boolean {
  interface GroupFrame {
    hasQuantifier: boolean;
    hasAlternation: boolean;
    branches: string[];
    branchStart: number;
  }

  const stack: GroupFrame[] = [{ hasQuantifier: false, hasAlternation: false, branches: [], branchStart: 0 }];
  let lastPopped: GroupFrame | null = null;
  let inCharClass = false;

  for (let i = 0; i < pattern.length; ) {
    const ch = pattern[i];
    if (ch === "\\") {
      i += 2;
      lastPopped = null;
      continue;
    }
    if (inCharClass) {
      if (ch === "]") inCharClass = false;
      i++;
      continue;
    }
    if (ch === "[") {
      inCharClass = true;
      lastPopped = null;
      i++;
      continue;
    }
    if (ch === "(") {
      let openEnd = i + 1;
      if (pattern[openEnd] === "?") {
        if (pattern[openEnd + 1] === ":" || pattern[openEnd + 1] === "=" || pattern[openEnd + 1] === "!") {
          openEnd += 2;
        } else if (pattern[openEnd + 1] === "<") {
          const closeAngle = pattern.indexOf(">", openEnd + 2);
          if (closeAngle !== -1) openEnd = closeAngle + 1;
        }
      }
      stack.push({ hasQuantifier: false, hasAlternation: false, branches: [], branchStart: openEnd });
      lastPopped = null;
      i = openEnd;
      continue;
    }
    if (ch === "|") {
      const top = stack[stack.length - 1];
      top.branches.push(pattern.slice(top.branchStart, i));
      top.branchStart = i + 1;
      top.hasAlternation = true;
      lastPopped = null;
      i++;
      continue;
    }
    if (ch === ")") {
      if (stack.length > 1) {
        const popped = stack.pop()!;
        popped.branches.push(pattern.slice(popped.branchStart, i));
        lastPopped = popped;
        const parent = stack[stack.length - 1];
        if (popped.hasQuantifier) parent.hasQuantifier = true;
      } else {
        lastPopped = null;
      }
      i++;
      continue;
    }

    const q = readQuantifier(pattern, i);
    if (q) {
      if (q.repeating) {
        if (lastPopped) {
          if (lastPopped.hasQuantifier) {
            return true;
          }
          if (lastPopped.hasAlternation) {
            const seen = new Set<string>();
            for (const branch of lastPopped.branches) {
              if (seen.has(branch)) return true;
              seen.add(branch);
            }
          }
        }
        stack[stack.length - 1].hasQuantifier = true;
      }
      lastPopped = null;
      i = q.end;
      continue;
    }

    lastPopped = null;
    i++;
  }

  return false;
}

export function buildJsRegexFlags(rawFlags: string): string {
  const flags = new Set<string>(["g"]);
  for (const ch of rawFlags) {
    if (/\s/.test(ch)) continue;
    const lower = ch.toLowerCase();
    if (!SUPPORTED_REGEX_FLAGS.has(lower)) {
      throw new Error(`Unsupported regex flag '${ch}' (supported flags: i, m, s)`);
    }
    flags.add(lower);
  }
  return [...flags].join("");
}

const regexRuleSchema = z
  .object({
    pattern: z.string().min(1).max(MAX_REGEX_PATTERN_LENGTH),
    replacement: z.string(),
    flags: nullishDefault(z.string().trim().max(MAX_FLAGS_LENGTH), DEFAULT_FLAGS),
  })
  .superRefine((rule, ctx) => {
    let jsFlags: string;
    try {
      jsFlags = buildJsRegexFlags(rule.flags);
    } catch (err) {
      ctx.addIssue({
        code: "custom",
        path: ["flags"],
        message: err instanceof Error ? err.message : String(err),
      });
      return;
    }

    try {
      new RegExp(rule.pattern, jsFlags);
    } catch (err) {
      ctx.addIssue({
        code: "custom",
        path: ["pattern"],
        message: `Invalid regex pattern: ${err instanceof Error ? err.message : String(err)}`,
      });
      return;
    }

    if (isUnsafeRegexPattern(rule.pattern)) {
      ctx.addIssue({
        code: "custom",
        path: ["pattern"],
        message: "Unsafe regex pattern: nested quantifiers or catastrophic backtracking detected",
      });
    }
  });

const createRegexStageSchema = z.object({
  name: nonEmptyTrimmedString(MAX_NAME_LENGTH),
  rules: z.array(regexRuleSchema).min(1).max(MAX_REGEX_RULES),
});

const patchRegexStageSchema = z
  .object({
    name: nonEmptyTrimmedString(MAX_NAME_LENGTH).optional(),
    rules: z.array(regexRuleSchema).min(1).max(MAX_REGEX_RULES).optional(),
  })
  .refine(
    (data) => data.name !== undefined || data.rules !== undefined,
    "At least one field ('name', 'rules') is required",
  );

export const regexStageRoutes = new Hono<AppEnv>();

regexStageRoutes.post("/", requireAdmin, validateJson(createRegexStageSchema), async (c) => {
  const { name, rules } = c.req.valid("json");
  const id = crypto.randomUUID();
  const nowSec = unixNow();

  await c.env.DB.prepare(
    `INSERT INTO regex_stages (id, name, rules_json, created_at)
     VALUES (?, ?, ?, ?)`,
  )
    .bind(id, name, JSON.stringify(rules), nowSec)
    .run();

  logEvent("regex_stage_created", {
    stageId: id,
    name,
    ruleCount: rules.length,
    actor: c.get("auth").name,
  });

  return c.json(
    {
      id,
      name,
      rules,
      created_at: nowSec,
    },
    201,
  );
});

regexStageRoutes.get("/", requireAnyRole, validatePagination, async (c) => {
  const pagination = c.req.valid("query");
  const { items: stages, pagination: meta } = await paginateQuery<
    RegexStageRow,
    ReturnType<typeof formatRegexStage>
  >(c.env.DB, {
    countStmt: c.env.DB.prepare("SELECT COUNT(*) AS total FROM regex_stages"),
    itemsStmt: c.env.DB.prepare(
      `SELECT id, name, rules_json, created_at
       FROM regex_stages
       ORDER BY created_at DESC, id ASC
       LIMIT ? OFFSET ?`,
    ).bind(pagination.limit, pagination.offset),
    pagination,
    map: formatRegexStage,
  });

  return c.json({
    stages,
    pagination: meta,
  });
});

regexStageRoutes.patch(
  "/:id",
  requireAdmin,
  idParam("Regex stage not found"),
  validateJson(patchRegexStageSchema),
  async (c) => {
    const stageId = c.get("resourceId");
    const patch = c.req.valid("json");

    const existing = await c.env.DB.prepare(
      `SELECT id, name, rules_json, created_at
       FROM regex_stages
       WHERE id = ?
       LIMIT 1`,
    )
      .bind(stageId)
      .first<RegexStageRow>();

    if (!existing) {
      return c.json({ error: "Regex stage not found" }, 404);
    }

    const nextName = patch.name ?? existing.name;
    const nextRulesJson =
      patch.rules !== undefined ? JSON.stringify(patch.rules) : existing.rules_json;

    await c.env.DB.prepare("UPDATE regex_stages SET name = ?, rules_json = ? WHERE id = ?")
      .bind(nextName, nextRulesJson, stageId)
      .run();

    logEvent("regex_stage_updated", {
      stageId,
      name: nextName,
      actor: c.get("auth").name,
    });

    return c.json(
      formatRegexStage({
        id: existing.id,
        name: nextName,
        rules_json: nextRulesJson,
        created_at: existing.created_at,
      }),
    );
  },
);

regexStageRoutes.delete("/:id", requireAdmin, idParam("Regex stage not found"), async (c) => {
  const stageId = c.get("resourceId");

  const [stageRes, refRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT id FROM regex_stages WHERE id = ? LIMIT 1").bind(stageId),
    c.env.DB.prepare(
      "SELECT COUNT(*) AS total FROM pipeline_steps WHERE regex_stage_id = ?",
    ).bind(stageId),
  ]);

  if (stageRes.results.length === 0) {
    return c.json({ error: "Regex stage not found" }, 404);
  }

  const refCount = Number(((refRes.results[0] as { total: number } | undefined)?.total) ?? 0);
  if (refCount > 0) {
    return c.json(
      { error: `Regex stage is referenced by ${refCount} pipeline step(s); delete those pipelines first` },
      409,
    );
  }

  await c.env.DB.prepare("DELETE FROM regex_stages WHERE id = ?").bind(stageId).run();

  logEvent("regex_stage_deleted", {
    stageId,
    actor: c.get("auth").name,
  });

  return c.json({ deleted: true, id: stageId });
});
