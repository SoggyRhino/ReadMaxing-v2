interface ModelRate {
  /** USD per 1,000,000 input tokens */
  inputPerMillion: number;
  /** USD per 1,000,000 output tokens */
  outputPerMillion: number;
}

const MODEL_RATES: Array<{ provider: string; match: (model: string) => boolean; rate: ModelRate }> = [
  // Google Gemini models
  {
    provider: "gemini",
    match: (m) => m.includes("gemini-2.5-flash-lite"),
    rate: { inputPerMillion: 0.1, outputPerMillion: 0.4 },
  },
  {
    provider: "gemini",
    match: (m) => m.includes("gemini-2.5-flash"),
    rate: { inputPerMillion: 0.3, outputPerMillion: 2.5 },
  },
  {
    provider: "gemini",
    match: (m) => m.includes("gemini-2.5-pro"),
    rate: { inputPerMillion: 1.25, outputPerMillion: 10.0 },
  },
  {
    provider: "gemini",
    match: (m) => m.includes("gemini-2.0-flash-lite"),
    rate: { inputPerMillion: 0.075, outputPerMillion: 0.3 },
  },
  {
    provider: "gemini",
    match: (m) => m.includes("gemini-2.0-flash"),
    rate: { inputPerMillion: 0.1, outputPerMillion: 0.4 },
  },
  {
    provider: "gemini",
    match: (m) => m.includes("gemini-1.5-flash"),
    rate: { inputPerMillion: 0.075, outputPerMillion: 0.3 },
  },
  {
    provider: "gemini",
    match: (m) => m.includes("gemini-1.5-pro"),
    rate: { inputPerMillion: 1.25, outputPerMillion: 5.0 },
  },
  // Cloudflare Workers AI approximate rates
  {
    provider: "cloudflare",
    match: (m) => m.includes("llama-3.1-8b") || m.includes("llama-3.2-3b") || m.includes("llama-3.2-1b"),
    rate: { inputPerMillion: 0.045, outputPerMillion: 0.38 },
  },
  {
    provider: "cloudflare",
    match: (m) => m.includes("llama-3.3-70b") || m.includes("llama-3.1-70b"),
    rate: { inputPerMillion: 0.29, outputPerMillion: 2.25 },
  },
  {
    provider: "cloudflare",
    match: (m) => m.includes("gemma-3-12b") || m.includes("mistral-small"),
    rate: { inputPerMillion: 0.15, outputPerMillion: 0.5 },
  },
];

export function estimateModelCostUsd(
  provider: string,
  model: string,
  inputTokens: number,
  outputTokens: number,
): number | null {
  const normalizedProvider = provider.trim().toLowerCase();
  const normalizedModel = model.trim().toLowerCase();

  const entry = MODEL_RATES.find(
    (item) => item.provider === normalizedProvider && item.match(normalizedModel),
  );
  if (!entry) return null;

  const cost =
    (Math.max(0, inputTokens) / 1_000_000) * entry.rate.inputPerMillion +
    (Math.max(0, outputTokens) / 1_000_000) * entry.rate.outputPerMillion;

  return Math.round(cost * 1_000_000) / 1_000_000;
}
