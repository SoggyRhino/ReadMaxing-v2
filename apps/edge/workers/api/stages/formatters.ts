import type { AiProvider } from "../ai/providers";
import { parseJsonArray, parseJsonRecord } from "../utils";
import type { StageType } from "../validation";

export interface RegexRule {
  pattern: string;
  replacement: string;
  flags: string;
}

export interface RegexStageRow {
  id: string;
  name: string;
  rules_json: string;
  created_at: number;
}

export interface AiStageRow {
  id: string;
  name: string;
  provider: AiProvider;
  model_name: string;
  system_prompt: string | null;
  user_prompt_template: string;
  temperature: number | null;
  created_at: number;
}

export interface TtsEngineRow {
  id: string;
  name: string;
  description: string | null;
  param_schema_json: string;
  created_at: number;
}

export interface TtsStageRow {
  id: string;
  name: string;
  engine_id: string;
  model_name: string;
  sample_rate_hz: number;
  bitrate_kbps: number;
  audio_format: string;
  config_json: string;
  created_at: number;
}

export interface UnifiedStageRow {
  id: string;
  type: StageType;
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

export interface PipelineStepRow {
  step_order: number;
  stage_type: StageType;
  stage_id: string;
  stage_name: string | null;
  regex_rules_json: string | null;
  ai_provider: string | null;
  ai_model_name: string | null;
  ai_system_prompt: string | null;
  ai_user_prompt_template: string | null;
  ai_temperature: number | null;
  tts_engine_id: string | null;
  tts_model_name: string | null;
  tts_sample_rate_hz: number | null;
  tts_bitrate_kbps: number | null;
  tts_audio_format: string | null;
  tts_config_json: string | null;
}

function nullableNumber(value: number | null): number | null {
  return value === null ? null : Number(value);
}

export function formatRegexStage(row: RegexStageRow) {
  return {
    id: row.id,
    name: row.name,
    rules: parseJsonArray<RegexRule>(row.rules_json),
    created_at: row.created_at,
  };
}

export function formatTtsEngine(row: TtsEngineRow) {
  return {
    id: row.id,
    name: row.name,
    description: row.description,
    param_schema: parseJsonRecord(row.param_schema_json),
    created_at: row.created_at,
  };
}

export function formatTtsStage(row: TtsStageRow) {
  return {
    id: row.id,
    name: row.name,
    engine_id: row.engine_id,
    model_name: row.model_name,
    sample_rate_hz: Number(row.sample_rate_hz),
    bitrate_kbps: Number(row.bitrate_kbps),
    audio_format: row.audio_format,
    config: parseJsonRecord(row.config_json),
    created_at: row.created_at,
  };
}

export function formatUnifiedStage(row: UnifiedStageRow) {
  if (row.type === "REGEX") {
    return {
      id: row.id,
      type: "REGEX" as const,
      name: row.name,
      rules: parseJsonArray<RegexRule>(row.rules_json),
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
    sample_rate_hz: nullableNumber(row.sample_rate_hz),
    bitrate_kbps: nullableNumber(row.bitrate_kbps),
    audio_format: row.audio_format,
    config: parseJsonRecord(row.config_json),
    created_at: row.created_at,
  };
}

export function formatPipelineStep(row: PipelineStepRow) {
  const config =
    row.stage_type === "REGEX"
      ? { rules: parseJsonArray<RegexRule>(row.regex_rules_json) }
      : row.stage_type === "AI"
        ? {
            provider: row.ai_provider,
            model_name: row.ai_model_name,
            system_prompt: row.ai_system_prompt,
            user_prompt_template: row.ai_user_prompt_template,
            temperature: row.ai_temperature,
          }
        : {
            engine_id: row.tts_engine_id,
            model_name: row.tts_model_name,
            sample_rate_hz: nullableNumber(row.tts_sample_rate_hz),
            bitrate_kbps: nullableNumber(row.tts_bitrate_kbps),
            audio_format: row.tts_audio_format,
            config: parseJsonRecord(row.tts_config_json),
          };

  return {
    step_order: Number(row.step_order),
    stage_type: row.stage_type,
    stage_id: row.stage_id,
    stage_name: row.stage_name,
    config,
  };
}
