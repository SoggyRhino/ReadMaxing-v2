import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { app } from "../workers/api/api";

const BOOTSTRAP_SECRET = "rm_boot_test_bootstrap_secret_value_32chars";
const QUEUE_ENV_OVERRIDES = {
  CF_ACCOUNT_ID: "acct-123",
  CF_QUEUE_ID: "queue-456",
  CF_QUEUE_API_TOKEN: "cf-queue-token-secret",
};

async function issueToken(
  role: "ADMIN" | "WORKER",
  deviceName: string,
  authBearer: string,
  ip: string,
): Promise<string> {
  const pairRes = await exports.default.fetch("https://example.com/auth/pair", {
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

  const redeemRes = await exports.default.fetch("https://example.com/auth/redeem", {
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

async function seedNovelAndPipeline() {
  await env.DB.prepare(
    "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES (?, ?, ?, NULL, 1000)",
  )
    .bind("novel-1", "Test Novel", "Author")
    .run();

  for (let ch = 1; ch <= 3; ch++) {
    await env.DB.prepare(
      "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES (?, ?, ?, ?, ?, 1000)",
    )
      .bind(`ch-${ch}`, "novel-1", ch, `Chapter ${ch}`, `Raw text ${ch}`)
      .run();
  }

  await env.DB.prepare(
    "INSERT INTO pipelines (id, name, description, created_at) VALUES (?, ?, NULL, 1000)",
  )
    .bind("pipe-1", "Regex Pipe")
    .run();
}

describe("work pull/complete/fail proxy API", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await env.DB.prepare("DELETE FROM chapter_dispatches").run();
    await env.DB.prepare("DELETE FROM chapter_receipts").run();
    await env.DB.prepare("DELETE FROM chapter_failures").run();
    await env.DB.prepare("DELETE FROM novel_cursors").run();
    await env.DB.prepare("DELETE FROM pipeline_steps").run();
    await env.DB.prepare("DELETE FROM pipelines").run();
    await env.DB.prepare("DELETE FROM chapters").run();
    await env.DB.prepare("DELETE FROM novels").run();
    await env.DB.prepare("DELETE FROM auth_tokens").run();
    await env.DB.prepare("DELETE FROM pairing_codes").run();

    adminToken = await issueToken("ADMIN", "work-admin", BOOTSTRAP_SECRET, "198.51.100.110");
    workerToken = await issueToken("WORKER", "work-node", adminToken, "198.51.100.111");
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("returns 503 on all /work endpoints when queue pull secrets are not configured", async () => {
    for (const path of ["/work/pull", "/work/complete", "/work/fail"]) {
      const res = await app.fetch(
        new Request(`https://example.com${path}`, {
          method: "POST",
          headers: {
            Authorization: `Bearer ${workerToken}`,
            "CF-Connecting-IP": "198.51.100.112",
          },
        }),
        env,
      );
      expect(res.status, `Expected 503 on ${path}`).toBe(503);
    }
  });

  it("allows empty body on POST /work/pull even with JSON Content-Type and rejects invalid payloads", async () => {
    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          success: true,
          errors: [],
          result: { message_backlog_count: 0, messages: [] },
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      ),
    );

    const emptyJsonRes = await app.fetch(
      new Request("https://example.com/work/pull", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.112",
        },
        body: "",
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(emptyJsonRes.status).toBe(200);

    const badBatchRes = await app.fetch(
      new Request("https://example.com/work/pull", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.112",
        },
        body: JSON.stringify({ batch_size: 99 }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(badBatchRes.status).toBe(400);
    const badBatchBody = (await badBatchRes.json()) as { error: string };
    expect(typeof badBatchBody.error).toBe("string");
  });

  it("proxies POST /work/pull and normalizes JSON string bodies", async () => {
    const fetchSpy = vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          success: true,
          errors: [],
          result: {
            message_backlog_count: 7,
            messages: [
              {
                id: "msg-1",
                lease_id: "lease-abc",
                attempts: 1,
                timestamp_ms: 1700000000000,
                body: JSON.stringify({
                  novel_id: "novel-1",
                  pipeline_id: "pipe-1",
                  chapter_number: 1,
                }),
              },
            ],
          },
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      ),
    );

    const res = await app.fetch(
      new Request("https://example.com/work/pull", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.113",
        },
        body: JSON.stringify({ batch_size: 2, visibility_timeout_ms: 60_000 }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );

    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({
      message_backlog_count: 7,
      messages: [
        {
          id: "msg-1",
          lease_id: "lease-abc",
          attempts: 1,
          timestamp_ms: 1700000000000,
          body: {
            novel_id: "novel-1",
            pipeline_id: "pipe-1",
            chapter_number: 1,
          },
        },
      ],
    });

    expect(fetchSpy).toHaveBeenCalledTimes(1);
    const [calledUrl, calledInit] = fetchSpy.mock.calls[0];
    expect(calledUrl).toBe(
      "https://api.cloudflare.com/client/v4/accounts/acct-123/queues/queue-456/messages/pull",
    );
    expect(JSON.parse(String(calledInit?.body))).toEqual({
      batch_size: 2,
      visibility_timeout_ms: 60_000,
    });
  });

  it("completes a chapter, writes idempotent receipt, prunes dispatch, acks lease, and advances cursor", async () => {
    await seedNovelAndPipeline();

    await env.DB.prepare(
      `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
       VALUES ('cur-1', 'novel-1', 'pipe-1', 'ACTIVE', 0, 1, 0, 1, 2, 1000, 1000)`,
    ).run();
    await env.DB.prepare(
      "INSERT INTO chapter_dispatches (novel_id, pipeline_id, chapter_number, dispatched_at) VALUES ('novel-1', 'pipe-1', 1, 1000)",
    ).run();

    const fetchSpy = vi.spyOn(globalThis, "fetch").mockImplementation(
      async () =>
        new Response(JSON.stringify({ success: true, errors: [], result: { ackCount: 1 } }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        }),
    );

    const completeOnce = () =>
      app.fetch(
        new Request("https://example.com/work/complete", {
          method: "POST",
          headers: {
            Authorization: `Bearer ${workerToken}`,
            "Content-Type": "application/json",
            "CF-Connecting-IP": "198.51.100.114",
          },
          body: JSON.stringify({
            lease_id: "lease-1",
            novel_id: "novel-1",
            pipeline_id: "pipe-1",
            chapter_number: 1,
          }),
        }),
        { ...env, ...QUEUE_ENV_OVERRIDES },
      );

    const res = await completeOnce();
    expect(res.status).toBe(200);
    const body = (await res.json()) as {
      receipt: { novel_id: string; pipeline_id: string; chapter_number: number };
      acked: boolean;
      feed: { seek_chapter: number; dispatched: Array<{ chapter_number: number }> };
    };
    expect(body.acked).toBe(true);
    expect(body.receipt).toMatchObject({
      novel_id: "novel-1",
      pipeline_id: "pipe-1",
      chapter_number: 1,
    });
    // Cursor seek advanced from 1 -> 2 and dispatched chapters 2, 3
    expect(body.feed.seek_chapter).toBe(2);
    expect(body.feed.dispatched.map((m) => m.chapter_number)).toEqual([2, 3]);

    // Verify ack call payload
    const [ackUrl, ackInit] = fetchSpy.mock.calls[0];
    expect(ackUrl).toBe(
      "https://api.cloudflare.com/client/v4/accounts/acct-123/queues/queue-456/messages/ack",
    );
    expect(JSON.parse(String(ackInit?.body))).toEqual({ acks: [{ lease_id: "lease-1" }] });

    // Idempotent duplicate complete succeeds without error
    const dupRes = await completeOnce();
    expect(dupRes.status).toBe(200);
  });

  it("retries transient failures and records permanent failure receipt after 3 attempts", async () => {
    await seedNovelAndPipeline();

    await env.DB.prepare(
      `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
       VALUES ('cur-1', 'novel-1', 'pipe-1', 'ACTIVE', 0, 1, 0, 1, 1, 1000, 1000)`,
    ).run();
    await env.DB.prepare(
      "INSERT INTO chapter_dispatches (novel_id, pipeline_id, chapter_number, dispatched_at) VALUES ('novel-1', 'pipe-1', 1, 1000)",
    ).run();

    const fetchSpy = vi.spyOn(globalThis, "fetch").mockImplementation(
      async () =>
        new Response(JSON.stringify({ success: true, errors: [], result: {} }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        }),
    );

    // Attempt 1 -> retry
    const retryRes = await app.fetch(
      new Request("https://example.com/work/fail", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.115",
        },
        body: JSON.stringify({
          lease_id: "lease-retry",
          novel_id: "novel-1",
          pipeline_id: "pipe-1",
          chapter_number: 1,
          error_message: "Temporary glitch",
          failed_stage_type: "REGEX",
          failed_step_order: 1,
          attempts: 1,
          retry_delay_seconds: 15,
        }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(retryRes.status).toBe(200);
    expect(await retryRes.json()).toEqual({
      action: "retried",
      acked: true,
      retry_delay_seconds: 15,
    });
    expect(JSON.parse(String(fetchSpy.mock.calls[0][1]?.body))).toEqual({
      retries: [{ lease_id: "lease-retry", delay_seconds: 15 }],
    });

    // Attempt 3 -> permanent failure receipt + ack + cursor advances to chapter 2
    const permRes = await app.fetch(
      new Request("https://example.com/work/fail", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.115",
        },
        body: JSON.stringify({
          lease_id: "lease-perm",
          novel_id: "novel-1",
          pipeline_id: "pipe-1",
          chapter_number: 1,
          error_message: "Bad regex pattern",
          failed_stage_type: "REGEX",
          failed_step_order: 1,
          attempts: 3,
        }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(permRes.status).toBe(200);
    const permBody = (await permRes.json()) as {
      action: string;
      failure_id: string;
      acked: boolean;
      feed: { seek_chapter: number; dispatched: Array<{ chapter_number: number }> };
    };
    expect(permBody.action).toBe("recorded_failure");
    expect(permBody.failure_id).toBeTruthy();
    expect(permBody.acked).toBe(true);
    expect(permBody.feed.seek_chapter).toBe(2);
    expect(permBody.feed.dispatched.map((m) => m.chapter_number)).toEqual([2]);

    const receiptRow = await env.DB.prepare(
      "SELECT failure_id FROM chapter_receipts WHERE novel_id = 'novel-1' AND pipeline_id = 'pipe-1' AND chapter_number = 1",
    ).first<{ failure_id: string | null }>();
    expect(receiptRow?.failure_id).toBe(permBody.failure_id);
  });

  it("overwrites a prior failure receipt on text-only /work/complete and accepts unknown failed_stage_type on /work/fail", async () => {
    await seedNovelAndPipeline();

    vi.spyOn(globalThis, "fetch").mockImplementation(
      async () =>
        new Response(JSON.stringify({ success: true, result: { ackCount: 1, retryCount: 0 } }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        }),
    );

    const failRes = await app.fetch(
      new Request("https://example.com/work/fail", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.116",
        },
        body: JSON.stringify({
          lease_id: "lease-unknown-stage",
          novel_id: "novel-1",
          pipeline_id: "pipe-1",
          chapter_number: 1,
          error_message: "Unsupported stage type",
          failed_stage_type: "custom_stage",
          failed_step_order: 1,
          permanent: true,
        }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(failRes.status).toBe(200);
    const failBody = (await failRes.json()) as { failure_id: string };

    const failureRow = await env.DB.prepare(
      "SELECT failed_stage_type FROM chapter_failures WHERE id = ?",
    )
      .bind(failBody.failure_id)
      .first<{ failed_stage_type: string | null }>();
    expect(failureRow?.failed_stage_type).toBe("CUSTOM_STAGE");

    const beforeReceipt = await env.DB.prepare(
      "SELECT audio_id, failure_id FROM chapter_receipts WHERE novel_id = 'novel-1' AND pipeline_id = 'pipe-1' AND chapter_number = 1",
    ).first<{ audio_id: string | null; failure_id: string | null }>();
    expect(beforeReceipt?.failure_id).toBe(failBody.failure_id);
    expect(beforeReceipt?.audio_id).toBeNull();

    const completeRes = await app.fetch(
      new Request("https://example.com/work/complete", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.116",
        },
        body: JSON.stringify({
          lease_id: "lease-text-complete",
          novel_id: "novel-1",
          pipeline_id: "pipe-1",
          chapter_number: 1,
          audio_id: null,
        }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(completeRes.status).toBe(200);

    const afterReceipt = await env.DB.prepare(
      "SELECT audio_id, failure_id FROM chapter_receipts WHERE novel_id = 'novel-1' AND pipeline_id = 'pipe-1' AND chapter_number = 1",
    ).first<{ audio_id: string | null; failure_id: string | null }>();
    expect(afterReceipt?.audio_id).toBeNull();
    expect(afterReceipt?.failure_id).toBeNull();
  });
});
