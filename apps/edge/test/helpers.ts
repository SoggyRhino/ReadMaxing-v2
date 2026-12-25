import { env, exports } from "cloudflare:workers";
import { expect } from "vitest";
import { seedDefaultAiCatalog } from "../workers/api/ai/catalog";

export const BOOTSTRAP_SECRET = "rm_boot_test_bootstrap_secret_value_32chars";

export async function issueToken(
  role: "ADMIN" | "WORKER",
  deviceName: string,
  authBearer: string,
  ip: string,
): Promise<string> {
  const pairRes = await exports.default.fetch("https://example.com/auth/pair", {
    method: "POST",
    headers: {
      Authorization: `Bearer ${authBearer}`,
      "Content-Type": "application/json",
      "CF-Connecting-IP": ip,
    },
    body: JSON.stringify({ role }),
  });
  expect(pairRes.status).toBe(201);
  const { code } = (await pairRes.json()) as { code: string };

  const redeemRes = await exports.default.fetch("https://example.com/auth/redeem", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "CF-Connecting-IP": ip,
    },
    body: JSON.stringify({ code, device_name: deviceName }),
  });
  expect(redeemRes.status).toBe(201);
  const { token } = (await redeemRes.json()) as { token: string };
  return token;
}

const RESET_TABLES = [
  "ai_usage_events",
  "worker_nodes",
  "system_status",
  "chapter_dispatches",
  "chapter_receipts",
  "chapter_failures",
  "chapter_audio",
  "novel_cursors",
  "ai_artifact_cache",
  "pipeline_steps",
  "pipelines",
  "ai_stages",
  "regex_stages",
  "tts_stages",
  "tts_engines",
  "chapters",
  "novels",
  "auth_tokens",
  "pairing_codes",
] as const;

export async function resetDatabase(db: D1Database = env.DB): Promise<void> {
  await db.batch(RESET_TABLES.map((table) => db.prepare(`DELETE FROM ${table}`)));
  await seedDefaultAiCatalog(db);
}
