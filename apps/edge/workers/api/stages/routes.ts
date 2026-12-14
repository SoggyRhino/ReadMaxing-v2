import { Hono } from "hono";
import { requireAuth, type AppEnv } from "../auth/middleware";
import { buildPaginationMeta, parsePagination } from "../pagination";
import { parseRulesJson, regexStageRoutes } from "./regex/routes";

interface RegexStageRow {
  id: string;
  name: string;
  rules_json: string;
  created_at: number;
}

interface CountRow {
  total: number;
}

export const stageRoutes = new Hono<AppEnv>();

stageRoutes.get("/", requireAuth({ roles: ["ADMIN", "WORKER"] }), async (c) => {
  const pagination = parsePagination(c);
  if (!pagination.ok) {
    return c.json({ error: pagination.error }, 400);
  }
  const { page, limit, offset } = pagination.value;

  // TODO: include AI and TTS stages once implemented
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
  const stages = (stagesRes.results as RegexStageRow[]).map((row) => ({
    id: row.id,
    type: "REGEX" as const,
    name: row.name,
    rules: parseRulesJson(row.rules_json),
    created_at: row.created_at,
  }));

  return c.json({
    stages,
    pagination: buildPaginationMeta(page, limit, total),
  });
});

stageRoutes.route("/regex", regexStageRoutes);
