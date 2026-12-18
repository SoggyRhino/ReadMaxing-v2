import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vitest/config";

export default defineConfig(async () => {
  const migrations = await readD1Migrations("./migrations");

  return {
    test: {
      projects: [
        {
          plugins: [
            cloudflareTest({
              wrangler: { configPath: "./wrangler.api.jsonc" },
              remoteBindings: false,
              miniflare: {
                bindings: {
                  TEST_MIGRATIONS: migrations,
                  BOOTSTRAP_SECRET: "rm_boot_test_bootstrap_secret_value_32chars",
                },
              },
            }),
          ],
          test: {
            name: "api",
            include: ["test/**/*.test.ts"],
            exclude: ["test/cron-feeder.test.ts"],
            setupFiles: ["./test/setup.ts"],
          },
        },
        {
          plugins: [
            cloudflareTest({
              wrangler: { configPath: "./wrangler.cron-feeder.jsonc" },
              remoteBindings: false,
              miniflare: {
                bindings: {
                  TEST_MIGRATIONS: migrations,
                },
              },
            }),
          ],
          test: {
            name: "cron-feeder",
            include: ["test/cron-feeder.test.ts"],
            setupFiles: ["./test/setup.ts"],
          },
        },
      ],
    },
  };
});
