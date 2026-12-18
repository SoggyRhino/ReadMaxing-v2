export const MAX_D1_BIND_PARAMS = 100;
export const MAX_D1_BATCH_STATEMENTS = 100;

export async function chunkedInsert(
  db: D1Database,
  options: {
    table: string;
    columns: readonly string[];
    rows: ReadonlyArray<ReadonlyArray<unknown>>;
    prefixStatements?: readonly D1PreparedStatement[];
    onBatchError?: () => Promise<void>;
  },
): Promise<void> {
  const { table, columns, rows, prefixStatements = [], onBatchError } = options;
  const rowsPerStatement = Math.max(1, Math.floor(MAX_D1_BIND_PARAMS / columns.length));
  const rowPlaceholder = `(${columns.map(() => "?").join(", ")})`;
  const columnList = columns.join(", ");

  const insertStmts: D1PreparedStatement[] = [];
  for (let i = 0; i < rows.length; i += rowsPerStatement) {
    const chunk = rows.slice(i, i + rowsPerStatement);
    const placeholders = chunk.map(() => rowPlaceholder).join(", ");
    const params: unknown[] = [];
    for (const row of chunk) {
      params.push(...row);
    }
    insertStmts.push(
      db.prepare(`INSERT INTO ${table} (${columnList}) VALUES ${placeholders}`).bind(...params),
    );
  }

  const allStmts = [...prefixStatements, ...insertStmts];
  if (allStmts.length === 0) return;

  if (allStmts.length <= MAX_D1_BATCH_STATEMENTS) {
    await db.batch(allStmts);
    return;
  }

  try {
    for (let i = 0; i < allStmts.length; i += MAX_D1_BATCH_STATEMENTS) {
      await db.batch(allStmts.slice(i, i + MAX_D1_BATCH_STATEMENTS));
    }
  } catch (err) {
    if (onBatchError) {
      await onBatchError().catch(() => {});
    }
    throw err;
  }
}

export async function chunkedInQuery<TRow>(
  db: D1Database,
  options: {
    buildSql: (placeholders: string) => string;
    values: readonly unknown[];
    fixedParams?: readonly unknown[];
    dedupe?: boolean;
  },
): Promise<TRow[]> {
  const { buildSql, values, fixedParams = [], dedupe = true } = options;
  const items = dedupe ? [...new Set(values)] : [...values];
  if (items.length === 0) return [];

  const chunkSize = Math.max(1, MAX_D1_BIND_PARAMS - fixedParams.length);
  const stmts: D1PreparedStatement[] = [];
  for (let i = 0; i < items.length; i += chunkSize) {
    const chunk = items.slice(i, i + chunkSize);
    const placeholders = chunk.map(() => "?").join(", ");
    stmts.push(db.prepare(buildSql(placeholders)).bind(...fixedParams, ...chunk));
  }

  const rows: TRow[] = [];
  for (let i = 0; i < stmts.length; i += MAX_D1_BATCH_STATEMENTS) {
    const batchResults = await db.batch(stmts.slice(i, i + MAX_D1_BATCH_STATEMENTS));
    for (const res of batchResults) {
      rows.push(...(res.results as TRow[]));
    }
  }
  return rows;
}

export interface EntityCheck {
  statement: D1PreparedStatement;
  error: string;
  status?: 400 | 404;
}

export type EntityCheckResult =
  | { ok: true; results: D1Result[] }
  | { ok: false; status: 400 | 404; error: string };

export async function assertEntitiesExist(
  db: D1Database,
  checks: readonly EntityCheck[],
): Promise<EntityCheckResult> {
  if (checks.length === 0) {
    return { ok: true, results: [] };
  }

  const results = await db.batch(checks.map((check) => check.statement));
  for (let i = 0; i < checks.length; i++) {
    if (results[i].results.length === 0) {
      return {
        ok: false,
        status: checks[i].status ?? 404,
        error: checks[i].error,
      };
    }
  }

  return { ok: true, results };
}
