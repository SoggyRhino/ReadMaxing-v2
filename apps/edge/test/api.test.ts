import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";
import { app, PUBLIC_ROUTES } from "../workers/api/api";

const BOOTSTRAP_SECRET = "rm_boot_test_bootstrap_secret_value_32chars";

describe("readmaxing-edge API worker", () => {
  beforeEach(async () => {
    await env.DB.prepare("DELETE FROM auth_tokens").run();
    await env.DB.prepare("DELETE FROM pairing_codes").run();
  });

  it("returns ok from GET /health without auth", async () => {
    const res = await exports.default.fetch("http://example.com/health", {
      headers: { "CF-Connecting-IP": "198.51.100.1" },
    });
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({
      ok: true,
      service: "readmaxing-edge",
    });
  });

  it("denies unknown routes by default without auth and returns 404 when authenticated", async () => {
    const unauthRes = await exports.default.fetch("http://example.com/does-not-exist", {
      headers: { "CF-Connecting-IP": "198.51.100.2" },
    });
    expect(unauthRes.status).toBe(401);

    // Bootstrap cannot access non-bootstrap routes
    const bootstrapRes = await exports.default.fetch("http://example.com/does-not-exist", {
      headers: {
        Authorization: `Bearer ${BOOTSTRAP_SECRET}`,
        "CF-Connecting-IP": "198.51.100.2",
      },
    });
    expect(bootstrapRes.status).toBe(401);

    // Pair an ADMIN token and verify authenticated unknown route returns 404
    const pairRes = await exports.default.fetch("http://example.com/auth/pair", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${BOOTSTRAP_SECRET}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.2",
      },
      body: JSON.stringify({ role: "ADMIN" }),
    });
    const { code } = (await pairRes.json()) as { code: string };

    const redeemRes = await exports.default.fetch("http://example.com/auth/redeem", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.2",
      },
      body: JSON.stringify({ code, device_name: "api-test-admin" }),
    });
    const { token } = (await redeemRes.json()) as { token: string };

    const authedNotFoundRes = await exports.default.fetch("http://example.com/does-not-exist", {
      headers: {
        Authorization: `Bearer ${token}`,
        "CF-Connecting-IP": "198.51.100.2",
      },
    });
    expect(authedNotFoundRes.status).toBe(404);
    expect(await authedNotFoundRes.json()).toEqual({
      error: "Not Found",
      path: "/does-not-exist",
    });
  });

  it("enforces authentication on every registered non-public route", async () => {
    const seen = new Set<string>();
    const nonPublicRoutes: Array<{ method: string; path: string }> = [];

    for (const route of app.routes) {
      if (route.method === "ALL" || route.path.includes("*")) continue;
      const key = `${route.method.toUpperCase()} ${route.path}`;
      if (seen.has(key)) continue;
      seen.add(key);
      if (!PUBLIC_ROUTES.has(key)) {
        nonPublicRoutes.push({ method: route.method.toUpperCase(), path: route.path });
      }
    }

    expect(nonPublicRoutes.length).toBeGreaterThan(0);

    for (const route of nonPublicRoutes) {
      const res = await exports.default.fetch(`http://example.com${route.path}`, {
        method: route.method,
        headers: { "CF-Connecting-IP": "198.51.100.3" },
      });
      expect(res.status, `Expected 401 on unauthenticated ${route.method} ${route.path}`).toBe(401);
    }
  });

  it("returns 400 with a JSON error string on malformed JSON bodies", async () => {
    const res = await exports.default.fetch("http://example.com/auth/redeem", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.4",
      },
      body: "{not valid json",
    });
    expect(res.status).toBe(400);
    expect(await res.json()).toEqual({ error: "Invalid JSON body" });
  });

  it("responds to CORS preflight OPTIONS requests without auth and sets CORS headers", async () => {
    const preflightRes = await exports.default.fetch("http://example.com/novels", {
      method: "OPTIONS",
      headers: {
        Origin: "https://app.example.com",
        "Access-Control-Request-Method": "GET",
        "Access-Control-Request-Headers": "Authorization",
        "CF-Connecting-IP": "198.51.100.5",
      },
    });
    expect(preflightRes.status).toBe(204);
    expect(preflightRes.headers.get("access-control-allow-origin")).toBe("*");
    expect(preflightRes.headers.get("access-control-allow-headers")).toContain("Authorization");

    const healthRes = await exports.default.fetch("http://example.com/health", {
      headers: {
        Origin: "https://app.example.com",
        "CF-Connecting-IP": "198.51.100.5",
      },
    });
    expect(healthRes.status).toBe(200);
    expect(healthRes.headers.get("access-control-allow-origin")).toBe("*");
  });
});
