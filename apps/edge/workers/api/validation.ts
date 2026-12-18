import type { Env, MiddlewareHandler } from "hono";
import { defineMiddleware } from "hono/handler";
import { validator } from "hono/validator";
import { z } from "zod";
import type { AppEnv } from "./auth/middleware";
import { isPlainObject } from "./utils";

function formatIssuePath(path: readonly PropertyKey[]): string {
  if (path.length === 0) return "";
  if (path.length === 1 && typeof path[0] === "string") {
    return `Field '${path[0]}'`;
  }
  return path.reduce<string>((acc, segment) => {
    if (typeof segment === "number") {
      return `${acc}[${segment}]`;
    }
    const key = String(segment);
    return acc.length === 0 ? key : `${acc}.${key}`;
  }, "");
}

export function formatZodError(error: z.ZodError): string {
  const issue = error.issues[0];
  if (!issue) return "Invalid request";
  const path = formatIssuePath(issue.path);
  return path ? `${path}: ${issue.message}` : issue.message;
}

export function validateJson<T extends z.ZodType, E extends Env = any>(
  schema: T,
  options: { allowEmpty?: boolean } = {},
): MiddlewareHandler<
  E,
  any,
  {
    in: { json: z.input<T> };
    out: { json: z.output<T> };
  }
> {
  const { allowEmpty = false } = options;

  return async (c, next) => {
    let parsed: unknown;
    try {
      if (allowEmpty) {
        const raw = await c.req.text();
        parsed = raw.trim().length === 0 ? {} : JSON.parse(raw);
      } else {
        parsed = await c.req.json();
      }
    } catch {
      return c.json({ error: "Invalid JSON body" }, 400);
    }

    if (!isPlainObject(parsed)) {
      return c.json({ error: "Invalid JSON body" }, 400);
    }

    const result = schema.safeParse(parsed);
    if (!result.success) {
      return c.json({ error: formatZodError(result.error) }, 400);
    }

    c.req.addValidatedData("json", result.data as Record<string, unknown>);
    await next();
  };
}

export function validateQuery<T extends z.ZodType>(schema: T) {
  return validator("query", (value, c) => {
    const result = schema.safeParse(value);
    if (!result.success) {
      return c.json({ error: formatZodError(result.error) }, 400);
    }
    return result.data as z.output<T>;
  });
}

export function validateParam<T extends z.ZodType>(schema: T) {
  return validator("param", (value, c) => {
    const result = schema.safeParse(value);
    if (!result.success) {
      return c.json({ error: formatZodError(result.error) }, 400);
    }
    return result.data as z.output<T>;
  });
}

export function idParam(notFoundMessage: string, paramName = "id") {
  return defineMiddleware<AppEnv>(async (c, next) => {
    const value = (c.req.param(paramName) ?? "").trim();
    if (value.length === 0) {
      return c.json({ error: notFoundMessage }, 404);
    }
    c.set("resourceId", value);
    await next();
  });
}

export function nonEmptyTrimmedString(maxLength?: number) {
  const base = z.string().trim().min(1);
  return maxLength !== undefined ? base.max(maxLength) : base;
}

export function optionalNullableTrimmedString(maxLength: number) {
  return z
    .string()
    .trim()
    .max(maxLength)
    .nullish()
    .transform((v) => (v && v.length > 0 ? v : null));
}

export function optionalNullablePreservedString() {
  return z
    .string()
    .nullish()
    .transform((v) => (v && v.trim().length > 0 ? v : null));
}

export function nullishDefault<T extends z.ZodType, D extends z.output<T> | null = z.output<T>>(
  schema: T,
  defaultValue: D,
) {
  return schema
    .nullish()
    .transform((v): z.output<T> | D => (v === undefined || v === null ? defaultValue : v));
}

export function trimmedEnum<const T extends readonly [string, ...string[]]>(
  values: T,
  casing: "upper" | "lower",
) {
  return z
    .string()
    .transform((v) => (casing === "upper" ? v.trim().toUpperCase() : v.trim().toLowerCase()))
    .pipe(z.enum(values));
}

export const jsonObjectSchema = z.record(z.string(), z.unknown());

export const positiveIntStringSchema = z
  .string()
  .regex(/^\d+$/, "Must be a positive integer")
  .transform((v) => Number(v))
  .refine((v) => Number.isSafeInteger(v) && v >= 1, "Must be a positive integer");

export const booleanQuerySchema = z
  .string()
  .optional()
  .transform((raw, ctx) => {
    if (raw === undefined) return false;
    const normalized = raw.trim().toLowerCase();
    if (normalized === "true" || normalized === "1") return true;
    if (normalized === "false" || normalized === "0") return false;
    ctx.addIssue({
      code: "custom",
      message: "Must be 'true' or 'false'",
    });
    return z.NEVER;
  });

export const stageTypeSchema = trimmedEnum(["REGEX", "AI", "TTS"], "upper");
export type StageType = z.infer<typeof stageTypeSchema>;
