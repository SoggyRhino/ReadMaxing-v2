import { env } from "cloudflare:workers";
import { beforeEach, describe, expect, it, vi } from "vitest";
import cronFeeder from "../workers/cron-feeder";

describe("cron-feeder scheduled worker", () => {
  beforeEach(async () => {
    await env.DB.batch([
      env.DB.prepare("DELETE FROM chapter_dispatches"),
      env.DB.prepare("DELETE FROM chapter_receipts"),
      env.DB.prepare("DELETE FROM chapter_failures"),
      env.DB.prepare("DELETE FROM novel_cursors"),
      env.DB.prepare("DELETE FROM pipeline_steps"),
      env.DB.prepare("DELETE FROM pipelines"),
      env.DB.prepare("DELETE FROM chapters"),
      env.DB.prepare("DELETE FROM novels"),
    ]);
  });

  it("runs the window feeder on scheduled tick and dispatches chapters for the active cursor", async () => {
    await env.DB.batch([
      env.DB.prepare(
        "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('n1', 'Cron Book', 'Author', NULL, 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('c1', 'n1', 1, 'Ch 1', 'Body 1', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES ('c2', 'n1', 2, 'Ch 2', 'Body 2', 1000)",
      ),
      env.DB.prepare(
        "INSERT INTO pipelines (id, name, description, created_at) VALUES ('p1', 'Cron Pipe', NULL, 1000)",
      ),
      env.DB.prepare(
        `INSERT INTO novel_cursors (id, novel_id, pipeline_id, status, priority, seek_chapter, loop_to_start, auto_advance, window_size, created_at, updated_at)
         VALUES ('cur-1', 'n1', 'p1', 'ACTIVE', 0, 1, 0, 1, 5, 1000, 1000)`,
      ),
    ]);

    const sentBatches: unknown[] = [];
    const mockQueue = {
      sendBatch: vi.fn(async (messages: Iterable<unknown>) => {
        sentBatches.push(...messages);
      }),
    } as unknown as Queue;

    const logSpy = vi.spyOn(console, "log").mockImplementation(() => {});

    await cronFeeder.scheduled(
      { cron: "*/5 * * * *", scheduledTime: Date.now(), noRetry() {} } as ScheduledController,
      {
        ...env,
        WORK_QUEUE: mockQueue,
        MAX_IN_FLIGHT: "25",
        DISPATCH_BATCH_SIZE: "10",
      } as CronFeederEnv,
      {} as ExecutionContext,
    );

    expect(sentBatches).toHaveLength(2);
    expect(logSpy).toHaveBeenCalledTimes(1);
    const logged = JSON.parse(String(logSpy.mock.calls[0][0])) as Record<string, unknown>;
    expect(logged).toMatchObject({
      worker: "readmaxing-cron-feeder",
      event: "window_feeder_tick",
      cron: "*/5 * * * *",
      activeCursorId: "cur-1",
      activeCursorStatus: "ACTIVE",
      dispatchedCount: 2,
      inFlight: 2,
      windowSize: 5,
    });

    logSpy.mockRestore();
  });
});
