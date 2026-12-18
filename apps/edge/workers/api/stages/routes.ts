import { Hono } from "hono";
import { requireAnyRole, type AppEnv } from "../auth/middleware";
import { paginateQuery, validatePagination } from "../pagination";
import { aiStageRoutes } from "./ai/routes";
import { formatUnifiedStage, type UnifiedStageRow } from "./formatters";
import { regexStageRoutes } from "./regex/routes";
import { ttsStageRoutes } from "./tts/routes";

export const stageRoutes = new Hono<AppEnv>();

stageRoutes.get("/", requireAnyRole, validatePagination, async (c) => {
  const pagination = c.req.valid("query");
  const { items: stages, pagination: meta } = await paginateQuery<
    UnifiedStageRow,
    ReturnType<typeof formatUnifiedStage>
  >(c.env.DB, {
    countStmt: c.env.DB.prepare(
      `SELECT
         (SELECT COUNT(*) FROM regex_stages)
         + (SELECT COUNT(*) FROM ai_stages)
         + (SELECT COUNT(*) FROM tts_stages) AS total`,
    ),
    itemsStmt: c.env.DB.prepare(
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
    ).bind(pagination.limit, pagination.offset),
    pagination,
    map: formatUnifiedStage,
  });

  return c.json({
    stages,
    pagination: meta,
  });
});

stageRoutes.route("/ai", aiStageRoutes);
stageRoutes.route("/regex", regexStageRoutes);
stageRoutes.route("/tts", ttsStageRoutes);
