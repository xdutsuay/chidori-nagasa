# Codebase Optimization Audit

**Branch:** `feat/companion-multi-desktop` (HEAD `f674573`)
**Scope:** read-only audit of `app/src/main` (Kotlin + JNI/C++) and build config. No code changes made.
**Out of scope exclusions:** wire-contract changes, native ABI changes, and any change that alters pairing/protocol semantics (see final section).

This is a prioritized, evidence-based roadmap. Severities: **P0** = user-visible regression / crash / OOM risk on supported devices; **P1** = measurable perf/battery/memory win with modest risk; **P2** = hygiene / future-proofing. Effort: **S** (<1 day), **M** (1–3 days), **L** (>3 days). "Measure" flags items that need a device/benchmark measurement before committing.

---

## 1. Startup / cold start

- **O1.1 — Eager singletons + DB in `App.onCreate` (main process)** — P1
  - Evidence: `app/src/main/java/com/xdutsuay/chidori/App.kt:157-166` builds `AppDatabase`, repos, `CoordinatorRepository`, `CompanionMonitorDriver`, `NeedsYouBadgePoller` synchronously in `onCreate` after binding `InferenceClient`. `AppDatabase.getInstance` runs migrations on first access; `companionDriver.start()` and badge poller start immediately.
  - Fix: defer `CoordinatorRepository`/driver/badge-poller construction to first `ChidoriViewModel`/monitor surface (lazy init), keep `InferenceClient.bind()` + DB open on a background dispatcher. Gate monitor polling on a foreground surface lease (already partially there via `CompanionMonitorDriver`).
  - Effort: M. Measure: cold-start to first frame (Macrobenchmark) before/after.

- **O1.2 — `LegacyDownloadCleanup` + `LocalDesktopBridge.get` on daemon threads at startup** — P2
  - Evidence: `App.kt:146-155` spawns two `thread(isDaemon=true)` at `onCreate`. Cheap but adds thread churn during cold start; `LocalDesktopBridge.get` reads rootfs marker.
  - Fix: coalesce into a single background coroutine on `appScope` (Dispatchers.IO) with `launch`; reuse existing scope instead of raw threads.
  - Effort: S.

- **O1.3 — `InferenceClient.bind()` + `svc.initBackend()` on main thread** — P1
  - Evidence: `App.kt:138` calls `inferenceClient.bind()` in `onCreate`; `InferenceClient.kt:55-87` `bindService` + `svc.initBackend()` (which triggers `System.loadLibrary` + `llama_backend_init`) inside `onServiceConnected` callback delivered on main thread for in-process binding.
  - Fix: move `initBackend()` invocation to a background dispatcher (post-bind), or call lazily on first model load. Keep `bindService` (must be main-ish but cheap).
  - Effort: S. Measure: first-frame / ANR traces.

- **O1.4 — Compose BOM / `ui-googlefonts` / `material-iconsExtended` inflate APK & inflate time** — P2
  - Evidence: `app/build.gradle.kts:566` `material-iconsExtended`, `571` `ui-googlefonts`. Full icon set is large.
  - Fix: use `material-icons-core` + targeted icons; load fonts lazily. Measure APK size.
  - Effort: M.

---

## 2. Threading & coroutines

- **O2.1 — `runBlocking` in request paths** — P1
  - Evidence: `library/Library.kt:40` `runBlocking(Dispatchers.IO)` inside `search`; `computer/api/ComputerApiServer.kt:102` `runBlocking { routes.handle(...) }`; `tools/CosExecTool.kt:84`; `coordinator/node/NodeOpenAiServer.kt:182`; `tools/InFlightCalls.kt:28` exposes `runBlocking` helper.
  - Fix: convert to `suspend` and propagate; for the HTTP server handlers, use a coroutine-aware dispatcher instead of blocking a thread per request. `InFlightCalls.run` callers should become `suspend`.
  - Effort: M. Measure: thread contention / latency under load.

- **O2.2 — `Thread.sleep` polling** — P2
  - Evidence: `computer/remote/SshTransport.kt:57` `Thread.sleep(POLL_MS)` in wait loop; `computer/ProotTerminator.kt:58`; `computer/desktop/DesktopSession.kt:159`.
  - Fix: use `delay()` on a coroutine, or `Object.wait`/`CountDownLatch`; for the SSH channel poll, consider `channel.waitForCondition`.
  - Effort: S.

- **O2.3 — `CoroutineScope(Dispatchers.Main).launch` created inside `withContext(Dispatchers.Default)`** — P2
  - Evidence: `inference/ModelRuntime.kt:234` `val progressJob = CoroutineScope(Dispatchers.Main).launch { ... }` while inside `withContext(Dispatchers.Default)` (line 214). Creates a non-supervised scope per load; cancellation handled via `finally { progressJob.cancel() }`.
  - Fix: use the passed-in scope or `launch(Dispatchers.Main)` via a captured main scope; ensure supervisor. Minor leak risk if `finally` skipped on process death (bounded).
  - Effort: S.

- **O2.4 — `Dispatchers.IO` for CPU-bound JSON/decode in some paths** — P2
  - Evidence: `ChatImageStore.resizeImageForVision` runs on `Dispatchers.IO` (`GenerationCoordinator.kt:117`); bitmap decode is CPU. `CoordinatorApi` JSON parsing on IO.
  - Fix: move bitmap decode to `Dispatchers.Default`; keep IO for actual file/network. Low impact; consistency.
  - Effort: S.

- **O2.5 — Model list / storage scans on main thread risk** — P1
  - Evidence: `storage/StorageRepository.getModelFiles()` (`StorageRepository.kt:43-69`) does SAF `listFiles()` synchronously; called from `StorageViewModel`/`ConversationViewModel` (lines 542, 591). If invoked on main, jank.
  - Fix: ensure all callers wrap in `withContext(Dispatchers.IO)` and cache result; add a cached snapshot invalidated on storage URI change.
  - Effort: M. Measure: frame drops on Models screen.

---

## 3. Memory / allocations

- **O3.1 — `ModelFileHandle.pfd` kept for model lifetime (intended) but mmproj temp copy** — P2
  - Evidence: `ModelRuntime.kt:279` creates `File(app.cacheDir, "mmproj_temp.gguf")` and deletes after load; `StorageRepository.copyModelToFile` uses 64KB buffer. For large mmproj (~hundreds MB) this doubles disk I/O but bounded. No change needed beyond documenting.
  - Fix: none (acceptable). Could stream with larger buffer; already 64KB.

- **O3.2 — `ByteArrayOutputStream` + `toByteArray()` for vision resize** — P2
  - Evidence: `ChatImageStore.kt:92-95` allocates full JPEG bytes. Bounded by 768px JPEG (~100-300KB). Fine but allocates on IO thread.
  - Fix: reuse buffer / `ByteArrayOutputStream(initialCapacity)`; minor.

- **O3.3 — `rememberDecodedFrame` decodes JPEG on composition** — P1
  - Evidence: `coordinator/ui/DesktopScreenViewer.kt:694-703` `BitmapFactory.decodeByteArray` inside `remember(frame)` runs on composition (main) for every new frame. Desktop viewer polls frames; repeated decode on main thread → jank.
  - Fix: decode on `Dispatchers.Default` via `produceState`/`LaunchedEffect` + `withContext`; cache last decoded bitmap; recycle previous.
  - Effort: M. Measure: frame rate / jank.

- **O3.4 — `ActivityPanel` decodes bitmaps with `remember(id)` but retains all** — P2
  - Evidence: `computer/activity/ActivityPanel.kt:103,180` `BitmapFactory.decodeByteArray` remembered per id; no eviction. Could grow memory for long sessions.
  - Fix: LRU cache or decode on demand with size cap; `recycle()` old.
  - Effort: M.

- **O3.5 — `WeakHashMap` + `Collections.synchronizedMap` for session prompts/cos states** — P2
  - Evidence: `ModelRuntime.kt:115-128`. Synchronization on every read/write; okay. Could use `ConcurrentHashMap` with weak keys (not available) — leave.

- **O3.6 — `SpeedTracker` mutable list with `removeAll` O(n) per sample** — P2
  - Evidence: `download/DownloadWorker.kt:359-386`. At 500ms cadence over 3s window (~6 samples) negligible.

- **O3.7 — Coordinator API creates a new `OkHttpClient` per long-poll / probe** — P1
  - Evidence: `coordinator/transport/CoordinatorApi.kt:426-431` `probeClient by lazy` (one, okay); `pollNotifications` line 600-606 `client.newBuilder()` per call with custom read timeout. Each `newBuilder()` allocates connection pool? Actually shares pool if not changed? `newBuilder` copies config; connection pool shared by default? OkHttpClient.Builder copies the pool if not set? It defaults to new pool? Need verify. Frequent allocation + DNS.
  - Fix: pre-build a small set of clients (default, probe, long-poll with max timeout) or set per-call timeout via `Call.timeout()`? OkHttp `Call` has `timeout()` mutable? `okhttp3.Call.timeout()` returns Timeout; can adjust before execute. Prefer adjusting `call.timeout().timeout(waitMs+margin, MILLISECONDS)` on the shared client instead of newBuilder.
  - Effort: S. Measure: allocations/GC during polling.

---

## 4. Database (Room)

- **O4.1 — `getAllSessions()` as `LiveData` ordering by `pinned DESC, updatedAt DESC`** — P2
  - Evidence: `data/ChatDao.kt:12`. No index on `(pinned, updatedAt)`; table grows with sessions. Add index.
  - Fix: add `@Index` on `ChatSessionEntity` for pinned/updatedAt; migration.
  - Effort: S.

- **O4.2 — `getMessages` loads all messages including `toolCallsJson`** — P2
  - Evidence: `ChatDao.kt:15`; `ChatSessionStore.loadSessionMessages` maps all. For very long chats, large. Consider paging (Paging 3) for message list UI.
  - Fix: adopt `PagingSource` for messages; keep full load only for replay. Effort L.

- **O4.3 — `exportSchema = false`** — P2
  - Evidence: `AppDatabase.kt:22` `exportSchema = false` despite ksp arg `room.schemaLocation`. Actually ksp arg set; exportSchema false means no schema export. Inconsistent; enable `exportSchema = true` for migration validation.
  - Fix: set true. Effort S.

- **O4.4 — `getMessages` called in `deleteSession` + image file deletes** — P2
  - Evidence: `ChatSessionStore.deleteSession` loops messages. Fine.

- **O4.5 — Room DB name `lmplayground.db` legacy** — P3 (no perf). Skip.

- **O4.6 — No `fallbackToDestructiveMigration`** — fine (data safety).

---

## 5. Network / companion transport

- **O5.1 — `org.json` parsing on IO but allocations per call** — P2
  - Evidence: `CoordinatorApi.kt` uses `JSONObject` everywhere. For small payloads fine. Could adopt kotlinx.serialization but adds dependency; not worth for now (out of scope deps? okay but low priority).

- **O5.2 — `connectionStates`/`chatSockets` mutable maps guarded by `synchronized`** — P2
  - Evidence: `CoordinatorApi.kt:333,816`. Fine.

- **O5.3 — `probeClient` lazy + short timeouts; good.** Keep.

- **O5.4 — WebSocket `onMessage` calls `trySend` without backpressure handling** — P2
  - Evidence: `CoordinatorApi.kt:837-848`. `trySend` drops if buffer full (default 64). For chat stream, messages could be dropped under burst. Consider `Channel.BUFFERED` or `trySend` with logging.
  - Effort: S.

- **O5.5 — mDNS discovery (`InstanceDiscovery`) polling map** — P2
  - Evidence: `coordinator/discovery/InstanceDiscovery.kt:90` `discovered.map { it.values.toList() }`. Review for repeated allocations; minor.

---

## 6. Compose UI

- **O6.1 — Large screens without `@Stable`/immutable collections** — P2
  - Evidence: `coordinator/ui/ChidoriScreen.kt` (1760 lines), `ChidoriMonitorScreen.kt` (1093 lines), `ConversationFragment.kt`. State classes may be mutable; recomposition scope large. Use `kotlinx.collections.immutable` (already dep) for list state.
  - Effort: L. Measure: recomposition counts (Layout Inspector).

- **O6.2 — `rememberDecodedFrame` on main thread** — P1 (see O3.3).

- **O6.3 — `MessageChatBubble` splits thinking on every recomposition?** — P2
  - Evidence: `conversation/MessageChatBubble.kt:140` `remember(message.content) { splitThinking(...) }` already keyed. Good. `MessageFormatter` regex `findAll().toList()` per call but cached via remember? Check `MessageFormatter.kt:70`. Ensure cached.

- **O6.4 — `SessionListDrawer` filters sessions in composition** — P2
  - Evidence: line 191 `remember(sessions, sessionFilter, searchQuery) { ... }`. Good.

- **O6.5 — `derivedStateOf` usage good (ModelsScreen, ConversationFragment).** Keep.

- **O6.6 — Image loading via Coil 2.4.0 (old)** — P2
  - Evidence: `libs.versions.toml` coil = 2.4.0. Upgrade to Coil 3.x for performance/memory improvements and Compose-first. Effort M (breaking changes). Measure.

---

## 7. Native / inference

- **O7.1 — `MODEL` repack enabled by default doubles resident memory** — P1 (already documented)
  - Evidence: `StoragePreferences.repackEnabled` comment; `ModelRuntime.loadModel` passes `disableRepack = !repackEnabled`. Default repack ON → ~2x weights resident; OOM risk on low-RAM. Already user-toggleable. Could default OFF on low-RAM devices or auto-detect.
  - Fix: default repack OFF when `ActivityManager.isLowRamDevice()` or available memory < threshold; keep user override. Effort S. Measure: OOM/crash rates.

- **O7.2 — Vulkan vision safety nets (crash sentinel) permanent disable** — P2 (by design). Leave.

- **O7.3 — `printReport()` called in `finally` of every turn** — P2
  - Evidence: `GenerationCoordinator.kt:383` `llamaSession.printReport()` inside `NonCancellable`. Binder call per turn; minor. Could make optional/debug-only.
  - Effort: S.

- **O7.4 — `getModelSize()` / `supportsVision()` invoked during tool round** — P2
  - Evidence: `GenerationCoordinator.kt:343` `runCatching { runtime.model?.supportsVision() }` per tool round. Cache result.
  - Effort: S.

- **O7.5 — Native thread count / OpenMP disabled** — by design (cleaner stacks). Leave; document KleidiAI on.

- **O7.6 — `fd:N` model file kept open for lifetime** — by design (mmap). Leave.

---

## 8. Battery / background

- **O8.1 — `CompanionMonitorDriver` + `NeedsYouBadgePoller` start at `App.onCreate`** — P1
  - Evidence: `App.kt:182-198`. Polling desktops even when no paired instance? Driver keyed by surface leases; but pollers start process-wide. Ensure they no-op when no leases/paired instances; add backoff (already `DesktopPollBackoff`). Measure battery with profiler.
  - Fix: lazy start on first paired instance / foreground; stop on background with no leases.
  - Effort: M.

- **O8.2 — `isAppInForeground` activity count logic** — P2
  - Evidence: `App.kt:107-126`. Fine; multi-window edge cases. Not perf.

- **O8.3 — Download worker FGS dataSync type** — okay. Keep.

- **O8.4 — Haptic tick per token gated by 60ms; notification update 1s** — already throttled. Good. Keep.

- **O8.5 — `GenerationHaptics.isSystemHapticsEnabled` ContentResolver query once per turn** — P2 (already cached per turn). Good.

---

## 9. Storage / downloads

- **O9.1 — `findPart` scans `dir.listFiles()` on every resume** — P2
  - Evidence: `DownloadWorker.kt:328-331`. Minor.

- **O9.2 — `getModelFiles` filters/maps on every call; no cache** — P1 (see O2.5).

- **O9.3 — `getStorageInfo` calls `listFiles()` + StatFs** — P2
  - Evidence: `StorageRepository.kt:71-139`. Cache; invalidate on URI change.

- **O9.4 — Chat images stored in `filesDir/chat_images` never cleaned on session delete?** — check: `ChatSessionStore.deleteSession` deletes image files. Good. But orphan cleanup for crashed runs? `LegacyDownloadCleanup` exists for models. Add similar for chat_images maybe.
  - Effort: S.

- **O9.5 — mmproj temp file in `cacheDir` not cleaned on process death** — P2
  - Evidence: `ModelRuntime.kt:279` deletes after load; crash mid-load leaves file. Add startup cleanup of `mmproj_temp.gguf`.
  - Effort: S.

---

## 10. Build / size

- **O10.1 — R8 minification only in release; debug large** — expected. Keep.

- **O10.2 — ABI splits + universal APK** — `isUniversalApk = true` doubles size for sideload. Consider defaulting off for release AAB; keep for debug. Effort S.

- **O10.3 — `keepDebugSymbols` for proot libs prevents stripping** — required for GPL sha256. Leave.

- **O10.4 — NDK `SYMBOL_TABLE` in release AAB** — by design for Play Console. Leave.

- **O10.5 — Paparazzi + Robolectric test deps in main?** — test scope only. Fine.

- **O10.6 — `jsch`, `jsoup`, `commonmark`, `haze`, `zxing`, `camera-*`** — all used. Audit transitive deps via `./gradlew :app:dependencies` before release (per SECURITY-TELEMETRY). Effort S (CI).

---

## Quick wins (S effort, low risk)

1. O1.3 — move `initBackend()` off main thread.
2. O2.2 — replace `Thread.sleep` with `delay`/latch.
3. O3.7 — avoid per-call `OkHttpClient.newBuilder()` in long-poll (adjust call timeout).
4. O7.3/O7.4 — cache `supportsVision()` and gate `printReport()` behind debug.
5. O9.5 — clean stale `mmproj_temp.gguf` at startup.
6. O4.3 — `exportSchema = true`.
7. O10.2 — disable universal APK for release.

## Measure first (needs device/benchmark)

- O1.1 cold start (Macrobenchmark first-frame).
- O3.3 desktop viewer frame decode (Layout Inspector / frame metrics).
- O7.1 repack default (OOM/crash rates on low-RAM devices).
- O8.1 battery impact of monitor pollers (Battery Historian / profiler).
- O2.5 storage scan jank (frame drops).
- O6.1 recomposition counts.

## Out of scope (do NOT change as part of this audit)

- No wire-contract changes: endpoint paths, payloads, auth, `protocol_version` negotiation (CHIDORI_PROTOCOL.md §2). Any perf work touching transport must preserve exact wire behavior and tests.
- No native ABI changes: NDK version, CMake flags, GGML backend selection, KleidiAI/Vulkan policy, `fd:N` patch, crash sentinel. Native changes require review and device validation.
- No changes to pairing/trust model, node-mode registration, or foreground-service semantics that alter security posture.
- No removal of debug symbols / R8 mapping (crash visibility commitment).
- No data-destructive DB changes (migrations must be additive; no `fallbackToDestructiveMigration`).
- No dependency major upgrades that change transitive security posture without review (Coil 3, Kotlin/Compose BOM bumps) — track separately.
- No changes to GPL/LGPL native libs (proot/talloc/shmem) or their hashes.
