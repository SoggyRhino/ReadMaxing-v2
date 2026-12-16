DROP INDEX IF EXISTS idx_novel_queues_dispatch;
DROP TABLE IF EXISTS novel_queues;

CREATE TABLE novel_cursors
(
    id            TEXT PRIMARY KEY,
    novel_id      TEXT    NOT NULL,
    pipeline_id   TEXT    NOT NULL,
    status        TEXT    NOT NULL DEFAULT 'PENDING'
                  CHECK (status IN ('ACTIVE', 'PENDING', 'STOPPED', 'COMPLETED')),
    priority      INTEGER NOT NULL DEFAULT 0,
    seek_chapter  INTEGER NOT NULL DEFAULT 1 CHECK (seek_chapter >= 1),
    loop_to_start INTEGER NOT NULL DEFAULT 0 CHECK (loop_to_start IN (0, 1)),
    auto_advance  INTEGER NOT NULL DEFAULT 1 CHECK (auto_advance IN (0, 1)),
    window_size   INTEGER CHECK (window_size IS NULL OR window_size >= 1),
    created_at    INTEGER NOT NULL,
    updated_at    INTEGER NOT NULL,
    UNIQUE (novel_id, pipeline_id),
    FOREIGN KEY (novel_id) REFERENCES novels (id) ON DELETE CASCADE,
    FOREIGN KEY (pipeline_id) REFERENCES pipelines (id) ON DELETE CASCADE
);

CREATE UNIQUE INDEX idx_novel_cursors_single_active
    ON novel_cursors (status)
    WHERE status = 'ACTIVE';

CREATE INDEX idx_novel_cursors_pending_priority
    ON novel_cursors (status, priority DESC, created_at ASC);

CREATE TABLE chapter_dispatches
(
    novel_id       TEXT    NOT NULL,
    pipeline_id    TEXT    NOT NULL,
    chapter_number INTEGER NOT NULL,
    dispatched_at  INTEGER NOT NULL,
    PRIMARY KEY (novel_id, pipeline_id, chapter_number),
    FOREIGN KEY (novel_id, chapter_number) REFERENCES chapters (novel_id, chapter_number) ON DELETE CASCADE,
    FOREIGN KEY (pipeline_id) REFERENCES pipelines (id) ON DELETE CASCADE
);
