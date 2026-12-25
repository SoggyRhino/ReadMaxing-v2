CREATE INDEX IF NOT EXISTS idx_chapter_audio_expires_at
    ON chapter_audio (expires_at);

CREATE INDEX IF NOT EXISTS idx_chapter_audio_pipeline_id
    ON chapter_audio (pipeline_id);

CREATE INDEX IF NOT EXISTS idx_chapter_audio_tts_stage_id
    ON chapter_audio (tts_stage_id);

CREATE INDEX IF NOT EXISTS idx_pairing_codes_expires_at
    ON pairing_codes (expires_at);

CREATE INDEX IF NOT EXISTS idx_pipeline_steps_ai_stage_id
    ON pipeline_steps (ai_stage_id)
    WHERE ai_stage_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_pipeline_steps_regex_stage_id
    ON pipeline_steps (regex_stage_id)
    WHERE regex_stage_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_pipeline_steps_tts_stage_id
    ON pipeline_steps (tts_stage_id)
    WHERE tts_stage_id IS NOT NULL;
