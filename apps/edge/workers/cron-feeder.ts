import { runWindowFeeder } from "../shared/window-feeder";

export default {
  async scheduled(
    controller: ScheduledController,
    env: CronFeederEnv,
    _ctx: ExecutionContext,
  ): Promise<void> {
    const result = await runWindowFeeder(env.DB, env.WORK_QUEUE, {
      maxInFlight: Number(env.MAX_IN_FLIGHT),
      dispatchBatchSize: Number(env.DISPATCH_BATCH_SIZE),
    });

    console.log(
      JSON.stringify({
        worker: "readmaxing-cron-feeder",
        event: "window_feeder_tick",
        cron: controller.cron,
        activeCursorId: result.active_cursor_id,
        activeCursorStatus: result.active_cursor_status,
        seekChapter: result.seek_chapter,
        promotedCursorId: result.promoted_cursor_id,
        dispatchedCount: result.dispatched.length,
        inFlight: result.in_flight,
        windowSize: result.window_size,
      }),
    );
  },
} satisfies ExportedHandler<CronFeederEnv>;
