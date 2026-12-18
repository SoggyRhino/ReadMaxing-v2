import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { app } from "../workers/api/api";
import { sha256BytesHex } from "../workers/api/auth/crypto";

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

async function seedAudioFixtures() {
  await env.DB.prepare(
    "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES ('novel-audio', 'Audio Novel', 'Author', NULL, 1000)",
  ).run();

  for (let ch = 1; ch <= 2; ch++) {
    await env.DB.prepare(
      "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES (?, 'novel-audio', ?, ?, ?, 1000)",
    )
      .bind(`ch-${ch}`, ch, `Chapter ${ch}`, `Text ${ch}`)
      .run();
  }

  await env.DB.prepare(
    "INSERT INTO tts_engines (id, name, description, param_schema_json, created_at) VALUES ('kokoro', 'Kokoro', NULL, '{}', 1000)",
  ).run();

  await env.DB.prepare(
    `INSERT INTO tts_stages (id, name, engine_id, model_name, sample_rate_hz, bitrate_kbps, audio_format, config_json, created_at)
     VALUES ('tts-1', 'Kokoro Opus', 'kokoro', 'kokoro-v1.0', 24000, 32, 'opus', '{"voice":"af_heart"}', 1000)`,
  ).run();

  await env.DB.prepare(
    "INSERT INTO pipelines (id, name, description, created_at) VALUES ('pipe-tts', 'TTS Pipe', NULL, 1000)",
  ).run();

  await env.DB.prepare(
    `INSERT INTO pipeline_steps (pipeline_id, step_order, stage_type, ai_stage_id, regex_stage_id, tts_stage_id)
     VALUES ('pipe-tts', 1, 'TTS', NULL, NULL, 'tts-1')`,
  ).run();
}

describe("chapter audio R2 upload, streaming, listing, deletion, and receipt linking", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await env.DB.prepare("DELETE FROM chapter_dispatches").run();
    await env.DB.prepare("DELETE FROM chapter_receipts").run();
    await env.DB.prepare("DELETE FROM chapter_failures").run();
    await env.DB.prepare("DELETE FROM chapter_audio").run();
    await env.DB.prepare("DELETE FROM novel_cursors").run();
    await env.DB.prepare("DELETE FROM pipeline_steps").run();
    await env.DB.prepare("DELETE FROM pipelines").run();
    await env.DB.prepare("DELETE FROM tts_stages").run();
    await env.DB.prepare("DELETE FROM tts_engines").run();
    await env.DB.prepare("DELETE FROM chapters").run();
    await env.DB.prepare("DELETE FROM novels").run();
    await env.DB.prepare("DELETE FROM auth_tokens").run();
    await env.DB.prepare("DELETE FROM pairing_codes").run();

    adminToken = await issueToken("ADMIN", "audio-admin", BOOTSTRAP_SECRET, "198.51.100.120");
    workerToken = await issueToken("WORKER", "audio-worker", adminToken, "198.51.100.121");
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("uploads audio to R2, verifies SHA-256, streams with Range support, lists, and deletes", async () => {
    await seedAudioFixtures();

    const payloadBytes = new TextEncoder().encode("OggS-fake-opus-audio-bytes-0123456789");
    const validHash = await sha256BytesHex(payloadBytes);

    // Reject mismatched SHA-256 header
    const badHashRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "audio/ogg; codecs=opus",
          "X-Audio-Sha256": "0".repeat(64),
          "CF-Connecting-IP": "198.51.100.122",
        },
        body: payloadBytes,
      },
    );
    expect(badHashRes.status).toBe(400);

    // Reject empty body
    const emptyRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.122",
        },
        body: new Uint8Array(),
      },
    );
    expect(emptyRes.status).toBe(400);

    // Valid upload (auto-resolves tts_stage_id from pipeline_steps)
    const uploadRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "audio/ogg; codecs=opus",
          "X-Audio-Sha256": validHash,
          "CF-Connecting-IP": "198.51.100.122",
        },
        body: payloadBytes,
      },
    );
    expect(uploadRes.status).toBe(201);
    const uploaded = (await uploadRes.json()) as {
      id: string;
      novel_id: string;
      chapter_number: number;
      pipeline_id: string;
      tts_stage_id: string;
      r2_key: string;
      sha256_hash: string;
      size_bytes: number;
      audio_format: string;
    };
    expect(uploaded).toMatchObject({
      novel_id: "novel-audio",
      chapter_number: 1,
      pipeline_id: "pipe-tts",
      tts_stage_id: "tts-1",
      r2_key: "audio/novel-audio/pipe-tts/1.opus",
      sha256_hash: validHash,
      size_bytes: payloadBytes.byteLength,
      audio_format: "opus",
    });

    // Full download
    const getRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.122",
        },
      },
    );
    expect(getRes.status).toBe(200);
    expect(getRes.headers.get("accept-ranges")).toBe("bytes");
    expect(getRes.headers.get("x-audio-sha256")).toBe(validHash);
    expect(await getRes.text()).toBe("OggS-fake-opus-audio-bytes-0123456789");

    // Partial Range download (206)
    const rangeRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          Range: "bytes=0-3",
          "CF-Connecting-IP": "198.51.100.122",
        },
      },
    );
    expect(rangeRes.status).toBe(206);
    expect(rangeRes.headers.get("content-range")).toBe(`bytes 0-3/${payloadBytes.byteLength}`);
    expect(await rangeRes.text()).toBe("OggS");

    // Unsatisfiable range -> 416
    const badRangeRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          Range: "bytes=999-1000",
          "CF-Connecting-IP": "198.51.100.122",
        },
      },
    );
    expect(badRangeRes.status).toBe(416);

    // List novel audio
    const listRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/audio?pipeline_id=pipe-tts",
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.122",
        },
      },
    );
    expect(listRes.status).toBe(200);
    const listBody = (await listRes.json()) as {
      novel_id: string;
      audio: Array<{ id: string; chapter_number: number }>;
      pagination: { total: number };
    };
    expect(listBody.pagination.total).toBe(1);
    expect(listBody.audio[0].id).toBe(uploaded.id);

    // WORKER cannot delete audio
    const workerDelRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        method: "DELETE",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.122",
        },
      },
    );
    expect(workerDelRes.status).toBe(403);

    // ADMIN deletes audio from R2 + D1
    const delRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        method: "DELETE",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.122",
        },
      },
    );
    expect(delRes.status).toBe(200);
    expect(await delRes.json()).toEqual({
      deleted: true,
      id: uploaded.id,
      r2_key: "audio/novel-audio/pipe-tts/1.opus",
    });

    const afterDelRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.122",
        },
      },
    );
    expect(afterDelRes.status).toBe(404);
  });

  it("links uploaded audio_id on POST /work/complete and replaces prior failure receipts", async () => {
    await seedAudioFixtures();

    // Seed a prior failure receipt for chapter 1
    await env.DB.prepare(
      `INSERT INTO chapter_failures (id, novel_id, pipeline_id, chapter_number, error_message, attempt_count, created_at)
       VALUES ('fail-1', 'novel-audio', 'pipe-tts', 1, 'old error', 3, 1000)`,
    ).run();
    await env.DB.prepare(
      `INSERT INTO chapter_receipts (novel_id, pipeline_id, chapter_number, audio_id, failure_id, completed_at)
       VALUES ('novel-audio', 'pipe-tts', 1, NULL, 'fail-1', 1000)`,
    ).run();

    const audioBytes = new TextEncoder().encode("OggS-retry-success-audio");
    const uploadRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "audio/ogg; codecs=opus",
          "CF-Connecting-IP": "198.51.100.123",
        },
        body: audioBytes,
      },
    );
    expect(uploadRes.status).toBe(201);
    const { id: audioId } = (await uploadRes.json()) as { id: string };

    vi.spyOn(globalThis, "fetch").mockImplementation(
      async () =>
        new Response(JSON.stringify({ success: true, errors: [], result: { ackCount: 1 } }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        }),
    );

    const completeRes = await app.fetch(
      new Request("https://example.com/work/complete", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.123",
        },
        body: JSON.stringify({
          lease_id: "lease-audio-1",
          novel_id: "novel-audio",
          pipeline_id: "pipe-tts",
          chapter_number: 1,
          audio_id: audioId,
        }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(completeRes.status).toBe(200);
    const body = (await completeRes.json()) as {
      receipt: { audio_id: string | null };
      acked: boolean;
    };
    expect(body.acked).toBe(true);
    expect(body.receipt.audio_id).toBe(audioId);

    const receiptRow = await env.DB.prepare(
      "SELECT audio_id, failure_id FROM chapter_receipts WHERE novel_id = 'novel-audio' AND pipeline_id = 'pipe-tts' AND chapter_number = 1",
    ).first<{ audio_id: string | null; failure_id: string | null }>();
    expect(receiptRow).toEqual({ audio_id: audioId, failure_id: null });

    // Unknown audio_id -> 404
    const missingAudioRes = await app.fetch(
      new Request("https://example.com/work/complete", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.123",
        },
        body: JSON.stringify({
          lease_id: "lease-audio-2",
          novel_id: "novel-audio",
          pipeline_id: "pipe-tts",
          chapter_number: 2,
          audio_id: "does-not-exist",
        }),
      }),
      { ...env, ...QUEUE_ENV_OVERRIDES },
    );
    expect(missingAudioRes.status).toBe(404);
  });

  it("streams uploads with Content-Length, upserts atomically preserving id, and returns 200 on malformed Range", async () => {
    await seedAudioFixtures();

    const firstBytes = new TextEncoder().encode("OggS-first-stream-payload");
    const firstHash = await sha256BytesHex(firstBytes);

    const firstRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "audio/ogg; codecs=opus",
          "Content-Length": String(firstBytes.byteLength),
          "X-Audio-Sha256": firstHash,
          "CF-Connecting-IP": "198.51.100.124",
        },
        body: firstBytes,
      },
    );
    expect(firstRes.status).toBe(201);
    const firstBody = (await firstRes.json()) as { id: string; sha256_hash: string; size_bytes: number };
    expect(firstBody.sha256_hash).toBe(firstHash);
    expect(firstBody.size_bytes).toBe(firstBytes.byteLength);

    const secondBytes = new TextEncoder().encode("OggS-second-updated-stream-payload-123");
    const secondHash = await sha256BytesHex(secondBytes);

    const secondRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Type": "audio/ogg; codecs=opus",
          "Content-Length": String(secondBytes.byteLength),
          "X-Audio-Sha256": secondHash,
          "CF-Connecting-IP": "198.51.100.124",
        },
        body: secondBytes,
      },
    );
    expect(secondRes.status).toBe(201);
    const secondBody = (await secondRes.json()) as { id: string; sha256_hash: string; size_bytes: number };
    expect(secondBody.id).toBe(firstBody.id);
    expect(secondBody.sha256_hash).toBe(secondHash);
    expect(secondBody.size_bytes).toBe(secondBytes.byteLength);

    const malformedRangeRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          Range: "items=0-5",
          "CF-Connecting-IP": "198.51.100.124",
        },
      },
    );
    expect(malformedRangeRes.status).toBe(200);
    expect(await malformedRangeRes.text()).toBe("OggS-second-updated-stream-payload-123");

    const badHashRes = await exports.default.fetch(
      "https://example.com/novels/novel-audio/chapters/1/audio?pipeline_id=pipe-tts",
      {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "Content-Length": String(secondBytes.byteLength),
          "X-Audio-Sha256": "0".repeat(64),
          "CF-Connecting-IP": "198.51.100.124",
        },
        body: secondBytes,
      },
    );
    expect(badHashRes.status).toBe(400);
  });
});
