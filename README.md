# ReadMaxing

EPUB-to-audiobook pipeline and synced reader/player built on Cloudflare Workers, a Python TTS worker (local or Oracle Cloud), a Python management CLI, a Kotlin EPUB library, and an Android Compose client.

## Layout

- `apps/edge` — Cloudflare Workers API + cron window feeder (D1, R2, Queues, Workers AI)
- `apps/android` — Android Compose reader/player client
- `apps/cli` — Interactive CLI for auth pairing, novels, pipelines, stages, and cursors
- `apps/worker` — Compute worker that pulls queued chapters, runs pipelines (Regex / AI / TTS), and uploads audio
- `packages/edge-client` — Shared Python HTTP client and `.env.local` loader for the Edge API
- `packages/epub` — Kotlin EPUB parser and builder library
- `packages/novel-core` — Shared Kotlin/Android core library (Room DB, sync, models)
- `tools/epub-cli` — Kotlin CLI wrapper around `packages/epub` used by `apps/cli`
- `infra/oracle` — Terraform and deploy script for running `apps/worker` on an Oracle Cloud VM

## Prerequisites

- [just](https://github.com/casey/just)
- Node.js + npm (for `apps/edge`)
- Python 3.12+ and [uv](https://docs.astral.sh/uv/) (for `apps/cli` and `apps/worker`)
- JDK 17+ (for `packages/epub`, `packages/novel-core`, `apps/android`, and `tools/epub-cli`)
- Terraform 1.6+ (for `infra/oracle`)
- `ffmpeg` (for TTS audio encoding in `apps/worker`)

## Local Setup

1. Copy the example environment files and fill in your values:
   ```sh
   cp .env.local.example .env.local
   cp apps/edge/.dev.vars.example apps/edge/.dev.vars
   ```
   Generate a `BOOTSTRAP_SECRET` with `just gen-bootstrap` and put it in both files.

2. Install dependencies:
   ```sh
   npm --prefix apps/edge install
   just cli-install
   just worker-install
   ```

3. Apply local D1 migrations and start the Edge API:
   ```sh
   just edge-db-local
   just edge-dev
   ```

4. Pair an admin token (and a worker token when running `apps/worker`):
   ```sh
   just pair --role admin
   just cli auth redeem
   ```

## Common Commands

Run `just --list` for all recipes. Key commands:

| Command | Description |
| --- | --- |
| `just edge-dev` | Run Cloudflare Workers locally |
| `just edge-test` | Run Edge API test suite |
| `just edge-check` | Typecheck `apps/edge` |
| `just edge-deploy` | Deploy Cloudflare Workers |
| `just cli` | Launch the interactive CLI |
| `just cli-test` | Run Python CLI unit tests |
| `just edge-client-test` | Run shared Python `edge-client` unit tests |
| `just worker` | Run the Python TTS worker |
| `just worker-test` | Run Python worker unit tests |
| `just epub-test` | Run Kotlin EPUB library and `epub-cli` tests |
| `just tf-validate` | Format-check and validate Oracle Terraform config |

## Environment Variables

- **Root `.env.local`** (see `.env.local.example`): used by `.justfile`, `apps/cli`, `apps/worker`, and `infra/oracle/deploy_worker.py` (`WORKER_URL`, `BOOTSTRAP_SECRET`, `ADMIN_TOKEN`, `WORKER_TOKEN`, `CLOUDFLARE_API_TOKEN`, optional `READMAXING_MODELS_DIR` and `ORACLE_SSH_*`).
- **Edge `apps/edge/.dev.vars`** (see `apps/edge/.dev.vars.example`): local Wrangler secrets (`BOOTSTRAP_SECRET`, `CF_ACCOUNT_ID`, `CF_AIG_TOKEN`, `CF_QUEUE_ID`, `CF_QUEUE_API_TOKEN`).

## Contributing & Agents

See [AGENTS.md](AGENTS.md) for architecture notes, repository conventions, verification commands, and commit guidelines.
