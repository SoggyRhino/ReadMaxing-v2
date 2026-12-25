import { Hono } from "hono";
import { cors } from "hono/cors";
import { HTTPException } from "hono/http-exception";
import { defaultDenyAuth, rateLimitMiddleware, type AppEnv } from "./auth/middleware";
import { logError } from "./utils";
import { aiRoutes } from "./ai/routes";
import { authRoutes } from "./auth/routes";
import { cloudRoutes } from "./cloud/routes";
import { cursorRoutes } from "./cursors/routes";
import { novelRoutes } from "./novels/routes";
import { pipelineRoutes } from "./pipelines/routes";
import { stageRoutes } from "./stages/routes";
import { workRoutes } from "./work/routes";

export const PUBLIC_ROUTES: ReadonlySet<string> = new Set([
  "GET /health",
  "POST /auth/redeem",
]);

export const BOOTSTRAP_ROUTES: ReadonlySet<string> = new Set([
  "POST /auth/pair",
  "POST /auth/revoke",
  "GET /auth/tokens",
  "GET /auth/me",
]);

export const app = new Hono<AppEnv>();

app.use("*", rateLimitMiddleware());
app.use(
  "*",
  cors({
    origin: "*",
    allowMethods: ["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"],
    allowHeaders: ["Authorization", "Content-Type", "Range", "X-Audio-Sha256"],
    exposeHeaders: [
      "Accept-Ranges",
      "Content-Length",
      "Content-Range",
      "ETag",
      "Retry-After",
      "X-Audio-Sha256",
    ],
  }),
);
app.use(
  "*",
  defaultDenyAuth({
    publicRoutes: PUBLIC_ROUTES,
    bootstrapRoutes: BOOTSTRAP_ROUTES,
  }),
);

app.get("/health", async (c) => {
  const row = await c.env.DB.prepare("SELECT 1 AS ok").first<{ ok: number }>();
  return c.json({
    ok: row?.ok === 1,
    service: "readmaxing-edge",
  });
});

app.route("/auth", authRoutes);
app.route("/ai", aiRoutes);
app.route("/cloud", cloudRoutes);
app.route("/novels", novelRoutes);
app.route("/cursors", cursorRoutes);
app.route("/pipelines", pipelineRoutes);
app.route("/stages", stageRoutes);
app.route("/work", workRoutes);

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
  if (err instanceof HTTPException) {
    return err.res ?? c.json({ error: err.message }, err.status);
  }
  logError("unhandled_error", {
    message: "unhandled error",
    path: c.req.path,
    error: err instanceof Error ? err.message : String(err),
  });
  return c.json({ error: "Internal Server Error" }, 500);
});

export default {
  fetch: app.fetch,
} satisfies ExportedHandler<ApiEnv>;
