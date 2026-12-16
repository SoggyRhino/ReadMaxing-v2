import { Hono } from "hono";
import type { AppEnv } from "../auth/middleware";
import { aiCacheRoutes } from "./cache/routes";
import { aiGenerateRoutes } from "./generate/routes";
import { aiRunRoutes } from "./run/routes";

export const aiRoutes = new Hono<AppEnv>();

aiRoutes.route("/generate", aiGenerateRoutes);
aiRoutes.route("/run", aiRunRoutes);
aiRoutes.route("/cache", aiCacheRoutes);
