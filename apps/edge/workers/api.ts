import { Hono } from "hono";

const app = new Hono<{ Bindings: ApiEnv }>();

app.get("/health", async (c) => {
  const row = await c.env.DB.prepare("SELECT 1 AS ok").first<{ ok: number }>();
  return c.json({
    ok: row?.ok === 1,
    service: "readmaxing-edge",
  });
});

app.notFound((c) =>
  c.json(
    {
      error: "Not Found",
      path: c.req.path,
    },
    404,
  ),
);

app.onError((err, c) => {
  console.error(
    JSON.stringify({
      worker: "readmaxing-edge",
      message: "unhandled error",
      path: c.req.path,
      error: err instanceof Error ? err.message : String(err),
    }),
  );
  return c.json({ error: "Internal Server Error" }, 500);
});

export default {
  fetch: app.fetch,
} satisfies ExportedHandler<ApiEnv>;
