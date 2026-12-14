import { Hono } from "hono";
import type { Context } from "hono";
import { requireAuth, type AppEnv } from "../../auth/middleware";
import { buildPaginationMeta, parsePagination } from "../../pagination";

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

interface CountRow {
  total: number;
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

export function parseRulesJson(raw: string): RegexRule[] {
  try {
    const parsed: unknown = JSON.parse(raw);
    return Array.isArray(parsed) ? (parsed as RegexRule[]) : [];
  } catch {
    return [];
  }
}

function formatRegexStage(row: RegexStageRow) {
  return {
    id: row.id,
    name: row.name,
    rules: parseRulesJson(row.rules_json),
    created_at: row.created_at,
  };
}

export const regexStageRoutes = new Hono<AppEnv>();

regexStageRoutes.post("/", requireAuth({ roles: ["ADMIN"] }), async (c) => {
  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (typeof body.name !== "string") {
    return c.json({ error: "Field 'name' is required" }, 400);
  }
  const name = body.name.trim();
  if (name.length === 0 || name.length > MAX_NAME_LENGTH) {
    return c.json(
      { error: `Field 'name' must be between 1 and ${MAX_NAME_LENGTH} characters` },
      400,
    );
  }

  if (!Array.isArray(body.rules) || body.rules.length === 0) {
    return c.json({ error: "Field 'rules' must be a non-empty array" }, 400);
  }

  const rules: RegexRule[] = [];
  for (let idx = 0; idx < body.rules.length; idx++) {
    const rawItem: unknown = body.rules[idx];
    if (typeof rawItem !== "object" || rawItem === null || Array.isArray(rawItem)) {
      return c.json({ error: `rules[${idx}] must be an object` }, 400);
    }
    const item = rawItem as Record<string, unknown>;

    if (typeof item.pattern !== "string" || item.pattern.length === 0) {
      return c.json({ error: `rules[${idx}].pattern must be a non-empty string` }, 400);
    }

    if (typeof item.replacement !== "string") {
      return c.json({ error: `rules[${idx}].replacement must be a string` }, 400);
    }

    let flags = DEFAULT_FLAGS;
    if (item.flags !== undefined && item.flags !== null) {
      if (typeof item.flags !== "string") {
        return c.json({ error: `rules[${idx}].flags must be a string` }, 400);
      }
      const trimmedFlags = item.flags.trim();
      if (trimmedFlags.length > MAX_FLAGS_LENGTH) {
        return c.json(
          { error: `rules[${idx}].flags must be at most ${MAX_FLAGS_LENGTH} characters` },
          400,
        );
      }
      flags = trimmedFlags;
    }

    rules.push({
      pattern: item.pattern,
      replacement: item.replacement,
      flags,
    });
  }

  const id = crypto.randomUUID();
  const nowSec = Math.floor(Date.now() / 1000);
  const rulesJson = JSON.stringify(rules);

  await c.env.DB.prepare(
    `INSERT INTO regex_stages (id, name, rules_json, created_at)
     VALUES (?, ?, ?, ?)`,
  )
    .bind(id, name, rulesJson, nowSec)
    .run();

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "regex_stage_created",
      stageId: id,
      name,
      ruleCount: rules.length,
      actor: auth.name,
    }),
  );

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

regexStageRoutes.get("/", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const pagination = parsePagination(c);
  if (!pagination.ok) {
    return c.json({ error: pagination.error }, 400);
  }
  const { page, limit, offset } = pagination.value;

  const [countRes, stagesRes] = await c.env.DB.batch([
    c.env.DB.prepare("SELECT COUNT(*) AS total FROM regex_stages"),
    c.env.DB.prepare(
      `SELECT id, name, rules_json, created_at
       FROM regex_stages
       ORDER BY created_at DESC, id ASC
       LIMIT ? OFFSET ?`,
    ).bind(limit, offset),
  ]);

  const total = Number(((countRes.results[0] as CountRow | undefined)?.total) ?? 0);
  const stages = (stagesRes.results as RegexStageRow[]).map(formatRegexStage);

  return c.json({
    stages,
    pagination: buildPaginationMeta(page, limit, total),
  });
});
