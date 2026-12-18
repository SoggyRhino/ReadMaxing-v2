import type { Context } from "hono";

const WORKER_NAME = "readmaxing-edge";

export function unixNow(): number {
  return Math.floor(Date.now() / 1000);
}

export function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function logEvent(event: string, fields: Record<string, unknown> = {}): void {
  console.log(JSON.stringify({ worker: WORKER_NAME, event, ...fields }));
}

export function logWarn(event: string, fields: Record<string, unknown> = {}): void {
  console.warn(JSON.stringify({ worker: WORKER_NAME, event, ...fields }));
}

export function logError(event: string, fields: Record<string, unknown> = {}): void {
  console.error(JSON.stringify({ worker: WORKER_NAME, event, ...fields }));
}

export function isUniqueConstraintError(err: unknown): boolean {
  const message = err instanceof Error ? err.message : String(err);
  return message.includes("UNIQUE") || message.includes("PRIMARY KEY");
}

export function safeJsonParse<T>(
  raw: string | null,
  fallback: T,
  guard?: (value: unknown) => value is T,
): T {
  if (raw === null) return fallback;
  try {
    const parsed: unknown = JSON.parse(raw);
    if (guard) {
      return guard(parsed) ? parsed : fallback;
    }
    return parsed as T;
  } catch {
    return fallback;
  }
}

export function parseJsonRecord(raw: string | null): Record<string, unknown> {
  return safeJsonParse(raw, {}, isPlainObject);
}

export function parseJsonArray<T>(raw: string | null): T[] {
  return safeJsonParse(raw, [], (value): value is T[] => Array.isArray(value));
}

export async function waitUntilSafe(c: Context<any>, work: Promise<unknown>): Promise<void> {
  try {
    c.executionCtx.waitUntil(work);
  } catch {
    await work;
  }
}
