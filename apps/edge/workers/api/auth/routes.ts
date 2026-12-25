import { Hono } from "hono";
import { z } from "zod";
import { paginateQuery, validatePagination } from "../pagination";
import { isUniqueConstraintError, logEvent, unixNow } from "../utils";
import {
  nonEmptyTrimmedString,
  optionalNullableTrimmedString,
  trimmedEnum,
  validateJson,
} from "../validation";
import {
  generateBearerToken,
  generatePairingCode,
  normalizePairingCode,
  sha256Hex,
} from "./crypto";
import {
  requireAdminOrBootstrap,
  requireAnyRoleOrBootstrap,
  type AppEnv,
  type TokenRole,
} from "./middleware";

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

const pairSchema = z.object({
  role: trimmedEnum(["ADMIN", "WORKER"], "upper"),
  label: optionalNullableTrimmedString(MAX_LABEL_LENGTH),
});

const redeemSchema = z.object({
  code: z.string().transform((raw, ctx) => {
    const normalized = normalizePairingCode(raw);
    if (!normalized) {
      ctx.addIssue({ code: "custom", message: "Invalid pairing code format" });
      return z.NEVER;
    }
    return normalized;
  }),
  device_name: nonEmptyTrimmedString(MAX_DEVICE_NAME_LENGTH),
});

const revokeSchema = z.object({
  id: nonEmptyTrimmedString(),
});

export const authRoutes = new Hono<AppEnv>();

authRoutes.post("/pair", requireAdminOrBootstrap, validateJson(pairSchema), async (c) => {
  const { role, label } = c.req.valid("json");
  const nowSec = unixNow();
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
      if (isUniqueConstraintError(err)) {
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
  logEvent("pairing_code_created", {
    role,
    label,
    actor: auth.name,
    isBootstrap: auth.isBootstrap,
    expiresAt,
  });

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

authRoutes.post("/redeem", validateJson(redeemSchema), async (c) => {
  const { code: normalizedCode, device_name: deviceName } = c.req.valid("json");
  const nowSec = unixNow();
  const tokenId = crypto.randomUUID();
  const plaintextToken = generateBearerToken();
  const tokenHash = await sha256Hex(plaintextToken);

  const [, redeemRes] = await c.env.DB.batch([
    c.env.DB.prepare(
      `INSERT INTO auth_tokens (id, name, role, token_hash, created_at, last_used_at, revoked_at)
       SELECT ?, ?, role, ?, ?, NULL, NULL
       FROM pairing_codes
       WHERE code = ?
         AND used_at IS NULL
         AND expires_at > ?`,
    ).bind(tokenId, deviceName, tokenHash, nowSec, normalizedCode, nowSec),
    c.env.DB.prepare(
      `UPDATE pairing_codes
       SET used_at = ?
       WHERE code = ?
         AND used_at IS NULL
         AND expires_at > ?
       RETURNING code, role, label`,
    ).bind(nowSec, normalizedCode, nowSec),
  ]);

  const redeemed = redeemRes.results[0] as RedeemedPairingRow | undefined;
  if (!redeemed) {
    return c.json({ error: "Invalid, expired, or already used pairing code" }, 401);
  }

  logEvent("auth_token_issued", {
    tokenId,
    name: deviceName,
    role: redeemed.role,
  });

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

authRoutes.post("/revoke", requireAdminOrBootstrap, validateJson(revokeSchema), async (c) => {
  const { id: tokenId } = c.req.valid("json");
  const nowSec = unixNow();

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
    logEvent("auth_token_revoked", {
      tokenId: updated.id,
      targetName: updated.name,
      targetRole: updated.role,
      actor: auth.name,
      isBootstrap: auth.isBootstrap,
    });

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

authRoutes.get("/tokens", requireAdminOrBootstrap, validatePagination, async (c) => {
  const pagination = c.req.valid("query");
  const { items: tokens, pagination: meta } = await paginateQuery<ListedTokenRow>(c.env.DB, {
    countStmt: c.env.DB.prepare("SELECT COUNT(*) AS total FROM auth_tokens"),
    itemsStmt: c.env.DB.prepare(
      `SELECT id, name, role, created_at, last_used_at, revoked_at
       FROM auth_tokens
       ORDER BY created_at DESC, id ASC
       LIMIT ? OFFSET ?`,
    ).bind(pagination.limit, pagination.offset),
    pagination,
  });

  return c.json({
    tokens,
    pagination: meta,
  });
});

authRoutes.get("/me", requireAnyRoleOrBootstrap, (c) => {
  const auth = c.get("auth");
  return c.json({
    id: auth.tokenId,
    name: auth.name,
    role: auth.role,
    is_bootstrap: auth.isBootstrap,
  });
});
