import { z } from "zod";
import { positiveIntStringSchema, validateQuery } from "./validation";

export const DEFAULT_PAGE = 1;
export const DEFAULT_LIMIT = 20;
export const MAX_LIMIT = 100;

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

interface CountRow {
  total: number;
}

export const paginationQueryFields = {
  page: positiveIntStringSchema.optional(),
  limit: positiveIntStringSchema
    .refine((v) => v <= MAX_LIMIT, `Must be an integer between 1 and ${MAX_LIMIT}`)
    .optional(),
};

export function toPaginationParams(raw: { page?: number; limit?: number }): PaginationParams {
  const page = raw.page ?? DEFAULT_PAGE;
  const limit = raw.limit ?? DEFAULT_LIMIT;
  return {
    page,
    limit,
    offset: (page - 1) * limit,
  };
}

export const paginationQuerySchema = z.object(paginationQueryFields).transform(toPaginationParams);

export const validatePagination = validateQuery(paginationQuerySchema);

export function buildPaginationMeta(page: number, limit: number, total: number): PaginationMeta {
  const totalPages = total === 0 ? 0 : Math.ceil(total / limit);
  return {
    page,
    limit,
    total,
    total_pages: totalPages,
    has_next: page < totalPages,
    has_prev: totalPages > 0 && page > 1,
  };
}

export async function paginateQuery<TRow, TOut = TRow>(
  db: D1Database,
  options: {
    countStmt: D1PreparedStatement;
    itemsStmt: D1PreparedStatement;
    pagination: PaginationParams;
    map?: (row: TRow) => TOut;
  },
): Promise<{ items: TOut[]; pagination: PaginationMeta }> {
  const [countRes, itemsRes] = await db.batch([options.countStmt, options.itemsStmt]);
  const total = Number(((countRes.results[0] as CountRow | undefined)?.total) ?? 0);
  const rawItems = itemsRes.results as TRow[];
  const items = options.map ? rawItems.map(options.map) : (rawItems as unknown as TOut[]);

  return {
    items,
    pagination: buildPaginationMeta(options.pagination.page, options.pagination.limit, total),
  };
}
