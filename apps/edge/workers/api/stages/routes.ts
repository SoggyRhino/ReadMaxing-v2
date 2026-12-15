import { Hono } from "hono";
import { requireAuth, type AppEnv } from "../auth/middleware";
import { buildPaginationMeta, parsePagination } from "../pagination";
import { aiStageRoutes } from "./ai/routes";
import { parseRulesJson, regexStageRoutes } from "./regex/routes";

interface UnifiedStageRow {
  id: string;
  type: "REGEX" | "AI";
  name: string;
  rules_json: string | null;
  provider: string | null;
  model_name: string | null;
  system_prompt: string | null;
  user_prompt_template: string | null;
  temperature: number | null;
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

  // TODO: include TTS stages once implemented
  const [countRes, stagesRes] = await c.env.DB.batch([
    c.env.DB.prepare(
      `SELECT
         (SELECT COUNT(*) FROM regex_stages) + (SELECT COUNT(*) FROM ai_stages) AS total`,
    ),
    c.env.DB.prepare(
      `SELECT
         id,
         'REGEX' AS type,
         name,
         rules_json,
         NULL AS provider,
         NULL AS model_name,
         NULL AS system_prompt,
         NULL AS user_prompt_template,
         NULL AS temperature,
         created_at
       FROM regex_stages
       UNION ALL
       SELECT
         id,
         'AI' AS type,
         name,
         NULL AS rules_json,
         provider,
         model_name,
         system_prompt,
         user_prompt_template,
         temperature,
         created_at
       FROM ai_stages
       ORDER BY created_at DESC, id ASC
       LIMIT ? OFFSET ?`,
    ).bind(limit, offset),
  ]);

  const total = Number(((countRes.results[0] as CountRow | undefined)?.total) ?? 0);
  const stages = (stagesRes.results as UnifiedStageRow[]).map((row) => {
    if (row.type === "REGEX") {
      return {
        id: row.id,
        type: "REGEX" as const,
        name: row.name,
        rules: parseRulesJson(row.rules_json ?? "[]"),
        created_at: row.created_at,
      };
    }

    return {
      id: row.id,
      type: "AI" as const,
      name: row.name,
      provider: row.provider,
      model_name: row.model_name,
      system_prompt: row.system_prompt,
      user_prompt_template: row.user_prompt_template,
      temperature: row.temperature,
      created_at: row.created_at,
    };
  });

  return c.json({
    stages,
    pagination: buildPaginationMeta(page, limit, total),
  });
});

stageRoutes.route("/ai", aiStageRoutes);
stageRoutes.route("/regex", regexStageRoutes);
