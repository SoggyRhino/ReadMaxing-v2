import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";
import { app } from "../workers/api/api";
import { sha256Hex } from "../workers/api/auth/crypto";
import { BOOTSTRAP_SECRET, resetDatabase } from "./helpers";

let testIpOctet = 10;
let currentTestIp = "198.51.100.10";

async function jsonRequest(
  path: string,
  options: {
    method?: string;
    token?: string;
    body?: unknown;
    ip?: string;
  } = {},
): Promise<Response> {
  const headers = new Headers();
  headers.set("CF-Connecting-IP", options.ip ?? currentTestIp);
  if (options.token) {
    headers.set("Authorization", `Bearer ${options.token}`);
  }
  let body: string | undefined;
  if (options.body !== undefined) {
    headers.set("Content-Type", "application/json");
    body = JSON.stringify(options.body);
  }
  return exports.default.fetch(`http://example.com${path}`, {
    method: options.method ?? "GET",
    headers,
    body,
  });
}

describe("auth pairing, token lifecycle, and role separation", () => {
  beforeEach(async () => {
    testIpOctet += 1;
    currentTestIp = `198.51.100.${testIpOctet}`;
    await resetDatabase();
  });

  it("bootstraps an ADMIN token, stores only SHA-256 hash, and enforces single-use codes", async () => {
    const pairRes = await jsonRequest("/auth/pair", {
      method: "POST",
      token: BOOTSTRAP_SECRET,
      body: { role: "admin", label: "ian-pixel" },
    });
    expect(pairRes.status).toBe(201);
    expect(pairRes.headers.get("Cache-Control")).toBe("no-store");

    const pairBody = (await pairRes.json()) as {
      code: string;
      role: string;
      label: string | null;
      expires_at: number;
      expires_in: number;
    };
    expect(pairBody.code).toMatch(/^[2-9A-HJ-KM-NP-Z]{4}-[2-9A-HJ-KM-NP-Z]{4}$/);
    expect(pairBody.role).toBe("ADMIN");
    expect(pairBody.label).toBe("ian-pixel");
    expect(pairBody.expires_in).toBe(300);

    // Redeem with lowercase and no hyphen to verify normalization
    const redeemRes = await jsonRequest("/auth/redeem", {
      method: "POST",
      body: {
        code: pairBody.code.replace("-", "").toLowerCase(),
        device_name: "ian-pixel",
      },
    });
    expect(redeemRes.status).toBe(201);
    expect(redeemRes.headers.get("Cache-Control")).toBe("no-store");

    const redeemBody = (await redeemRes.json()) as {
      id: string;
      name: string;
      role: string;
      token: string;
      created_at: number;
    };
    expect(redeemBody.name).toBe("ian-pixel");
    expect(redeemBody.role).toBe("ADMIN");
    expect(redeemBody.token).toMatch(/^rm_live_[A-Za-z0-9_-]{43}$/);

    // Verify D1 stores only the SHA-256 hash, never plaintext
    const stored = await env.DB.prepare(
      "SELECT id, name, role, token_hash, revoked_at FROM auth_tokens WHERE id = ?",
    )
      .bind(redeemBody.id)
      .first<{ id: string; name: string; role: string; token_hash: string; revoked_at: number | null }>();
    expect(stored).not.toBeNull();
    expect(stored!.token_hash).toBe(await sha256Hex(redeemBody.token));
    expect(stored!.token_hash).not.toBe(redeemBody.token);
    expect(stored!.revoked_at).toBeNull();

    // Reusing the same pairing code must fail
    const secondRedeemRes = await jsonRequest("/auth/redeem", {
      method: "POST",
      body: {
        code: pairBody.code,
        device_name: "attacker-device",
      },
    });
    expect(secondRedeemRes.status).toBe(401);

    // Authenticated request succeeds with the issued ADMIN token
    const meRes = await jsonRequest("/auth/me", {
      token: redeemBody.token,
    });
    expect(meRes.status).toBe(200);
    expect(await meRes.json()).toEqual({
      id: redeemBody.id,
      name: "ian-pixel",
      role: "ADMIN",
      is_bootstrap: false,
    });
  });

  it("disables bootstrap once an active ADMIN exists and re-enables it if all ADMINs are revoked", async () => {
    // Bootstrap works when 0 active ADMIN tokens exist
    const meBefore = await jsonRequest("/auth/me", { token: BOOTSTRAP_SECRET });
    expect(meBefore.status).toBe(200);
    expect(await meBefore.json()).toEqual({
      id: null,
      name: "bootstrap",
      role: "ADMIN",
      is_bootstrap: true,
    });

    // Pair and redeem an ADMIN token
    const pairRes = await jsonRequest("/auth/pair", {
      method: "POST",
      token: BOOTSTRAP_SECRET,
      body: { role: "ADMIN" },
    });
    expect(pairRes.status).toBe(201);
    const { code } = (await pairRes.json()) as { code: string };

    const redeemRes = await jsonRequest("/auth/redeem", {
      method: "POST",
      body: { code, device_name: "primary-admin" },
    });
    expect(redeemRes.status).toBe(201);
    const admin = (await redeemRes.json()) as { id: string; token: string };

    // Bootstrap secret is now locked out on all bootstrap-capable endpoints
    expect(
      (
        await jsonRequest("/auth/pair", {
          method: "POST",
          token: BOOTSTRAP_SECRET,
          body: { role: "WORKER" },
        })
      ).status,
    ).toBe(403);
    expect((await jsonRequest("/auth/tokens", { token: BOOTSTRAP_SECRET })).status).toBe(403);
    expect(
      (
        await jsonRequest("/auth/revoke", {
          method: "POST",
          token: BOOTSTRAP_SECRET,
          body: { id: admin.id },
        })
      ).status,
    ).toBe(403);
    expect((await jsonRequest("/auth/me", { token: BOOTSTRAP_SECRET })).status).toBe(403);

    // Revoking the last ADMIN token re-enables bootstrap for recovery
    const revokeRes = await jsonRequest("/auth/revoke", {
      method: "POST",
      token: admin.token,
      body: { id: admin.id },
    });
    expect(revokeRes.status).toBe(200);

    const recoveryPairRes = await jsonRequest("/auth/pair", {
      method: "POST",
      token: BOOTSTRAP_SECRET,
      body: { role: "ADMIN", label: "recovery-device" },
    });
    expect(recoveryPairRes.status).toBe(201);
  });

  it("rejects BOOTSTRAP_SECRET values shorter than 32 characters", async () => {
    const shortSecret = "too-short-secret";
    const req = new Request("http://example.com/auth/pair", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${shortSecret}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.200",
      },
      body: JSON.stringify({ role: "ADMIN" }),
    });

    const res = await app.fetch(req, {
      ...env,
      BOOTSTRAP_SECRET: shortSecret,
    });
    expect(res.status).toBe(401);
  });

  it("allows ADMIN to pair a WORKER and blocks WORKER from admin endpoints", async () => {
    // Bootstrap ADMIN
    const adminPair = (await (
      await jsonRequest("/auth/pair", {
        method: "POST",
        token: BOOTSTRAP_SECRET,
        body: { role: "ADMIN" },
      })
    ).json()) as { code: string };
    const adminRedeem = (await (
      await jsonRequest("/auth/redeem", {
        method: "POST",
        body: { code: adminPair.code, device_name: "admin-phone" },
      })
    ).json()) as { id: string; token: string };

    // ADMIN mints WORKER pairing code
    const workerPairRes = await jsonRequest("/auth/pair", {
      method: "POST",
      token: adminRedeem.token,
      body: { role: "WORKER", label: "oracle-vm-1" },
    });
    expect(workerPairRes.status).toBe(201);
    const workerPair = (await workerPairRes.json()) as { code: string; role: string };
    expect(workerPair.role).toBe("WORKER");

    // WORKER redeems code
    const workerRedeemRes = await jsonRequest("/auth/redeem", {
      method: "POST",
      body: { code: workerPair.code, device_name: "oracle-vm-1" },
    });
    expect(workerRedeemRes.status).toBe(201);
    const workerRedeem = (await workerRedeemRes.json()) as { id: string; token: string; role: string };
    expect(workerRedeem.role).toBe("WORKER");

    // WORKER can access /auth/me
    const workerMeRes = await jsonRequest("/auth/me", { token: workerRedeem.token });
    expect(workerMeRes.status).toBe(200);
    expect(await workerMeRes.json()).toEqual({
      id: workerRedeem.id,
      name: "oracle-vm-1",
      role: "WORKER",
      is_bootstrap: false,
    });

    // WORKER cannot pair, list tokens, or revoke
    const workerTryPair = await jsonRequest("/auth/pair", {
      method: "POST",
      token: workerRedeem.token,
      body: { role: "WORKER" },
    });
    expect(workerTryPair.status).toBe(403);

    const workerTryList = await jsonRequest("/auth/tokens", {
      token: workerRedeem.token,
    });
    expect(workerTryList.status).toBe(403);

    const workerTryRevoke = await jsonRequest("/auth/revoke", {
      method: "POST",
      token: workerRedeem.token,
      body: { id: adminRedeem.id },
    });
    expect(workerTryRevoke.status).toBe(403);
  });

  it("revokes a single token without affecting other tokens and never exposes token_hash", async () => {
    // Mint ADMIN and WORKER tokens
    const adminPair = (await (
      await jsonRequest("/auth/pair", {
        method: "POST",
        token: BOOTSTRAP_SECRET,
        body: { role: "ADMIN" },
      })
    ).json()) as { code: string };
    const admin = (await (
      await jsonRequest("/auth/redeem", {
        method: "POST",
        body: { code: adminPair.code, device_name: "admin-phone" },
      })
    ).json()) as { id: string; token: string };

    const workerPair = (await (
      await jsonRequest("/auth/pair", {
        method: "POST",
        token: admin.token,
        body: { role: "WORKER" },
      })
    ).json()) as { code: string };
    const worker = (await (
      await jsonRequest("/auth/redeem", {
        method: "POST",
        body: { code: workerPair.code, device_name: "compromised-vm" },
      })
    ).json()) as { id: string; token: string };

    // List tokens as ADMIN and verify token_hash is omitted
    const listRes = await jsonRequest("/auth/tokens", { token: admin.token });
    expect(listRes.status).toBe(200);
    const listBody = (await listRes.json()) as { tokens: Array<Record<string, unknown>> };
    expect(listBody.tokens).toHaveLength(2);
    for (const item of listBody.tokens) {
      expect(item).not.toHaveProperty("token_hash");
    }

    // Revoke only the worker token
    const revokeRes = await jsonRequest("/auth/revoke", {
      method: "POST",
      token: admin.token,
      body: { id: worker.id },
    });
    expect(revokeRes.status).toBe(200);
    const revokeBody = (await revokeRes.json()) as {
      id: string;
      revoked: boolean;
      already_revoked: boolean;
      revoked_at: number;
    };
    expect(revokeBody.id).toBe(worker.id);
    expect(revokeBody.revoked).toBe(true);
    expect(revokeBody.already_revoked).toBe(false);
    expect(typeof revokeBody.revoked_at).toBe("number");

    // Idempotent second revoke
    const revokeAgainRes = await jsonRequest("/auth/revoke", {
      method: "POST",
      token: admin.token,
      body: { id: worker.id },
    });
    expect(revokeAgainRes.status).toBe(200);
    expect((await revokeAgainRes.json()) as { already_revoked: boolean }).toMatchObject({
      already_revoked: true,
    });

    // Revoked worker token is rejected immediately
    const revokedMe = await jsonRequest("/auth/me", { token: worker.token });
    expect(revokedMe.status).toBe(401);

    // Admin token still works
    const adminMe = await jsonRequest("/auth/me", { token: admin.token });
    expect(adminMe.status).toBe(200);

    // Revoking an unknown token returns 404
    const unknownRevoke = await jsonRequest("/auth/revoke", {
      method: "POST",
      token: admin.token,
      body: { id: "nonexistent-id" },
    });
    expect(unknownRevoke.status).toBe(404);
  });

  it("rejects expired codes, unknown codes, unauthorized requests, and invalid payloads", async () => {
    // Missing / wrong auth
    expect((await jsonRequest("/auth/pair", { method: "POST", body: { role: "ADMIN" } })).status).toBe(401);
    expect(
      (
        await jsonRequest("/auth/pair", {
          method: "POST",
          token: "wrong-secret",
          body: { role: "ADMIN" },
        })
      ).status,
    ).toBe(401);

    // Expired pairing code
    const past = Math.floor(Date.now() / 1000) - 60;
    await env.DB.prepare(
      `INSERT INTO pairing_codes (code, role, label, expires_at, used_at, created_at)
       VALUES ('ABCD2345', 'WORKER', 'expired', ?, NULL, ?)`,
    )
      .bind(past, past - 300)
      .run();

    const expiredRes = await jsonRequest("/auth/redeem", {
      method: "POST",
      body: { code: "ABCD-2345", device_name: "late-node" },
    });
    expect(expiredRes.status).toBe(401);

    // Unknown pairing code
    const unknownRes = await jsonRequest("/auth/redeem", {
      method: "POST",
      body: { code: "ZZZZ-9999", device_name: "ghost-node" },
    });
    expect(unknownRes.status).toBe(401);

    // Validation errors
    expect(
      (
        await jsonRequest("/auth/pair", {
          method: "POST",
          token: BOOTSTRAP_SECRET,
          body: { role: "SUPERADMIN" },
        })
      ).status,
    ).toBe(400);

    expect(
      (
        await jsonRequest("/auth/redeem", {
          method: "POST",
          body: { code: "SHORT", device_name: "node" },
        })
      ).status,
    ).toBe(400);

    expect(
      (
        await jsonRequest("/auth/redeem", {
          method: "POST",
          body: { code: "ABCD-2345", device_name: "   " },
        })
      ).status,
    ).toBe(400);
  });

  it("rate limits POST /auth/redeem per IP and enforces AUTH_LIMITER with 429", async () => {
    const throttledIp = "203.0.113.50";
    const otherIp = "203.0.113.51";

    for (let i = 0; i < 10; i++) {
      const res = await jsonRequest("/auth/redeem", {
        method: "POST",
        ip: throttledIp,
        body: { code: "ZZZZ-9999", device_name: `probe-${i}` },
      });
      expect(res.status).toBe(401);
    }

    const limitedRes = await jsonRequest("/auth/redeem", {
      method: "POST",
      ip: throttledIp,
      body: { code: "ZZZZ-9999", device_name: "probe-over-limit" },
    });
    expect(limitedRes.status).toBe(429);
    expect(limitedRes.headers.get("Retry-After")).toBe("60");

    // Different IP is unaffected
    const otherIpRes = await jsonRequest("/auth/redeem", {
      method: "POST",
      ip: otherIp,
      body: { code: "ZZZZ-9999", device_name: "other-client" },
    });
    expect(otherIpRes.status).toBe(401);

    // Verify AUTH_LIMITER blocks requests before D1 lookup when limit is exceeded
    const deniedLimiter: RateLimit = {
      limit: async () => ({ success: false }),
    };

    const limitedHealthRes = await app.fetch(
      new Request("http://example.com/health", {
        headers: { "CF-Connecting-IP": "203.0.113.99" },
      }),
      { ...env, AUTH_LIMITER: deniedLimiter },
    );
    expect(limitedHealthRes.status).toBe(429);
    expect(limitedHealthRes.headers.get("Retry-After")).toBe("60");

    const limitedAuthRes = await app.fetch(
      new Request("http://example.com/auth/me", {
        headers: {
          Authorization: "Bearer rm_live_anything",
          "CF-Connecting-IP": "203.0.113.99",
        },
      }),
      { ...env, AUTH_LIMITER: deniedLimiter },
    );
    expect(limitedAuthRes.status).toBe(429);
    expect(limitedAuthRes.headers.get("Retry-After")).toBe("60");
  });

  it("throttles auth_tokens.last_used_at updates to > 60s intervals", async () => {
    const pairRes = await jsonRequest("/auth/pair", {
      method: "POST",
      token: BOOTSTRAP_SECRET,
      body: { role: "ADMIN", label: "throttle-admin" },
    });
    const { code } = (await pairRes.json()) as { code: string };
    const redeemRes = await jsonRequest("/auth/redeem", {
      method: "POST",
      body: { code, device_name: "throttle-admin" },
    });
    const { id, token } = (await redeemRes.json()) as { id: string; token: string };

    const recentTs = Math.floor(Date.now() / 1000) - 10;
    await env.DB.prepare("UPDATE auth_tokens SET last_used_at = ? WHERE id = ?")
      .bind(recentTs, id)
      .run();

    const withinWindowRes = await jsonRequest("/auth/me", { token });
    expect(withinWindowRes.status).toBe(200);
    const afterRecent = await env.DB.prepare(
      "SELECT last_used_at FROM auth_tokens WHERE id = ?",
    )
      .bind(id)
      .first<{ last_used_at: number | null }>();
    expect(afterRecent?.last_used_at).toBe(recentTs);

    const staleTs = Math.floor(Date.now() / 1000) - 120;
    await env.DB.prepare("UPDATE auth_tokens SET last_used_at = ? WHERE id = ?")
      .bind(staleTs, id)
      .run();

    const afterStaleRes = await jsonRequest("/auth/me", { token });
    expect(afterStaleRes.status).toBe(200);
    const afterStale = await env.DB.prepare(
      "SELECT last_used_at FROM auth_tokens WHERE id = ?",
    )
      .bind(id)
      .first<{ last_used_at: number | null }>();
    expect(afterStale?.last_used_at).toBeGreaterThan(staleTs);
  });

  it("paginates GET /auth/tokens", async () => {
    const pairRes = await jsonRequest("/auth/pair", {
      method: "POST",
      token: BOOTSTRAP_SECRET,
      body: { role: "ADMIN", label: "tok-admin" },
    });
    const { code } = (await pairRes.json()) as { code: string };
    const redeemRes = await jsonRequest("/auth/redeem", {
      method: "POST",
      body: { code, device_name: "tok-admin" },
    });
    const { token: adminToken } = (await redeemRes.json()) as { token: string };
    await env.DB.batch([
      env.DB.prepare(
        "INSERT INTO auth_tokens (id, name, role, token_hash, created_at) VALUES ('t-1', 'one', 'WORKER', 'h1', 1001)",
      ),
      env.DB.prepare(
        "INSERT INTO auth_tokens (id, name, role, token_hash, created_at) VALUES ('t-2', 'two', 'WORKER', 'h2', 1002)",
      ),
      env.DB.prepare(
        "INSERT INTO auth_tokens (id, name, role, token_hash, created_at) VALUES ('t-3', 'three', 'WORKER', 'h3', 1003)",
      ),
    ]);

    const res = await jsonRequest("/auth/tokens?page=1&limit=2", { token: adminToken });
    expect(res.status).toBe(200);
    const body = (await res.json()) as {
      tokens: Array<{ id: string }>;
      pagination: {
        page: number;
        limit: number;
        total: number;
        total_pages: number;
        has_next: boolean;
        has_prev: boolean;
      };
    };
    expect(body.tokens).toHaveLength(2);
    expect(body.pagination).toEqual({
      page: 1,
      limit: 2,
      total: 4,
      total_pages: 2,
      has_next: true,
      has_prev: false,
    });
  });
});
