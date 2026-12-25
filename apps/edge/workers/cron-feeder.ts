import { purgeExpiredArtifacts } from "../shared/cleanup";
import { runWindowFeeder } from "../shared/window-feeder";

export { purgeExpiredArtifacts };

export default {
  async scheduled(
    controller: ScheduledController,
    env: CronFeederEnv,
    _ctx: ExecutionContext,
  ): Promise<void> {
    const nowSec = Math.floor(Date.now() / 1000);
    const result = await runWindowFeeder(env.DB, env.WORK_QUEUE, {
      nowSec,
      maxInFlight: Number(env.MAX_IN_FLIGHT),
      dispatchBatchSize: Number(env.DISPATCH_BATCH_SIZE),
    });

    let expiredAudioPurged = 0;
    let expiredPairingCodesPurged = 0;
    let aiEventsPruned = 0;
    try {
      const cleanup = await purgeExpiredArtifacts(env.DB, env.BUCKET, nowSec);
      expiredAudioPurged = cleanup.expiredAudioPurged;
      expiredPairingCodesPurged = cleanup.expiredPairingCodesPurged;
      aiEventsPruned = cleanup.aiEventsPruned;
    } catch (err) {
      console.error(
        JSON.stringify({
          worker: "readmaxing-cron-feeder",
          event: "expired_cleanup_failed",
          cron: controller.cron,
          error: err instanceof Error ? err.message : String(err),
        }),
      );
    }

    const statusPayload = {
      cron: controller.cron,
      ran_at: nowSec,
      active_cursor_id: result.active_cursor_id,
      active_cursor_status: result.active_cursor_status,
      dispatched_count: result.dispatched.length,
      in_flight: result.in_flight,
      window_size: result.window_size,
      expired_audio_purged: expiredAudioPurged,
      expired_pairing_codes_purged: expiredPairingCodesPurged,
      ai_events_pruned: aiEventsPruned,
    };

    try {
      await env.DB.prepare(
        `INSERT INTO system_status (key, value_json, updated_at)
         VALUES ('cron_feeder_last_run', ?, ?)
         ON CONFLICT(key) DO UPDATE SET
           value_json = excluded.value_json,
           updated_at = excluded.updated_at`,
      )
        .bind(JSON.stringify(statusPayload), nowSec)
        .run();
    } catch (err) {
      console.error(
        JSON.stringify({
          worker: "readmaxing-cron-feeder",
          event: "system_status_update_failed",
          cron: controller.cron,
          error: err instanceof Error ? err.message : String(err),
        }),
      );
    }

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
        expiredAudioPurged,
        expiredPairingCodesPurged,
        aiEventsPruned,
      }),
    );
  },
} satisfies ExportedHandler<CronFeederEnv>;
