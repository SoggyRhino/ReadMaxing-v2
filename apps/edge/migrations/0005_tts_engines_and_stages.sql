PRAGMA foreign_keys = OFF;

CREATE TABLE tts_engines
(
    id                TEXT PRIMARY KEY,
    name              TEXT    NOT NULL,
    description       TEXT,
    param_schema_json TEXT    NOT NULL DEFAULT '{}' CHECK (json_valid(param_schema_json)),
    created_at        INTEGER NOT NULL
);

CREATE TABLE tts_stages_new
(
    id             TEXT PRIMARY KEY,
    name           TEXT    NOT NULL,
    engine_id      TEXT    NOT NULL,
    model_name     TEXT    NOT NULL,
    sample_rate_hz INTEGER NOT NULL DEFAULT 24000,
    bitrate_kbps   INTEGER NOT NULL DEFAULT 32,
    audio_format   TEXT    NOT NULL DEFAULT 'opus',
    config_json    TEXT    NOT NULL DEFAULT '{}' CHECK (json_valid(config_json)),
    created_at     INTEGER NOT NULL,
    FOREIGN KEY (engine_id) REFERENCES tts_engines (id)
);

INSERT OR IGNORE INTO tts_engines (id, name, description, param_schema_json, created_at)
SELECT 'default', 'Default', 'Migrated legacy TTS engine', '{}', 0
WHERE EXISTS (SELECT 1 FROM tts_stages);

INSERT INTO tts_stages_new (
    id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at
)
SELECT
    id,
    name,
    'default',
    model_name,
    COALESCE(sample_rate_hz, 24000),
    COALESCE(bitrate_kbps, 32),
    COALESCE(audio_format, 'opus'),
    CASE
        WHEN extra_params_json IS NOT NULL AND json_valid(extra_params_json) THEN extra_params_json
        ELSE '{}'
    END,
    created_at
FROM tts_stages;

DROP TABLE tts_stages;

ALTER TABLE tts_stages_new RENAME TO tts_stages;

PRAGMA foreign_keys = ON;
