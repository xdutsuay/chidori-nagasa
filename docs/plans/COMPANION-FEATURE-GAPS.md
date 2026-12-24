# Companion feature gaps — media streaming and beyond

**Status:** Research / planning only. No code or existing-doc changes.
**Date:** 2026-12-24.
**Audit baseline:** working tree at `a545aec` (`main` + untracked `.temp/`), `ProtocolVersion.CURRENT = 1.2.0`.
**Sources:** `README.md`, `PRD.md`, `ROADMAP.md`, `WIRE_CONTRACT.md`, `CHIDORI_PROTOCOL.md`, `DESKTOP_HANDOFF.md`, `docs/SECURITY-TELEMETRY.md`, `docs/plans/COMPANION-CONNECTION-UX-PLAN.md`, `docs/plans/MULTI-DESKTOP-COMPANION-PLAN.md`, `docs/plans/PAIRING-LINK-QR-SPEC.md`, `docs/plans/CP6-CP10-POST-V3-PLAN.md`, `docs/COS_DESKTOP_TOOLS.md`, `docs/plans/CINDI-COMPUTER-SHARING-HANDOUT.md`, and `app/src/main/java/com/xdutsuay/chidori/coordinator/**`.
**External reference:** canonical opencode mobile page https://opencode.ai/mobile (official: one-time link/QR, 5-min expiry, voice call to a session, spoken replies, sessions on user's computer) and the community OpenCode Mobile docs https://getopencode.app/docs/introduction , `/docs/features/` , `/docs/guides/tasks/` , `/docs/guides/sessions/` , `/docs/guides/approvals-and-changes/` , `/docs/guides/workspace-files/` , `/docs/guides/voice/` (consulted 2026-12-24: sessions, diffs, permissions/questions, file browser + media preview, attachments ≤10 MB, voice dictation/conversation mode, xterm PTY terminal, completion/needs-input notifications).

---

## 1. Direct answer: can the phone stream images or video from the laptop/PC?

**No.** There is no desktop→phone image or video streaming capability today — not an endpoint, not a WebSocket frame type, not a UI surface, and not a planned item in `ROADMAP.md`, `WIRE_CONTRACT.md` or `CHIDORI_PROTOCOL.md` §2.4.

### What exists today (exact code paths)

| Capability | Where | Direction / scope |
|---|---|---|
| Full companion wire contract | `coordinator/transport/CoordinatorApi.kt` (`OkHttpCoordinatorApi`), `coordinator/model/ChidoriModels.kt`, `WIRE_CONTRACT.md` | Text + JSON only. `RemoteChatMessage(id, fromUser, text: String, sentAtEpochMillis)`; `WS /chat/stream` client frame `{"text": string}`, server frame `{"id","from_user","text","sent_at"}`. No `bytes`, `mime`, `image`, `frame`, `url` or `codec` field anywhere in `coordinator/`. |
| Run log / step tail | `GET /runs/{run_id}`, `GET /runs?limit=50`, `GET /notifications` (`CoordinatorApi.kt` `getRunDetail`, `listRuns`, `pollNotifications`) | Strings only (`log_tail: [string]`, `current_step: string?`, `reason: string`). |
| On-device COS screenshots (NOT desktop streaming) | `tools/CosScreenshotTool.kt` (`cos_screenshot`), `computer/desktop/DesktopScreenshots.kt` (`XwdDecoder.kt`, `ScreenshotScaling.kt`), `tools/ToolImageAttachments.kt`, `conversation/ChatImageStore.kt` | Reads the **phone's own** Xvfb `-fbdir` XWD file inside the Alpine proot guest, converts to PNG/JPEG, downscales (`max_edge`, JPEG fallback >700 KB), attaches to the **on-device** LLM chat. Never contacts the desktop. |
| Phone-hosted COS screenshot HTTP endpoint (opposite direction) | `computer/api/ComputerApiRoutes.kt` `GET /v1/computer/screenshot?format=png|jpeg&scale=0.1..1`, `GET /v1/computer/state`, `POST /v1/computer/exec|gui`, `POST /v1/pair` (`computer/api/*`) | **Phone is the server; a laptop/agent is the client.** HTTPS on the phone's Wi-Fi unicast address with pinned self-signed cert + per-client bearer token from QR pairing (`CINDI-COMPUTER-SHARING-HANDOUT.md` P3). Single still frame, no stream. |
| On-device vision input | `conversation/ConversationFragment.kt` (`PickVisualMedia`, `takePicture`), `conversation/UserInput.kt`, `conversation/GenerationCoordinator.kt`, `cloud/CloudPayload.kt` (`data:image/png;base64,...`) | Phone camera/gallery → on-device GGUF vision model or user-configured cloud API. Not routed through the companion WS. |
| Temporary USB VNC viewer | `README.md` "Other computers", `docs/SECURITY-TELEMETRY.md` | `x11vnc` bound to `127.0.0.1`, reachable from a connected laptop via `adb forward`; explicitly **not LAN sharing** and shows phone COS → laptop, not laptop → phone. |

**Search evidence:** no `screenshot`, `screen_share`, `video`, `MediaRecorder`, `multipart`, `image/jpeg`, `image/png`, `CameraX`, `WebRTC`, `H.264`, or binary WS frame handling exists under `coordinator/`. The only `image/png`/`image/jpeg` strings in `coordinator/` are `Icons.*` imports and Compose `Modifier.clip`.

### Why it isn't there

1. **Wire-contract scope (binding):** `CHIDORI_PROTOCOL.md` §2.4 defines v1 wire scope as status, active run list/detail, chat messages, pairing/session management. `WIRE_CONTRACT.md` §Transport binding fixes a dedicated cleartext HTTP/WS listener on port 8027 and `DESKTOP_HANDOFF.md` §1/§7 states the companion listener serves small JSON frames. Adding a media plane is a §2 change: notify `lclreason` (§1.3) and get explicit acknowledgement for the new endpoint/frame schema (§2.3), with a semver bump.
2. **Bandwidth:** LAN-only cleartext HTTP/WS on a shared home Wi-Fi; a 1080p 30 fps stream is 2–8 Mbps sustained, competing with the same Wi-Fi used for model downloads and IDE traffic. `docs/SECURITY-TELEMETRY.md` already flags app-wide `cleartextTrafficPermitted="true"` (`app/src/main/res/xml/network_security_config.xml`) as a MITM risk; streaming a full desktop (IDE, terminal, browser, PII) over that cleartext channel widens the exposure far beyond telemetry JSON.
3. **Codec / platform:** the app has no WebRTC, no `MediaCodec` video decoder, no H.264/VP8/AV1 pipeline, and no desktop capture API contract (`lclreason` is Go/Wails). `DesktopScreenshots`/`XwdDecoder` is X11/XWD-specific to the phone's Xvfb, useless for macOS/Windows/Linux desktop capture. Android `MediaCodec` H.264 decoding exists at `minSdk 30`, but synchronising a desktop encoder + keyframe/IDR + jitter buffer + render surface is a full feature, not a frame field.
4. **Battery / thermals:** the phone already runs llama.cpp GGUF inference, COS/proot, node-mode FGS, and up to ~70–100 companion requests/min when monitors are open (`MULTI-DESKTOP-COMPANION-PLAN.md` §4.4). Continuous screen decode + compose rendering would hold the CPU/GPU and radio awake, and `COMPANION-CONNECTION-UX-PLAN.md` §7 decision 7 mandates foreground-only companion activity with no new always-on loops.

---

## 2. Feature matrix

Legend: **Yes** = shipped in current tree; **Partial** = implemented but materially incomplete; **Spec only** = designed in a plan doc, no code; **No** = absent. "Desktop wire support" reflects the client implementation in `CoordinatorApi.kt` plus documented endpoints; note that `WIRE_CONTRACT.md` / `DESKTOP_HANDOFF.md` lag behind the code (see §5).

| Capability | Desktop wire support today | Phone support today | opencode-like reference | Gap / priority |
|---|---|---|---|---|
| **Screenshots / screen streaming (desktop → phone)** | **No** endpoint or WS frame type; port 8027 serves JSON/text only. Opposite direction exists only on phone: `GET /v1/computer/screenshot` (`ComputerApiRoutes.kt`). | **No** desktop viewer. `cos_screenshot` is on-device COS; on-device vision input exists. | Not a headline feature of https://opencode.ai/mobile; community app previews images/video **files** in project files (`/docs/guides/workspace-files/`), not live screen mirror. | **P1 (proposal, desktop sign-off)** — §3 design sketch; one-shot frame first, live stream later. |
| **Media attachments in remote chat** | **No** — `WS /chat/stream` is `{"text": string}` → `{id, from_user, text, sent_at}` (`WIRE_CONTRACT.md` §Remote chat, `CoordinatorApi.kt` `observeRemoteChat`/`sendRemoteChatMessage`). | **No** — `ChidoriChatScreen.kt` has a plain `OutlinedTextField`; no picker, no attachment chip. On-device chat *does* support images (`ConversationFragment.kt`, `ChatImageStore.kt`). | Attachments/images/documents ≤10 MB, preview before send, Android share-into-draft (`/docs/guides/tasks/`, `/docs/features/`). | **P0/P1** — highest-value media gap; needs small additive WS/HTTP change on desktop. |
| **File / diff browsing** | **Partial** — `GET /runs/{id}` returns `current_step` + `log_tail` strings; `POST /runs/{id}/edits/accept|reject` takes `ApplyEditsRequest` with `ProposedEdit(path, kind, after, before, id, summary)` (`WIRE_CONTRACT.md` §Run gate + edit actions). No file listing, file read, or diff endpoint. | **Partial/broken** — `ChidoriViewModel.kt` `acceptRunEdits()`/`rejectRunEdits()` post `ApplyEditsRequest(edits = emptyList())` with comment "Companion detail does not yet carry the edit list"; no diff UI. | Projects → Files: search/read text, inline image/audio/video preview, download, Turn/Uncommitted/Branch diff overlay (`/docs/guides/workspace-files/`, `/docs/guides/approvals-and-changes/`). | **P1** — phase 1: surface proposed edits already on wire; phase 2: read-only file/diff endpoints (desktop). |
| **Run approvals / gates** | **Yes** — `POST /runs/{id}/approve`, `/reject`, `/edits/accept`, `/edits/reject`, `/cancel`, `/messages`; `needs_you` run state + `GET /notifications?since&wait_ms` (`WIRE_CONTRACT.md` §Run gate + edit actions, `CoordinatorApi.kt`). | **Partial** — gate/stop/inject buttons wired in `ChidoriMonitorScreen.kt` and `ChidoriViewModel.kt`, needs-you notification + inbox + deep link (`notifications/*`). Approve is blind (no command/diff context shown before tap); edits payload empty. | Permission cards (Allow once / Always allow / Deny), question cards with forms, change chip + diff overlay (`/docs/guides/approvals-and-changes/`). | **P0** — add gate detail/payload rendering phone-side (+ additive desktop fields for command/risk). |
| **Voice input** | **N/A** (client-side input; voice would dictate into existing text WS). | **No** — no `RECORD_AUDIO` permission, no `SpeechRecognizer`, no TTS in `AndroidManifest.xml` / `coordinator/`; `ResponseSound.kt` is only a short completion tone. | Mic dictation into reviewed draft, wake-word hands-free conversation mode, spoken replies (`https://opencode.ai/mobile` "Voice"; `/docs/guides/voice/`). | **P2** — phone-only, no wire change; start with OS `SpeechRecognizer` dictation into remote chat draft. |
| **Clipboard sync** | **No** endpoint. | **No** sync — only local copy actions (`conversation/MessageChatBubble.kt`, `inference/ResponseActionActivity.kt`, `computer/remote/RemoteComputersDialog.kt` "Copy key"). | "Copy path" writes server path to device clipboard; long-press copy messages (`/docs/guides/workspace-files/`, `/docs/guides/sessions/`). | **P2 / low** — local copy actions in remote chat + file paths are cheap; bidirectional sync needs a desktop endpoint + privacy review. |
| **Remote terminal / command execution** | **No** — `CHIDORI_PROTOCOL.md` §2.4 explicitly out of scope; `CoordinatorApi.kt` has run `/cancel` and `/messages` but no PTY/shell endpoint. | **No** companion terminal. Separate phone-hosted `POST /v1/computer/exec` exists (phone COS, with `CosConfirmGate` approval). | xterm-based project PTY over short-lived ticket + project-scoped WS, mobile keyboard accessory (`/docs/introduction`, `/docs/guides/terminal/`). | **Out of scope (governance)** — requires protocol amendment + security review; see §5. |
| **Notifications** | **Yes** — `GET /notifications?since=<cursor>&wait_ms=<ms>` (KMA-288) with bounded server-side event replay and 30 s clamp. | **Yes** — `NeedsYouNotification` (`chidori_needs_you` channel, composite per-desktop id/group), `NeedsYouBadgeStore`/`Poller`, `NeedsYouInbox*`, deep link `instanceId`+`runId`, cancel-on-unpair. | Completion + needs-input notifications, quick actions, home-screen widgets (`/docs/guides/notifications/`, `/docs/features/`). | **P2** — completion/result notifications (event `state=completed|failed` already arrives), optional Android home-screen widget; no new wire calls. |
| **Session resume** | **No** history endpoint; `WS /chat/stream` has no replay or `since` cursor; one logical stream per instance. | **No** — `ChatSession.kt` message list is in-memory only; restarting process or leaving surface loses transcript; no desktop session id in models. | Server-side session library: sessions created on Desktop/TUI appear on phone, full transcript paging, fork/revert (`https://opencode.ai/mobile`, `/docs/guides/sessions/`). | **P1** — needs additive desktop history endpoint + chat-session id; phone-side durable Room cache can be designed first. |
| **Multi-desktop** | **Yes** (per-instance endpoints, `instance_id` keyed). | **Yes** (mostly) — `CoordinatorDatabase` v2, `resolveActiveDesktop`, `CompanionSessions`, `CompanionProbeScheduler` (cap 3, backoff, foreground gate), `MonitorSession`/`ChatSession` registries, per-desktop notification identity. `MULTI-DESKTOP-COMPANION-PLAN.md` M1–M6 landed; M7 transport cleanup partly (`disconnectDesktop` exists). | Multiple saved server profiles, switch from chat library, running & recent across servers (`/docs/guides/multiple-servers/`). | **P2** — finish M7 (node/follower cleanup) and cap/status polish; no wire change. |
| **QR / link pairing** | **No** — `POST /pairing/begin` returns only `pairing_code_hint`; 6-digit code shown on desktop. `PAIRING-LINK-QR-SPEC.md` §1 is a **proposal requiring `lclreason` sign-off**. | **Spec only** — `PairingOrigin` has `NEARBY/MANUAL/EXISTING`, `PairingStage` has `CONTACTING/ENTER_CODE/VERIFYING/CONNECTED` (`PairingSheet.kt`). No `PairingLink.kt`, no paste field, no CameraX scanner, no `chidori://pair` intent filter. | `opencode pair` one-time link + QR, 5-min expiry, single-use, paste or scan, sessions open immediately (`https://opencode.ai/mobile`). | **P0** — highest-impact UX gap; parser/paste (S6a) then camera scan (S6b); end-to-end needs desktop minting. |
| **Token expiry / re-pair** | **No** explicit expiry contract; bearer scoped to `instance_id`, invalidated by `DELETE /pairing/{id}` or desktop settings. `PAIRING-LINK-QR-SPEC.md` proposes ~30-day TTL; **desktop-owned, unconfirmed**. | **Partial** — Keystore-backed `SecretStore` (`AndroidKeystoreSecretStore`), `PairingState.REQUIRES_REPAIR`, `CoordinatorHttpException.isAuthLost`, `AUTH_LOST` chip + "Re-pair" CTA in monitor/chat. No proactive expiry clock; no renewable token flow. | ~30-day sessions renewed on use; re-pair after expiry or password change (`COMPANION-CONNECTION-UX-PLAN.md` §0 from opencode). | **P1** — confirm TTL with desktop, add `AUTH_LOST`→re-pair recovery polish and optional expiry hint; no new wire if desktop enforces TTL. |

Additional unimplemented, lower-priority opencode-like features (no desktop wire): model picker for remote chat, `@Desktop` peer in team room and hybrid routing (`CP6-CP10-POST-V3-PLAN.md` CP10), quick actions/widgets, inbound Android share-into-chat, off-LAN access (`ROADMAP.md` Phase 5 / KMA-21; explicitly deferred).

---

## 3. Design sketch: desktop → phone image / video streaming — **PROPOSAL, needs `lclreason` sign-off**

> **Governance gate:** adds a new media plane to `CHIDORI_PROTOCOL.md` §2 → notify `lclreason` per §1.3, obtain explicit acknowledgement per §2.3, bump `protocol_version` MINOR (e.g. `1.3.0` or `1.4.0`, coordinated with `PAIRING-LINK-QR-SPEC.md`), add a row to the §5 amendment log, and update `WIRE_CONTRACT.md` + `DESKTOP_HANDOFF.md` before any live implementation. Nothing in this section is authorized by the current contract.

### 3.1 Staged transport: still frame → low-fps motion → (optional) WebRTC

**Stage A — on-demand still frame (recommended first; ~15 KB code on desktop).**
Reuse the existing authenticated companion port 8027:

```
GET /screen/frame?max_edge=960&format=jpeg&quality=75
  Authorization: Bearer <paired auth_token>
  X-Chidori-Protocol-Version: <version>
  -> 200 Content-Type: image/jpeg
     X-Chidori-Screen: width=1440,height=900,scale=0.667,captured_at_ms=...
     <JPEG bytes, capped at 250 KB>
  -> 404/501 if desktop has no capture support (phone shows "Requires chidori desktop update")
  -> 409 if no display / locked session / capture denied
```

Optional variant for chats: `POST /chat/stream` frame `{ "text": "...", "attachments": [{"kind": "screen_frame", "max_edge": 960}] }` → desktop captures and includes an image reference in the echoed/model frames (see §4 P0-3). Prefer a short-lived `attachment_id` + `GET /attachments/{id}` over base64 in JSON to avoid OkHttp/JSON string bloat.

**Stage B — bounded live motion (MJPEG over WS, no new ports or dependencies).**

```
WS /screen/stream?max_edge=960&fps=2&quality=70
  Authorization: Bearer <paired auth_token>  (or WS subprotocol bearer)
  server -> binary WebSocket frame:
    [1 byte version=1][1 byte codec=1 (JPEG)][4 bytes BE seq][8 bytes BE captured_at_ms]
    [2 bytes BE width][2 bytes BE height][JPEG bytes]
  server -> text control frame: {"type":"state","state":"active|paused|ended","reason":"..."}
  client -> text control frame: {"type":"stop"} | {"type":"set_fps","fps":1}
```

A `multipart/x-mixed-replace; boundary=...` MJPEG response on `GET /screen/stream` is an equivalent no-WS alternative if the desktop Go stack finds it simpler; both avoid codec negotiation entirely. OkHttp already handles both.

**Stage C — deferred H.264 / WebRTC (only if Stage B proves insufficient).**
H.264/AVC via `MediaCodec` on Android + desktop hardware encoder, or WebRTC with SDP offer/answer over `/screen/webrtc` and **host/ICE candidates restricted to LAN addresses only**. No WebRTC library is present in `app/build.gradle.kts`; adding it is a native/dependency review (protocol §3.2/§3.1) and is not justified until a real use case needs >5 fps or low latency. "VS" (vendor stream) is not a standard codec — do not introduce a proprietary transport.

### 3.2 Caps, security, and battery rules (non-negotiable)

| Dimension | Rule |
|---|---|
| Resolution / size | `max_edge` ≤ 1280 (default 960), never upscale; JPEG quality 65–80; single frame ≤ 250 KB; drop frame if encoder exceeds budget. |
| Rate | Stage A: user-tapped, ≤ 1 frame per 2 s. Stage B: **default 2 fps, hard cap 5 fps**, ≤ 1.5 Mbps; server drops frames when client is slow (no queue growth). No audio, no 30/60 fps screen mirroring. |
| Lease / stop | Explicit user-initiated start; **30 s idle timeout** (no taps/interactions) and **5 min hard expiry**, extendable from an ongoing notification only while foreground; `{"type":"stop"}` and desktop-side Stop immediately end the stream. One stream per `instance_id`. |
| Foreground-only battery | Gate on `App.isAppInForeground` (existing flag used by `NeedsYouBadgePoller`) plus surface lease in `CompanionSessions`; on background → send stop and cancel decoder. **No FGS, no WakeLock, no multicast lock for streaming.** Decoder runs on `Dispatchers.IO`/`Default` and recycles bitmaps; cap in-flight frames at 1 (`STRATEGY_KEEP_ONLY_LATEST` equivalent). |
| LAN-only security | Companion port 8027 only (never IDE port 8080), same `instance_id`-scoped bearer, never emit non-LAN/tunnel hosts; prefer a scoped `screen.read` capability token if desktop supports it. Confirm TLS posture: existing `network_security_config.xml` permits cleartext app-wide (`docs/SECURITY-TELEMETRY.md` priority 2); streaming full desktop content over cleartext needs an explicit security decision (ideally TLS on the companion port) **before** shipping, and must never be enabled on untrusted/public Wi-Fi without that decision. |
| Privacy / UX | Always-visible provenance banner naming the desktop + "Screen shared · Stop"; no background capture; no screenshots persisted to disk or backups by default; desktop must display "Phone is viewing screen" indicator. Honour desktop lock/secure-input/DRM surfaces (black out or refuse). |

### 3.3 UI surfaces (phone)

- **Monitor detail** (`ChidoriMonitorScreen.kt` run detail / header): "View desktop screen" toggle → Stage A one-shot frame or Stage B low-fps viewer while a `needs_you` gate is open, so the user can *see* the blocked dialog before approving.
- **Remote chat composer** (`ChidoriChatScreen.kt`): "Attach desktop screen" action → single frame attached to the next prompt (desktop-side capture; pairs naturally with §4 P0-3 media attachments).
- **Fullscreen viewer** (new `coordinator/ui/DesktopScreenViewer.kt`): pinch-zoom, rotate, stationary "shared from <desktop>" chip, Stop button, auto-closes on lease expiry/disconnect; failure message "Requires chidori desktop update" when `/screen/frame` returns 404/501.

### 3.4 What can ship phone-side first **without desktop changes**

1. **Capability probe + honest "requires desktop update" state** in `CoordinatorApi.probeVersion` / `ProtocolOffer` (`coordinator/model/ChidoriModels.kt`) — no new endpoint is called until the desktop advertises support; avoids 404 storms against 1.2.0 desktops.
2. **Foreground-leased viewer component + bitmap/JPEG decode + zoom UI** (`coordinator/ui/DesktopScreenViewer.kt`), feature-flagged off, fed by a fake/in-memory frame source in unit/Compose tests — all battery and lifecycle rules proven before any real bytes arrive.
3. **Image-capable remote chat rendering and attachment picker foundation** (`ChidoriChatScreen.kt`, `RemoteChatMessage` extended with optional `attachments` that older desktops omit) — renders text-only correctly against 1.2.0, ready for additive media frames after desktop sign-off.
4. **On-device COS "Add to chat" / screenshot attach** (`CP6-CP10-POST-V3-PLAN.md` CP8, `tools/CosScreenshotTool.kt`, `conversation/ChatImageStore.kt`) — gives the user an immediate "see a screen on the phone" feature on the phone's own COS, explicitly labelled as **not** laptop streaming.
5. **Phone-hosted `/v1/computer/screenshot` client tooling** — the direction that *does* exist is laptop→phone (phone COS screenshot served over HTTPS to a paired laptop); documenting/exposing that in Settings clarifies the asymmetry for users without touching the companion wire.

---

## 4. Prioritized unimplemented feature list

Effort in engineer-days (S/M/L consistent with existing plan docs). "Desktop dep" = requires `lclreason` change / §2 amendment.

### P0 — high value, low-to-moderate risk

| # | Slice | File-level pointers | Effort | Desktop dep |
|---|---|---|---|---|
| **P0-1** | **Reconcile wire docs with shipped code.** `WIRE_CONTRACT.md` / `DESKTOP_HANDOFF.md` omit `/runs/{id}/cancel`, `/messages` (KMA-129), `/runs/{id}/approve|reject|edits/*` (KMA-288), `/notifications` details, `/node/register|heartbeat`; `ChidoriMonitorScreen.kt` kdoc still claims "read-only". Add an accurate §5 amendment log entry and update doc wording **only after `lclreason` acknowledgement** of what it actually serves. No runtime change. | `WIRE_CONTRACT.md`, `DESKTOP_HANDOFF.md`, `CHIDORI_PROTOCOL.md` §2.4/§5, `coordinator/ui/ChidoriMonitorScreen.kt` kdoc; tests `app/src/test/java/com/xdutsuay/chidori/coordinator/transport/ChidoriApproveApiTest.kt` | 1 | **Yes** for §2/§5 amendment; none for code |
| **P0-2** | **Pairing link parser + paste (S6a).** `PairingLink.parse` (strict scheme/v/port/exp/secret-key rejection), `chidori://pair` `ACTION_VIEW` deep link, paste field in `ChidoriScreen.kt`, `CoordinatorRepository.acceptPairingLink` → `PairingManager.confirmPairingLink` (no `/pairing/begin`, optimistic row + rollback), `PairingOrigin.LINK`, staged `CONFIRMING_LINK`/`FAILED` sheet. Parser + validation are unit-testable now; end-to-end requires desktop to mint links. | new `coordinator/pairing/PairingLink.kt`, `coordinator/pairing/PairingManager.kt`, `coordinator/transport/CoordinatorApi.kt`, `coordinator/CoordinatorRepository.kt`, `coordinator/ui/PairingSheet.kt`, `coordinator/ui/ChidoriViewModel.kt`, `coordinator/ui/ChidoriScreen.kt`, `AndroidManifest.xml`, `MainActivity.kt`, `strings.xml`; `PairingLinkTest.kt`, `OkHttpCoordinatorApiTest.kt` | 2 | **Yes** for E2E (spec §1 checklist) |
| **P0-3** | **Blind-gate fix: show what is being approved.** Render `needs_you` `reason`, `workflow_run_id`, and `branch`/`pr` context already present on `AgentRunSummary` in `ChidoriMonitorScreen.kt` run-detail dialog; add confirmation step for approve/reject; surface `ApplyEditsResult.applied/failed` instead of discarding it. Pure phone-side, uses existing wire fields. | `coordinator/ui/ChidoriMonitorScreen.kt`, `coordinator/ui/ChidoriViewModel.kt` (`approveRunGate`, `acceptRunEdits`), `coordinator/model/ChidoriModels.kt`, `strings.xml`; tests in `coordinator/ui/CompanionSessionsTest.kt` | 2 | **No** |
| **P0-4** | **QR scanner (S6b).** CameraX + existing `zxing-core` decode, tap-time `CAMERA` permission with rationale/permanent-denial fallback, foreground-only camera binding, feeds `acceptPairingLink`. | `gradle/libs.versions.toml`, `app/build.gradle.kts`, `AndroidManifest.xml`, new `coordinator/ui/PairingQrScanner.kt`, `ChidoriScreen.kt` | 3–5 | **Yes** (needs P0-2 + desktop QR) |

### P1 — major capability gaps

| # | Slice | File-level pointers | Effort | Desktop dep |
|---|---|---|---|---|
| **P1-1** | **Media attachments in remote chat (additive wire).** Extend `RemoteChatMessage` with optional `attachments: List<RemoteChatAttachment>` (id, mime, size, sha256, optional `data:` for small images), extend `WS /chat/stream` send with optional `attachments` and provide `GET /attachments/{id}` (bearer, ≤10 MB, image/jpeg|png, server-side quota). Phone: image picker + preview + provenance note in `ChidoriChatScreen.kt`. | `coordinator/model/ChidoriModels.kt`, `coordinator/transport/CoordinatorApi.kt`, `CoordinatorRepository.kt`, `coordinator/ui/ChidoriChatScreen.kt`, `ChatSession.kt`, `conversation/ChatImageStore.kt`, `RemoteChatCoalesce.kt`; `OkHttpCoordinatorApiTest.kt`, `RemoteChatCoalesceTest.kt` | 3–4 | **Yes** (MINOR §2 amendment + ack) |
| **P1-2** | **Unify remote chat into Conversation (`TODO(unify-transports)`).** Add `ChatRoute.DESKTOP` + `UsageRoute.DESKTOP`, remove duplicate list/input/banner in `ChidoriChatScreen.kt`, keep provenance bar and draft-on-failure semantics. Prerequisite for attachments, voice, and durable history. | `data/ChatRoute` (`app/src/main/java/com/xdutsuay/chidori/data/`), `conversation/ConversationFragment.kt`, `ConversationViewModel.kt`, `conversation/UserInput.kt`, `coordinator/ui/ChidoriChatScreen.kt`, `conversation/InferenceProvenance.kt` | 4–5 | **No** |
| **P1-3** | **Desktop→phone still frame + low-fps viewer** (§3). Stage A `GET /screen/frame` first, then Stage B `WS /screen/stream`; foreground-only lease, caps, provenance, "requires desktop update" fallback. | `coordinator/transport/CoordinatorApi.kt` (or new `coordinator/media/DesktopScreenApi.kt`), `coordinator/model/ChidoriModels.kt`, `CoordinatorRepository.kt`, new `coordinator/ui/DesktopScreenViewer.kt`, `coordinator/ui/ChidoriMonitorScreen.kt`, `ChidoriViewModel.kt`, `App.kt`; new `DesktopScreenLeaseTest.kt`, `OkHttpCoordinatorApiTest.kt` | 4 (A) + 5 (B) | **Yes** (§2 amendment + ack; TLS/security decision) |
| **P1-4** | **Proposed edits + read-only file/diff review.** Step 1: extend `AgentRunDetail` with optional `proposed_edits: [ProposedEdit]` and pass real edits to `acceptRunEdits` instead of `emptyList()`. Step 2: additive `GET /files?path=`, `GET /files/{path}`, `GET /runs/{id}/diff` (read-only). | `coordinator/model/ChidoriModels.kt`, `coordinator/transport/CoordinatorApi.kt`, `CoordinatorRepository.kt`, `coordinator/ui/ChidoriMonitorScreen.kt`, `coordinator/ui/ChidoriViewModel.kt`; new `RunDiffPanel.kt`, tests | 3 (step 1) + 5 (step 2) | **Yes** (additive endpoints, §2 notification) |
| **P1-5** | **Session resume / durable remote chat history.** Additive `session_id` on `WS /chat/stream` + `GET /chat/history?session_id=&limit=` (or `before_id`), phone Room cache for remote messages keyed by `(instance_id, session_id)`; restore on reopen/restart. | `coordinator/model/ChidoriModels.kt`, `coordinator/transport/CoordinatorApi.kt`, new `coordinator/pairing/data/RemoteChatEntity.kt` + DAO + `CoordinatorDatabase` v3 migration, `ChidoriViewModel.kt`, `ChatSession.kt`, `ChidoriChatScreen.kt` | 4–5 | **Yes** (additive endpoint + ack) |
| **P1-6** | **30-day token expiry / re-pair policy alignment.** Confirm desktop TTL; surface expiry/revocation distinctly from network failure (`AUTH_LOST` already exists), add pre-expiry warning if desktop emits `expires_at` on confirm, and verify backup exclusion of `companion_secrets.xml*`. | `coordinator/pairing/PairingManager.kt`, `coordinator/transport/CoordinatorApi.kt`, `coordinator/ui/CompanionLink.kt`, `coordinator/ui/ChidoriScreen.kt`, `backup_rules.xml`, `data_extraction_rules.xml` | 1–2 | **Yes** for TTL / `expires_at` confirmation |

### P2 — polish and opencode-like breadth (mostly phone-only)

| # | Slice | File-level pointers | Effort | Desktop dep |
|---|---|---|---|---|
| **P2-1** | **Voice dictation into chat draft** (OS `SpeechRecognizer`, tap-time `RECORD_AUDIO`, reviewed draft, no auto-send; optional TTS for replies). Start on remote chat after P1-2 or on on-device chat independently. | `AndroidManifest.xml`, new `voice/VoiceDictation.kt`, `conversation/UserInput.kt`, `coordinator/ui/ChidoriChatScreen.kt` | 2–3 (dictation) / +3 (conversation mode) | **No** |
| **P2-2** | **Completion / failure notifications + home-screen widget.** `GET /notifications` already emits `completed`/`failed`; add opt-in notification for tracked runs and a widget showing needs-you count. | `coordinator/notifications/NeedsYouNotification.kt`, `NeedsYouKind.kt`, `NeedsYouDispatch.kt`, `NeedsYouBadgeStore.kt`, `AppWidgetProvider` + `res/xml/` | 2–3 | **No** |
| **P2-3** | **Local copy / share actions in remote chat and gate cards** (copy message, copy `branch`/`pr.url`/file path to clipboard; no bidirectional sync). | `coordinator/ui/ChidoriChatScreen.kt`, `ChidoriMonitorScreen.kt`, `inference/ResponseActionActivity.kt` pattern | 1 | **No** |
| **P2-4** | **Finish multi-desktop M7 + provenance/ChatRoute.DESKTOP usage recording.** Clean transport maps on unpair, per-desktop node offering cleanup, router chip / `@Desktop` peer from CP10. | `coordinator/ui/ChidoriViewModel.kt`, `coordinator/transport/CoordinatorApi.kt`, `coordinator/node/NodeRegistration.kt`, `coordinator/ui/NodeOffering.kt` | 2–3 | **No** |
| **P2-5** | **Off-LAN remote access (KMA-21)** — Tailscale / tunnel / cloud relay; explicitly deferred in `ROADMAP.md` Phase 5 and `CHIDORI_PROTOCOL.md` §2.1; do not start before product/security decision. | `ROADMAP.md` Phase 5, `WIRE_CONTRACT.md`, `network_security_config.xml` | L | **Yes** (MAJOR amendment) |

---

## 5. Explicit out-of-scope / governance guardrails (`CHIDORI_PROTOCOL.md` §2.4)

`CHIDORI_PROTOCOL.md` §2.4 (binding, 1.2.0) says: *"In scope for v1: coordinator status (idle/running/error), active agent run list, agent run detail ..., chat messages to/from an attached local or remote LLM, and pairing/session management. Out of scope for v1 (do not implement against the live API until the Roadmap says so): remote file editing, remote terminal execution, triggering new Agent/Plan/Debug runs from the phone. v1 is read/monitor + chat only; write/control actions are a v2 decision requiring their own protocol amendment because of the security surface they open up."*

Consequences for every proposal in this document:

- **Do NOT propose or add** `POST /runs` (triggering a new Ask/Agent/Plan/Debug run), a PTY/terminal endpoint, or arbitrary remote file write/edit/delete endpoints. `ROADMAP.md` Phase 5 lists all three as requiring their own protocol amendment and security review; `CP6-CP10-POST-V3-PLAN.md` "Later" defers phone-triggered Agent runs.
- **Read-only exception already carved out by subsequent KMA work:** KMA-129 (`/runs/{id}/cancel`, `/messages`) and KMA-288 (approval-gate accept/reject/edits ack, `needs_you`) are shipped and tested in `ChidoriApproveApiTest.kt` / `ChidoriNotificationsApiTest.kt`, and `CHIDORI_PROTOCOL.md` §2.5 separately authorizes node-mode registration. **But the protocol/roadmap documents have not been amended to reflect them** — that drift is P0-1, not a licence to expand scope further. Any additional write/control surface needs the §1.3 notify + §2.3 acknowledgement + amendment log row first.
- **Screen streaming itself is read-only in intent**, yet it is a new §2 media plane carrying potentially sensitive desktop content and therefore follows the same governance discipline: proposal only until `lclreason` signs off (§3).
- **Module boundary (§3.4):** everything here stays behind `CoordinatorRepository` in `net/coordinator`; UI never constructs coordinator requests; `coordinator` must not gain a compile-time dependency on `inference/`. Anything touching `net/coordinator` requires the §3.1 manual pairing/session smoke test in the PR description.
- **Merge gates (§3.1):** green CI (unit + instrumentation + lint), one reviewer approval, manual pairing/session smoke test for `net/coordinator` changes. `docs/SECURITY-TELEMETRY.md` follow-ups (cleartext posture, `allowBackup`, transitive dep audit) remain open and are directly relevant to any media or camera work.
