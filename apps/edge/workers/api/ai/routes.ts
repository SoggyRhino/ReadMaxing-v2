import { Hono } from "hono";
import type { AppEnv } from "../auth/middleware";
import { aiGenerateRoutes } from "./generate/routes";

export const aiRoutes = new Hono<AppEnv>();

aiRoutes.route("/generate", aiGenerateRoutes);
