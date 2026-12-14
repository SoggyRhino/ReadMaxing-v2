CREATE TABLE IF NOT EXISTS auth_tokens
(
    id           TEXT PRIMARY KEY,
    name         TEXT    NOT NULL,
    role         TEXT    NOT NULL CHECK (role IN ('ADMIN', 'WORKER')),
    token_hash   TEXT    NOT NULL UNIQUE,
    created_at   INTEGER NOT NULL,
    last_used_at INTEGER,
    revoked_at   INTEGER
);

CREATE TABLE IF NOT EXISTS pairing_codes
(
    code       TEXT PRIMARY KEY,
    role       TEXT    NOT NULL CHECK (role IN ('ADMIN', 'WORKER')),
    label      TEXT,
    expires_at INTEGER NOT NULL,
    used_at    INTEGER,
    created_at INTEGER NOT NULL
);
