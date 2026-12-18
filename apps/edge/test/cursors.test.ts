import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";
import type { WorkQueueMessage } from "../shared/types";
import { MAX_CURSORS, runWindowFeeder } from "../shared/window-feeder";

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

async function seedNovel(id: string, title: string, chapterCount: number): Promise<void> {
  await env.DB.prepare(
    "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES (?, ?, ?, ?, ?)",
  )
    .bind(id, title, "Test Author", null, 1000)
    .run();

  for (let ch = 1; ch <= chapterCount; ch++) {
    await env.DB.prepare(
      "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES (?, ?, ?, ?, ?, ?)",
    )
      .bind(`${id}-ch-${ch}`, id, ch, `Chapter ${ch}`, `Body ${ch}`, 1000)
      .run();
  }
}

async function seedPipeline(id: string, name: string): Promise<void> {
  await env.DB.prepare(
    "INSERT INTO pipelines (id, name, description, created_at) VALUES (?, ?, ?, ?)",
  )
    .bind(id, name, null, 1000)
    .run();
}

async function seedReceipt(
  novelId: string,
  pipelineId: string,
  chapterNumber: number,
  mode: "audio" | "failure" = "audio",
): Promise<void> {
  if (mode === "failure") {
    const failureId = `fail-${novelId}-${pipelineId}-${chapterNumber}`;
    await env.DB.prepare(
      `INSERT INTO chapter_failures (id, novel_id, pipeline_id, chapter_number, error_message, attempt_count, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)`,
    )
      .bind(failureId, novelId, pipelineId, chapterNumber, "Permanent failure", 3, 2000)
      .run();
    await env.DB.prepare(
      `INSERT INTO chapter_receipts (novel_id, pipeline_id, chapter_number, audio_id, failure_id, completed_at)
       VALUES (?, ?, ?, NULL, ?, ?)`,
    )
      .bind(novelId, pipelineId, chapterNumber, failureId, 2000)
      .run();
    return;
  }

  await env.DB.prepare(
    `INSERT INTO chapter_receipts (novel_id, pipeline_id, chapter_number, audio_id, failure_id, completed_at)
     VALUES (?, ?, ?, NULL, NULL, ?)`,
  )
    .bind(novelId, pipelineId, chapterNumber, 2000)
    .run();
}

function createSpyQueue() {
  const sent: WorkQueueMessage[] = [];
  const queue = {
    async send(body: WorkQueueMessage) {
      sent.push(body);
    },
    async sendBatch(messages: Iterable<MessageSendRequest<WorkQueueMessage>>) {
      for (const item of messages) {
        sent.push(item.body);
      }
    },
    async metrics() {
      return { backlogCount: sent.length, backlogBytes: 0 };
    },
  } as unknown as Queue<WorkQueueMessage>;
  return { queue, sent };
}

describe("cursors API and sliding-window feeder", () => {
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

    adminToken = await issueToken("ADMIN", "cursor-admin", BOOTSTRAP_SECRET, "198.51.100.70");
    workerToken = await issueToken("WORKER", "cursor-worker", adminToken, "198.51.100.71");
  });

  it("supports full CRUD lifecycle, role checks, and atomic single-ACTIVE demotion", async () => {
    await seedNovel("novel-1", "Shadow Slave", 12);
    await seedNovel("novel-2", "Lord of the Mysteries", 20);
    await seedPipeline("pipe-1", "Audio Pipeline");

    // Empty list
    const emptyRes = await exports.default.fetch("http://example.com/cursors", {
      headers: { Authorization: `Bearer ${workerToken}`, "CF-Connecting-IP": "198.51.100.72" },
    });
    expect(emptyRes.status).toBe(200);
    expect(await emptyRes.json()).toEqual({
      cursors: [],
      max_cursors: MAX_CURSORS,
      default_window_size: 25,
      in_flight: 0,
    });

    // WORKER cannot mutate cursors
    const forbiddenRes = await exports.default.fetch("http://example.com/cursors", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.72",
      },
      body: JSON.stringify({ novel_id: "novel-1", pipeline_id: "pipe-1" }),
    });
    expect(forbiddenRes.status).toBe(403);

    // Create first cursor as ACTIVE (triggers immediate top-up)
    const create1Res = await exports.default.fetch("http://example.com/cursors", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.72",
      },
      body: JSON.stringify({
        novel_id: "novel-1",
        pipeline_id: "pipe-1",
        status: "ACTIVE",
        priority: 5,
        seek_chapter: 3,
        loop_to_start: true,
        auto_advance: true,
        window_size: 4,
      }),
    });
    expect(create1Res.status).toBe(201);
    const created1 = (await create1Res.json()) as {
      cursor: {
        id: string;
        status: string;
        seek_chapter: number;
        loop_to_start: boolean;
        auto_advance: boolean;
        window_size: number | null;
        in_flight_chapters: number;
        total_chapters: number;
      };
      feed: { dispatched: WorkQueueMessage[]; in_flight: number; window_size: number };
    };
    expect(created1.cursor.status).toBe("ACTIVE");
    expect(created1.cursor.seek_chapter).toBe(3);
    expect(created1.cursor.loop_to_start).toBe(true);
    expect(created1.cursor.window_size).toBe(4);
    expect(created1.cursor.in_flight_chapters).toBe(4);
    expect(created1.cursor.total_chapters).toBe(12);
    expect(created1.feed.dispatched.map((m) => m.chapter_number)).toEqual([3, 4, 5, 6]);

    // Create second cursor as ACTIVE -> demotes first to PENDING atomically
    const create2Res = await exports.default.fetch("http://example.com/cursors", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.72",
      },
      body: JSON.stringify({
        novel_id: "novel-2",
        pipeline_id: "pipe-1",
        status: "ACTIVE",
        priority: 10,
        seek_chapter: 5,
        trigger: false,
      }),
    });
    expect(create2Res.status).toBe(201);
    const created2 = (await create2Res.json()) as {
      cursor: { id: string; status: string };
      feed: null;
    };
    expect(created2.cursor.status).toBe("ACTIVE");
    expect(created2.feed).toBeNull();

    // GET /cursors orders ACTIVE first, then PENDING
    const listRes = await exports.default.fetch("http://example.com/cursors", {
      headers: { Authorization: `Bearer ${workerToken}`, "CF-Connecting-IP": "198.51.100.72" },
    });
    expect(listRes.status).toBe(200);
    const listBody = (await listRes.json()) as {
      cursors: Array<{ id: string; status: string; novel_title: string; pipeline_name: string }>;
      in_flight: number;
    };
    expect(listBody.cursors.map((c) => [c.id, c.status])).toEqual([
      [created2.cursor.id, "ACTIVE"],
      [created1.cursor.id, "PENDING"],
    ]);
    expect(listBody.cursors[0].novel_title).toBe("Lord of the Mysteries");
    expect(listBody.cursors[0].pipeline_name).toBe("Audio Pipeline");
    expect(listBody.in_flight).toBe(4);

    // GET /cursors/:id
    const singleRes = await exports.default.fetch(
      `http://example.com/cursors/${created1.cursor.id}`,
      {
        headers: { Authorization: `Bearer ${workerToken}`, "CF-Connecting-IP": "198.51.100.72" },
      },
    );
    expect(singleRes.status).toBe(200);
    const single = (await singleRes.json()) as { id: string; status: string };
    expect(single.id).toBe(created1.cursor.id);
    expect(single.status).toBe("PENDING");

    // PATCH /cursors/:id: seek + reactivate + clear window_size
    const patchRes = await exports.default.fetch(
      `http://example.com/cursors/${created1.cursor.id}`,
      {
        method: "PATCH",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.72",
        },
        body: JSON.stringify({
          status: "ACTIVE",
          seek_chapter: 10,
          window_size: null,
        }),
      },
    );
    expect(patchRes.status).toBe(200);
    const patched = (await patchRes.json()) as {
      cursor: { id: string; status: string; seek_chapter: number; window_size: number | null };
      feed: { dispatched: WorkQueueMessage[] };
    };
    expect(patched.cursor.status).toBe("ACTIVE");
    expect(patched.cursor.seek_chapter).toBe(10);
    expect(patched.cursor.window_size).toBeNull();
    // Chapters 10, 11, 12 plus wrapped 1, 2 (3..6 already dispatched, 7..9 next -> up to batch 10)
    expect(patched.feed.dispatched.map((m) => m.chapter_number)).toEqual([
      10, 11, 12, 1, 2, 7, 8, 9,
    ]);

    // Previously active cursor #2 was demoted to PENDING
    const secondAfterRes = await exports.default.fetch(
      `http://example.com/cursors/${created2.cursor.id}`,
      {
        headers: { Authorization: `Bearer ${adminToken}`, "CF-Connecting-IP": "198.51.100.72" },
      },
    );
    expect(((await secondAfterRes.json()) as { status: string }).status).toBe("PENDING");

    // POST /cursors/trigger allowed for WORKER
    const triggerRes = await exports.default.fetch("http://example.com/cursors/trigger", {
      method: "POST",
      headers: { Authorization: `Bearer ${workerToken}`, "CF-Connecting-IP": "198.51.100.72" },
    });
    expect(triggerRes.status).toBe(200);

    // DELETE /cursors/:id
    const delRes = await exports.default.fetch(`http://example.com/cursors/${created2.cursor.id}`, {
      method: "DELETE",
      headers: { Authorization: `Bearer ${adminToken}`, "CF-Connecting-IP": "198.51.100.72" },
    });
    expect(delRes.status).toBe(200);
    expect(await delRes.json()).toEqual({ deleted: true, id: created2.cursor.id });

    // Deleting again -> 404
    const delAgainRes = await exports.default.fetch(
      `http://example.com/cursors/${created2.cursor.id}`,
      {
        method: "DELETE",
        headers: { Authorization: `Bearer ${adminToken}`, "CF-Connecting-IP": "198.51.100.72" },
      },
    );
    expect(delAgainRes.status).toBe(404);
  });

  it("enforces validation, duplicate prevention, and MAX_CURSORS limit", async () => {
    await seedPipeline("pipe-1", "Pipeline 1");
    for (let i = 1; i <= MAX_CURSORS + 1; i++) {
      await seedNovel(`n-${i}`, `Novel ${i}`, 5);
    }

    const post = (payload: unknown) =>
      exports.default.fetch("http://example.com/cursors", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.73",
        },
        body: JSON.stringify(payload),
      });

    // Validation failures
    expect((await post({ novel_id: "missing", pipeline_id: "pipe-1" })).status).toBe(400);
    expect((await post({ novel_id: "n-1", pipeline_id: "missing" })).status).toBe(400);
    expect((await post({ novel_id: "n-1", pipeline_id: "pipe-1", seek_chapter: 99 })).status).toBe(
      400,
    );
    expect((await post({ novel_id: "n-1", pipeline_id: "pipe-1", priority: 5000 })).status).toBe(
      400,
    );
    expect((await post({ novel_id: "n-1", pipeline_id: "pipe-1", window_size: 0 })).status).toBe(
      400,
    );
    expect((await post({ novel_id: "n-1", pipeline_id: "pipe-1", status: "COMPLETED" })).status).toBe(
      400,
    );

    // Create MAX_CURSORS entries
    for (let i = 1; i <= MAX_CURSORS; i++) {
      const res = await post({
        novel_id: `n-${i}`,
        pipeline_id: "pipe-1",
        status: "PENDING",
      });
      expect(res.status).toBe(201);
    }

    // Duplicate (novel_id, pipeline_id) -> 409
    const dupRes = await post({ novel_id: "n-1", pipeline_id: "pipe-1", status: "PENDING" });
    expect(dupRes.status).toBe(409);

    // Exceeding MAX_CURSORS -> 409
    const capRes = await post({
      novel_id: `n-${MAX_CURSORS + 1}`,
      pipeline_id: "pipe-1",
      status: "PENDING",
    });
    expect(capRes.status).toBe(409);
  });

  it("re-opens a COMPLETED cursor to PENDING when seek_chapter is updated via PATCH", async () => {
    await seedNovel("novel-1", "Reopen Book", 5);
    await seedPipeline("pipe-1", "Pipe");

    await env.DB.prepare(
      `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
       VALUES (?, ?, ?, 'COMPLETED', 0, 5, 0, 1, NULL, 1000, 1000)`,
    )
      .bind("cur-completed", "novel-1", "pipe-1")
      .run();

    const res = await exports.default.fetch("http://example.com/cursors/cur-completed", {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.74",
      },
      body: JSON.stringify({ seek_chapter: 2 }),
    });
    expect(res.status).toBe(200);
    const body = (await res.json()) as { cursor: { status: string; seek_chapter: number } };
    expect(body.cursor.status).toBe("PENDING");
    expect(body.cursor.seek_chapter).toBe(2);
  });

  it("advances seek past audio & failure receipts, respects loop_to_start, and auto-promotes by priority", async () => {
    await seedNovel("n1", "Book One", 5);
    await seedNovel("n2", "Book Two", 4);
    await seedNovel("n3", "Book Three", 4);
    await seedPipeline("p1", "Pipe");

    // n1 starts at seek=4, loop_to_start=false, auto_advance=true
    await env.DB.prepare(
      `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
       VALUES
         ('c1', 'n1', 'p1', 'ACTIVE',  0, 4, 0, 1, 3, 1000, 1000),
         ('c2', 'n2', 'p1', 'PENDING', 5, 1, 0, 1, NULL, 1001, 1001),
         ('c3', 'n3', 'p1', 'PENDING', 20, 1, 0, 0, NULL, 1002, 1002)`,
    ).run();

    const { queue, sent } = createSpyQueue();

    // Tick 1: dispatches n1 chapters 4, 5
    const r1 = await runWindowFeeder(env.DB, queue, { maxInFlight: 10, dispatchBatchSize: 2 });
    expect(r1.dispatched.map((m) => [m.novel_id, m.chapter_number])).toEqual([
      ["n1", 4],
      ["n1", 5],
    ]);
    expect(r1.in_flight).toBe(2);

    // Tick 2 before receipts: nothing double-enqueued
    const r2 = await runWindowFeeder(env.DB, queue, { maxInFlight: 10, dispatchBatchSize: 2 });
    expect(r2.dispatched).toEqual([]);

    // Chapter 4 succeeds (audio), chapter 5 permanently fails -> both advance seek!
    await seedReceipt("n1", "p1", 4, "audio");
    await seedReceipt("n1", "p1", 5, "failure");

    // Tick 3: n1 completes (loop_to_start=0 so 1..3 skipped), promotes highest-priority PENDING (c3, priority 20)
    const r3 = await runWindowFeeder(env.DB, queue, { maxInFlight: 10, dispatchBatchSize: 2 });
    expect(r3.promoted_cursor_id).toBe("c3");
    expect(r3.active_cursor_id).toBe("c3");
    expect(r3.dispatched.map((m) => [m.novel_id, m.chapter_number])).toEqual([
      ["n3", 1],
      ["n3", 2],
    ]);
    expect(r3.in_flight).toBe(2);

    const c1Row = await env.DB.prepare("SELECT status FROM novel_cursors WHERE id = 'c1'").first<{
      status: string;
    }>();
    expect(c1Row?.status).toBe("COMPLETED");

    // Finish all chapters of n3 -> c3 has auto_advance=0 so c2 is NOT promoted
    for (let ch = 1; ch <= 4; ch++) {
      await seedReceipt("n3", "p1", ch, "audio");
    }
    const r4 = await runWindowFeeder(env.DB, queue, { maxInFlight: 10, dispatchBatchSize: 2 });
    expect(r4.active_cursor_id).toBe("c3");
    expect(r4.active_cursor_status).toBe("COMPLETED");
    expect(r4.promoted_cursor_id).toBeNull();
    expect(r4.dispatched).toEqual([]);

    const c2Row = await env.DB.prepare("SELECT status FROM novel_cursors WHERE id = 'c2'").first<{
      status: string;
    }>();
    expect(c2Row?.status).toBe("PENDING");
    expect(sent.length).toBe(4);
  });

  it("wraps around to chapter 1 when loop_to_start is true and supports window_size > MAX_IN_FLIGHT", async () => {
    await seedNovel("loop-novel", "Loop Book", 40);
    await seedPipeline("fast-regex", "Regex Only");

    // Custom window_size = 35 > default maxInFlight = 25, starting at chapter 30 with loop_to_start = 1
    await env.DB.prepare(
      `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
       VALUES ('c-loop', 'loop-novel', 'fast-regex', 'ACTIVE', 0, 30, 1, 1, 35, 1000, 1000)`,
    ).run();

    const { queue } = createSpyQueue();

    // Dispatches 30..40 (11 chapters) + wraps to 1..24 (24 chapters) = 35 total in one batch
    const r1 = await runWindowFeeder(env.DB, queue, { maxInFlight: 25, dispatchBatchSize: 10 });
    expect(r1.window_size).toBe(35);
    expect(r1.dispatched.length).toBe(35);
    expect(r1.dispatched.slice(0, 11).map((m) => m.chapter_number)).toEqual([
      30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40,
    ]);
    expect(r1.dispatched.slice(11).map((m) => m.chapter_number)).toEqual(
      Array.from({ length: 24 }, (_, i) => i + 1),
    );

    // Receipt chapters 30..40 -> seek wraps to 1, and remaining 25..29 get dispatched
    for (let ch = 30; ch <= 40; ch++) {
      await seedReceipt("loop-novel", "fast-regex", ch, "audio");
    }
    const r2 = await runWindowFeeder(env.DB, queue, { maxInFlight: 25, dispatchBatchSize: 10 });
    expect(r2.seek_chapter).toBe(1);
    expect(r2.dispatched.map((m) => m.chapter_number)).toEqual([25, 26, 27, 28, 29]);

    // Receipt chapters 1..29 -> all 40 receipted -> COMPLETED
    for (let ch = 1; ch <= 29; ch++) {
      await seedReceipt("loop-novel", "fast-regex", ch, "audio");
    }
    const r3 = await runWindowFeeder(env.DB, queue, { maxInFlight: 25, dispatchBatchSize: 10 });
    expect(r3.active_cursor_status).toBe("COMPLETED");
    expect(r3.dispatched).toEqual([]);
    expect(r3.in_flight).toBe(0);
  });

  it("prunes stale chapter_dispatches past TTL and re-dispatches them", async () => {
    await seedNovel("ttl-novel", "TTL Book", 3);
    await seedPipeline("ttl-pipe", "TTL Pipe");

    await env.DB.prepare(
      `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
       VALUES ('c-ttl', 'ttl-novel', 'ttl-pipe', 'ACTIVE', 0, 1, 0, 1, 2, 1000, 1000)`,
    ).run();

    const { queue } = createSpyQueue();

    const r1 = await runWindowFeeder(env.DB, queue, {
      dispatchTtlSec: 600,
      nowSec: 1000,
    });
    expect(r1.dispatched.map((m) => m.chapter_number)).toEqual([1, 2]);
    expect(r1.in_flight).toBe(2);

    const r2 = await runWindowFeeder(env.DB, queue, {
      dispatchTtlSec: 600,
      nowSec: 1599,
    });
    expect(r2.dispatched).toEqual([]);
    expect(r2.in_flight).toBe(2);

    const r3 = await runWindowFeeder(env.DB, queue, {
      dispatchTtlSec: 600,
      nowSec: 1600,
    });
    expect(r3.dispatched.map((m) => m.chapter_number)).toEqual([1, 2]);
    expect(r3.in_flight).toBe(2);
  });

  it("caps batchLimit at MAX_QUEUE_BATCH_SIZE (100) even when window_size is null and dispatchBatchSize > 100", async () => {
    await seedNovel("big-novel", "Big Book", 120);
    await seedPipeline("big-pipe", "Big Pipe");

    await env.DB.prepare(
      `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
       VALUES ('c-big', 'big-novel', 'big-pipe', 'ACTIVE', 0, 1, 0, 1, NULL, 1000, 1000)`,
    ).run();

    const { queue, sent } = createSpyQueue();
    const res = await runWindowFeeder(env.DB, queue, {
      maxInFlight: 200,
      dispatchBatchSize: 150,
    });

    expect(res.dispatched.length).toBe(100);
    expect(sent.length).toBe(100);
    expect(res.in_flight).toBe(100);
  });

  it("rolls back claimed dispatches if workQueue.sendBatch fails", async () => {
    await seedNovel("err-novel", "Err Book", 3);
    await seedPipeline("err-pipe", "Err Pipe");

    await env.DB.prepare(
      `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
       VALUES ('c-err', 'err-novel', 'err-pipe', 'ACTIVE', 0, 1, 0, 1, 3, 1000, 1000)`,
    ).run();

    const failingQueue = {
      async sendBatch() {
        throw new Error("queue unavailable");
      },
    } as unknown as Queue<WorkQueueMessage>;

    await expect(
      runWindowFeeder(env.DB, failingQueue, { nowSec: 2000 }),
    ).rejects.toThrow("queue unavailable");

    const countRow = await env.DB.prepare(
      "SELECT COUNT(*) AS count FROM chapter_dispatches",
    ).first<{ count: number }>();
    expect(Number(countRow?.count ?? 0)).toBe(0);
  });

  it("clears cursor dispatches when DELETE /cursors/:id is called", async () => {
    await seedNovel("del-novel", "Delete Book", 5);
    await seedPipeline("del-pipe", "Delete Pipe");

    const createRes = await exports.default.fetch("http://example.com/cursors", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        novel_id: "del-novel",
        pipeline_id: "del-pipe",
        status: "ACTIVE",
        window_size: 3,
      }),
    });
    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as {
      cursor: { id: string };
      feed: { dispatched: WorkQueueMessage[] };
    };
    expect(created.feed.dispatched.length).toBe(3);

    const beforeDelete = await env.DB.prepare(
      "SELECT COUNT(*) AS count FROM chapter_dispatches WHERE novel_id = 'del-novel' AND pipeline_id = 'del-pipe'",
    ).first<{ count: number }>();
    expect(Number(beforeDelete?.count ?? 0)).toBe(3);

    const delRes = await exports.default.fetch(
      `http://example.com/cursors/${created.cursor.id}`,
      {
        method: "DELETE",
        headers: {
          Authorization: `Bearer ${adminToken}`,
        },
      },
    );
    expect(delRes.status).toBe(200);

    const afterDelete = await env.DB.prepare(
      "SELECT COUNT(*) AS count FROM chapter_dispatches WHERE novel_id = 'del-novel' AND pipeline_id = 'del-pipe'",
    ).first<{ count: number }>();
    expect(Number(afterDelete?.count ?? 0)).toBe(0);
  });
});
