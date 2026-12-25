CREATE TABLE ai_providers
(
    id           TEXT PRIMARY KEY,
    display_name TEXT    NOT NULL,
    enabled      INTEGER NOT NULL DEFAULT 0 CHECK (enabled IN (0, 1)),
    sort_order   INTEGER NOT NULL DEFAULT 0,
    updated_at   INTEGER NOT NULL
);

CREATE TABLE ai_provider_models
(
    provider_id  TEXT    NOT NULL,
    model_id     TEXT    NOT NULL,
    display_name TEXT,
    sort_order   INTEGER NOT NULL DEFAULT 0,
    created_at   INTEGER NOT NULL,
    PRIMARY KEY (provider_id, model_id),
    FOREIGN KEY (provider_id) REFERENCES ai_providers (id) ON DELETE CASCADE
);

CREATE INDEX idx_ai_provider_models_order ON ai_provider_models (provider_id, sort_order, model_id);

INSERT OR IGNORE INTO ai_providers (id, display_name, enabled, sort_order, updated_at)
VALUES
    ('gemini', 'Google Gemini', 1, 10, 0),
    ('cloudflare', 'Cloudflare Workers AI', 1, 20, 0),
    ('openai', 'OpenAI', 0, 30, 0),
    ('anthropic', 'Anthropic', 0, 40, 0),
    ('openrouter', 'OpenRouter', 0, 50, 0);

INSERT OR IGNORE INTO ai_provider_models (provider_id, model_id, display_name, sort_order, created_at)
VALUES
    ('gemini', 'gemini-2.5-flash', 'Gemini 2.5 Flash', 10, 0),
    ('gemini', 'gemini-2.5-pro', 'Gemini 2.5 Pro', 20, 0),
    ('gemini', 'gemini-2.0-flash', 'Gemini 2.0 Flash', 30, 0),
    ('cloudflare', '@cf/meta/llama-3.3-70b-instruct-fp8-fast', 'Llama 3.3 70B Instruct Fast', 10, 0),
    ('cloudflare', '@cf/meta/llama-3.1-8b-instruct-fast', 'Llama 3.1 8B Instruct Fast', 20, 0),
    ('cloudflare', '@cf/qwen/qwen2.5-72b-instruct', 'Qwen 2.5 72B Instruct', 30, 0),
    ('openai', 'gpt-4.1-mini', 'GPT-4.1 Mini', 10, 0),
    ('openai', 'gpt-4.1', 'GPT-4.1', 20, 0),
    ('openai', 'gpt-4o-mini', 'GPT-4o Mini', 30, 0),
    ('openai', 'gpt-4o', 'GPT-4o', 40, 0),
    ('anthropic', 'claude-sonnet-4-5', 'Claude Sonnet 4.5', 10, 0),
    ('anthropic', 'claude-haiku-4-5', 'Claude Haiku 4.5', 20, 0),
    ('openrouter', 'openai/gpt-4.1-mini', 'GPT-4.1 Mini (OpenRouter)', 10, 0),
    ('openrouter', 'anthropic/claude-sonnet-4-5', 'Claude Sonnet 4.5 (OpenRouter)', 20, 0),
    ('openrouter', 'google/gemini-2.5-flash', 'Gemini 2.5 Flash (OpenRouter)', 30, 0),
    ('openrouter', 'deepseek/deepseek-chat', 'DeepSeek Chat (OpenRouter)', 40, 0);
