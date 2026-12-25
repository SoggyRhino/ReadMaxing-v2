# ReadMaxing-v2 — Sub-Agent Worktree Concurrency & Implementation Plan

Concurrency plan for [`tasks.md`](tasks.md) (**Tracks 7–12**, 19 tasks total; Tracks 0–6 complete), grounded in `master` @ `33ee3ca` (with code-review fixes, Chat, Cloud page/charts, `PipelineReviewCard`, `ReaderPreferences`, worker `telemetry.py`, D1 migration `0009`, and Room schema `v2` all merged).

---

## 1. Readiness Summary

| Status | Count | Tasks | Notes |
| :--- | :---: | :--- | :--- |
| **Wave 0 — Pre-Work Setup** | **1** | Pre-split monoliths & prefs | Run first on `master` to unlock maximum Wave 1 parallelism |
| **Wave 1 — Ready Now (Parallel)** | **9** | `T7.1`, `T8.1`, `T9.1`, `T10.1`, `T10.4` *(Edge)*, `T11.1`, `T11.3`, `T11.5`, `T12.1` | Disjoint ownership after Wave 0 (`T10.1` and `T11.1` are now unblocked on `master`) |
| **Wave 2 — Core Architecture (Parallel)** | **6** | `T7.2`, `T8.2`, `T8.3`, `T9.2`, `T10.2`, `T11.4` | Build on Wave 1 foundations / D1 schema reservations |
| **Wave 3 — Extensions (Parallel)** | **4** | `T7.3`, `T7.4`, `T9.3`, `T10.3` | Depend on `T7.2`, `T7.1`, or Room `v3` landing first |
| **Blocked / Deferred** | **3** | `T11.2`, `T7.5`, `T8.4` | `T11.2` awaits swarm design review; `T7.5` needs export format matrix; `T8.4` deferred until `T7.2` + `T8.1` land |

---

## 2. Wave 0 — Pre-Work Setup (Run First to Unlock Concurrency)

Before fanning out Wave 1 worktrees, the implementation agent should land one small, zero-behavior-change prep commit on `master`:

1. **Split `apps/android/src/main/java/com/readmaxing/android/ui/home/CreationScreens.kt` (~2,200 LOC)** into 4 focused files:
   - `ImportEpubScreen.kt` (owned by `T9.1`)
   - `CreateInstanceScreen.kt` (owned by `T11.1`)
   - `CreatePipelineScreen.kt` (owned by `T11.1` / future pipeline work)
   - `CreateStageScreen.kt` (owned by `T7.1`, then `T7.4`)
2. **Add preference keys & reactive flows to `apps/android/src/main/java/com/readmaxing/android/data/ReaderPreferences.kt`** (or a sibling `AppearancePreferences.kt`):
   - `hideStatusBar: Boolean` (for `T11.3`)
   - `oledBlackEnabled: Boolean` & `accentColorKey: String` (for `T11.5`)
   - Prevents `T11.3` and `T11.5` from colliding on `ReaderPreferences.kt`.
3. **(Optional) Keep `CloudScreen.kt` (1,928 LOC) cleanly sectioned:**
   - `T10.1` only needs `CloudCharts.kt` (specifically line 169: `val useBars = points.size <= 7`), keeping `CloudScreen.kt` untouched in Wave 1 so `T10.2` has clean ownership in Wave 2.
4. **Verify baseline build & tests pass** (`just edge-check && just edge-test`, `just worker-test`, `just cli-test`, `./gradlew test`).

---

## 3. Critical Merge-Conflict Hotspots

| Hotspot | Affected Tasks | Why It Collides | Mitigation |
| :--- | :--- | :--- | :--- |
| **D1 Migrations** (`apps/edge/migrations/0010_*.sql+`) | `T10.4` (`0010`), `T7.2` (`0011`), `T8.2` (`0012`), `T9.2` (`0013`), `T7.3` (`0014`), `T10.3` (`0015`) | Current latest is `0009_indexes.sql`. Sequential numeric prefixes collide if two worktrees both pick `0010`. | Use the reserved migration numbers in Section 5, or stage SQL as `PENDING_<task>.sql` and number at merge time. |
| **Room DB Schema** (`ReadMaxingDatabase.kt`, currently `version = 2`) | `T7.2` (`v3`), `T9.3` (`v4` if needed) | Single `version` counter + exported JSON schema in `packages/novel-core/schemas/.../`. | Only one active worktree per wave may bump Room `version`. |
| **Android Creation Monolith** (`CreationScreens.kt`) | `T7.1`, `T7.4`, `T9.1`, `T11.1` | Single ~2,200-LOC file housing all 4 creation flows. | Resolved by **Wave 0** file split. |
| **Library & API Monolith** (`ReadMaxingLibraryImpl.kt`, `EdgeApiClient.kt`, `EdgeModels.kt`) | `T7.2`, `T7.4`, `T7.5`, `T9.1`, `T9.3`, `T10.2`, `T10.4` | 1,800+ LOC central facade in `packages/novel-core`. | Serialize major `novel-core` work across waves (`T9.1` W1 → `T7.2` W2 → `T9.3` W3). |
| **Edge Audio Routes & Cron** (`audio/routes.ts`, `cron-feeder.ts`) | `T7.2`, `T7.3`, `T10.3` | All three modify R2 upload/delete/retention/quota logic. | Strictly serialize across waves: `T7.2` (W2) → `T7.3` (W3) → `T10.3` (W3 after `T7.3` merge). |
| **Edge Router & Wrangler** (`api.ts`, `wrangler.*.jsonc`, `types/*.d.ts`) | `T10.4`, `T8.3`, `T7.3`, `T10.3` | Additive route mounts and generated `types/*.d.ts`. | Keep route modules isolated in subdirectories; regenerate `types/*.d.ts` right after each Edge merge. |

---

## 4. Dependency Graph

```mermaid
flowchart LR
    W0["Wave 0 Pre-Work<br/>Split CreationScreens.kt<br/>+ Prefs keys (ReaderPreferences)"]

    subgraph Wave1["Wave 1 — Max Concurrency (Up to 9 Worktrees)"]
        T81["T8.1 Worker Concurrency"]
        T91["T9.1 EPUB Chapter Range"]
        T71["T7.1 Opus Defaults + MB/hr"]
        T101["T10.1 Fix 7d Chart Histogram"]
        T104E["T10.4 Image Gen API (Edge)"]
        T111["T11.1 Lazy Chat + Pipeline Card"]
        T113["T11.3 Hide Status Bar"]
        T115["T11.5 OLED + Accent Theme"]
        T121["T12.1 MCP Spike (Doc)"]
    end

    subgraph Wave2["Wave 2 — Core Architecture (Up to 6 Worktrees)"]
        T72["T7.2 R2 Rolling Buffer<br/>+ Async Android Download"]
        T82["T8.2 Worker Telemetry<br/>+ Self-Non-Acceptance"]
        T83["T8.3 Edge Light Stages"]
        T92["T9.2 Lookback N Chapters"]
        T102["T10.2 Cloud Queue Window<br/>+ Storage Stats"]
        T114["T11.4 Android Perf + Back Lag"]
    end

    subgraph Wave3["Wave 3 — Extensions (Up to 4 Worktrees)"]
        T73["T7.3 Audio Storage Router"]
        T74["T7.4 TTS Param UI + Samples"]
        T93["T9.3 Local vs Cloud Deletion"]
        T103["T10.3 R2 & Daily AI Limits"]
    end

    subgraph Deferred["Blocked / Deferred"]
        T112["T11.2 UI/Cloud/Settings Cleanup<br/>(Awaits Design Review)"]
        T75["T7.5 Audio Export<br/>(Needs Format Matrix)"]
        T84["T8.4 Live TTS Streaming<br/>(After T7.2 + T8.1)"]
    end

    W0 --> T71
    W0 --> T91
    W0 --> T111
    W0 --> T113
    W0 --> T115

    T81 --> T82
    T81 --> T84
    T71 --> T72
    T71 --> T74
    T101 --> T102
    T72 --> T73
    T72 --> T84
    T72 --> T93
    T72 --> T103
    T73 --> T103
    T104E --> T93
```

---

## 5. Parallel Worktree Waves & Exclusive Ownership

### Wave 1 — Up to 9 Concurrent Worktrees (After Wave 0)

| Worktree Branch | Task | Exclusive File Ownership | Migrations / Schema | Verification |
| :--- | :--- | :--- | :--- | :--- |
| `wt/worker-concurrency` | **T8.1** | `apps/worker/main.py`, `simple_runner.py`, `stages/models/__init__.py`, `tests/test_main.py`, `test_simple_runner.py` | None | `just worker-test` |
| `wt/epub-range-import` | **T9.1** | `packages/epub/**`, `tools/epub-cli/**`, `apps/cli/api/novels.py`, `apps/cli/commands/novels.py`, `packages/novel-core/.../EpubTransferService.kt`, `ImportEpubScreen.kt` | None | `./gradlew test && just cli-test` |
| `wt/opus-defaults` | **T7.1** | `apps/edge/workers/api/stages/tts/routes.ts`, `apps/worker/stages/models/model.py`, `apps/cli/commands/stages.py`, `CreateStageScreen.kt` | None | `just edge-test && just worker-test && just cli-test` |
| `wt/cloud-chart-7d` | **T10.1** | `apps/android/src/main/java/com/readmaxing/android/ui/cloud/CloudCharts.kt` *(fix line 169 `val useBars = points.size <= 7`)* | None | `./gradlew :apps:android:testDebugUnitTest` |
| `wt/image-gen-api` | **T10.4** *(Phase 1: Edge + CoverStore)* | `apps/edge/workers/api/images/**` *(new)*, `apps/edge/workers/api/api.ts` *(mount only)*, `packages/novel-core/.../CoverStore.kt` | D1 `0010_images.sql` | `just edge-check && just edge-test` |
| `wt/chat-and-pipeline-card` | **T11.1** | `apps/android/.../ui/chat/{ChatScreen,ChatViewModel}.kt`, `apps/android/.../ui/components/PipelineReviewCard.kt`, `CreateInstanceScreen.kt`, `ChatViewModelTest.kt` | None | `./gradlew :apps:android:testDebugUnitTest` |
| `wt/android-immersive` | **T11.3** | `apps/android/.../ui/reader/{TextReaderScreen,TextReaderViewModel}.kt`, `apps/android/.../ui/audio/{AudioPlayerScreen,AudioPlayerViewModel}.kt` | None | `./gradlew :apps:android:testDebugUnitTest` |
| `wt/android-theme` | **T11.5** | `apps/android/.../ui/theme/Theme.kt`, `MainActivity.kt`, `SettingsScreen.kt`, `SettingsViewModel.kt` | None | `./gradlew :apps:android:testDebugUnitTest` |
| `wt/spike-mcp` | **T12.1** | Design/research doc only (no code edits) | None | N/A |

---

### Wave 2 — Up to 6 Concurrent Worktrees (After Wave 1 Merges)

| Worktree Branch | Task | Exclusive File Ownership | Migrations / Schema | Verification |
| :--- | :--- | :--- | :--- | :--- |
| `wt/r2-rolling-buffer` | **T7.2** | `apps/edge/workers/api/novels/audio/routes.ts`, `apps/edge/workers/cron-feeder.ts`, `packages/novel-core/.../AudioStore.kt`, `ReadMaxingLibraryImpl.kt` *(audio download)*, `ReadMaxingDatabase.kt` | D1 `0011_audio_ack.sql` + **Room `v3`** | `just edge-test && ./gradlew test` |
| `wt/worker-telemetry` | **T8.2** | `apps/worker/telemetry.py`, `apps/worker/client.py`, `apps/worker/simple_runner.py`, `apps/edge/workers/api/work/routes.ts` | D1 `0012_worker_backpressure.sql` | `just worker-test && just edge-test` |
| `wt/edge-light-stages` | **T8.3** | `apps/edge/workers/light-consumer.ts` *(new)*, `apps/edge/shared/window-feeder.ts`, wrangler config | None | `just edge-check && just edge-test` |
| `wt/stage-lookback` | **T9.2** | `apps/edge/workers/api/stages/ai/routes.ts`, `apps/edge/workers/api/ai/routes.ts`, `apps/worker/stages/ai_stage.py`, `apps/worker/pipeline.py` | D1 `0013_stage_lookback.sql` | `just edge-test && just worker-test` |
| `wt/cloud-queue-stats` | **T10.2** | `apps/edge/workers/api/cloud/{routes,analytics}.ts`, `apps/android/.../ui/cloud/{CloudScreen,CloudSheets,CloudViewModel}.kt`, `CloudModels.kt`, `CloudViewModelTest.kt` | None | `just edge-test && ./gradlew :apps:android:testDebugUnitTest` |
| `wt/android-perf` | **T11.4** | `apps/android/.../ui/navigation/ReadMaxingNavHost.kt`, `HomeViewModel.kt`, `TextReaderViewModel.kt`, `AudioPlayerViewModel.kt` | None | `./gradlew :apps:android:testDebugUnitTest` |

---

### Wave 3 — Up to 4 Concurrent Worktrees (After Wave 2 Merges)

| Worktree Branch | Task | Exclusive File Ownership | Migrations / Schema | Notes |
| :--- | :--- | :--- | :--- | :--- |
| `wt/audio-storage-router` | **T7.3** | `apps/edge/shared/storage-router.ts` *(new)*, `apps/edge/workers/api/novels/audio/routes.ts`, `cron-feeder.ts` | D1 `0014_audio_backend_id.sql` | Merge **before** `T10.3` wires R2 byte-quota hooks |
| `wt/tts-samples` | **T7.4** | `apps/edge/workers/api/stages/tts/samples.ts` *(new)*, `apps/worker/benchmark.py`, `CreateStageScreen.kt`, `apps/cli/commands/stages.py` | None | Independent from Edge storage/limits |
| `wt/local-vs-cloud` | **T9.3** | `packages/novel-core/.../ReadMaxingLibraryImpl.kt`, `DomainModels.kt`, `ReadMaxingDatabase.kt`, `HomeScreen.kt`, `OpenInstanceScreen.kt` (+ `T10.4` cover UI picker) | **Room `v4`** *(if needed)* | Independent from Edge work |
| `wt/edge-usage-limits` | **T10.3** | `apps/edge/workers/api/limits.ts` *(new)*, `apps/edge/workers/api/ai/routes.ts`, `apps/edge/workers/api/cloud/routes.ts` | D1 `0015_usage_limits.sql` | Reuses `ai_usage_events` (`0008`); integrate R2 hook after `T7.3` |

---

### Wave 4 — Blocked / Deferred

| Task | Unblocking Condition |
| :--- | :--- |
| **T11.2** UI, Cloud, Settings polish | Active swarm design review (`impeccable`) finishes; run **last** on UI screens |
| **T7.5** User-selectable audio export | Confirm format matrix (M4B / ZIP of MP3/Opus / folder & on-device transcoding) |
| **T8.4** Live TTS streaming via secondary queue | `T7.2` + `T8.1` landed on `master` |

---

## 6. Sub-Agent Worktree Guardrails

1. **Migration reservation:** Never pick `000X` ad-hoc. Follow the reserved numbers above (`0010`–`0015`) or place SQL in `apps/edge/migrations/PENDING_<task>.sql` and assign the next number during merge.
2. **Room schema serialization:** Never bump `ReadMaxingDatabase.version` (currently `2`) in two concurrent worktrees. Always run `./gradlew :packages:novel-core:testDebugUnitTest` and commit the updated schema JSON.
3. **Generated Edge types:** Avoid committing `apps/edge/types/*.d.ts` churn across parallel PRs unless required for typecheck; regenerate cleanly on merge.
4. **Required CI gate before merging any worktree:**
   - Edge: `just edge-check && just edge-test`
   - Worker: `just worker-test`
   - CLI: `just cli-test`
   - Kotlin / Android: `./gradlew test`
