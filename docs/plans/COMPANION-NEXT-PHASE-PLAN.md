# Companion next-phase plan

**Status:** Planning only — no code, manifest, or existing-doc changes in this document.
**Date:** 2026-12-24.
**Baseline:** branch `feat/companion-multi-desktop`, HEAD `3b627c5` (`feat(companion): QR camera pairing scanner (S6b)`), `ProtocolVersion.CURRENT = 1.2.0`, `CoordinatorDatabase` v3.
**Sources verified against the tree:** git log `62fa1ce` → `3b627c5`, `CHIDORI_PROTOCOL.md`, `WIRE_CONTRACT.md`, `DESKTOP_HANDOFF.md`, `TEST_PLAN.md`, `docs/plans/COMPANION-CONNECTION-UX-PLAN.md`, `MULTI-DESKTOP-COMPANION-PLAN.md`, `PAIRING-LINK-QR-SPEC.md`, `COMPANION-FEATURE-GAPS.md`, and `app/src/main/java/com/xdutsuay/chidori/coordinator/**`, `settings/**`, `data/**`, `voice/**`, `AndroidManifest.xml`, `app/build.gradle.kts`.

Legend: **Shipped** = present in HEAD; **Phone-ready / desktop-blocked** = phone code landed but unusable end-to-end until `lclreason` implements its half; **Planned** = not in tree; **Out of scope** = governance prohibition (§5).

---

## 1. Shipped vs planned status

| Area | Status in HEAD `3b627c5` | Evidence / residual gap |
|---|---|---|
| Unified connection states, reconnect/backoff, auth-lost, version negotiation | **Shipped** | `CompanionLink.kt` (`AUTH_LOST`, `UPDATE_REQUIRED`), `ReconnectPolicy.kt`, `CompanionProbeScheduler.kt` (cap 3, priority, backoff, foreground gate), `CoordinatorApi.probeVersion` / `negotiateProtocolVersion`, `CoordinatorHttpException.isAuthLost`, `ProtocolVersionTest.kt`. |
| Keystore token storage | **Shipped** | `secrets/AndroidKeystoreSecretStore.kt`, `CoordinatorDatabase` v3 (`migration1To2` drops plaintext `authToken`, `migration2To3` adds metadata), `backup_rules.xml` / `data_extraction_rules.xml` exclude `companion_secrets.xml*` and `chidori_coordinator.db*`, `PairingState.REQUIRES_REPAIR` fail-closed. |
| Multi-desktop M1–M7 | **Shipped** | M1 scheduler; M2 durable metadata + `resolveActiveDesktop`; M3 hub/detail (`ChidoriScreen.kt`, `ChidoriDesktopDetail.kt`); M4 per-desktop `ChatSession` / `ChatSessionRegistry`; M5 composite per-desktop notifications, badge map, inbox grouping, cancel-on-unpair; M6 multi-monitor (`MonitorSession`, `CompanionSessions`, `CompanionMonitorDriver`, cap 3); M7 `NodeOffering.kt` + `CoordinatorApi.disconnect` + `NeedsYouNotification.cancelForDesktop` on unpair. |
| Process-owned monitor driver + needs-you ownership | **Shipped** | `CompanionMonitorDriver.kt`, `NeedsYouOwnership.kt`, `NeedsYouEventConsumer.kt`, `NeedsYouBadgePoller.kt` — single owner per desktop, shared `/notifications` cursor, foreground-only (`App.isAppInForeground`). |
| UI polish, gate context + confirmation, copy actions, opt-in run-result alerts | **Shipped** | `14c7cc0` + `c65854e`: `RunGatePresentation.kt` (gate context lines, explicit `GateAction` confirm, `RunCopyField`), `ChidoriMonitorScreen.kt`, `ChidoriChatScreen.kt` copy action, `RunResultNotifications.kt` + `NeedsYouNotification.postRunResult`, `SettingsScreen.kt` toggle (off by default). **No quick actions on result notifications yet.** |
| Pairing link parser, paste, deep link (S6a / P0-2); voice dictation (P2-1); QR camera scanner (S6b) | **Phone-ready / desktop-blocked** | `PairingLink.kt`, `PairingManager.confirmPairingLink`, `CoordinatorApi.confirmPairingAt`, `PairingSheet.kt`, `chidori://pair` intent filter + `MainActivity`, `PairingQrScanner.kt` / `PairingQrScanLogic.kt` (CameraX + ZXing, tap-time `CAMERA`), `voice/VoiceDictation*.kt` + `RECORD_AUDIO`. Voice dictation works standalone; **link/QR cannot complete until desktop mints a link** (B1). |
| Phone-side desktop screen viewer foundation | **Phone-ready / desktop-blocked** | `DesktopScreenCapability.kt` (1.3.0 gate off `ProtocolOffer`), `DesktopScreenLease.kt` (foreground lease/caps), `DesktopScreenViewer.kt`, `DesktopScreenViewerLauncher.kt` with `DESKTOP_SCREEN_VIEWER_ENABLED = false`. No `/screen/*` endpoint, no capability field in `/version`, no TLS posture decision (B2). |
| Run gate edit payloads | **Phone-ready / desktop-blocked** | `CoordinatorApi.acceptRunEdits` / `rejectRunEdits` and `ApplyEditsResult` surfacing exist, but `ChidoriViewModel.kt:1254-1276` posts `ApplyEditsRequest(edits = emptyList())` because `AgentRunDetail` has no `proposed_edits` field (B4). |
| 30-day token TTL / expiry policy | **Phone-ready / desktop-blocked** | 401/403 → `AUTH_LOST` → "Re-pair" CTA works; desktop TTL unconfirmed, no `expires_at`, no renewable-token flow (B6). |
| Wire-doc reconciliation (P0-1) | **Partially done / desktop-ack blocked** | `WIRE_CONTRACT.md` already documents `/runs/{id}/cancel`, `/messages`, approve/reject/edits, `/notifications`; `DESKTOP_HANDOFF.md` still omits them (and `/node/*`); `CHIDORI_PROTOCOL.md` §2.4/§5 still say "read-only v1" with no amendment rows for KMA-129/288; `ChidoriModels.kt:202` and `ChidoriMonitorScreen` kdocs still say "read-only". Needs `lclreason` acknowledgement (B7). |
| Home-screen widget | **Planned** | No `AppWidgetProvider`, no `res/xml/*widget*`, no `appwidget` dependency. |
| Durable remote chat history cache | **Planned** | `ChatSession.messages` is in-memory only; `CoordinatorDatabase` has only `PairedInstanceEntity`; no `session_id` in models. |
| `ChatRoute.DESKTOP` unification | **Planned** | `TODO(unify-transports)` at `ChidoriChatScreen.kt:92`; `data/ChatRoute.kt` has `LOCAL`/`CLOUD` only (`UsageRoute.DESKTOP` already exists in `UsageEventEntity.kt:33`). |
| Remote chat attachment display foundation | **Planned** | `RemoteChatMessage` is `text: String` only; no attachment chip/thumbnail in `ChidoriChatScreen`; on-device `ChatImageStore` exists. |
| Instrumented smoke tests for coordinator | **Planned** | `app/src/androidTest` has zero coordinator tests (only JVM unit tests + Paparazzi snapshots under `app/src/test/.../screenshots`). |
| QR link minting, `/screen/frame` + MJPEG, media attachments, file/diff endpoints, chat history endpoint | **Planned / desktop-blocked** | See §3 B1–B5 for exact desktop asks. |
| `POST /runs`, remote PTY/terminal, arbitrary remote file write, off-LAN tunnel | **Out of scope** | `CHIDORI_PROTOCOL.md` §2.4 / Roadmap Phase 5 / KMA-21 — see §5. |

---

## 2. Phone-only roadmap — can start now

All slices below are phone-only against the shipped 1.2.0 wire contract: **no new endpoint, no new required field, no §2 amendment, no new always-on loop or foreground service.** Effort: S ≈ 1–2 engineer-days, M ≈ 3–5, L ≈ 6+.

### F1 · Durable remote chat history cache (P0, M)

- **Goal:** Stop losing remote chat transcripts on process death / surface switch; key them per desktop so switching active desktops never mixes histories; provide the local store that a future `GET /chat/history` (B5) can reconcile against.
- **File pointers:** new `coordinator/pairing/data/RemoteChatEntity.kt` + `RemoteChatDao.kt` (or under `coordinator/chat/data/`); `CoordinatorDatabase.kt` v3 → v4 migration (`exportSchema = true`, append schema JSON under `app/schemas/`), `backup_rules.xml` / `data_extraction_rules.xml` (already exclude `chidori_coordinator.db*`); `CoordinatorRepository.kt` (observe/append/clear by `instanceId`); `ChidoriViewModel.kt` (`coalesceRemoteChat` path ~line 1404, `ChatSession` restore in `ChatSession.kt`); `RemoteChatCoalesce.kt`.
- **Design constraint:** key by `(instanceId, sessionId)` with `sessionId` defaulting to `"default"` until B5 introduces a desktop `session_id`; dedupe by desktop `id`, cap rows per desktop (e.g. 500), cascade-delete on unpair; offline restore must say "cached" and never claim fresh delivery.
- **Risks:** Room upsert/`REPLACE` wiping columns (use `@Upsert` or read-modify-write as in `RoomPairedInstanceStore`); duplicate ids from server echo; unbounded DB growth; secrets accidentally cached (text-only cache, never store link/code/token).
- **Test strategy:** `CoordinatorDatabaseMigrationTest` v3→v4; DAO dedupe/cap/unpair-delete unit + `MigrationTestHelper` on device; `ChidoriViewModel` restore/draft-preservation test; `RemoteChatCoalesceTest` extension.

### F2 · Completion/needs-you notification quick actions (P0, S)

- **Goal:** Make opt-in `completed`/`failed` alerts (and `needs_you` alerts) actionable from the shade without opening the app first: "Open run" (existing deep link) plus "Copy run ID", mirroring `inference/ResponseActionActivity.kt` — no wire call.
- **File pointers:** `coordinator/notifications/NeedsYouNotification.kt` (`postRunResult` ~line 100, `post` ~line 51 — add `addAction` with immutable `PendingIntent`s), `coordinator/notifications/NeedsYouDeepLink.kt`, new `coordinator/notifications/CompanionNotificationActionActivity.kt` or explicit non-exported receiver + `AndroidManifest.xml`, `strings*.xml`.
- **Design constraint:** **no one-tap Approve/Reject gate action from a notification** — that would be a blind write/control action (§2.4 discipline, P0-3's whole point). Quick actions are read/navigation/clipboard only.
- **Risks:** `PendingIntent` collision across desktops (reuse `needsYouNotificationIdentity` composite request code); Android 12+ mutability flags; clipboard access restricted to foreground (perform on activity start); notification channel permanence (keep single `chidori_needs_you`).
- **Test strategy:** `NeedsYouNotificationIdTest` / `RunResultDispatchTest` extensions (distinct actions per desktop/run), Robolectric notification action click + clipboard check, manual device shade check (§4).

### F3 · Instrumented coordinator smoke tests (P0, M — parallel with F1)

- **Goal:** Close the CI/instrumentation gap for `net/coordinator` (`TEST_PLAN.md` §2.2) so Keystore, Room migrations, deep links and Compose navigation are exercised on a real Android runtime, not just JVM fakes/Paparazzi.
- **File pointers:** new `app/src/androidTest/java/com/xdutsuay/chidori/coordinator/...`: `CoordinatorMigrationSmokeTest.kt` (v1→v2→v3→v4 with `MigrationTestHelper`), `AndroidKeystoreSecretStoreInstrumentedTest.kt`, `CoordinatorDeepLinkSmokeTest.kt` (`chidori://pair` + `ACTION_OPEN_NEEDS_YOU`), `CompanionHubNavigationTest.kt`, `app/src/androidTest/AndroidManifest.xml`.
- **Risks:** emulator-only false confidence for OEM camera/Wi-Fi/Keystore behaviour; MockWebServer vs real LAN long-poll timing; test flakiness from `App` process-wide singletons.
- **Test strategy:** instrumentation suite green in CI; supplement with the real-device checklist in §4 (required by `CHIDORI_PROTOCOL.md` §3.1 for `coordinator/` changes).

### F4 · Home-screen widget for needs-you count (P1, M)

- **Goal:** At-a-glance "N needs you" / "2 of 3 desktops online" widget tapping into the needs-you inbox, driven by existing foreground state (`NeedsYouBadgeStore`, `NeedsYouOwnership`) with **no background network**.
- **File pointers:** new `coordinator/ui/CompanionWidgetProvider.kt` (`AppWidgetProvider`), `res/xml/companion_widget_info.xml`, `res/layout/companion_widget.xml` (`RemoteViews`), `AndroidManifest.xml` receiver, `App.kt` (broadcast update on foreground badge change), `coordinator/notifications/NeedsYouBadgeStore.kt`, `NeedsYouInboxFragment.kt` (tap target).
- **Risks:** Android 12+ widget pin/update throttling; `RemoteViews` only supports a restricted view set; widget process death while app backgrounded → show last known count marked stale, never launch a poller; `AppWidgetProvider` runs on main thread (no Room/network I/O there).
- **Test strategy:** Robolectric `AppWidgetProvider` update + tap intent test; badge-count derivation test; physical device pin/rotate/reboot/background check (§4).

### F5 · Remote chat attachment display foundation (P1, S)

- **Goal:** Prepare the remote chat UI to render optional image/file attachments with provenance without touching the wire contract or the app's on-device vision pipeline.
- **File pointers:** new `coordinator/ui/RemoteChatDisplayMessage.kt` (presentation-only `RemoteChatAttachment` + mapper from `RemoteChatMessage`, **not** in `coordinator/model/` — §3.4 treats `model/` changes as wire changes), `ChidoriChatScreen.kt` (attachment chip/thumbnail using `Message` / existing image loading from `ChatImageStore`), `strings*.xml`; future mapping hook in `CoordinatorApi.observeRemoteChat` once B3 is signed off.
- **Design constraint:** text-only against 1.2.0; no picker, no upload, no base64 JSON, no `content://` sharing of desktop files until B3 lands.
- **Risks:** accidentally decoding/requiring a field older desktops omit; exposing local file URIs; `coordinator/` gaining a compile-time dependency on `inference/`.
- **Test strategy:** mapper unit test (no attachments → identical rendering), Paparazzi snapshots with/without attachment chips, `RemoteChatCoalesceTest` unaffected.

### F6 · `ChatRoute.DESKTOP` unification (P1, L — split into F6a/F6b)

- **Goal:** Resolve `TODO(unify-transports)` at `ChidoriChatScreen.kt:92`: one Conversation surface with a `DESKTOP` route instead of a duplicate list/input/banner, enabling future attachments, voice and durable history in the main chat.
- **Slice F6a (M):** add `ChatRoute.DESKTOP` in `data/ChatRoute.kt`; teach `ChatSessionStore.kt`, `ChatRepository.kt`, `HubSessionFilter.kt`, `SessionListDrawer.kt`, `ConversationViewModel.kt`; record `UsageRoute.DESKTOP` (already defined). Define a provider interface in `data/` so `conversation/` never imports `coordinator/` transport directly (§3.4).
- **Slice F6b (M):** drive the conversation composer/bubbles from `ChatSession` / `CoordinatorRepository`, keep provenance bar, per-desktop draft and awaiting-reply, and draft-on-failure semantics; delete the duplicate `ChidoriChatContent` list/banner and wire `VoiceDictationController` + F5 attachment rendering into the shared `UserInput.kt`.
- **Risks:** §3.4 module boundary violation; provenance regression (desktop vs local vs cloud); losing draft on desktop switch or reconnect; F1 must land first so unified sessions have durable history.
- **Test strategy:** `ChatSessionStoreTest`, `HubSessionFilterTest`, `ConversationTest`, `ConversationViewModelToolCallTest` extensions + new route-mapping tests; Paparazzi conversation snapshots for LOCAL/CLOUD/DESKTOP; manual two-desktop switch + socket drop (§4).

---

## 3. Blocked on `lclreason` sign-off / wire amendment

Every item below needs `CHIDORI_PROTOCOL.md` §1.3 notification + §2.3 explicit acknowledgement from `lclreason`, a semver bump (MINOR unless noted) and a §5 amendment log row **before merge or release signing** (`TEST_PLAN.md` §5). `WIRE_CONTRACT.md` + `DESKTOP_HANDOFF.md` must be reconciled in the same change.

| # | Slice | Exact desktop ask (`lclreason`) | Phone-side state / notes |
|---|---|---|---|
| **B1** | **QR link minting (S6a/S6b E2E)** — *top ask* | Settings → Companion App "Pair device / Show QR" (or `chidori pair`) mints `chidori://pair?v=1&host=<LAN IPv4>&port=8027&instance_id=<uuid>&name=<url-encoded>&pv=<semver>&exp=<now+300>&code=<≥128-bit CSPRNG base64url>`; renders QR (EC level M) and prints the link. Accept `POST /pairing/confirm {"code": "<link-code>"}` **without preceding `/pairing/begin`**, keep the 6-digit flow unchanged; atomic single-use consume, 5-min TTL, one active link challenge, per-IP failed-attempt rate limit, optional whitelisted 403 `error` (`pairing_code_expired` / `used` / `invalid` / `wrong_instance`); never emit loopback, `0.0.0.0`, `::1`, a public/tunnel host, or IDE port 8080; return stable `instance_id` + ~30-day bearer token. Decide 1.3.0 vs UI-only 1.2.0 (`PAIRING-LINK-QR-SPEC.md` §1.4/§1.5). | **Complete**: `PairingLink.kt`, `PairingManager.confirmPairingLink`, `PairingSheet.kt`, `PairingQrScanner.kt`, deep link. Currently untestable end-to-end. |
| **B2** | **`/screen/frame` (Stage A) + MJPEG `/screen/stream` (Stage B)** | Stage A: `GET /screen/frame?max_edge=960&format=jpeg&quality=75` with bearer + `X-Chidori-Protocol-Version`; `200 image/jpeg`, `X-Chidori-Screen: width=,height=,scale=,captured_at_ms=`, ≤250 KB; `404/501` if unsupported, `409` if locked/capture denied. Stage B: `WS /screen/stream?max_edge=960&fps=2&quality=70` binary frames `[ver][codec=JPEG][4B seq][8B ts][2B w][2B h][JPEG]` + text `state`/`stop`/`set_fps` (or `multipart/x-mixed-replace` MJPEG); default 2 fps, hard cap 5 fps, ≤1.5 Mbps, drop frames on slow client, 30 s idle / 5 min hard expiry, one stream per `instance_id`, desktop "Phone is viewing screen" indicator, honour lock/DRM. Advertise support through `/version` ≥1.3.0. **Explicit TLS/cleartext security decision before shipping** (desktop content over cleartext 8027). | **Complete, flagged off**: `DesktopScreenCapability`, `DesktopScreenLease`, `DesktopScreenViewer`, `DESKTOP_SCREEN_VIEWER_ENABLED = false`. Do not flip flag until signed off. |
| **B3** | **Media attachments in remote chat** | Optional `attachments: [{id, mime, size, sha256}]` on `WS /chat/stream` client and server frames; `GET /attachments/{id}` bearer-authenticated, ≤10 MB, `image/jpeg`/`image/png` only, server quota and short-lived ids (prefer id + GET over base64 in JSON). MINOR §2 bump. | F5 display foundation can land first; picker/send awaits B3. |
| **B4** | **Proposed edits + read-only file/diff endpoints** | Add optional `proposed_edits: [ProposedEdit]` to `GET /runs/{id}` so `POST /runs/{id}/edits/accept|reject` receives real edits instead of `emptyList()`; phase 2 additive read-only `GET /files?path=`, `GET /files/{path}`, `GET /runs/{id}/diff` with workspace path confinement and bearer auth. | `AcceptRunEdits` / `ApplyEditsResult` UI already exists; `ChidoriViewModel.kt:1265` currently sends empty edits. |
| **B5** | **Chat history endpoint** | Additive `session_id` on `WS /chat/stream` frames + `GET /chat/history?session_id=&limit=&before_id=` returning the same `{id, from_user, text, sent_at}` shape in stable order for dedupe against F1's local cache. | F1 local cache can land now; server replay/true session resume awaits B5. |
| **B6** | **30-day token TTL confirmation** | Confirm actual bearer lifetime and expiry response (`401` vs `403`, immediate revocation on `DELETE /pairing/{id}`, optional `expires_at` on `/pairing/confirm`); clarify whether tokens renew on use. No new endpoint required if desktop already enforces; needs §1.3 acknowledgement of the lifetime contract. | `AUTH_LOST` → "Re-pair" works; no expiry hint/renewal yet. |
| **B7** | **Wire-doc reconciliation (P0-1)** | Acknowledge the endpoints the desktop actually serves: `/runs/{id}/cancel`, `/runs/{id}/messages`, `/runs/{id}/approve|reject|edits/accept|edits/reject`, `/notifications`, `/node/register|heartbeat`; then update `DESKTOP_HANDOFF.md`, `WIRE_CONTRACT.md`, `CHIDORI_PROTOCOL.md` §2.4 + §5 amendment log, and stale "read-only" kdocs (`ChidoriModels.kt:202`, `ChidoriMonitorScreen.kt`, `coordinator/README.md`). No runtime change — **documentation drift only, not a licence to expand scope**. | `WIRE_CONTRACT.md` already covers KMA-129/288; `DESKTOP_HANDOFF.md` and `CHIDORI_PROTOCOL.md` lag. |

---

## 4. Real Android device verification checklist

Robolectric/Paparazzi cannot cover CameraX on OEM hardware, Android Keystore invalidation, Wi-Fi/mDNS, or 20–30 s long-poll timing. Run on a physical phone on home Wi-Fi with the real `lclreason` desktop and **record device model, Android version and Wi-Fi in the PR** (`CHIDORI_PROTOCOL.md` §3.1, `TEST_PLAN.md` §3–§5). Builds directly on `PAIRING-LINK-QR-SPEC.md` §5.

**Camera / QR (S6b; B1 for end-to-end)**
- [ ] Tap "Scan QR" → first-time `CAMERA` rationale → grant → bind only while foreground; scan desktop QR → `ConfirmingLink` → `Connected` with **no `/pairing/begin`** in desktop logs; camera released immediately on decode.
- [ ] Deny once → rationale + "Paste link" works; permanent denial → settings shortcut + paste/6-digit fallback; non-chidori QR → inline error, scanner keeps running; rotate, background, and airplane-mode while scanner open → no camera leak, clean reopen.

**Keystore, migration and auth**
- [ ] Force-stop and relaunch → paired rows remain, monitor/chat authenticate without re-pair; inspection confirms `companion_secrets.xml*` and `chidori_coordinator.db*` excluded from Auto Backup / device transfer.
- [ ] On-device upgrade v1 → current (v3 today, v4 after F1) → tokens moved to Keystore, plaintext column gone, remote chat history intact; delete Keystore entry → `REQUIRES_REPAIR` fail-closed, no crash.
- [ ] Revoke/expire token on desktop → next request returns 401/403 → `AUTH_LOST` chip + "Re-pair" CTA, **no infinite reconnect loop**; re-pair restores monitor/chat.

**Long-poll, notifications and widget**
- [ ] 20 s `wait_ms` long-poll survives full wait without `SocketTimeoutException`; `since` cursor replays events emitted while no monitor was open; ownership handoff monitor ↔ badge poller dispatches each event exactly once (no duplicate completed/needs-you alerts).
- [ ] Opt-in run-result alert shows "Open run" + "Copy run ID" quick actions (F2) and routes to the correct desktop/run; pin widget (F4), confirm needs-you count and tap-to-inbox; background 10 min → no probes, no camera, badge/widget stale; foreground → resync within scheduler bound.

**Multi-desktop and chat**
- [ ] Two desktops (A active, B offline then back): distinct notification ids/groups, B's alert opens B's run; unpair A → A's posted notifications cancelled even after restart, chat socket closed, `connectionStates` cleaned, B unaffected.
- [ ] Send/receive remote chat, force-stop app, relaunch → cached transcript restored per desktop with "cached" marker (F1); switch active desktop mid-draft → drafts and histories stay isolated; socket drop → draft preserved (F6).

**Automated companions (must be green alongside the device pass):** `PairingLinkTest`, `PairingQrScanLogicTest`, `OkHttpCoordinatorApiTest`, `CoordinatorDatabaseMigrationTest` (+ v3→v4), `DesktopScreenCapabilityTest`, `DesktopScreenLeaseTest`, `RunResultDispatchTest`, `NeedsYouNotificationIdTest`, and the new `app/src/androidTest` coordinator smoke suite (F3).

---

## 5. Governance guardrail (`CHIDORI_PROTOCOL.md` §2.4 / §3)

**Do NOT build without a §2 amendment (§1.3 notify + §2.3 explicit `lclreason` acknowledgement + semver bump + §5 amendment log):**

- `POST /runs` — triggering new Ask/Agent/Plan/Debug runs from the phone.
- Remote terminal / PTY / arbitrary command execution.
- Arbitrary remote file write/edit/delete (the shipped KMA-288 `/edits/accept|reject` gate acks are narrow, explicit-ack exceptions; B4's `proposed_edits` and read-only file/diff endpoints still need agreement).
- Any new companion endpoint, WebSocket frame shape, or field on the shared wire: QR link confirm semantics, `/screen/*` media plane (including MJPEG), chat `attachments`, `/attachments/{id}`, `/chat/history`, file/diff endpoints, `expires_at`.
- Off-LAN relay / tunnel / Tailscale (KMA-21, Roadmap Phase 5 — MAJOR amendment and product/security decision).
- Flipping `DESKTOP_SCREEN_VIEWER_ENABLED` or calling `/screen/frame` while `desktopScreenCapability(...) != SUPPORTED`.

**Standing engineering rules (§3):**

- §3.4: `CoordinatorRepository` is the only UI boundary to `net/coordinator`; UI never constructs coordinator requests; `coordinator/` must never gain a compile-time dependency on `inference/`. Keep optional display-only types out of `coordinator/model/` (F5).
- §3.1: no merge without green CI (unit + instrumentation + lint), one reviewer approval, and a manual pairing/session smoke test recorded in the PR for anything touching `coordinator/`, `inference/`, or native/JNI.
- §3.3 / §3.6 + `TEST_PLAN.md` §5: regression test for every bug hitting `main`; no release signed unless any wire-contract amendment was acknowledged by `lclreason` **before** signing.
- §2.5: node mode stays opt-in, off by default, per pairing, reusing the same pairing/versioning machinery; node data plane stays LAN-only.
