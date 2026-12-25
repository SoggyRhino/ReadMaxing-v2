const EXPIRED_AUDIO_BATCH_LIMIT = 500;
const D1_DELETE_CHUNK_SIZE = 100;
const R2_DELETE_BATCH_SIZE = 1000;
const AI_USAGE_RETENTION_SECONDS = 90 * 86_400;
const AI_USAGE_PRUNE_BATCH_LIMIT = 500;

interface ExpiredAudioRow {
  id: string;
  r2_key: string;
}

export interface PurgeExpiredResult {
  expiredAudioPurged: number;
  expiredPairingCodesPurged: number;
  aiEventsPruned: number;
}

export async function purgeExpiredArtifacts(
  db: D1Database,
  bucket: R2Bucket,
  nowSec: number,
): Promise<PurgeExpiredResult> {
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

  const aiCutoff = nowSec - AI_USAGE_RETENTION_SECONDS;
  const oldAiRows = await db
    .prepare(
      `SELECT id
       FROM ai_usage_events
       WHERE created_at < ?
       LIMIT ?`,
    )
    .bind(aiCutoff, AI_USAGE_PRUNE_BATCH_LIMIT)
    .all<{ id: string }>();

  let aiEventsPruned = 0;
  if (oldAiRows.results.length > 0) {
    const aiIds = oldAiRows.results.map((r) => r.id);
    const pruneStmts: D1PreparedStatement[] = [];
    for (let i = 0; i < aiIds.length; i += D1_DELETE_CHUNK_SIZE) {
      const chunk = aiIds.slice(i, i + D1_DELETE_CHUNK_SIZE);
      const placeholders = chunk.map(() => "?").join(", ");
      pruneStmts.push(
        db.prepare(`DELETE FROM ai_usage_events WHERE id IN (${placeholders})`).bind(...chunk),
      );
    }
    await db.batch(pruneStmts);
    aiEventsPruned = aiIds.length;
  }

  return {
    expiredAudioPurged: expiredAudio.length,
    expiredPairingCodesPurged: Number(pairingRes.meta?.changes ?? 0),
    aiEventsPruned,
  };
}
