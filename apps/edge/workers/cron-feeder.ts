import { runWindowFeeder } from "../shared/window-feeder";

const EXPIRED_AUDIO_BATCH_LIMIT = 500;
const D1_DELETE_CHUNK_SIZE = 100;
const R2_DELETE_BATCH_SIZE = 1000;

interface ExpiredAudioRow {
  id: string;
  r2_key: string;
}

export async function purgeExpiredArtifacts(
  db: D1Database,
  bucket: R2Bucket,
  nowSec: number,
): Promise<{ expiredAudioPurged: number; expiredPairingCodesPurged: number }> {
  const expiredAudioRes = await db
    .prepare(
      `SELECT id, r2_key
       FROM chapter_audio
       WHERE expires_at <= ?
       LIMIT ?`,
    )
    .bind(nowSec, EXPIRED_AUDIO_BATCH_LIMIT)
    .all<ExpiredAudioRow>();

  const expiredAudio = expiredAudioRes.results;
  if (expiredAudio.length > 0) {
    const r2Keys = expiredAudio.map((row) => row.r2_key);
    for (let i = 0; i < r2Keys.length; i += R2_DELETE_BATCH_SIZE) {
      await bucket.delete(r2Keys.slice(i, i + R2_DELETE_BATCH_SIZE));
    }

    const ids = expiredAudio.map((row) => row.id);
    const deleteStmts: D1PreparedStatement[] = [];
    for (let i = 0; i < ids.length; i += D1_DELETE_CHUNK_SIZE) {
      const chunk = ids.slice(i, i + D1_DELETE_CHUNK_SIZE);
      const placeholders = chunk.map(() => "?").join(", ");
      deleteStmts.push(
        db.prepare(`DELETE FROM chapter_audio WHERE id IN (${placeholders})`).bind(...chunk),
      );
    }
    await db.batch(deleteStmts);
  }

  const pairingRes = await db
    .prepare("DELETE FROM pairing_codes WHERE expires_at <= ?")
    .bind(nowSec)
    .run();

  return {
    expiredAudioPurged: expiredAudio.length,
    expiredPairingCodesPurged: Number(pairingRes.meta?.changes ?? 0),
  };
}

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
    try {
      const cleanup = await purgeExpiredArtifacts(env.DB, env.BUCKET, nowSec);
      expiredAudioPurged = cleanup.expiredAudioPurged;
      expiredPairingCodesPurged = cleanup.expiredPairingCodesPurged;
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
      }),
    );
  },
} satisfies ExportedHandler<CronFeederEnv>;
