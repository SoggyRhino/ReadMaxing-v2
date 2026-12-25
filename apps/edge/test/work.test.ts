import { env } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { app } from "../workers/api/api";
import { BOOTSTRAP_SECRET, issueToken, resetDatabase } from "./helpers";

const QUEUE_ENV_OVERRIDES = {
  CF_ACCOUNT_ID: "acct-123",
  CF_QUEUE_ID: "queue-456",
  CF_QUEUE_API_TOKEN: "cf-queue-token-secret",
};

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
    await resetDatabase();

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

  it("lists, filters, and paginates failures via GET /work/failures even without queue proxy config", async () => {
    await seedNovelAndPipeline();
    await env.DB.batch([
      env.DB.prepare(
        "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('novel-2', 'Second Novel', NULL, NULL, 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('ch-2-1', 'novel-2', 1, 'Intro', 'Text', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO pipelines (id, name, description, created_at) VALUES ('pipe-2', 'TTS Pipe', NULL, 1000)",
      ),
      env.DB.prepare(
        `INSERT INTO chapter_failures (id, novel_id, pipeline_id, chapter_number, failed_stage_type, failed_step_order, error_message, attempt_count, created_at)
         VALUES ('fail-1', 'novel-1', 'pipe-1', 1, 'REGEX', 1, 'Bad regex', 3, 1001)`,
      ),
      env.DB.prepare(
        `INSERT INTO chapter_failures (id, novel_id, pipeline_id, chapter_number, failed_stage_type, failed_step_order, error_message, attempt_count, created_at)
         VALUES ('fail-2', 'novel-1', 'pipe-2', 2, 'TTS', 2, 'OOM', 3, 1002)`,
      ),
      env.DB.prepare(
        `INSERT INTO chapter_failures (id, novel_id, pipeline_id, chapter_number, failed_stage_type, failed_step_order, error_message, attempt_count, created_at)
         VALUES ('fail-3', 'novel-2', 'pipe-1', 1, 'AI', 1, 'Rate limit', 3, 1003)`,
      ),
    ]);

    // Unfiltered, paginated (no CF_QUEUE_* env overrides passed)
    const page1Res = await app.fetch(
      new Request("https://example.com/work/failures?page=1&limit=2", {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.117",
        },
      }),
      env,
    );
    expect(page1Res.status).toBe(200);
    const page1 = (await page1Res.json()) as {
      failures: Array<{
        id: string;
        novel_title: string;
        pipeline_name: string;
        chapter_title: string | null;
      }>;
      pagination: { total: number; total_pages: number; has_next: boolean; has_prev: boolean };
    };
    expect(page1.failures.map((f) => f.id)).toEqual(["fail-3", "fail-2"]);
    expect(page1.failures[0]).toMatchObject({
      novel_title: "Second Novel",
      pipeline_name: "Regex Pipe",
      chapter_title: "Intro",
    });
    expect(page1.pagination).toEqual({
      page: 1,
      limit: 2,
      total: 3,
      total_pages: 2,
      has_next: true,
      has_prev: false,
    });

    // Filtered by novel_id and pipeline_id
    const filteredRes = await app.fetch(
      new Request("https://example.com/work/failures?novel_id=novel-1&pipeline_id=pipe-1", {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.117",
        },
      }),
      env,
    );
    expect(filteredRes.status).toBe(200);
    const filtered = (await filteredRes.json()) as { failures: Array<{ id: string }> };
    expect(filtered.failures.map((f) => f.id)).toEqual(["fail-1"]);
  });

  it("clears failures via DELETE /work/failures and DELETE /work/failures/:id, cascading receipts and supporting trigger", async () => {
    await seedNovelAndPipeline();
    const nowSec = Math.floor(Date.now() / 1000);
    await env.DB.batch([
      env.DB.prepare(
        `INSERT INTO chapter_failures (id, novel_id, pipeline_id, chapter_number, failed_stage_type, failed_step_order, error_message, attempt_count, created_at)
         VALUES ('fail-1', 'novel-1', 'pipe-1', 1, 'REGEX', 1, 'Err 1', 3, 1001)`,
      ),
      env.DB.prepare(
        `INSERT INTO chapter_failures (id, novel_id, pipeline_id, chapter_number, failed_stage_type, failed_step_order, error_message, attempt_count, created_at)
         VALUES ('fail-2', 'novel-1', 'pipe-1', 2, 'REGEX', 1, 'Err 2', 3, 1002)`,
      ),
      env.DB.prepare(
        `INSERT INTO chapter_receipts (novel_id, pipeline_id, chapter_number, audio_id, failure_id, completed_at)
         VALUES ('novel-1', 'pipe-1', 1, NULL, 'fail-1', 1001)`,
      ),
      env.DB.prepare(
        `INSERT INTO chapter_receipts (novel_id, pipeline_id, chapter_number, audio_id, failure_id, completed_at)
         VALUES ('novel-1', 'pipe-1', 2, NULL, 'fail-2', 1002)`,
      ),
      // Active dispatch for chapter 3 has NO failure -> must NOT be deleted
      env.DB.prepare(
        "INSERT INTO chapter_dispatches (novel_id, pipeline_id, chapter_number, dispatched_at) VALUES ('novel-1', 'pipe-1', 3, ?)",
      ).bind(nowSec),
      // Stale dispatch for failed chapter 1 -> SHOULD be deleted
      env.DB.prepare(
        "INSERT INTO chapter_dispatches (novel_id, pipeline_id, chapter_number, dispatched_at) VALUES ('novel-1', 'pipe-1', 1, ?)",
      ).bind(nowSec),
      env.DB.prepare(
        `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
         VALUES ('cur-1', 'novel-1', 'pipe-1', 'ACTIVE', 0, 1, 0, 1, 2, ?, ?)`,
      ).bind(nowSec, nowSec),
    ]);

    // WORKER blocked
    expect(
      (
        await app.fetch(
          new Request("https://example.com/work/failures?novel_id=novel-1", {
            method: "DELETE",
            headers: {
              Authorization: `Bearer ${workerToken}`,
              "CF-Connecting-IP": "198.51.100.118",
            },
          }),
          env,
        )
      ).status,
    ).toBe(403);

    expect(
      (
        await app.fetch(
          new Request("https://example.com/work/failures/fail-1", {
            method: "DELETE",
            headers: {
              Authorization: `Bearer ${workerToken}`,
              "CF-Connecting-IP": "198.51.100.118",
            },
          }),
          env,
        )
      ).status,
    ).toBe(403);

    // Filter required on bulk DELETE
    expect(
      (
        await app.fetch(
          new Request("https://example.com/work/failures", {
            method: "DELETE",
            headers: {
              Authorization: `Bearer ${adminToken}`,
              "CF-Connecting-IP": "198.51.100.118",
            },
          }),
          env,
        )
      ).status,
    ).toBe(400);

    // Missing ID -> 404
    expect(
      (
        await app.fetch(
          new Request("https://example.com/work/failures/no-such-id", {
            method: "DELETE",
            headers: {
              Authorization: `Bearer ${adminToken}`,
              "CF-Connecting-IP": "198.51.100.118",
            },
          }),
          env,
        )
      ).status,
    ).toBe(404);

    // Delete single failure with trigger=true -> cascades receipt, clears ch 1 dispatch, re-dispatches ch 1
    const singleDelRes = await app.fetch(
      new Request("https://example.com/work/failures/fail-1?trigger=true", {
        method: "DELETE",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.118",
        },
      }),
      env,
    );
    expect(singleDelRes.status).toBe(200);
    const singleDelBody = (await singleDelRes.json()) as {
      deleted: boolean;
      id: string;
      chapter_number: number;
      feed: { dispatched: Array<{ chapter_number: number }> };
    };
    expect(singleDelBody.deleted).toBe(true);
    expect(singleDelBody.id).toBe("fail-1");
    expect(singleDelBody.chapter_number).toBe(1);
    expect(singleDelBody.feed.dispatched.map((m) => m.chapter_number)).toEqual([1]);

    // Verify receipt for ch 1 cascaded, ch 2 still present, ch 3 dispatch untouched
    const receiptsAfterSingle = await env.DB.prepare(
      "SELECT chapter_number FROM chapter_receipts ORDER BY chapter_number ASC",
    ).all<{ chapter_number: number }>();
    expect(receiptsAfterSingle.results.map((r) => r.chapter_number)).toEqual([2]);

    const ch3Dispatch = await env.DB.prepare(
      "SELECT chapter_number FROM chapter_dispatches WHERE chapter_number = 3",
    ).first<{ chapter_number: number }>();
    expect(ch3Dispatch?.chapter_number).toBe(3);

    // Bulk DELETE remaining failure by novel_id + pipeline_id
    const bulkDelRes = await app.fetch(
      new Request("https://example.com/work/failures?novel_id=novel-1&pipeline_id=pipe-1", {
        method: "DELETE",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.118",
        },
      }),
      env,
    );
    expect(bulkDelRes.status).toBe(200);
    expect(await bulkDelRes.json()).toEqual({
      deleted: 1,
      novel_id: "novel-1",
      pipeline_id: "pipe-1",
      chapter_number: null,
      feed: null,
    });

    const [failuresLeft, receiptsLeft, ch3AfterBulk] = await env.DB.batch([
      env.DB.prepare("SELECT id FROM chapter_failures"),
      env.DB.prepare("SELECT chapter_number FROM chapter_receipts"),
      env.DB.prepare("SELECT chapter_number FROM chapter_dispatches WHERE chapter_number = 3"),
    ]);
    expect(failuresLeft.results).toHaveLength(0);
    expect(receiptsLeft.results).toHaveLength(0);
    expect(ch3AfterBulk.results).toHaveLength(1);
  });

  it("returns 200 persisted=true acked=false when queue ack fails after D1 commit (EDGE-01)", async () => {
    await seedNovelAndPipeline();

    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(JSON.stringify({ success: false, errors: [{ message: "queue down" }] }), {
        status: 502,
        headers: { "Content-Type": "application/json" },
      }),
    );

    const completeRes = await app.fetch(
      new Request("https://example.com/work/complete", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.119",
        },
        body: JSON.stringify({
          lease_id: "lease-ack-fail",
          novel_id: "novel-1",
          pipeline_id: "pipe-1",
          chapter_number: 1,
        }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(completeRes.status).toBe(200);
    const body = (await completeRes.json()) as {
      persisted: boolean;
      acked: boolean;
      ack_error?: string;
    };
    expect(body.persisted).toBe(true);
    expect(body.acked).toBe(false);
    expect(body.ack_error).toContain("queue down");

    const receipt = await env.DB.prepare(
      "SELECT chapter_number FROM chapter_receipts WHERE novel_id = 'novel-1' AND pipeline_id = 'pipe-1' AND chapter_number = 1",
    ).first<{ chapter_number: number }>();
    expect(receipt?.chapter_number).toBe(1);
  });
});
