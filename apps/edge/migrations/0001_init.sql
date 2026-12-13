CREATE TABLE novels
(
    id            TEXT PRIMARY KEY,
    title         TEXT    NOT NULL,
    author        TEXT,
    metadata_json TEXT,
    created_at    INTEGER NOT NULL
);

CREATE TABLE chapters
(
    id             TEXT PRIMARY KEY,
    novel_id       TEXT    NOT NULL,
    chapter_number INTEGER NOT NULL,
    chapter_title  TEXT,
    raw_content    TEXT    NOT NULL,
    created_at     INTEGER NOT NULL,
    UNIQUE (novel_id, chapter_number),
    FOREIGN KEY (novel_id) REFERENCES novels (id) ON DELETE CASCADE
);

CREATE TABLE ai_stages
(
    id                   TEXT PRIMARY KEY,
    name                 TEXT    NOT NULL,
    model_name           TEXT    NOT NULL,
    system_prompt        TEXT,
    user_prompt_template TEXT    NOT NULL,
    temperature          REAL DEFAULT 0.2,
    created_at           INTEGER NOT NULL
);

CREATE TABLE regex_stages
(
    id          TEXT PRIMARY KEY,
    name        TEXT    NOT NULL,
    pattern     TEXT    NOT NULL,
    replacement TEXT    NOT NULL,
    flags       TEXT DEFAULT 'm',
    created_at  INTEGER NOT NULL
);

CREATE TABLE tts_stages
(
    id                TEXT PRIMARY KEY,
    name              TEXT    NOT NULL,
    model_name        TEXT    NOT NULL,
    voice_id          TEXT    NOT NULL,
    sample_rate_hz    INTEGER DEFAULT 24000,
    bitrate_kbps      INTEGER DEFAULT 32,
    audio_format      TEXT    DEFAULT 'opus',
    extra_params_json TEXT,
    created_at        INTEGER NOT NULL
);

CREATE TABLE pipelines
(
    id          TEXT PRIMARY KEY,
    name        TEXT    NOT NULL,
    description TEXT,
    created_at  INTEGER NOT NULL
);

CREATE TABLE pipeline_steps
(
    pipeline_id    TEXT    NOT NULL,
    step_order     INTEGER NOT NULL,
    stage_type     TEXT    NOT NULL CHECK (stage_type IN ('AI', 'REGEX', 'TTS')),
    ai_stage_id    TEXT,
    regex_stage_id TEXT,
    tts_stage_id   TEXT,
    PRIMARY KEY (pipeline_id, step_order),
    FOREIGN KEY (pipeline_id) REFERENCES pipelines (id) ON DELETE CASCADE,
    FOREIGN KEY (ai_stage_id) REFERENCES ai_stages (id),
    FOREIGN KEY (regex_stage_id) REFERENCES regex_stages (id),
    FOREIGN KEY (tts_stage_id) REFERENCES tts_stages (id),
    CHECK (
        (stage_type = 'AI' AND ai_stage_id IS NOT NULL AND regex_stage_id IS NULL AND tts_stage_id IS NULL) OR
        (stage_type = 'REGEX' AND regex_stage_id IS NOT NULL AND ai_stage_id IS NULL AND tts_stage_id IS NULL) OR
        (stage_type = 'TTS' AND tts_stage_id IS NOT NULL AND ai_stage_id IS NULL AND regex_stage_id IS NULL)
        )
);

CREATE TRIGGER enforce_single_tts_at_end
    BEFORE INSERT
    ON pipeline_steps
BEGIN
    SELECT RAISE(ABORT, 'A pipeline can have at most one TTS stage') WHERE NEW.stage_type = 'TTS'
    AND EXISTS (
      SELECT 1 FROM pipeline_steps
      WHERE pipeline_id = NEW.pipeline_id
        AND stage_type = 'TTS'
    );

    SELECT RAISE(ABORT, 'Non-TTS steps cannot follow a TTS stage') WHERE NEW.stage_type != 'TTS'
    AND EXISTS (
      SELECT 1 FROM pipeline_steps
      WHERE pipeline_id = NEW.pipeline_id
        AND step_order < NEW.step_order
        AND stage_type = 'TTS'
    );

    SELECT RAISE(ABORT, 'TTS stage must be the final step in a pipeline') WHERE NEW.stage_type = 'TTS'
    AND EXISTS (
      SELECT 1 FROM pipeline_steps
      WHERE pipeline_id = NEW.pipeline_id
        AND step_order > NEW.step_order
    );
END;

CREATE TRIGGER prevent_pipeline_step_update
    BEFORE UPDATE
    ON pipeline_steps
BEGIN
    SELECT RAISE(ABORT, 'pipeline_steps are immutable');
END;

CREATE TABLE ai_artifact_cache
(
    ai_stage_id      TEXT    NOT NULL,
    input_hash       TEXT    NOT NULL,
    novel_id         TEXT    NOT NULL,
    output_content   TEXT    NOT NULL,
    created_at       INTEGER NOT NULL,
    last_accessed_at INTEGER NOT NULL,
    PRIMARY KEY (ai_stage_id, input_hash),
    FOREIGN KEY (ai_stage_id) REFERENCES ai_stages (id) ON DELETE CASCADE,
    FOREIGN KEY (novel_id) REFERENCES novels (id) ON DELETE CASCADE
);

CREATE INDEX idx_ai_cache_novel ON ai_artifact_cache (novel_id);

CREATE TABLE chapter_audio
(
    id             TEXT PRIMARY KEY,
    novel_id       TEXT    NOT NULL,
    chapter_number INTEGER NOT NULL,
    pipeline_id    TEXT    NOT NULL,
    tts_stage_id   TEXT    NOT NULL,
    r2_key         TEXT    NOT NULL UNIQUE,
    sha256_hash    TEXT    NOT NULL,
    size_bytes     INTEGER NOT NULL,
    expires_at     INTEGER NOT NULL,
    created_at     INTEGER NOT NULL,
    UNIQUE (novel_id, pipeline_id, chapter_number),
    FOREIGN KEY (novel_id, chapter_number) REFERENCES chapters (novel_id, chapter_number) ON DELETE CASCADE,
    FOREIGN KEY (pipeline_id) REFERENCES pipelines (id) ON DELETE CASCADE,
    FOREIGN KEY (tts_stage_id) REFERENCES tts_stages (id)
);

CREATE TABLE chapter_failures
(
    id                TEXT PRIMARY KEY,
    novel_id          TEXT    NOT NULL,
    pipeline_id       TEXT    NOT NULL,
    chapter_number    INTEGER NOT NULL,
    failed_stage_type TEXT,
    failed_step_order INTEGER,
    error_message     TEXT    NOT NULL,
    attempt_count     INTEGER NOT NULL DEFAULT 1,
    created_at        INTEGER NOT NULL,
    UNIQUE (novel_id, pipeline_id, chapter_number),
    FOREIGN KEY (novel_id, chapter_number) REFERENCES chapters (novel_id, chapter_number) ON DELETE CASCADE,
    FOREIGN KEY (pipeline_id) REFERENCES pipelines (id) ON DELETE CASCADE
);

CREATE TABLE novel_queues
(
    novel_id      TEXT    NOT NULL,
    pipeline_id   TEXT    NOT NULL,
    status        TEXT    NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'PAUSED', 'COMPLETED')),
    priority      INTEGER NOT NULL DEFAULT 0,
    seek_chapter  INTEGER NOT NULL DEFAULT 1,
    final_chapter INTEGER NOT NULL,
    created_at    INTEGER NOT NULL,
    PRIMARY KEY (novel_id, pipeline_id),
    FOREIGN KEY (novel_id) REFERENCES novels (id) ON DELETE CASCADE,
    FOREIGN KEY (pipeline_id) REFERENCES pipelines (id) ON DELETE CASCADE
);

CREATE INDEX idx_novel_queues_dispatch ON novel_queues (status, priority DESC, created_at ASC);

CREATE TABLE chapter_receipts
(
    novel_id       TEXT    NOT NULL,
    pipeline_id    TEXT    NOT NULL,
    chapter_number INTEGER NOT NULL,
    audio_id       TEXT,
    failure_id     TEXT,
    completed_at   INTEGER NOT NULL,
    PRIMARY KEY (novel_id, pipeline_id, chapter_number),
    FOREIGN KEY (novel_id, chapter_number) REFERENCES chapters (novel_id, chapter_number) ON DELETE CASCADE,
    FOREIGN KEY (pipeline_id) REFERENCES pipelines (id) ON DELETE CASCADE,
    FOREIGN KEY (audio_id) REFERENCES chapter_audio (id) ON DELETE CASCADE,
    FOREIGN KEY (failure_id) REFERENCES chapter_failures (id) ON DELETE CASCADE,
    CHECK (NOT (audio_id IS NOT NULL AND failure_id IS NOT NULL))
);

CREATE TABLE auth_tokens
(
    id           TEXT PRIMARY KEY,
    name         TEXT    NOT NULL,
    role         TEXT    NOT NULL CHECK (role IN ('ADMIN', 'WORKER')),
    token_hash   TEXT    NOT NULL UNIQUE,
    created_at   INTEGER NOT NULL,
    last_used_at INTEGER,
    revoked_at   INTEGER
);

CREATE TABLE pairing_codes
(
    code       TEXT PRIMARY KEY,
    role       TEXT    NOT NULL CHECK (role IN ('ADMIN', 'WORKER')),
    label      TEXT,
    expires_at INTEGER NOT NULL,
    used_at    INTEGER,
    created_at INTEGER NOT NULL
);
