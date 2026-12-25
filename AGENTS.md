# AGENTS.md

Concise guide for coding agents working in **ReadMaxing-v2**.

## Project Overview & Goals

ReadMaxing is an **EPUB-to-audiobook pipeline and synced reader/player** designed for low-cost, self-hosted personal use:

- **Ingest & normalize EPUBs** into structured chapters (`packages/epub`, `tools/epub-cli`).
- **Store novels, pipelines, stages, cursors, auth, and cloud telemetry** on Cloudflare's edge stack (`apps/edge`: Workers + D1 + R2 + Queues + Workers AI).
- **Process chapters asynchronously** via a configurable pipeline of **Regex → AI → TTS** stages on a Python worker (`apps/worker`) that can run locally or on an Oracle Cloud VM (`infra/oracle`).
- **Manage & debug everything** from a Typer + Rich CLI (`apps/cli`).
- **Read and listen** on an Android Jetpack Compose client (`apps/android` + `packages/novel-core`).

Primary engineering goals:
- Keep infrastructure cheap and reliable (edge-first, streaming uploads/ZIPs, bounded queues, idempotent receipts, retry/backoff).
- Keep modules small, testable, and decoupled (shared `packages/edge-client` in Python, shared `packages/epub` in Kotlin).
- Avoid re-learning conventions—update this file when architecture, commands, or key gotchas change.

## Architecture & Data Flow

```text
EPUB file
  └─▶ tools/epub-cli (packages/epub) ─▶ apps/cli (or apps/android)
        └─▶ apps/edge (API Worker: Hono + D1 + R2 + Workers AI)
              ├─▶ apps/edge (cron-feeder Worker: sliding window dispatch + cleanup)
              └─▶ Cloudflare Queue
                    └─▶ apps/worker (Regex → AI → TTS + ffmpeg)
                          └─▶ uploads audio to R2 & receipts/telemetry to API
                                └─▶ apps/android (packages/novel-core) & apps/cli
```

## Repository Map

| Path | Stack | Purpose |
| --- | --- | --- |
| `apps/edge` | TypeScript, Hono, Zod, Vitest (`workerd`) | Two Cloudflare Workers: `workers/api/api.ts` (API) and `workers/cron-feeder.ts` (window feeder + TTL cleanup). Shared logic in `shared/`. D1 SQL migrations in `migrations/`. |
| `apps/worker` | Python 3.11+, `uv`, `ffmpeg` | Pulls queued chapters, runs `stages/` (`regex_stage`, `ai_stage`, `tts_stage` with optional `kokoro`/`phonon`/`zonos3` extras), encodes audio, reports telemetry. |
| `apps/cli` | Python 3.11+, Typer, Rich, Questionary | Management CLI. Command modules in `commands/` (`ai`, `auth`, `cursors`, `novels`, `pipelines`, `stages`, `work`); API wrappers in `api/`. |
| `apps/android` | Kotlin, Jetpack Compose, Gradle | Android reader/player client (ViewModels + Compose UI + unit tests). |
| `packages/edge-client` | Python 3.11+, `httpx`, `python-dotenv` | Shared Edge API HTTP client and `.env.local` loader. Used by `apps/cli` and `apps/worker` as an editable `uv` dependency. |
| `packages/epub` | Kotlin/JVM, Jsoup | Lazy `Closeable` `ZipFile`-based EPUB parser, streaming builder, and `HtmlSimplifier`. Shared with `apps/android` and `tools/epub-cli`. |
| `packages/novel-core` | Kotlin/Android | Shared domain models, Room DB, sync, and cloud telemetry models for Android. |
| `tools/epub-cli` | Kotlin/JVM, `kotlinx.serialization` | CLI wrapper around `packages/epub` used by `apps/cli` (`integrations/epub_cli.py`). |
| `infra/oracle` | Terraform, Python | OCI VM provisioning (`main.tf`, `cloud-init.yaml.tftpl`) and atomic worker deployment (`deploy_worker.py`, `ssh_vm.py`). |
| `.github/workflows` | GitHub Actions | Path-scoped CI: `ci-edge.yml`, `ci-python.yml`, `ci-android.yml`, `ci-epub.yml`, `ci-infra.yml`. |

## Commands (Run Only What Matches Your Changes)

Prefer `.justfile` recipes when available (`just --list`). Exact CI verification commands:

- **Edge (`apps/edge`)**
  - Typecheck & test: `npm --prefix apps/edge run check && npm --prefix apps/edge test`
  - Regen binding types: `npm --prefix apps/edge run typegen`
  - Local dev / migrations: `just edge-db-local`, `just edge-dev`
- **Python (`packages/edge-client`, `apps/worker`, `apps/cli`, `infra/oracle/*.py`)**
  - `uv --directory packages/edge-client run --locked --extra dev pytest -v` (or `just edge-client-test`)
  - `uv --directory apps/worker run --locked python -m unittest discover -s tests -v` (or `just worker-test`)
  - `uv --directory apps/cli run --locked --extra dev pytest -v` (or `just cli-test`)
  - `python3 -m unittest discover -s infra/oracle -p "test_*.py" -v`
- **EPUB & `epub-cli` (`packages/epub`, `tools/epub-cli`)**
  - `./gradlew :packages:epub:test :tools:epub-cli:test :tools:epub-cli:installDist --no-daemon` (or `just epub-test` / `just epub-cli-build`)
- **Android (`apps/android`, `packages/novel-core`)**
  - `./gradlew :packages:novel-core:testDebugUnitTest :apps:android:testDebugUnitTest :apps:android:lintDebug --no-daemon`
- **Infra (`infra/oracle`)**
  - `terraform -chdir=infra/oracle fmt -check -recursive && terraform -chdir=infra/oracle init -backend=false && terraform -chdir=infra/oracle validate` (or `just tf-validate`)

## Key Conventions & Gotchas

- **`snake_case` JSON** is the canonical wire format across `apps/edge`, `epub-cli`, `apps/cli`, and `apps/worker`.
- **Default-deny auth** in `apps/edge/workers/api/api.ts`: new routes require auth unless explicitly added to `PUBLIC_ROUTES` or `BOOTSTRAP_ROUTES`.
- **Edge migrations** in `apps/edge/migrations/` are numbered SQL files; add a new migration rather than rewriting already-applied ones.
- **Shared Python client**: put Edge HTTP/auth/dotenv logic in `packages/edge-client`, not duplicated in `apps/cli` or `apps/worker`.
- **CLI working directory**: `.justfile` runs `uv run --project apps/cli` so caller CWD is preserved for relative EPUB/file paths.
- **Pure Kotlin `packages/epub`**: keep it Android- and JVM-compatible (no `java.desktop` or server-only deps).
- **Secrets & binaries**: never commit `.env.local`, `apps/edge/.dev.vars`, or `*.epub` files. Line endings are LF (`.gitattributes`).
- **Backlog & plan**: `tasks.md` tracks the checklist (Tracks 0–6 are done; Tracks 7–12 are active alongside `WORKTREE_PLAN.md`). Don't re-implement completed items.

## Git & Commit Workflow

- **Prefer frequent, small, focused commits** over large monolithic commits. Commit each logical change (e.g. a single fix, refactor, or test addition) as soon as its relevant checks pass so diffs stay easy to review, revert, and bisect.
- Use Conventional Commit prefixes matching repo history: `feat`, `fix`, `refactor`, `test`, `docs`, `chore`, `ci` with an optional scope (`edge`, `worker`, `cli`, `android`, `epub`, `infra`, `python`, `git`).
  - Example: `fix(edge): handle empty range header on audio GET`
- Work on a dedicated branch rather than committing directly to `master` unless asked otherwise.
- Run only the tests/checks relevant to the paths you modified before committing.
