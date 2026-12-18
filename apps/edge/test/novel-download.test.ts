import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";
import { renderPromptTemplate } from "../workers/api/ai/run/routes";
import { sha256Hex } from "../workers/api/auth/crypto";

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

describe("novel download API", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await env.DB.prepare("DELETE FROM ai_artifact_cache").run();
    await env.DB.prepare("DELETE FROM pipeline_steps").run();
    await env.DB.prepare("DELETE FROM pipelines").run();
    await env.DB.prepare("DELETE FROM ai_stages").run();
    await env.DB.prepare("DELETE FROM regex_stages").run();
    await env.DB.prepare("DELETE FROM tts_stages").run();
    await env.DB.prepare("DELETE FROM tts_engines").run();
    await env.DB.prepare("DELETE FROM chapters").run();
    await env.DB.prepare("DELETE FROM novels").run();
    await env.DB.prepare("DELETE FROM auth_tokens").run();
    await env.DB.prepare("DELETE FROM pairing_codes").run();

    adminToken = await issueToken("ADMIN", "dl-admin", BOOTSTRAP_SECRET, "198.51.100.70");
    workerToken = await issueToken("WORKER", "dl-worker", adminToken, "198.51.100.71");
  });

  async function seedNovel(): Promise<string> {
    const res = await exports.default.fetch("http://example.com/novels", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.72",
      },
      body: JSON.stringify({
        title: "Starlight Chronicles",
        author: "Jane Vance",
        metadata: { authors: ["Jane Vance"], tags: ["Sci-Fi", "Epic"] },
        chapters: [
          { chapter_number: 1, chapter_title: "Prologue", raw_content: "<p>NOTE: Hello [Hero]</p>" },
          { chapter_number: 2, chapter_title: "Departure", raw_content: "<p>NOTE: Launch [Ship]</p>" },
          { chapter_number: 3, chapter_title: "Orbit", raw_content: "<p>NOTE: Zero [G]</p>" },
          { chapter_number: 4, chapter_title: null, raw_content: "<p>Raw untitled</p>" },
        ],
      }),
    });
    expect(res.status).toBe(201);
    const created = (await res.json()) as { id: string };
    return created.id;
  }

  it("downloads raw novel metadata and chapters with range filtering and pagination", async () => {
    const novelId = await seedNovel();

    const res = await exports.default.fetch(
      `http://example.com/novels/${novelId}/download?from_chapter=2&to_chapter=4&page=1&limit=2`,
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.73",
        },
      },
    );
    expect(res.status).toBe(200);
    const body = (await res.json()) as {
      novel: { id: string; title: string; chapter_count: number; metadata: { tags: string[] } };
      pipeline: unknown;
      chapters: Array<{
        chapter_number: number;
        chapter_title: string | null;
        content: string;
        processed: boolean;
        missing_ai_stage_id: string | null;
      }>;
      stats: { total_chapters: number; processed_chapters: number; uncached_chapters: number };
      pagination: {
        page: number;
        limit: number;
        total: number;
        total_pages: number;
        has_next: boolean;
        has_prev: boolean;
      };
    };

    expect(body.novel.id).toBe(novelId);
    expect(body.novel.title).toBe("Starlight Chronicles");
    expect(body.novel.chapter_count).toBe(4);
    expect(body.novel.metadata.tags).toEqual(["Sci-Fi", "Epic"]);
    expect(body.pipeline).toBeNull();
    expect(body.chapters.map((c) => c.chapter_number)).toEqual([2, 3]);
    expect(body.chapters[0].content).toBe("<p>NOTE: Launch [Ship]</p>");
    expect(body.chapters[0].processed).toBe(true);
    expect(body.chapters[0].missing_ai_stage_id).toBeNull();
    expect(body.stats).toEqual({
      total_chapters: 2,
      processed_chapters: 2,
      uncached_chapters: 0,
    });
    expect(body.pagination).toEqual({
      page: 1,
      limit: 2,
      total: 3,
      total_pages: 2,
      has_next: true,
      has_prev: false,
    });
  });

  it("applies pipeline regex stages and cached AI outputs in order and reports cache misses", async () => {
    const novelId = await seedNovel();

    // Create regex stage 1 (strips NOTE: and rewrites [X] -> <X> using $1)
    const r1Res = await exports.default.fetch("http://example.com/stages/regex", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.74",
      },
      body: JSON.stringify({
        name: "Pre-Clean",
        rules: [
          { pattern: "NOTE:\\s*", replacement: "", flags: "i" },
          { pattern: "\\[([^\\]]+)\\]", replacement: "$$$1", flags: "m" },
        ],
      }),
    });
    expect(r1Res.status).toBe(201);
    const { id: regex1Id } = (await r1Res.json()) as { id: string };

    // Create AI stage
    const promptTemplate = "Polish {{chapter_title}}:\n{{text}}";
    const aiRes = await exports.default.fetch("http://example.com/stages/ai", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.74",
      },
      body: JSON.stringify({
        name: "Polish AI",
        provider: "cloudflare",
        model_name: "@cf/meta/llama-3.1-8b-instruct",
        user_prompt_template: promptTemplate,
      }),
    });
    expect(aiRes.status).toBe(201);
    const { id: aiStageId } = (await aiRes.json()) as { id: string };

    // Create regex stage 2 (runs AFTER AI)
    const r2Res = await exports.default.fetch("http://example.com/stages/regex", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.74",
      },
      body: JSON.stringify({
        name: "Post-Clean",
        rules: [{ pattern: "AI_TAG", replacement: "FINAL", flags: "m" }],
      }),
    });
    expect(r2Res.status).toBe(201);
    const { id: regex2Id } = (await r2Res.json()) as { id: string };

    // Create pipeline: REGEX -> AI -> REGEX
    const pipeRes = await exports.default.fetch("http://example.com/pipelines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.74",
      },
      body: JSON.stringify({
        name: "Clean & Polish",
        steps: [
          { stage_type: "REGEX", stage_id: regex1Id },
          { stage_type: "AI", stage_id: aiStageId },
          { stage_type: "REGEX", stage_id: regex2Id },
        ],
      }),
    });
    expect(pipeRes.status).toBe(201);
    const { id: pipelineId } = (await pipeRes.json()) as { id: string };

    // Seed AI cache for chapter 1 only (after regex1 transforms "<p>NOTE: Hello [Hero]</p>" -> "<p>Hello $Hero</p>")
    const ch1Prompt = renderPromptTemplate(promptTemplate, "<p>Hello $Hero</p>", "Prologue");
    const ch1Hash = await sha256Hex(ch1Prompt);
    await env.DB.prepare(
      `INSERT INTO ai_artifact_cache (ai_stage_id, input_hash, novel_id, output_content, created_at, last_accessed_at)
       VALUES (?, ?, ?, ?, ?, ?)`,
    )
      .bind(aiStageId, ch1Hash, novelId, "<p>AI_TAG Polished Hero</p>", 1000, 1000)
      .run();

    // Download chapters 1..2 with pipeline_id
    const dlRes = await exports.default.fetch(
      `http://example.com/novels/${novelId}/download?pipeline_id=${pipelineId}&from_chapter=1&to_chapter=2`,
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.74",
        },
      },
    );
    expect(dlRes.status).toBe(200);
    const dl = (await dlRes.json()) as {
      pipeline: { id: string; name: string; text_step_count: number };
      chapters: Array<{
        chapter_number: number;
        content: string;
        processed: boolean;
        missing_ai_stage_id: string | null;
      }>;
      stats: { total_chapters: number; processed_chapters: number; uncached_chapters: number };
    };

    expect(dl.pipeline).toEqual({
      id: pipelineId,
      name: "Clean & Polish",
      text_step_count: 3,
    });
    expect(dl.stats).toEqual({
      total_chapters: 2,
      processed_chapters: 1,
      uncached_chapters: 1,
    });

    // Chapter 1: regex1 -> cached AI -> regex2
    expect(dl.chapters[0].processed).toBe(true);
    expect(dl.chapters[0].missing_ai_stage_id).toBeNull();
    expect(dl.chapters[0].content).toBe("<p>FINAL Polished Hero</p>");

    // Chapter 2: regex1 ran, AI missed cache -> stops before regex2
    expect(dl.chapters[1].processed).toBe(false);
    expect(dl.chapters[1].missing_ai_stage_id).toBe(aiStageId);
    expect(dl.chapters[1].content).toBe("<p>Launch $Ship</p>");

    // Single-chapter download endpoint matches
    const singleRes = await exports.default.fetch(
      `http://example.com/novels/${novelId}/download/chapters/1?pipeline_id=${pipelineId}`,
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.74",
        },
      },
    );
    expect(singleRes.status).toBe(200);
    const single = (await singleRes.json()) as {
      novel_id: string;
      pipeline: { id: string; name: string; text_step_count: number };
      chapter: { chapter_number: number; content: string; processed: boolean };
    };
    expect(single.novel_id).toBe(novelId);
    expect(single.pipeline.id).toBe(pipelineId);
    expect(single.chapter.chapter_number).toBe(1);
    expect(single.chapter.content).toBe("<p>FINAL Polished Hero</p>");
    expect(single.chapter.processed).toBe(true);
  });

  it("validates query params and returns 404 for missing novel, pipeline, or chapter", async () => {
    const novelId = await seedNovel();

    const missingNovel = await exports.default.fetch(
      "http://example.com/novels/nonexistent/download",
      {
        headers: { Authorization: `Bearer ${adminToken}`, "CF-Connecting-IP": "198.51.100.75" },
      },
    );
    expect(missingNovel.status).toBe(404);

    const missingPipeline = await exports.default.fetch(
      `http://example.com/novels/${novelId}/download?pipeline_id=no-such-pipeline`,
      {
        headers: { Authorization: `Bearer ${adminToken}`, "CF-Connecting-IP": "198.51.100.75" },
      },
    );
    expect(missingPipeline.status).toBe(404);

    const badRange = await exports.default.fetch(
      `http://example.com/novels/${novelId}/download?from_chapter=5&to_chapter=2`,
      {
        headers: { Authorization: `Bearer ${adminToken}`, "CF-Connecting-IP": "198.51.100.75" },
      },
    );
    expect(badRange.status).toBe(400);

    const missingChapter = await exports.default.fetch(
      `http://example.com/novels/${novelId}/download/chapters/99`,
      {
        headers: { Authorization: `Bearer ${adminToken}`, "CF-Connecting-IP": "198.51.100.75" },
      },
    );
    expect(missingChapter.status).toBe(404);

    const badChapter = await exports.default.fetch(
      `http://example.com/novels/${novelId}/download/chapters/abc`,
      {
        headers: { Authorization: `Bearer ${adminToken}`, "CF-Connecting-IP": "198.51.100.75" },
      },
    );
    expect(badChapter.status).toBe(400);
  });

  it("treats $0 as literal text instead of full-match interpolation in regex replacements", async () => {
    const novelId = await seedNovel();

    const regexRes = await exports.default.fetch("http://example.com/stages/regex", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.76",
      },
      body: JSON.stringify({
        name: "Literal dollar zero",
        rules: [{ pattern: "NOTE:\\s*(\\w+)", replacement: "$0.50 $1", flags: "m" }],
      }),
    });
    expect(regexRes.status).toBe(201);
    const { id: regexId } = (await regexRes.json()) as { id: string };

    const pipeRes = await exports.default.fetch("http://example.com/pipelines", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.76",
      },
      body: JSON.stringify({
        name: "Dollar Zero Pipe",
        steps: [{ stage_type: "REGEX", stage_id: regexId }],
      }),
    });
    expect(pipeRes.status).toBe(201);
    const { id: pipelineId } = (await pipeRes.json()) as { id: string };

    const chRes = await exports.default.fetch(
      `http://example.com/novels/${novelId}/download/chapters/1?pipeline_id=${pipelineId}`,
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.76",
        },
      },
    );
    expect(chRes.status).toBe(200);
    const body = (await chRes.json()) as { chapter: { content: string } };
    expect(body.chapter.content).toBe("<p>$0.50 Hello [Hero]</p>");
  });
});
