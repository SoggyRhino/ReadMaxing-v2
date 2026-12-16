import { Hono } from "hono";
import { z } from "zod";
import { requireAdmin, requireAnyRole, type AppEnv } from "../../auth/middleware";
import { paginateQuery, validatePagination } from "../../pagination";
import { logEvent, parseJsonArray, unixNow } from "../../utils";
import { nonEmptyTrimmedString, nullishDefault, validateJson } from "../../validation";

const MAX_NAME_LENGTH = 200;
const MAX_FLAGS_LENGTH = 20;
const DEFAULT_FLAGS = "m";

export interface RegexRule {
  pattern: string;
  replacement: string;
  flags: string;
}

interface RegexStageRow {
  id: string;
  name: string;
  rules_json: string;
  created_at: number;
}

const regexRuleSchema = z.object({
  pattern: z.string().min(1),
  replacement: z.string(),
  flags: nullishDefault(z.string().trim().max(MAX_FLAGS_LENGTH), DEFAULT_FLAGS),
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
