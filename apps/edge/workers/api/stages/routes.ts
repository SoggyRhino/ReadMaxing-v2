import { Hono } from "hono";
import { requireAuth, type AppEnv } from "../auth/middleware";
import { buildPaginationMeta, parsePagination } from "../pagination";
import { aiStageRoutes } from "./ai/routes";
import { parseRulesJson, regexStageRoutes } from "./regex/routes";
import { parseJsonRecord, ttsStageRoutes } from "./tts/routes";

interface UnifiedStageRow {
  id: string;
  type: "REGEX" | "AI" | "TTS";
  name: string;
  rules_json: string | null;
  provider: string | null;
  engine_id: string | null;
  model_name: string | null;
  system_prompt: string | null;
  user_prompt_template: string | null;
  temperature: number | null;
  sample_rate_hz: number | null;
  bitrate_kbps: number | null;
  audio_format: string | null;
  config_json: string | null;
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

  const [countRes, stagesRes] = await c.env.DB.batch([
    c.env.DB.prepare(
      `SELECT
         (SELECT COUNT(*) FROM regex_stages)
         + (SELECT COUNT(*) FROM ai_stages)
         + (SELECT COUNT(*) FROM tts_stages) AS total`,
    ),
    c.env.DB.prepare(
      `SELECT
         id,
         'REGEX' AS type,
         name,
         rules_json,
         NULL AS provider,
         NULL AS engine_id,
         NULL AS model_name,
         NULL AS system_prompt,
         NULL AS user_prompt_template,
         NULL AS temperature,
         NULL AS sample_rate_hz,
         NULL AS bitrate_kbps,
         NULL AS audio_format,
         NULL AS config_json,
         created_at
       FROM regex_stages
       UNION ALL
       SELECT
         id,
         'AI' AS type,
         name,
         NULL AS rules_json,
         provider,
         NULL AS engine_id,
         model_name,
         system_prompt,
         user_prompt_template,
         temperature,
         NULL AS sample_rate_hz,
         NULL AS bitrate_kbps,
         NULL AS audio_format,
         NULL AS config_json,
         created_at
       FROM ai_stages
       UNION ALL
       SELECT
         id,
         'TTS' AS type,
         name,
         NULL AS rules_json,
         NULL AS provider,
         engine_id,
         model_name,
         NULL AS system_prompt,
         NULL AS user_prompt_template,
         NULL AS temperature,
         sample_rate_hz,
         bitrate_kbps,
         audio_format,
         config_json,
         created_at
       FROM tts_stages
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

    if (row.type === "AI") {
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
    }

    return {
      id: row.id,
      type: "TTS" as const,
      name: row.name,
      engine_id: row.engine_id,
      model_name: row.model_name,
      sample_rate_hz: row.sample_rate_hz === null ? null : Number(row.sample_rate_hz),
      bitrate_kbps: row.bitrate_kbps === null ? null : Number(row.bitrate_kbps),
      audio_format: row.audio_format,
      config: parseJsonRecord(row.config_json ?? "{}"),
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
stageRoutes.route("/tts", ttsStageRoutes);
