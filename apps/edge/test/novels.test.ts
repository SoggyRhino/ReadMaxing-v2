import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";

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

describe("novels and chapters API", () => {
  let adminToken: string;
  let workerToken: string;

  beforeEach(async () => {
    await env.DB.prepare("DELETE FROM chapter_dispatches").run();
    await env.DB.prepare("DELETE FROM novel_cursors").run();
    await env.DB.prepare("DELETE FROM chapters").run();
    await env.DB.prepare("DELETE FROM novels").run();
    await env.DB.prepare("DELETE FROM auth_tokens").run();
    await env.DB.prepare("DELETE FROM pairing_codes").run();

    adminToken = await issueToken("ADMIN", "test-admin", BOOTSTRAP_SECRET, "198.51.100.50");
    workerToken = await issueToken("WORKER", "test-worker", adminToken, "198.51.100.51");
  });

  it("creates a novel with all chapters without inserting into novel_cursors", async () => {
    const chapters = Array.from({ length: 35 }, (_, i) => ({
      chapter_title: `Chapter ${i + 1}`,
      raw_content: `Content of chapter ${i + 1}.`,
    }));

    const res = await exports.default.fetch("http://example.com/novels", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.52",
      },
      body: JSON.stringify({
        title: "Lord of the Mysteries",
        author: "Cuttlefish That Loves Diving",
        metadata: { tags: ["fantasy", "mystery"], language: "en" },
        chapters,
      }),
    });

    expect(res.status).toBe(201);
    const created = (await res.json()) as {
      id: string;
      title: string;
      author: string | null;
      metadata: { tags: string[]; language: string } | null;
      chapter_count: number;
      created_at: number;
    };

    expect(created.id).toBeTruthy();
    expect(created.title).toBe("Lord of the Mysteries");
    expect(created.author).toBe("Cuttlefish That Loves Diving");
    expect(created.metadata).toEqual({ tags: ["fantasy", "mystery"], language: "en" });
    expect(created.chapter_count).toBe(35);
    expect(typeof created.created_at).toBe("number");

    const novelCount = await env.DB.prepare("SELECT COUNT(*) AS count FROM novels").first<{
      count: number;
    }>();
    const chapterCount = await env.DB.prepare(
      "SELECT COUNT(*) AS count FROM chapters WHERE novel_id = ?",
    )
      .bind(created.id)
      .first<{ count: number }>();
    const cursorCount = await env.DB.prepare("SELECT COUNT(*) AS count FROM novel_cursors").first<{
      count: number;
    }>();

    expect(novelCount?.count).toBe(1);
    expect(chapterCount?.count).toBe(35);
    expect(cursorCount?.count).toBe(0);
  });

  it("blocks WORKER tokens from creating novels", async () => {
    const res = await exports.default.fetch("http://example.com/novels", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.53",
      },
      body: JSON.stringify({
        title: "Unauthorized Novel",
        chapters: [{ raw_content: "text" }],
      }),
    });

    expect(res.status).toBe(403);
  });

  it("validates POST /novels payload strictly", async () => {
    const post = (payload: unknown) =>
      exports.default.fetch("http://example.com/novels", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.54",
        },
        body: JSON.stringify(payload),
      });

    expect((await post({ title: "", chapters: [{ raw_content: "a" }] })).status).toBe(400);
    expect((await post({ title: "Book", chapters: [] })).status).toBe(400);
    expect(
      (
        await post({
          title: "Book",
          metadata: ["not-an-object"],
          chapters: [{ raw_content: "a" }],
        })
      ).status,
    ).toBe(400);
    expect(
      (
        await post({
          title: "Book",
          chapters: [
            { chapter_number: 2, raw_content: "a" },
            { chapter_number: 2, raw_content: "b" },
          ],
        })
      ).status,
    ).toBe(400);
    expect(
      (
        await post({
          title: "Book",
          chapters: [{ chapter_number: 0, raw_content: "a" }],
        })
      ).status,
    ).toBe(400);
    expect(
      (
        await post({
          title: "Book",
          chapters: [{ chapter_title: "Missing content" }],
        })
      ).status,
    ).toBe(400);
  });

  it("paginates novels via GET /novels and views a single novel via GET /novels/:id", async () => {
    // Empty state first
    const emptyRes = await exports.default.fetch("http://example.com/novels", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.55",
      },
    });
    expect(emptyRes.status).toBe(200);
    expect(await emptyRes.json()).toEqual({
      novels: [],
      pagination: {
        page: 1,
        limit: 20,
        total: 0,
        total_pages: 0,
        has_next: false,
        has_prev: false,
      },
    });

    // Seed 5 novels with distinct created_at timestamps for deterministic ordering
    const createdIds: string[] = [];
    for (let i = 1; i <= 5; i++) {
      const id = `novel-${i}`;
      createdIds.push(id);
      await env.DB.prepare(
        "INSERT INTO novels (id, title, author, metadata_json, created_at) VALUES (?, ?, ?, ?, ?)",
      )
        .bind(id, `Novel ${i}`, `Author ${i}`, JSON.stringify({ index: i }), 1000 + i)
        .run();
      for (let ch = 1; ch <= i; ch++) {
        await env.DB.prepare(
          "INSERT INTO chapters (id, novel_id, chapter_number, chapter_title, raw_content, created_at) VALUES (?, ?, ?, ?, ?, ?)",
        )
          .bind(`ch-${i}-${ch}`, id, ch, `Ch ${ch}`, `Body ${ch}`, 1000 + i)
          .run();
      }
    }

    // Page 1, limit 2 -> Novel 5, Novel 4
    const page1Res = await exports.default.fetch("http://example.com/novels?page=1&limit=2", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.55",
      },
    });
    expect(page1Res.status).toBe(200);
    const page1 = (await page1Res.json()) as {
      novels: Array<{ id: string; title: string; chapter_count: number; metadata: { index: number } }>;
      pagination: {
        page: number;
        limit: number;
        total: number;
        total_pages: number;
        has_next: boolean;
        has_prev: boolean;
      };
    };
    expect(page1.novels.map((n) => n.id)).toEqual(["novel-5", "novel-4"]);
    expect(page1.novels.map((n) => n.chapter_count)).toEqual([5, 4]);
    expect(page1.novels[0].metadata).toEqual({ index: 5 });
    expect(page1.pagination).toEqual({
      page: 1,
      limit: 2,
      total: 5,
      total_pages: 3,
      has_next: true,
      has_prev: false,
    });

    // Page 3, limit 2 -> Novel 1
    const page3Res = await exports.default.fetch("http://example.com/novels?page=3&limit=2", {
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "CF-Connecting-IP": "198.51.100.55",
      },
    });
    expect(page3Res.status).toBe(200);
    const page3 = (await page3Res.json()) as {
      novels: Array<{ id: string }>;
      pagination: { has_next: boolean; has_prev: boolean };
    };
    expect(page3.novels.map((n) => n.id)).toEqual(["novel-1"]);
    expect(page3.pagination.has_next).toBe(false);
    expect(page3.pagination.has_prev).toBe(true);

    // Single novel view
    const singleRes = await exports.default.fetch("http://example.com/novels/novel-3", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.55",
      },
    });
    expect(singleRes.status).toBe(200);
    expect(await singleRes.json()).toEqual({
      id: "novel-3",
      title: "Novel 3",
      author: "Author 3",
      metadata: { index: 3 },
      chapter_count: 3,
      created_at: 1003,
    });

    // Missing novel -> 404
    const missingRes = await exports.default.fetch("http://example.com/novels/does-not-exist", {
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "CF-Connecting-IP": "198.51.100.55",
      },
    });
    expect(missingRes.status).toBe(404);

    // Invalid pagination params -> 400
    const badPageRes = await exports.default.fetch("http://example.com/novels?page=0", {
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "CF-Connecting-IP": "198.51.100.55",
      },
    });
    expect(badPageRes.status).toBe(400);

    const badLimitRes = await exports.default.fetch("http://example.com/novels?limit=500", {
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "CF-Connecting-IP": "198.51.100.55",
      },
    });
    expect(badLimitRes.status).toBe(400);
  });

  it("paginates chapters via GET /novels/:id/chapters and views a single chapter", async () => {
    const createRes = await exports.default.fetch("http://example.com/novels", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.56",
      },
      body: JSON.stringify({
        title: "Shadow Slave",
        chapters: [
          { chapter_number: 3, chapter_title: "Three", raw_content: "Third chapter body" },
          { chapter_number: 1, chapter_title: "One", raw_content: "First chapter body" },
          { chapter_number: 5, chapter_title: "Five", raw_content: "Fifth chapter body" },
          { chapter_number: 2, chapter_title: "Two", raw_content: "Second chapter body" },
          { chapter_number: 4, chapter_title: "Four", raw_content: "Fourth chapter body" },
        ],
      }),
    });
    expect(createRes.status).toBe(201);
    const { id: novelId } = (await createRes.json()) as { id: string };

    // Page 1, limit 2 (default omits raw_content, ordered by chapter_number ASC)
    const chPage1Res = await exports.default.fetch(
      `http://example.com/novels/${novelId}/chapters?page=1&limit=2`,
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.56",
        },
      },
    );
    expect(chPage1Res.status).toBe(200);
    const chPage1 = (await chPage1Res.json()) as {
      novel_id: string;
      chapters: Array<{
        chapter_number: number;
        chapter_title: string | null;
        raw_content?: string;
      }>;
      pagination: {
        page: number;
        limit: number;
        total: number;
        total_pages: number;
        has_next: boolean;
        has_prev: boolean;
      };
    };
    expect(chPage1.novel_id).toBe(novelId);
    expect(chPage1.chapters.map((ch) => ch.chapter_number)).toEqual([1, 2]);
    expect(chPage1.chapters[0].raw_content).toBeUndefined();
    expect(chPage1.pagination).toEqual({
      page: 1,
      limit: 2,
      total: 5,
      total_pages: 3,
      has_next: true,
      has_prev: false,
    });

    // Page 2 with include_content=true
    const chPage2Res = await exports.default.fetch(
      `http://example.com/novels/${novelId}/chapters?page=2&limit=2&include_content=true`,
      {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.56",
        },
      },
    );
    expect(chPage2Res.status).toBe(200);
    const chPage2 = (await chPage2Res.json()) as {
      chapters: Array<{ chapter_number: number; raw_content: string }>;
    };
    expect(chPage2.chapters.map((ch) => ch.chapter_number)).toEqual([3, 4]);
    expect(chPage2.chapters[0].raw_content).toBe("Third chapter body");

    // Single chapter endpoint
    const singleChapterRes = await exports.default.fetch(
      `http://example.com/novels/${novelId}/chapters/5`,
      {
        headers: {
          Authorization: `Bearer ${workerToken}`,
          "CF-Connecting-IP": "198.51.100.56",
        },
      },
    );
    expect(singleChapterRes.status).toBe(200);
    const singleChapter = (await singleChapterRes.json()) as {
      novel_id: string;
      chapter_number: number;
      chapter_title: string | null;
      raw_content: string;
    };
    expect(singleChapter.novel_id).toBe(novelId);
    expect(singleChapter.chapter_number).toBe(5);
    expect(singleChapter.chapter_title).toBe("Five");
    expect(singleChapter.raw_content).toBe("Fifth chapter body");

    // Nonexistent novel -> 404
    const missingNovelRes = await exports.default.fetch(
      "http://example.com/novels/missing-id/chapters",
      {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.56",
        },
      },
    );
    expect(missingNovelRes.status).toBe(404);

    // Nonexistent chapter -> 404
    const missingChRes = await exports.default.fetch(
      `http://example.com/novels/${novelId}/chapters/999`,
      {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.56",
        },
      },
    );
    expect(missingChRes.status).toBe(404);

    // Invalid chapter number -> 400
    const badChRes = await exports.default.fetch(
      `http://example.com/novels/${novelId}/chapters/abc`,
      {
        headers: {
          Authorization: `Bearer ${adminToken}`,
          "CF-Connecting-IP": "198.51.100.56",
        },
      },
    );
    expect(badChRes.status).toBe(400);
  });

  it("returns has_prev: false when total is 0 even if page > 1", async () => {
    const res = await exports.default.fetch("http://example.com/novels?page=2&limit=10", {
      headers: {
        Authorization: `Bearer ${workerToken}`,
        "CF-Connecting-IP": "198.51.100.57",
      },
    });
    expect(res.status).toBe(200);
    const body = (await res.json()) as {
      novels: unknown[];
      pagination: {
        page: number;
        limit: number;
        total: number;
        total_pages: number;
        has_next: boolean;
        has_prev: boolean;
      };
    };
    expect(body.novels).toEqual([]);
    expect(body.pagination).toEqual({
      page: 2,
      limit: 10,
      total: 0,
      total_pages: 0,
      has_next: false,
      has_prev: false,
    });
  });
});
