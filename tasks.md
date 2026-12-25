# ReadMaxing Actionable Backlog

Dependency-ordered commit checklist. Each track can be tackled independently once **Track 0** is complete.

---

## Track 0 — Repo Hygiene & Active Working-Tree Fixes

- [x] **T0.1 `chore(git): unstage 18.6MB epub, ignore *.epub, enforce LF, drop stale .gitkeeps`**
  - Unstage `lewis-carroll_alices-adventures-in-wonderland_john-tenniel.epub`; clean up `.gitignore` (add `*.epub`, remove dead Flutter/schemas rules, un-ignore `.terraform.lock.hcl`); add `.gitattributes` enforcing LF; delete stale `.gitkeep`s in `packages/epub` and `tools/epub-cli`.
  - Verify: `git status` clean of binary & CRLF warnings.
- [x] **T0.2 `fix(cli): normalize epub-cli parse output at boundary and fix raw-chapter selection`**
  - Move camelCase→snake_case normalization from `upload_novel()` into `parse_epub_with_cli()` in `apps/cli/api/novels.py` so `apps/cli/ui/formatters.py` displays real byte counts and titles.
  - Replace `None` cancel check in `apps/cli/ui/prompts.py` / `apps/cli/commands/novel/download_novel.py` with an explicit `_CANCELLED` sentinel so selecting `(None — raw chapters)` doesn't abort.
- [x] **T0.3 `docs: add README, .env.local.example, and missing queue vars in .dev.vars.example`**
  - Document architecture, local setup, and env vars; add `CF_QUEUE_ID` & `CF_QUEUE_API_TOKEN` to `apps/edge/.dev.vars.example`.

---

## Track 1 — Edge Correctness & Workers Best Practices (`apps/edge`)

- [x] **T1.1 `fix(edge): prevent dispatch slot leaks and concurrent double-enqueue in window feeder`**
  - In `apps/edge/shared/window-feeder.ts`: prune stale `chapter_dispatches` past a TTL, claim slots via `INSERT OR IGNORE ... RETURNING` *before* `workQueue.sendBatch()`, cap `batchLimit` at `MAX_QUEUE_BATCH_SIZE` (`100`), and batch cursor completion + promotion atomically.
  - Clear cursor dispatches in `DELETE /cursors/:id` (`apps/edge/workers/api/cursors/routes.ts`).
  - Verify: `npm --prefix apps/edge test` (add tests for stale dispatch expiry, cap at 100, and delete cleanup).
- [x] **T1.2 `fix(edge): fix text-only completion receipts and /work/fail edge cases`**
  - In `apps/edge/workers/api/work/routes.ts`: branch `finalizeReceiptAndAck` on `failureId === null` (not `audioId !== null`); accept unknown/nullable `failed_stage_type` (fixes worker 400 on `UnsupportedStageError`); add `AbortSignal.timeout` on queue API `fetch()`.
  - Verify: `apps/edge/test/work.test.ts` covering text-only completion overwriting a prior failure receipt.
- [x] **T1.3 `fix(edge): validate regex rules on create, fix $0 replacement, fix AI template injection`**
  - Share regex syntax/flag validation (`i`, `m`, `s`) between `apps/edge/workers/api/stages/regex/routes.ts` and `apps/edge/workers/api/novels/download/routes.ts`; fix `$0` handling; make `renderPromptTemplate()` in `apps/edge/workers/api/ai/run/routes.ts` single-pass so `{{text}}` inside `chapter_title` isn't expanded.
  - Verify: `apps/edge/test/stages.test.ts`, `apps/edge/test/novel-download.test.ts`, `apps/edge/test/ai.test.ts`.
- [x] **T1.4 `fix(edge): stream audio uploads to R2 and fix upload race & format validation`**
  - In `apps/edge/workers/api/novels/audio/routes.ts`: replace `c.req.arrayBuffer()` with streaming upload (`FixedLengthStream` + byte-cap `TransformStream` + `crypto.DigestStream("SHA-256")` / `R2PutOptions.sha256`), use atomic `INSERT ... ON CONFLICT DO UPDATE`, return `200` on malformed `Range` headers per RFC 9110, and restrict `audio_format` to an allowlist in `apps/edge/workers/api/stages/tts/routes.ts`.
  - Verify: `apps/edge/test/audio.test.ts`.
- [x] **T1.5 `fix(edge): use env.AI.gateway() binding in Gemini provider with try/catch & timeout`**
  - Replace raw `fetch("https://gateway.ai.cloudflare.com/...")` in `apps/edge/workers/api/ai/providers/gemini.ts` with the AI Gateway binding + error handling.
  - Verify: `apps/edge/test/ai.test.ts`.
- [x] **T1.6 `fix(edge): throttle auth last_used_at writes, fix pagination has_prev, regenerate clean worker types`**
  - Throttle `auth_tokens.last_used_at` updates (`> 60s`) and add CORS in `apps/edge/workers/api/api.ts`; fix `has_prev` when `total === 0` in `apps/edge/workers/api/pagination.ts`; regenerate `apps/edge/types/cron-feeder.d.ts` to purge leaked `.dev.vars` keys.
  - Verify: `npm --prefix apps/edge run check && npm --prefix apps/edge test`.
- [x] **T1.7 `test(edge): extract test/helpers.ts and add cron-feeder Vitest project`**
  - Deduplicate `issueToken` / DB reset across the 10 test files into `apps/edge/test/helpers.ts`; mount `apps/edge/wrangler.cron-feeder.jsonc` in `apps/edge/vitest.config.ts` and add `apps/edge/test/cron-feeder.test.ts`.

---

## Track 2 — Edge De-Bloat & Missing Endpoints (`apps/edge`)

- [x] **T2.1 `refactor(edge): add shared db/param/stage-formatter helpers and flatten ai/ & work/ boilerplate`**
  - Add `apps/edge/workers/api/db.ts` (`chunkedInsert`, `chunkedInQuery`, `assertEntitiesExist`), shared `waitUntilSafe` in `apps/edge/workers/api/utils.ts`, `idParam` middleware (replacing 13 `trimmedParam` blocks), single `apps/edge/workers/api/stages/formatters.ts`, single-query cursor stats join in `apps/edge/workers/api/cursors/routes.ts`, simplified `getQueueConfig()` in `apps/edge/workers/api/work/routes.ts`, and collapse `apps/edge/workers/api/ai/` micro-files.
  - Verify: `check` + all existing Edge tests stay green with ~600+ fewer LOC.
- [x] **T2.2 `feat(edge): add incremental chapter upload (POST /novels/:id/chapters) and DELETE /novels/:id`**
  - Enable uploading chapters in batches (avoiding 128 MB OOM on long novels) and deleting novels with prior R2 audio object cleanup.
- [x] **T2.3 `feat(edge): add failure inspection and retry endpoints (GET/DELETE /work/failures)`**
  - List `chapter_failures` (filterable by novel/pipeline) and clear/retry failed receipts so cursors can re-dispatch them.
- [x] **T2.4 `feat(edge): purge expired chapter_audio (R2 + D1) and expired pairing_codes in cron-feeder`**
  - Enforce `chapter_audio.expires_at` on `GET` and run periodic cleanup in `apps/edge/workers/cron-feeder.ts`.
- [x] **T2.5 `feat(edge): add DELETE/PATCH for pipelines, stages, and TTS engines + paginate /auth/tokens`**
  - Clean up orphaned R2 audio on pipeline deletion; prevent deleting stages referenced by active pipelines with clear `409` errors.

---

## Track 3 — Python Worker Reliability & De-Bloat (`apps/worker`)

- [x] **T3.1 `chore(worker): add pyproject.toml with engine extras and remove fragile REPO_ROOT parent depth`**
  - Replace comment-only `apps/worker/requirements.txt` with `apps/worker/pyproject.toml` (`[kokoro]`, `[phonon]`, `[zonos3]`, `[dev]`); remove `parents[2]`/`parents[4]` assumptions in `apps/worker/main.py` and `apps/worker/stages/models/model.py`.
- [x] **T3.2 `fix(worker): add failure backoff, non-retryable 4xx handling, and HTTP/signal hardening`**
  - Return `RunOutcome (IDLE | COMPLETED | FAILED)` from `run_once()` so failures back off; treat `400/404/413` as permanent and `401/403` as fatal; catch `TimeoutError`/`HTTPException`/`JSONDecodeError` in `apps/worker/client.py`; validate `--visibility-timeout`; fix reentrant logging in signal handler + force-exit on second `SIGINT` in `apps/worker/main.py`.
- [x] **T3.3 `fix(worker): fix ModelManager config reloads, models_dir forwarding, and audio encoding bugs`**
  - Key `ModelManager` (`apps/worker/stages/models/__init__.py`) by `(engine_id, model_name, load_signature)` with a lock; honor `models_dir` in Phonon/Zonos3; add `m4a`/`aac` and `libopus`-safe resampling (44.1kHz → 48kHz/24kHz) + subprocess timeout + empty-PCM guard in `apps/worker/stages/models/model.py`.
- [x] **T3.4 `refactor(worker): lift synthesize() template method into TTSModel and simplify stages`**
  - Deduplicate the 3 copy-pasted `synthesize()` loops across `apps/worker/stages/models/kokoro.py`, `apps/worker/stages/models/phonon.py`, and `apps/worker/stages/models/zonos3.py`; drop `Zonos3MiniGpuModel` and empty `StageExecutionError`; introduce `StageRuntime` passed to `pipeline.run()`.
- [x] **T3.5 `test(worker): share test fakes and add coverage for client.py, main.py, and ffmpeg encoding`**
  - Extract `apps/worker/tests/fakes.py` (removing 4 copy-pasted dummy models) and add unit tests for HTTP errors, malformed messages, signal handling, and `encode_pcm16`.

---

## Track 4 — Shared Python Client & CLI Rewrite (`packages/edge-client` + `apps/cli`)

- [x] **T4.1 `feat(python): extract shared Edge HTTP client and dotenv config package`**
  - Create a small `packages/edge-client/` (`httpx` + `python-dotenv`) supporting JSON + binary streaming, `TimeoutError` wrapping, `429 Retry-After`, URL encoding, and `paginate()`.
- [x] **T4.2 `refactor(worker): switch apps/worker to shared edge-client`**
  - Delete duplicate `urllib` & `.env.local` parsing from `apps/worker/client.py` and `apps/worker/main.py`.
- [x] **T4.3 `refactor(cli): migrate command tree to Typer + Rich and fix .justfile CWD`**
  - Replace `apps/cli/commands/base.py` + 28 command files + dead `__init__.py` barrels with 6 Typer modules (`auth`, `novels`, `stages`, `pipelines`, `cursors`, `ai`), global `--url`/`--token`/`--json`/`--yes`/`--no-input`, and `uv run --project apps/cli` in `.justfile` (preserving caller CWD).
- [x] **T4.4 `refactor(cli): isolate epub-cli bridge and streamline interactive prompts/formatters`**
  - Move `epub-cli` orchestration out of `apps/cli/api/novels.py` into `integrations/epub_cli.py` with source-mtime rebuild check; replace hand-rolled QR renderer with `segno.terminal(compact=True)`; use `questionary` `validate=` callbacks + `Rich` tables.
- [x] **T4.5 `feat(cli): expose missing Edge endpoints (auth, ai, chapters, audio, failures) & drop AI stub`**
  - Add `auth tokens/revoke/me`, `ai generate/run/cache-clear`, `novel chapters/audio/delete`, `stage list --type`, and `work failures`.
- [x] **T4.6 `test(cli): add Typer CliRunner unit test suite and just cli-test recipe`**
  - Test non-TTY flags (`--help`, `--yes`, `--json`), pagination across pages, `epub-cli` fixtures, and error paths.

---

## Track 5 — Kotlin EPUB Android-Ready Refactor (`packages/epub` & `tools/epub-cli`)

- [x] **T5.1 `chore(gradle): centralize Maven repos, drop unused kotlin-test & no-op JDK flags, add .justfile recipes`**
  - Clean up `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`, and add `just epub-test` / `just epub-cli-build`.
- [x] **T5.2 `refactor(epub): replace eager ZipDecoder with lazy Closeable ZipFile reader`**
  - Eliminate full-archive RAM decompression and ZIP-bomb exposure in `packages/epub/src/main/kotlin/com/readmaxing/epub/ZipDecoder.kt`; stream SHA-256 via `HexFormat`; fix URI resolution (`?query`, root-relative, `%` escaping) and `<meta charset>` sniffing.
- [x] **T5.3 `refactor(epub): delete ZipEncoder and stream deterministic ZIP output directly`**
  - Remove `packages/epub/src/main/kotlin/com/readmaxing/epub/zip/ZipEncoder.kt` and write directly to `ZipOutputStream` with fixed timestamps, `STORED` media entries, and `zip.finish()`.
- [x] **T5.4 `refactor(epub): replace XmlDocument with Jsoup XML parser`**
  - Delete `packages/epub/src/main/kotlin/com/readmaxing/epub/XmlDocument.kt` and parse `container.xml`, OPF, nav, and NCX via Jsoup's `Parser.xmlParser()` (XXE-safe, handles EPUB 2 `&nbsp;` entities, identical on JVM 17 & Android).
- [x] **T5.5 `fix(epub): fix EPUB 3 round-trip (xmlns:epub, image paths, cover detection, href encoding)`**
  - Add `xmlns:epub` to generated chapters, preserve/resolve cover identity via OPF metadata, rewrite/preserve relative image paths, percent-encode `href`s, guard empty TOC titles, and detect `META-INF/encryption.xml` DRM.
- [x] **T5.6 `refactor(epub): introduce symmetric lazy EpubMetadata/EpubResource model and slim EpubBuilder`**
  - Replace the 815-line Java-style `packages/epub/src/main/kotlin/com/readmaxing/epub/EpubBuilder.kt` and asymmetric `Novel` with a symmetric `EpubBook : Closeable` + `EpubMetadata` + lazy `EpubResource(href, mediaType, properties, openStream)`.
- [x] **T5.7 `fix(epub): simplify HtmlSimplifier, fix whitespace/block bugs, add preserveIds & fragment mode`**
  - Collapse the 3 duplicated walkers in `packages/epub/src/main/kotlin/com/readmaxing/epub/HtmlSimplifier.kt`, fix `<td>`/`<li>`/`<br>`/`\u3000` spacing bugs, add `preserveIds` (for footnotes & SMIL), and default to body fragments instead of `<html><head></head><body>` boilerplate.
- [x] **T5.8 `refactor(epub-cli): migrate to kotlinx.serialization (snake_case) and streaming I/O`**
  - Replace Gson in `tools/epub-cli/src/main/kotlin/com/readmaxing/epub/cli/Main.kt` (removing the 6-field `BuildChapterInput` hack and null-safety crashes), standardize on `snake_case`, stream stdin/output file directly, and skip reading image bytes on `parse`.
- [x] ~~**T5.9 `feat(epub): add EPUB 3 Media Overlays (SMIL) and audio resource support`**~~ *(skipped — TTS audio is served separately via Edge/Worker; `EpubResource` + `preserveIds` remain ready if ever needed)*
  - Leverage `EpubResource` + preserved `id`s to read/write `application/smil+xml` and audio tracks cleanly for Android audiobook sync.

---

## Track 6 — Oracle Infra Hardening & CI (`infra/oracle` + `.github`)

- [x] **T6.1 `fix(infra): lock down OCI networking, pin non-Minimal Ubuntu, track lockfile, ignore user_data drift`**
  - Default `enable_http_https = false`, require explicit `ssh_allowed_cidrs` (no `0.0.0.0/0` default), filter out Minimal Ubuntu images, commit `.terraform.lock.hcl`, add `ignore_changes` on `metadata["user_data"]`, and configure OCI Object Storage remote state backend.
- [x] **T6.2 `fix(infra): harden worker systemd service and fix deploy secret/shell bugs`**
  - Run worker as dedicated non-sudo `readmaxing` user with `NoNewPrivileges=true`, `ProtectSystem=strict`, `PrivateTmp=true`, `TimeoutStopSec=600`, `StartLimitBurst`, and journald size caps; fix `sudo tee` → `chmod 600` secret race, validate `--service-name`, and stop silently reusing VM #1's token from `.env.local`.
- [x] **T6.3 `refactor(infra): move OS/systemd provisioning into cloud-init and shrink deploy_worker.py`**
  - Make deploys atomic (stage release dir → test → symlink swap → restart); drop dead `dnf`/`yum` branches; clean up `.justfile`'s 500-char inline `python -c` recipes (`ssh` key support, remove dead `tf-env`).
- [x] **T6.4 `ci: add GitHub Actions workflow for Edge, Worker, CLI, Gradle, and Terraform`**
  - Run `edge check/test`, `worker-test`, `cli-test`, `gradlew test`, and `terraform fmt/validate` on PRs.

---

## Open Alignment Questions

1. **Starting priority:** Which track (or specific commit IDs, e.g. `T0.1–T0.3` + `T1.1–T1.4`) should we tackle first?
2. **Oracle deployment (`T6.3`):** Keep bare-metal `cloud-init` + `systemd`, or containerize `apps/worker` with Docker?
3. **Shared Python client (`T4.1`):** Okay with adding an internal `packages/edge-client` workspace package (with `httpx` + `python-dotenv`), or prefer keeping zero third-party HTTP deps in `apps/worker`?
4. **EPUB CLI JSON casing (`T5.8`):** Confirm `snake_case` everywhere as the canonical schema across `epub-cli`, `apps/cli`, and `apps/edge`?

---

## Active External Work & Baseline (`master` @ `33ee3ca`)

- **Code review fixes** (`EDGE-01..16`, `PY-01..19`, `AND-01..22`, `INFRA-01..16`), **Chat**, **Cloud page & charts**, and **Worker telemetry** are now merged on `master` (D1 migrations at `0009`, Room schema at `v2`).
- **Swarm design review (`impeccable` skill)** — still in progress (`T11.2` waits for its final recommendations).
- See [`WORKTREE_PLAN.md`](WORKTREE_PLAN.md) for the Wave 0 pre-work setup and parallel sub-agent worktree execution plan.

---

## Track 7 — Audio Storage, Compression & Export

- [ ] **T7.1 `feat(audio): default TTS stages to Opus (24–32 kbps) with MB/hr encoding warnings`**
  - Default new TTS stages to `opus` @ 24 kHz / 24–32 kbps (~11–14 MB/hr) in `apps/edge/workers/api/stages/tts/routes.ts`, `apps/worker/stages/models/model.py`, `apps/cli/commands/stages.py`, and Android stage creation UI; drop AAC as a recommended preset (do not hard-block other formats).
  - Add a live estimated MB/hr readout + warning badge when format/bitrate exceeds a configurable threshold.
- [ ] **T7.2 `feat(audio): treat R2 as a rolling buffer with delete-on-ack and async Android downloads`**
  - In `apps/edge/workers/api/novels/audio/routes.ts` and `apps/edge/workers/cron-feeder.ts`: add shorter configurable TTL and an ack/release endpoint so audio downloaded by the client can be purged from R2 promptly (avoiding the ~500-chapter R2 cap).
  - In `packages/novel-core/src/main/java/com/readmaxing/core/storage/AudioStore.kt` & Android: replace eager full-instance downloads with a background async downloader (sliding window ahead of the current chapter) with pause/resume/retry and local cache status.
- [ ] **T7.3 `feat(edge): add pluggable audio storage router (R2 default + S3-compatible overflow)`**
  - Add a storage router interface in `apps/edge` keyed by a `backend_id` column on `chapter_audio` (D1 migration).
  - Default to R2, and support a second S3-compatible backend (e.g., Backblaze B2 or Oracle Object Storage) for overflow or longer retention.
- [ ] **T7.4 `feat(tts): improve audio stage configuration and add voice/preset samples`**
  - Render engine `param_schema_json` controls cleanly in Android stage creation UI and CLI.
  - Add short sample audio playback previews per engine/voice/bitrate before creating a stage.
- [ ] **T7.5 `feat(android): add user-selectable audio export (TBD format matrix)`**
  - Export downloaded chapter audio via Android Storage Access Framework (SAF).
  - *Decision needed before implementation:* confirm exact export formats (e.g., M4B, ZIP of MP3/Opus, per-chapter folder) and whether on-device transcoding is required.

---

## Track 8 — Worker Concurrency, Backpressure & Edge Light Stages

- [ ] **T8.1 `feat(worker): add configurable concurrency with shared in-memory ModelManager`**
  - Refactor `SimpleRunner` / `apps/worker/main.py` and `apps/worker/stages/models/__init__.py` to support configurable I/O + inference threads sharing a single loaded `ModelManager` instance (thread-safe inference lock / work queue) so model weights are not duplicated in RAM.
  - Overlap chapter prefetching and audio upload I/O with TTS synthesis.
- [ ] **T8.2 `feat(worker,edge): extend worker telemetry with speed/RTF reporting and self-non-acceptance`**
  - Extend `apps/worker/telemetry.py` and `apps/edge/workers/api/work/routes.ts` (building on `0008_cloud_telemetry.sql`'s `worker_nodes`) to track rolling processing speed (chars/sec, RTF) and memory pressure.
  - Allow slow or overloaded workers to decline/skip leasing jobs for stages they cannot process efficiently, preventing slow nodes from bottlenecking the queue.
- [ ] **T8.3 `feat(edge): offload regex-only and AI-only pipelines to Cloudflare Workers`**
  - Add an Edge queue consumer execution path in `apps/edge` that processes pipelines containing only `regex` and/or `ai` stages directly on Cloudflare Workers without invoking a Python TTS worker.
- [ ] **T8.4 `spike(tts): design live TTS streaming from workers via secondary queue`** *(deferred until `T7.2` and `T8.1` land)*
  - Define chunk framing and a secondary queue/channel so workers can stream audio chunks while synthesizing and clients can play/buffer ahead of chapter completion.

---

## Track 9 — Pipeline & Novel Data Model Extensions

- [ ] **T9.1 `feat(epub): add start/end chapter range filtering on EPUB import`**
  - Support optional `start_chapter` / `end_chapter` selection during Import EPUB across `packages/epub`, `tools/epub-cli`, `apps/cli`, `packages/novel-core/.../EpubTransferService.kt`, and Android Import EPUB UI (importing into a single novel; auto-split into multiple parts can be layered later).
- [ ] **T9.2 `feat(pipeline): add read-only lookback of previous N chapters for compute stages`**
  - Allow compute stages (e.g., AI stages) to declare a read-only `lookback_chapters` count (e.g., 1–3 prior chapters) so context flows deterministically without mutable cross-novel state invalidation issues.
- [ ] **T9.3 `feat(android): improve local vs. cloud storage management and deletion`**
  - Clearly distinguish **Local Only**, **Synced**, and **Cloud Only** states for novels, instances, and cached audio in `packages/novel-core` and Android UI (`HomeScreen.kt`, `OpenInstanceScreen.kt`).
  - Add granular delete actions: *Delete local audio*, *Delete local book*, *Delete cloud audio/instance*, and *Delete everywhere*.

---

## Track 10 — Edge Stats, Usage Limits & Image Generation Endpoint

- [ ] **T10.1 `fix(cloud): unify 1d / 7d / 30d stats chart rendering`**
  - Fix `val useBars = points.size <= 7` in `apps/android/src/main/java/com/readmaxing/android/ui/cloud/CloudCharts.kt` (line 169), which forces the 7-day daily series into a bar histogram while 1d (24 hourly points) and 30d (30 daily points) render as smooth area/line curves; unify chart style across all windows.
- [ ] **T10.2 `feat(cloud): add dedicated processing queue window and improved cloud stats`**
  - Extend `apps/edge/workers/api/cloud/{routes,analytics}.ts` and `apps/android/src/main/java/com/readmaxing/android/ui/cloud/{CloudScreen,CloudSheets,CloudViewModel}.kt` with a clear Processing Queue window showing active dispatches, pending cursor backlog, retries, and failures (`GET/DELETE /work/failures`).
  - Surface R2 storage usage, estimated buffered chapters remaining, and worker throughput.
- [ ] **T10.3 `feat(edge): enforce R2 storage and daily AI usage limits`**
  - Add configurable limits for: (1) R2 storage bytes & max buffered chapters, and (2) daily AI request / token budget (leveraging `ai_usage_events` from `0008_cloud_telemetry.sql`), returning clear `429`/`403` errors with Cloud UI indicators.
- [ ] **T10.4 `feat(edge,android): add dedicated image generation endpoint and novel cover tool`**
  - Add a dedicated image endpoint (e.g., `POST /images/generate` + novel cover attachment route) separate from text-focused `/ai/generate` so future in-chapter images can reuse it.
  - Add Android UI to generate or manually set/upload a novel cover via `CoverStore.kt`.

---

## Track 11 — Android UI, UX & Performance

- [ ] **T11.1 `fix(android): lazy-create chats and align instance stage pipeline card`**
  - In `apps/android/src/main/java/com/readmaxing/android/ui/chat/{ChatViewModel,ChatScreen}.kt`: only persist/create a new chat session when a prompt is actually run (not on screen open / new-chat tap), and fix remaining chat bugs (state, scroll, focus).
  - Align the "Create Instance Stage Pipeline" UI component with `apps/android/src/main/java/com/readmaxing/android/ui/components/PipelineReviewCard.kt` (the display-pipeline skill card rendered inside the chat window).
- [ ] **T11.2 `refactor(android): clean up general UI, Cloud page, and Settings`** *(awaits swarm design review)*
  - Apply post-design-review polish across general UI, `CloudScreen.kt`, and `SettingsScreen.kt`.
- [ ] **T11.3 `feat(android): add toggle to hide top system bar (clock/battery/icons)`**
  - Persist toggle in `apps/android/src/main/java/com/readmaxing/android/data/ReaderPreferences.kt` and wire an immersive status-bar toggle in `TextReaderScreen.kt` / `AudioPlayerScreen.kt` using `WindowInsetsControllerCompat`.
- [ ] **T11.4 `perf(android): improve app responsiveness and fix back-navigation lag`**
  - Profile Compose recompositions, synchronous Room/disk reads, and screen teardown during back navigation (`ReadMaxingNavHost.kt`, `HomeViewModel.kt`, `TextReaderViewModel.kt`, `AudioPlayerViewModel.kt`).
- [ ] **T11.5 `feat(android): add OLED black theming with variable accent color`**
  - Extend `apps/android/src/main/java/com/readmaxing/android/ui/theme/Theme.kt` and `ReaderPreferences.kt` (or theme prefs) + `SettingsScreen.kt` to offer a pitch-black OLED theme mode with user-selectable variable accent color.

---

## Track 12 — Exploratory Spikes

- [ ] **T12.1 `spike(mcp): evaluate remote MCP control from the Gemini app`**
  - Assess exposing ReadMaxing's Edge API as a remote MCP server (novels, cursors, queue status, triggers, cover generation) and verify Gemini app auth/compatibility requirements.


