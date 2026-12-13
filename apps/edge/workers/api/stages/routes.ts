import { Hono } from "hono";
import type { AppEnv } from "../auth/middleware";
import { regexStageRoutes } from "./regex/routes";

export const stageRoutes = new Hono<AppEnv>();

stageRoutes.route("/regex", regexStageRoutes);
