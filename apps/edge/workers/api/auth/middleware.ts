import type { Context } from "hono";
import { defineMiddleware } from "hono/handler";
import { logError, logWarn, unixNow } from "../utils";
import { sha256Hex, timingSafeEqualString } from "./crypto";

export const MIN_BOOTSTRAP_SECRET_LENGTH = 32;
const RATE_LIMIT_WINDOW_SECONDS = 60;
const LAST_USED_THROTTLE_SECONDS = 60;

export type TokenRole = "ADMIN" | "WORKER";

export interface AuthPrincipal {
  tokenId: string | null;
  name: string;
  role: TokenRole;
  isBootstrap: boolean;
}

export type AppEnv = {
  Bindings: ApiEnv;
  Variables: {
    auth: AuthPrincipal;
  };
};

export interface RequireAuthOptions {
  roles?: readonly TokenRole[];
  allowBootstrap?: boolean;
}

export interface DefaultDenyAuthOptions {
  publicRoutes: ReadonlySet<string>;
  bootstrapRoutes?: ReadonlySet<string>;
}

interface AuthTokenRow {
  id: string;
  name: string;
  role: TokenRole;
  last_used_at: number | null;
}

type AuthOutcome =
  | { ok: true; principal: AuthPrincipal }
  | { ok: false; response: Response };

export function extractBearerToken(headerValue: string | undefined): string | null {
  if (!headerValue) return null;
  const match = /^Bearer\s+(\S+)$/i.exec(headerValue.trim());
  if (!match) return null;
  return match[1];
}

function getRouteKey(c: Context<AppEnv>): string {
  return `${c.req.method.toUpperCase()} ${c.req.path}`;
}

function getClientIp(c: Context<AppEnv>): string {
  return c.req.header("cf-connecting-ip")?.trim() || "unknown";
}

async function scheduleBackgroundWork(c: Context<AppEnv>, work: Promise<unknown>): Promise<void> {
  try {
    c.executionCtx.waitUntil(work);
  } catch {
    // Non-Worker execution context fallback (e.g. direct app.request tests)
    await work;
  }
}

async function hasActiveAdminToken(db: D1Database): Promise<boolean> {
  const row = await db
    .prepare(
      `SELECT 1 AS exists_flag
       FROM auth_tokens
       WHERE role = 'ADMIN' AND revoked_at IS NULL
       LIMIT 1`,
    )
    .first<{ exists_flag: number }>();
  return row !== null;
}

async function authenticateRequest(
  c: Context<AppEnv>,
  options: { allowBootstrap: boolean },
): Promise<AuthOutcome> {
  const token = extractBearerToken(c.req.header("Authorization"));
  if (!token) {
    return { ok: false, response: c.json({ error: "Unauthorized" }, 401) };
  }

  if (options.allowBootstrap && typeof c.env.BOOTSTRAP_SECRET === "string" && c.env.BOOTSTRAP_SECRET.length > 0) {
    if (c.env.BOOTSTRAP_SECRET.length < MIN_BOOTSTRAP_SECRET_LENGTH) {
      logWarn("bootstrap_secret_rejected_too_short", {
        minLength: MIN_BOOTSTRAP_SECRET_LENGTH,
      });
    } else {
      const isBootstrap = await timingSafeEqualString(token, c.env.BOOTSTRAP_SECRET);
      if (isBootstrap) {
        if (await hasActiveAdminToken(c.env.DB)) {
          return {
            ok: false,
            response: c.json({ error: "Bootstrap disabled while an active ADMIN token exists" }, 403),
          };
        }
        return {
          ok: true,
          principal: {
            tokenId: null,
            name: "bootstrap",
            role: "ADMIN",
            isBootstrap: true,
          },
        };
      }
    }
  }

  const tokenHash = await sha256Hex(token);
  const row = await c.env.DB.prepare(
    `SELECT id, name, role, last_used_at
     FROM auth_tokens
     WHERE token_hash = ? AND revoked_at IS NULL
     LIMIT 1`,
  )
    .bind(tokenHash)
    .first<AuthTokenRow>();

  if (!row) {
    return { ok: false, response: c.json({ error: "Unauthorized" }, 401) };
  }

  const nowSec = unixNow();
  if (row.last_used_at === null || nowSec - row.last_used_at > LAST_USED_THROTTLE_SECONDS) {
    const touchPromise = c.env.DB.prepare("UPDATE auth_tokens SET last_used_at = ? WHERE id = ?")
      .bind(nowSec, row.id)
      .run()
      .catch((err) => {
        logError("auth_last_used_update_failed", {
          tokenId: row.id,
          error: err instanceof Error ? err.message : String(err),
        });
      });
    await scheduleBackgroundWork(c, touchPromise);
  }

  return {
    ok: true,
    principal: {
      tokenId: row.id,
      name: row.name,
      role: row.role,
      isBootstrap: false,
    },
  };
}

export function rateLimitMiddleware() {
  return defineMiddleware<AppEnv>(async (c, next) => {
    const routeKey = getRouteKey(c);
    const clientIp = getClientIp(c);

    if (routeKey === "POST /auth/redeem") {
      const { success } = await c.env.REDEEM_LIMITER.limit({ key: `redeem:${clientIp}` });
      if (!success) {
        c.header("Retry-After", String(RATE_LIMIT_WINDOW_SECONDS));
        return c.json({ error: "Too Many Requests" }, 429);
      }
    } else {
      const scope = routeKey === "GET /health" ? "health" : "auth";
      const { success } = await c.env.AUTH_LIMITER.limit({ key: `${scope}:${clientIp}` });
      if (!success) {
        c.header("Retry-After", String(RATE_LIMIT_WINDOW_SECONDS));
        return c.json({ error: "Too Many Requests" }, 429);
      }
    }

    await next();
  });
}

export function defaultDenyAuth(options: DefaultDenyAuthOptions) {
  const { publicRoutes, bootstrapRoutes } = options;

  return defineMiddleware<AppEnv>(async (c, next) => {
    const routeKey = getRouteKey(c);
    if (publicRoutes.has(routeKey)) {
      await next();
      return;
    }

    const allowBootstrap = bootstrapRoutes?.has(routeKey) ?? false;
    const result = await authenticateRequest(c, { allowBootstrap });
    if (!result.ok) {
      return result.response;
    }

    c.set("auth", result.principal);
    await next();
  });
}

export function requireAuth(options: RequireAuthOptions = {}) {
  const { roles, allowBootstrap = false } = options;

  return defineMiddleware<AppEnv>(async (c, next) => {
    let principal = c.get("auth") as AuthPrincipal | undefined;

    if (!principal) {
      const result = await authenticateRequest(c, { allowBootstrap });
      if (!result.ok) {
        return result.response;
      }
      principal = result.principal;
      c.set("auth", principal);
    } else if (principal.isBootstrap && !allowBootstrap) {
      return c.json({ error: "Forbidden" }, 403);
    }

    if (roles && !roles.includes(principal.role)) {
      return c.json({ error: "Forbidden" }, 403);
    }

    await next();
  });
}

export const requireAdmin = requireAuth({ roles: ["ADMIN"] });
export const requireAnyRole = requireAuth({ roles: ["ADMIN", "WORKER"] });
export const requireAdminOrBootstrap = requireAuth({ roles: ["ADMIN"], allowBootstrap: true });
export const requireAnyRoleOrBootstrap = requireAuth({
  roles: ["ADMIN", "WORKER"],
  allowBootstrap: true,
});
