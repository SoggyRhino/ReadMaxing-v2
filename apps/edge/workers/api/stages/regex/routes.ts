import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../../auth/middleware";
import { paginateQuery, validatePagination } from "../../pagination";
import { logEvent, parseJsonArray, unixNow } from "../../utils";
import { nonEmptyTrimmedString, nullishDefault, validateJson } from "../../validation";

const MAX_NAME_LENGTH = 200;
const MAX_FLAGS_LENGTH = 20;
const DEFAULT_FLAGS = "m";
const SUPPORTED_REGEX_FLAGS = new Set(["i", "m", "s"]);

export interface RegexRule {
  pattern: string;
  replacement: string;
  flags: string;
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

interface RegexStageRow {
  id: string;
  name: string;
  rules_json: string;
  created_at: number;
}

const regexRuleSchema = z
  .object({
    pattern: z.string().min(1),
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
    }
  });

const createRegexStageSchema = z.object({
  name: nonEmptyTrimmedString(MAX_NAME_LENGTH),
  rules: z.array(regexRuleSchema).min(1),
});

function formatRegexStage(row: RegexStageRow) {
  return {
    id: row.id,
    name: row.name,
    rules: parseJsonArray<RegexRule>(row.rules_json),
    created_at: row.created_at,
  };
}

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
