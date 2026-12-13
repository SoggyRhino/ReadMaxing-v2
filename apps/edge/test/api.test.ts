import { exports } from "cloudflare:workers";
import { describe, expect, it } from "vitest";

describe("readmaxing-edge API worker", () => {
  it("returns ok from GET /health", async () => {
    const res = await exports.default.fetch("http://example.com/health");
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({
      ok: true,
      service: "readmaxing-edge",
    });
  });

  it("returns 404 JSON for unknown routes", async () => {
    const res = await exports.default.fetch("http://example.com/does-not-exist");
    expect(res.status).toBe(404);
    expect(await res.json()).toEqual({
      error: "Not Found",
      path: "/does-not-exist",
    });
  });
});
