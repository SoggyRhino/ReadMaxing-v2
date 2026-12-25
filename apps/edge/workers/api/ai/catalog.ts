import type { AiProvider } from "./providers";

export interface AiProviderRow {
  id: AiProvider;
  display_name: string;
  enabled: number;
  sort_order: number;
  updated_at: number;
}

export interface AiProviderModelRow {
  provider_id: AiProvider;
  model_id: string;
  display_name: string | null;
  sort_order: number;
  created_at: number;
}

export interface AiModelCatalogItem {
  id: string;
  display_name: string | null;
}

export interface AiProviderCatalogItem {
  id: AiProvider;
  display_name: string;
  enabled: boolean;
  models: AiModelCatalogItem[];
}

export interface DefaultAiProviderSeed {
  id: AiProvider;
  display_name: string;
  enabled: boolean;
  sort_order: number;
  models: ReadonlyArray<{
    model_id: string;
    display_name: string;
    sort_order: number;
  }>;
}

export const DEFAULT_AI_PROVIDER_SEEDS: readonly DefaultAiProviderSeed[] = [
  {
    id: "gemini",
    display_name: "Google Gemini",
    enabled: true,
    sort_order: 10,
    models: [
      { model_id: "gemini-2.5-flash", display_name: "Gemini 2.5 Flash", sort_order: 10 },
      { model_id: "gemini-2.5-pro", display_name: "Gemini 2.5 Pro", sort_order: 20 },
      { model_id: "gemini-2.0-flash", display_name: "Gemini 2.0 Flash", sort_order: 30 },
    ],
  },
  {
    id: "cloudflare",
    display_name: "Cloudflare Workers AI",
    enabled: true,
    sort_order: 20,
    models: [
      {
        model_id: "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
        display_name: "Llama 3.3 70B Instruct Fast",
        sort_order: 10,
      },
      {
        model_id: "@cf/meta/llama-3.1-8b-instruct-fast",
        display_name: "Llama 3.1 8B Instruct Fast",
        sort_order: 20,
      },
      {
        model_id: "@cf/qwen/qwen2.5-72b-instruct",
        display_name: "Qwen 2.5 72B Instruct",
        sort_order: 30,
      },
    ],
  },
  {
    id: "openai",
    display_name: "OpenAI",
    enabled: false,
    sort_order: 30,
    models: [
      { model_id: "gpt-4.1-mini", display_name: "GPT-4.1 Mini", sort_order: 10 },
      { model_id: "gpt-4.1", display_name: "GPT-4.1", sort_order: 20 },
      { model_id: "gpt-4o-mini", display_name: "GPT-4o Mini", sort_order: 30 },
      { model_id: "gpt-4o", display_name: "GPT-4o", sort_order: 40 },
    ],
  },
  {
    id: "anthropic",
    display_name: "Anthropic",
    enabled: false,
    sort_order: 40,
    models: [
      { model_id: "claude-sonnet-4-5", display_name: "Claude Sonnet 4.5", sort_order: 10 },
      { model_id: "claude-haiku-4-5", display_name: "Claude Haiku 4.5", sort_order: 20 },
    ],
  },
  {
    id: "openrouter",
    display_name: "OpenRouter",
    enabled: false,
    sort_order: 50,
    models: [
      { model_id: "openai/gpt-4.1-mini", display_name: "GPT-4.1 Mini (OpenRouter)", sort_order: 10 },
      {
        model_id: "anthropic/claude-sonnet-4-5",
        display_name: "Claude Sonnet 4.5 (OpenRouter)",
        sort_order: 20,
      },
      {
        model_id: "google/gemini-2.5-flash",
        display_name: "Gemini 2.5 Flash (OpenRouter)",
        sort_order: 30,
      },
      {
        model_id: "deepseek/deepseek-chat",
        display_name: "DeepSeek Chat (OpenRouter)",
        sort_order: 40,
      },
    ],
  },
];

function buildCatalogItems(
  providerRows: readonly AiProviderRow[],
  modelRows: readonly AiProviderModelRow[],
): AiProviderCatalogItem[] {
  const modelsByProvider = new Map<string, AiModelCatalogItem[]>();
  for (const row of modelRows) {
    const list = modelsByProvider.get(row.provider_id) ?? [];
    list.push({
      id: row.model_id,
      display_name: row.display_name,
    });
    modelsByProvider.set(row.provider_id, list);
  }

  return providerRows.map((row) => ({
    id: row.id,
    display_name: row.display_name,
    enabled: Number(row.enabled) === 1,
    models: modelsByProvider.get(row.id) ?? [],
  }));
}

export async function listAiProviders(
  db: D1Database,
  options: { includeDisabled: boolean },
): Promise<AiProviderCatalogItem[]> {
  const providerQuery = options.includeDisabled
    ? db.prepare(
        `SELECT id, display_name, enabled, sort_order, updated_at
         FROM ai_providers
         ORDER BY sort_order ASC, id ASC`,
      )
    : db.prepare(
        `SELECT id, display_name, enabled, sort_order, updated_at
         FROM ai_providers
         WHERE enabled = 1
         ORDER BY sort_order ASC, id ASC`,
      );

  const modelQuery = options.includeDisabled
    ? db.prepare(
        `SELECT provider_id, model_id, display_name, sort_order, created_at
         FROM ai_provider_models
         ORDER BY sort_order ASC, model_id ASC`,
      )
    : db.prepare(
        `SELECT m.provider_id, m.model_id, m.display_name, m.sort_order, m.created_at
         FROM ai_provider_models m
         INNER JOIN ai_providers p ON p.id = m.provider_id
         WHERE p.enabled = 1
         ORDER BY m.sort_order ASC, m.model_id ASC`,
      );

  const [providersRes, modelsRes] = await db.batch([providerQuery, modelQuery]);
  return buildCatalogItems(
    providersRes.results as AiProviderRow[],
    modelsRes.results as AiProviderModelRow[],
  );
}

export async function getAiProvider(
  db: D1Database,
  providerId: string,
): Promise<AiProviderCatalogItem | null> {
  const [providerRes, modelsRes] = await db.batch([
    db
      .prepare(
        `SELECT id, display_name, enabled, sort_order, updated_at
         FROM ai_providers
         WHERE id = ?
         LIMIT 1`,
      )
      .bind(providerId),
    db
      .prepare(
        `SELECT provider_id, model_id, display_name, sort_order, created_at
         FROM ai_provider_models
         WHERE provider_id = ?
         ORDER BY sort_order ASC, model_id ASC`,
      )
      .bind(providerId),
  ]);

  const rows = providerRes.results as AiProviderRow[];
  if (rows.length === 0) {
    return null;
  }

  return buildCatalogItems(rows, modelsRes.results as AiProviderModelRow[])[0];
}

export async function isAiProviderEnabled(
  db: D1Database,
  providerId: AiProvider,
): Promise<boolean> {
  const row = await db
    .prepare("SELECT enabled FROM ai_providers WHERE id = ? LIMIT 1")
    .bind(providerId)
    .first<{ enabled: number }>();
  return row !== null && Number(row.enabled) === 1;
}

export async function seedDefaultAiCatalog(db: D1Database): Promise<void> {
  const statements: D1PreparedStatement[] = [
    db.prepare("DELETE FROM ai_provider_models"),
    db.prepare("DELETE FROM ai_providers"),
  ];

  for (const provider of DEFAULT_AI_PROVIDER_SEEDS) {
    statements.push(
      db
        .prepare(
          `INSERT INTO ai_providers (id, display_name, enabled, sort_order, updated_at)
           VALUES (?, ?, ?, ?, 0)`,
        )
        .bind(provider.id, provider.display_name, provider.enabled ? 1 : 0, provider.sort_order),
    );
    for (const model of provider.models) {
      statements.push(
        db
          .prepare(
            `INSERT INTO ai_provider_models (provider_id, model_id, display_name, sort_order, created_at)
             VALUES (?, ?, ?, ?, 0)`,
          )
          .bind(provider.id, model.model_id, model.display_name, model.sort_order),
      );
    }
  }

  await db.batch(statements);
}
