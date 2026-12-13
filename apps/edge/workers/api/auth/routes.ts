import { Hono } from "hono";
import type { Context } from "hono";
import {
  generateBearerToken,
  generatePairingCode,
  normalizePairingCode,
  sha256Hex,
} from "./crypto";
import { requireAuth, type AppEnv, type TokenRole } from "./middleware";

const PAIRING_CODE_TTL_SECONDS = 300;
const MAX_LABEL_LENGTH = 100;
const MAX_DEVICE_NAME_LENGTH = 100;
const MAX_CODE_INSERT_ATTEMPTS = 3;

interface RedeemedPairingRow {
  code: string;
  role: TokenRole;
  label: string | null;
}

interface RevokedTokenRow {
  id: string;
  name: string;
  role: TokenRole;
  revoked_at: number | null;
}

interface ListedTokenRow {
  id: string;
  name: string;
  role: TokenRole;
  created_at: number;
  last_used_at: number | null;
  revoked_at: number | null;
}

async function parseJsonObject(c: Context<AppEnv>): Promise<Record<string, unknown> | null> {
  try {
    const parsed: unknown = await c.req.json();
    if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
      return null;
    }
    return parsed as Record<string, unknown>;
  } catch {
    return null;
  }
}

function parseRole(input: unknown): TokenRole | null {
  if (typeof input !== "string") return null;
  const normalized = input.trim().toUpperCase();
  if (normalized === "ADMIN" || normalized === "WORKER") {
    return normalized;
  }
  return null;
}

export const authRoutes = new Hono<AppEnv>();

authRoutes.post("/pair", requireAuth({ roles: ["ADMIN"], allowBootstrap: true }), async (c) => {
  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  const role = parseRole(body.role);
  if (!role) {
    return c.json({ error: "Field 'role' must be 'ADMIN' or 'WORKER'" }, 400);
  }

  let label: string | null = null;
  if (body.label !== undefined && body.label !== null) {
    if (typeof body.label !== "string") {
      return c.json({ error: "Field 'label' must be a string" }, 400);
    }
    const trimmed = body.label.trim();
    if (trimmed.length > MAX_LABEL_LENGTH) {
      return c.json({ error: `Field 'label' must be at most ${MAX_LABEL_LENGTH} characters` }, 400);
    }
    label = trimmed.length > 0 ? trimmed : null;
  }

  const nowSec = Math.floor(Date.now() / 1000);
  const expiresAt = nowSec + PAIRING_CODE_TTL_SECONDS;
  let generated = generatePairingCode();
  let inserted = false;

  for (let attempt = 0; attempt < MAX_CODE_INSERT_ATTEMPTS; attempt++) {
    try {
      await c.env.DB.prepare(
        `INSERT INTO pairing_codes (code, role, label, expires_at, used_at, created_at)
         VALUES (?, ?, ?, ?, NULL, ?)`,
      )
        .bind(generated.raw, role, label, expiresAt, nowSec)
        .run();
      inserted = true;
      break;
    } catch (err) {
      const message = err instanceof Error ? err.message : String(err);
      if (message.includes("UNIQUE") || message.includes("PRIMARY KEY")) {
        generated = generatePairingCode();
        continue;
      }
      throw err;
    }
  }

  if (!inserted) {
    return c.json({ error: "Failed to allocate unique pairing code" }, 500);
  }

  const auth = c.get("auth");
  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "pairing_code_created",
      role,
      label,
      actor: auth.name,
      isBootstrap: auth.isBootstrap,
      expiresAt,
    }),
  );

  c.header("Cache-Control", "no-store");
  return c.json(
    {
      code: generated.formatted,
      role,
      label,
      expires_at: expiresAt,
      expires_in: PAIRING_CODE_TTL_SECONDS,
    },
    201,
  );
});

authRoutes.post("/redeem", async (c) => {
  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  const normalizedCode = normalizePairingCode(body.code);
  if (!normalizedCode) {
    return c.json({ error: "Invalid pairing code format" }, 400);
  }

  if (typeof body.device_name !== "string") {
    return c.json({ error: "Field 'device_name' is required" }, 400);
  }
  const deviceName = body.device_name.trim();
  if (deviceName.length === 0 || deviceName.length > MAX_DEVICE_NAME_LENGTH) {
    return c.json(
      { error: `Field 'device_name' must be between 1 and ${MAX_DEVICE_NAME_LENGTH} characters` },
      400,
    );
  }

  const nowSec = Math.floor(Date.now() / 1000);
  const redeemed = await c.env.DB.prepare(
    `UPDATE pairing_codes
     SET used_at = ?
     WHERE code = ?
       AND used_at IS NULL
       AND expires_at > ?
     RETURNING code, role, label`,
  )
    .bind(nowSec, normalizedCode, nowSec)
    .first<RedeemedPairingRow>();

  if (!redeemed) {
    return c.json({ error: "Invalid, expired, or already used pairing code" }, 401);
  }

  const tokenId = crypto.randomUUID();
  const plaintextToken = generateBearerToken();
  const tokenHash = await sha256Hex(plaintextToken);

  await c.env.DB.prepare(
    `INSERT INTO auth_tokens (id, name, role, token_hash, created_at, last_used_at, revoked_at)
     VALUES (?, ?, ?, ?, ?, NULL, NULL)`,
  )
    .bind(tokenId, deviceName, redeemed.role, tokenHash, nowSec)
    .run();

  console.log(
    JSON.stringify({
      worker: "readmaxing-edge",
      event: "auth_token_issued",
      tokenId,
      name: deviceName,
      role: redeemed.role,
    }),
  );

  c.header("Cache-Control", "no-store");
  return c.json(
    {
      id: tokenId,
      name: deviceName,
      role: redeemed.role,
      token: plaintextToken,
      created_at: nowSec,
    },
    201,
  );
});

authRoutes.post("/revoke", requireAuth({ roles: ["ADMIN"], allowBootstrap: true }), async (c) => {
  const body = await parseJsonObject(c);
  if (!body) {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (typeof body.id !== "string" || body.id.trim().length === 0) {
    return c.json({ error: "Field 'id' is required" }, 400);
  }
  const tokenId = body.id.trim();
  const nowSec = Math.floor(Date.now() / 1000);

  const updated = await c.env.DB.prepare(
    `UPDATE auth_tokens
     SET revoked_at = ?
     WHERE id = ? AND revoked_at IS NULL
     RETURNING id, name, role, revoked_at`,
  )
    .bind(nowSec, tokenId)
    .first<RevokedTokenRow>();

  if (updated) {
    const auth = c.get("auth");
    console.log(
      JSON.stringify({
        worker: "readmaxing-edge",
        event: "auth_token_revoked",
        tokenId: updated.id,
        targetName: updated.name,
        targetRole: updated.role,
        actor: auth.name,
        isBootstrap: auth.isBootstrap,
      }),
    );

    return c.json({
      id: updated.id,
      name: updated.name,
      role: updated.role,
      revoked: true,
      already_revoked: false,
      revoked_at: updated.revoked_at,
    });
  }

  const existing = await c.env.DB.prepare(
    `SELECT id, name, role, revoked_at
     FROM auth_tokens
     WHERE id = ?
     LIMIT 1`,
  )
    .bind(tokenId)
    .first<RevokedTokenRow>();

  if (!existing) {
    return c.json({ error: "Token not found" }, 404);
  }

  return c.json({
    id: existing.id,
    name: existing.name,
    role: existing.role,
    revoked: true,
    already_revoked: true,
    revoked_at: existing.revoked_at,
  });
});

authRoutes.get("/tokens", requireAuth({ roles: ["ADMIN"], allowBootstrap: true }), async (c) => {
  const result = await c.env.DB.prepare(
    `SELECT id, name, role, created_at, last_used_at, revoked_at
     FROM auth_tokens
     ORDER BY created_at DESC`,
  ).all<ListedTokenRow>();

  return c.json({
    tokens: result.results,
  });
});

authRoutes.get("/me", requireAuth({ roles: ["ADMIN", "WORKER"], allowBootstrap: true }), (c) => {
  const auth = c.get("auth");
  return c.json({
    id: auth.tokenId,
    name: auth.name,
    role: auth.role,
    is_bootstrap: auth.isBootstrap,
  });
});
