import type { Context } from "hono";
import type { AppEnv } from "./auth/middleware";

const DEFAULT_PAGE = 1;
const DEFAULT_LIMIT = 20;
const MAX_LIMIT = 100;

export interface PaginationParams {
  page: number;
  limit: number;
  offset: number;
}

export interface PaginationMeta {
  page: number;
  limit: number;
  total: number;
  total_pages: number;
  has_next: boolean;
  has_prev: boolean;
}

export function parsePositiveInt(raw: string | undefined): number | null {
  if (raw === undefined) return null;
  if (!/^\d+$/.test(raw)) return null;
  const value = Number(raw);
  if (!Number.isSafeInteger(value) || value < 1) return null;
  return value;
}

export function parsePagination(
  c: Context<AppEnv>,
): { ok: true; value: PaginationParams } | { ok: false; error: string } {
  const rawPage = c.req.query("page");
  const rawLimit = c.req.query("limit");

  let page = DEFAULT_PAGE;
  if (rawPage !== undefined) {
    const parsed = parsePositiveInt(rawPage);
    if (parsed === null) {
      return { ok: false, error: "Query parameter 'page' must be a positive integer" };
    }
    page = parsed;
  }

  let limit = DEFAULT_LIMIT;
  if (rawLimit !== undefined) {
    const parsed = parsePositiveInt(rawLimit);
    if (parsed === null || parsed > MAX_LIMIT) {
      return {
        ok: false,
        error: `Query parameter 'limit' must be an integer between 1 and ${MAX_LIMIT}`,
      };
    }
    limit = parsed;
  }

  return {
    ok: true,
    value: {
      page,
      limit,
      offset: (page - 1) * limit,
    },
  };
}

export function buildPaginationMeta(page: number, limit: number, total: number): PaginationMeta {
  const totalPages = total === 0 ? 0 : Math.ceil(total / limit);
  return {
    page,
    limit,
    total,
    total_pages: totalPages,
    has_next: page < totalPages,
    has_prev: page > 1,
  };
}
