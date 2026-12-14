import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";

const BOOTSTRAP_SECRET = "rm_boot_test_bootstrap_secret_value_32chars";

async function issueToken(
  role: "ADMIN" | "WORKER",
  deviceName: string,
  authBearer: string,
  ip: string,
): Promise<string> {
  const pairRes = await exports.default.fetch("http://example.com/auth/pair", {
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

  const redeemRes = await exports.default.fetch("http://example.com/auth/redeem", {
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

describe("pipeline stages API", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await env.DB.prepare("DELETE FROM regex_stages").run();
    await env.DB.prepare("DELETE FROM auth_tokens").run();
    await env.DB.prepare("DELETE FROM pairing_codes").run();

    adminToken = await issueToken("ADMIN", "stages-admin", BOOTSTRAP_SECRET, "198.51.100.70");
    workerToken = await issueToken("WORKER", "stages-worker", adminToken, "198.51.100.71");
  });

  it("creates and lists regex stages with multiple pattern/replacement rules", async () => {
    const createRes = await exports.default.fetch("http://example.com/stages/regex", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.72",
      },
      body: JSON.stringify({
        name: "Clean webnovel formatting",
        rules: [
          { pattern: "\\[TL:.*?\\]", replacement: "" },
          { pattern: "Chapter (\\d+):\\s*(.+)", replacement: "Chapter $1 - $2", flags: "mi" },
        ],
      }),
    });

    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as {
      id: string;
      name: string;
      rules: Array<{ pattern: string; replacement: string; flags: string }>;
      created_at: number;
    };
    expect(created.id).toBeTruthy();
    expect(created.name).toBe("Clean webnovel formatting");
    expect(created.rules).toEqual([
      { pattern: "\\[TL:.*?\\]", replacement: "", flags: "m" },
      { pattern: "Chapter (\\d+):\\s*(.+)", replacement: "Chapter $1 - $2", flags: "mi" },
    ]);

    const listRes = await exports.default.fetch("http://example.com/stages/regex", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.72",
      },
    });
    expect(listRes.status).toBe(200);
    const listBody = (await listRes.json()) as {
      stages: Array<{ id: string; name: string; rules: unknown[] }>;
      pagination: { total: number };
    };
    expect(listBody.stages).toHaveLength(1);
    expect(listBody.stages[0].id).toBe(created.id);
    expect(listBody.stages[0].rules).toHaveLength(2);
    expect(listBody.pagination.total).toBe(1);
  });

  it("blocks WORKER tokens from creating regex stages and validates rules", async () => {
    const forbiddenRes = await exports.default.fetch("http://example.com/stages/regex", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.73",
      },
      body: JSON.stringify({
        name: "Blocked",
        rules: [{ pattern: "foo", replacement: "bar" }],
      }),
    });
    expect(forbiddenRes.status).toBe(403);

    const post = (payload: unknown) =>
      exports.default.fetch("http://example.com/stages/regex", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.73",
        },
        body: JSON.stringify(payload),
      });

    expect((await post({ name: "", rules: [{ pattern: "a", replacement: "b" }] })).status).toBe(400);
    expect((await post({ name: "Empty rules", rules: [] })).status).toBe(400);
    expect((await post({ name: "Empty pattern", rules: [{ pattern: "", replacement: "" }] })).status).toBe(400);
    expect((await post({ name: "Missing replacement", rules: [{ pattern: "a" }] })).status).toBe(400);
  });

  it("lists stages via GET /stages with type metadata", async () => {
    await env.DB.prepare(
      `INSERT INTO regex_stages (id, name, rules_json, created_at)
       VALUES (?, ?, ?, ?)`,
    )
      .bind(
        "stage-regex-1",
        "Strip footnotes",
        JSON.stringify([{ pattern: "\\[\\d+\\]", replacement: "", flags: "gm" }]),
        1000,
      )
      .run();

    const listRes = await exports.default.fetch("http://example.com/stages", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.74",
      },
    });
    expect(listRes.status).toBe(200);
    const body = (await listRes.json()) as {
      stages: Array<Record<string, unknown>>;
      pagination: { total: number };
    };
    expect(body.pagination.total).toBe(1);
    expect(body.stages[0]).toMatchObject({
      id: "stage-regex-1",
      type: "REGEX",
      name: "Strip footnotes",
      rules: [{ pattern: "\\[\\d+\\]", replacement: "", flags: "gm" }],
    });
  });
});
