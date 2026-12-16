CREATE TABLE tts_engines
(
    id                TEXT PRIMARY KEY,
    name              TEXT    NOT NULL,
    description       TEXT,
    param_schema_json TEXT    NOT NULL DEFAULT '{}' CHECK (json_valid(param_schema_json)),
    created_at        INTEGER NOT NULL
);

DROP TABLE tts_stages;

CREATE TABLE tts_stages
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
