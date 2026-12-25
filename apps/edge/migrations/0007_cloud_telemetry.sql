CREATE TABLE worker_nodes
(
    token_id                 TEXT PRIMARY KEY,
    name                     TEXT    NOT NULL,
    hostname                 TEXT,
    platform                 TEXT,
    arch                     TEXT,
    python_version           TEXT,
    worker_version           TEXT,
    cpu_cores                INTEGER,
    cpu_percent              REAL,
    memory_used_mb           INTEGER,
    memory_total_mb          INTEGER,
    loaded_models_json       TEXT    NOT NULL DEFAULT '[]' CHECK (json_valid(loaded_models_json)),
    state                    TEXT    NOT NULL DEFAULT 'IDLE'
                             CHECK (state IN ('IDLE', 'PROCESSING', 'DRAINING', 'STOPPED')),
    started_at               INTEGER NOT NULL,
    last_heartbeat_at        INTEGER NOT NULL,
    current_novel_id         TEXT,
    current_pipeline_id      TEXT,
    current_chapter_number   INTEGER,
    current_stage_type       TEXT,
    current_job_started_at   INTEGER,
    chapters_completed       INTEGER NOT NULL DEFAULT 0,
    chapters_failed          INTEGER NOT NULL DEFAULT 0,
    total_processing_ms      INTEGER NOT NULL DEFAULT 0,
    last_chapter_duration_ms INTEGER,
    last_completed_at        INTEGER,
    created_at               INTEGER NOT NULL,
    updated_at               INTEGER NOT NULL,
    FOREIGN KEY (token_id) REFERENCES auth_tokens (id) ON DELETE CASCADE
);

ALTER TABLE chapter_receipts ADD COLUMN worker_token_id TEXT;
ALTER TABLE chapter_receipts ADD COLUMN processing_duration_ms INTEGER;
ALTER TABLE chapter_receipts ADD COLUMN stage_timings_json TEXT;

CREATE INDEX idx_chapter_receipts_completed_at
    ON chapter_receipts (completed_at DESC);

CREATE TABLE ai_usage_events
(
    id            TEXT PRIMARY KEY,
    endpoint      TEXT    NOT NULL CHECK (endpoint IN ('run', 'generate')),
    provider      TEXT    NOT NULL,
    model         TEXT    NOT NULL,
    ai_stage_id   TEXT,
    novel_id      TEXT,
    cached        INTEGER NOT NULL DEFAULT 0 CHECK (cached IN (0, 1)),
    status        TEXT    NOT NULL DEFAULT 'ok' CHECK (status IN ('ok', 'error')),
    input_tokens  INTEGER,
    output_tokens INTEGER,
    latency_ms    INTEGER,
    actor         TEXT,
    created_at    INTEGER NOT NULL,
    FOREIGN KEY (ai_stage_id) REFERENCES ai_stages (id) ON DELETE SET NULL,
    FOREIGN KEY (novel_id) REFERENCES novels (id) ON DELETE SET NULL
);

CREATE INDEX idx_ai_usage_created_at
    ON ai_usage_events (created_at DESC);
CREATE INDEX idx_ai_usage_provider_model
    ON ai_usage_events (provider, model, created_at DESC);

CREATE TABLE system_status
(
    key        TEXT PRIMARY KEY,
    value_json TEXT    NOT NULL CHECK (json_valid(value_json)),
    updated_at INTEGER NOT NULL
);
