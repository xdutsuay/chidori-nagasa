# Handoff bundle to `lclreason` — desktop dependencies for CINDI

**Audience:** `lclreason` desktop maintainer(s) (`internal/api`, `internal/coordinator`, `internal/registry`).
**Baseline:** `chidori-nagasa` branch `feat/companion-multi-desktop`, HEAD `0d69978`; `ProtocolVersion.CURRENT = 1.2.0` (`coordinator/model/ChidoriModels.kt:15`); companion port `8027`.
**Status of this document:** **PROPOSAL / NOT AN AGREED CONTRACT.** Everything below is an ask to `lclreason`. No wire contract, endpoint, version, or existing doc has been changed without desktop acknowledgement. Under `CHIDORI_PROTOCOL.md` §1.3 a proposed §2 change must be notified to `lclreason` *before* merging on the phone side; §2.3 requires an **explicit acknowledgement** from `lclreason` for any §2 change; §1.4 requires a semver bump plus a §5 amendment-log row.

---

## 1. Status summary

CINDI has shipped the full client half of the 1.2.0 companion contract plus multi-desktop, Keystore-backed tokens, run-gate controls, long-poll notifications, and the complete phone-side pairing-link/QR and desktop-screen-viewer foundations. Those last two surfaces are **already in the tree but unusable end-to-end** because `lclreason` does not yet mint one-time pairing links or serve any `/screen/*` endpoint. In parallel, the phone code has moved ahead of the wire docs (KMA-129/288 endpoints are called but not reconciled in `DESKTOP_HANDOFF.md` or `CHIDORI_PROTOCOL.md` §2.4/§5). `ProtocolVersion.CURRENT` remains **1.2.0**; no wire/docs were altered without desktop ack.

| Shipped on phone (HEAD `0d69978`) | Phone-side code | Desktop dependency to unlock |
|---|---|---|
| Paste link, deep link, camera QR scan, staged pairing sheet | `coordinator/pairing/PairingLink.kt`, `PairingManager.confirmPairingLink`, `CoordinatorApi.confirmPairingAt` / `parsePairingErrorCode`, `CoordinatorRepository.acceptPairingLink`, `ui/ChidoriViewModel.kt`, `ui/PairingSheet.kt` (`CONFIRMING_LINK`), `ui/PairingQrScanner.kt`, `ui/PairingQrScanLogic.kt`, `AndroidManifest.xml` (`chidori://pair`), `MainActivity.kt` | **B1** — desktop mints one-time link/QR, accepts `/pairing/confirm` without `/pairing/begin` |
| Run cancel/message inject, gate approve/reject, edit accept/reject, `/notifications` long-poll, node register/heartbeat | `coordinator/transport/CoordinatorApi.kt`, `coordinator/node/NodeRegistration.kt`, `ui/ChidoriMonitorScreen.kt`, `notifications/*` | **B2** — desktop confirms what it actually serves; docs amended (no runtime change) |
| Foreground-leased screen viewer (capability gate, budget, lease, bitmap UI), feature-flagged off | `coordinator/media/DesktopScreenCapability.kt`, `DesktopScreenLease.kt`, `ui/DesktopScreenViewer.kt`, `ui/DesktopScreenViewerLauncher.kt` (`DESKTOP_SCREEN_VIEWER_ENABLED = false`) | **B3** — `GET /screen/frame` + 1.3.0 capability advertisement + TLS decision |
| Remote chat, run detail, durable remote chat cache, edit-confirmation UI | `coordinator/model/ChidoriModels.kt`, `CoordinatorApi.kt`, `ui/ChidoriViewModel.kt` (`acceptRunEdits` currently posts `emptyList()`), `ui/RemoteChatHistoryCache.kt`, `ui/RemoteChatCoalesce.kt` | **B4** — attachments, `proposed_edits`, file/diff, chat history (future) |

---

## 2. Asks in priority order

### B1 · QR / one-time pairing link minting — highest priority

**Why:** Unlocks already-shipped paste-link, `chidori://pair` deep link and CameraX QR scanner. Nothing on the phone needs to be written to make this work once the desktop mints links.

**Exact URI the desktop must mint** (all values illustrative except `v`, `port`):

```
chidori://pair?v=1&host=192.168.1.23&port=8027&instance_id=4f3a9c12-8b6e-4d05-9a11-2c7e6b8f1d03&name=Studio-MacBook&pv=1.3.0&exp=1798064100&code=k9VvQ2mR7xL4bN8wT1pZ0A
```

**Exact parser constraints in `coordinator/pairing/PairingLink.kt` — the desktop MUST satisfy all of these:**

| Constraint | Required value / rule (from `PairingLink.parse`) |
|---|---|
| Scheme / authority / format | `chidori://pair`, `v=1` exactly (`v` is link format version, not `protocol_version`); total length ≤ 2048 chars; no whitespace, ISO control chars or `#` |
| Query keys | **Only** `v, host, port, instance_id, name, pv, exp, code`; lowercase `[a-z_]`; no duplicate keys, no unknown keys, no empty segments; percent-decoding strict UTF-8. Any of `auth_token, token, secret, api_key, password, data_plane_token` (or percent-encoded variants) → hard reject on phone |
| `host` | **RFC1918 LAN IPv4 only**: `10/8`, `172.16/12`, `192.168/16`, canonical dotted quad (no leading zeros). No hostname, mDNS label, loopback, link-local, public IP, `0.0.0.0`, `::1` or tunnel address |
| `port` | Literal canonical string **`8027`** only (no leading zeros, no 8080, no other port) |
| `instance_id` | 1–128 chars from `[A-Za-z0-9._:-]`; stable desktop UUID identical to mDNS TXT `instance_id` and `/pairing/confirm` `instance_id` |
| `name` (optional) | ≤ 64 chars after UTF-8 percent-decoding, trimmed == untrimmed, no control/format chars, no `< > " ' \ ` { }` |
| `pv` (optional) | Strict `X.Y.Z` semver, ≤ 32 chars; pre-flight hint only, `GET /version` authoritative; major mismatch triggers "update required" |
| `exp` | Positive epoch **seconds**, ≤ 19 digits; desktop sets `mint + 300`; phone rejects `exp < now - 60s`, so desktop clock decides within ±60 s skew |
| `code` | **22–128 chars** base64url `[A-Za-z0-9_-]` (≥128-bit CSPRNG, no padding); one-time pairing challenge, never `auth_token`/API key/node token |

**Required desktop behavior:**

1. New user-initiated **Settings → Companion App → "Pair device / Show QR"** (and optional `chidori pair` CLI) mints the challenge, renders a QR (EC level M) of that URI and prints the same link. Label it "single-use, expires in 5 minutes — don't share"; never log the link or `code`.
2. **`POST /pairing/begin` must NOT return a usable link code.** It stays unauthenticated and returns only `pairing_code_hint`; desktop displays the 6-digit code. The link/QR challenge is minted out-of-band by the desktop UI.
3. **`POST /pairing/confirm` with `{"code": "<link-code>"}` must be accepted without a preceding `/pairing/begin`.** Keep the existing 6-digit `begin` → `confirm` flow unchanged; hold one challenge table with two kinds (`requires_begin=true|false`).
4. Confirm response stays wire-compatible: `200 {"instance_id": "<stable uuid>", "auth_token": "<bearer>", "protocol_version": "1.3.0"}` (`auth_token` mandatory; true stable `instance_id`, never echo a phone placeholder). `cfg.auth` API key must not gate `/pairing/begin` or `/pairing/confirm`.
5. Challenge rules: **atomic single-use** consume on first success (second redemption → `403`), **5-min TTL** from mint, **one active link challenge** at a time (minting a new link invalidates prior link challenges but not an in-flight 6-digit `begin`), **per-IP failed-confirm rate limit** (e.g. 10/min), bind challenge to minting `instance_id`.
6. Optional additive 403 body `{"error": "..."}` — phone whitelists exactly four tokens: `pairing_code_expired`, `pairing_code_used`, `pairing_code_invalid`, `pairing_code_wrong_instance` (`CoordinatorApi.kt:118-129`). Generic 403 without `error` degrades to combined wording.
7. Token lifetime: ~**30 days**, configurable if desktop allows; immediate revocation on `DELETE /pairing/{id}` / desktop Settings (next request must fail 401/403).

**Phone-side consumers:** `coordinator/pairing/PairingLink.kt`, `coordinator/pairing/PairingManager.kt` (`confirmPairingLink`, `commitConfirmation`, `beginPairingRollback`), `coordinator/transport/CoordinatorApi.kt` (`confirmPairingAt`, `postPairingConfirm`, `parsePairingErrorCode`), `coordinator/CoordinatorRepository.kt` (`acceptPairingLink`), `coordinator/ui/ChidoriViewModel.kt` (`acceptPairingLink`, `submitPairingLink`, `linkFailureText`), `ui/PairingSheet.kt`, `ui/PairingQrScanner.kt`, `ui/PairingQrScanLogic.kt`, `ui/ChidoriScreen.kt`, `AndroidManifest.xml`, `MainActivity.kt`, `PairingLinkPendingHold` (in `PairingLink.kt`).

**Acceptance criteria:**
- Paste link / `chidori://pair` deep link / QR scan → `CONFIRMING_LINK` → `CONNECTED` → `PAIRED` row with token in Keystore; **zero `/pairing/begin` calls** in desktop logs.
- Nearby 6-digit pairing and manual `host:port` pairing unchanged; `confirm` re-keys stored placeholder to true `instance_id`.
- Expired link (`403 pairing_code_expired`), replayed link (`403 pairing_code_used`), wrong Wi-Fi/port (`IOException`), secret-bearing link (rejected locally with no network call), `pv=9.9.9` ("update required", no crash) all produce honest inline errors with rollback (no ghost pairing row).
- Revoking/expiring the token returns 401/403 on the next request → `AUTH_LOST` → "Re-pair"; re-pair restores monitor/chat.

**Governance:** §1.3 notify + §2.3 explicit `lclreason` ack; **MINOR bump `1.2.0 → 1.3.0`** recommended (§1.5 of `PAIRING-LINK-QR-SPEC.md` offers a UI-only 1.2.0 alternative if desktop prefers — open decision §4.6); add a §5 amendment-log row; update `WIRE_CONTRACT.md` §Pairing and `DESKTOP_HANDOFF.md` §3–§4.

---

### B2 · Wire-doc reconciliation (P0-1, no runtime change)

**Why:** `CoordinatorApi.kt` calls endpoints that are absent from `DESKTOP_HANDOFF.md` and partly absent from `WIRE_CONTRACT.md`; `CHIDORI_PROTOCOL.md` §2.4 still declares "v1 is read/monitor + chat only". Desktop must confirm what `internal/api` actually serves so the docs can be brought into agreement — **documentation drift only, not a licence to expand scope**.

| Endpoint / shape on phone | In `WIRE_CONTRACT.md`? | In `DESKTOP_HANDOFF.md`? | Phone consumer |
|---|---|---|---|
| `POST /runs/{run_id}/cancel` (KMA-129), `POST /runs/{run_id}/messages` `{"text"}` (KMA-129) | **No** | **No** | `CoordinatorApi.cancelRun`, `injectRunMessage`; `ChidoriViewModel`, `ChidoriMonitorScreen.kt` |
| `POST /runs/{id}/approve` (`{"workflow_run_id"}`, 200/202), `/reject`, `/edits/accept`, `/edits/reject` (`ApplyEditsRequest`, `{"applied","failed"}`) (KMA-288) | Yes | **No** | `CoordinatorApi.approveRun`, `rejectRun`, `acceptRunEdits`, `rejectRunEdits`; `RunGatePresentation.kt`, `ChidoriViewModel.kt` |
| `GET /notifications?since=<cursor>&wait_ms=<ms>` → `{"events":[{id,run_id,state,reason,ts}],"cursor"}`; monotonic replay, 30 s clamp, `wait_ms>0` long-poll, 401 on invalid bearer | Yes | **No** | `CoordinatorApi.pollNotifications` (per-call read timeout `wait_ms + 5s`), `CompanionMonitorDriver.kt`, `NeedsYouBadgePoller.kt`, `NeedsYouOwnership.kt` |
| Run summary optional `needs_you`, `reason`, `branch`, `pr{state,number,url,checks_status,checks_url}`, `workflow_run_id`; `GET /runs/{id}` `current_step`, `log_tail` | Yes (partial) | **No** (`needs_you` missing) | `CoordinatorApi.toAgentRunSummary`, `toRunPR`, `getRunDetail`; `ChidoriModels.kt`, `ChidoriMonitorScreen.kt` |
| `POST /node/register` (+ `DELETE /node/register`), `POST /node/heartbeat` (§2.5) | **No** | **No** | `CoordinatorApi.registerAsNode`, `nodeHeartbeat`, `unregisterAsNode`; `coordinator/node/NodeRegistration.kt`, `NodeService.kt` |
| `WS /coordinator/status/stream`, `WS /runs/{id}/stream` | Optional / future | Only status/stream noted as optional | **Not called by phone** (polling only) |

`CHIDORI_PROTOCOL.md` §2.4 drift: says "remote file editing, remote terminal execution, triggering new runs" out of scope and "v1 is read/monitor + chat only", with **no §5 rows for KMA-129/288** and the 1.1.0 node-mode row still "Pending — notify lclreason". `CoordinatorApi.kt:307-313` still calls `WIRE_CONTRACT.md` an "unreconciled draft" whose endpoints are proposals.

**Exact ask:** reply with the authoritative list of companion endpoints `lclreason` actually serves on port 8027, including method, auth, exact JSON fields, status codes (especially 401/403 vs `needs_you`), `/notifications` clamp/replay semantics and node registration/heartbeat shapes — or identify any endpoint the phone calls that the desktop does **not** serve.

**Phone-side consumers (docs only):** `CHIDORI_PROTOCOL.md` §2.4 + §5, `WIRE_CONTRACT.md`, `DESKTOP_HANDOFF.md`, stale kdocs in `coordinator/model/ChidoriModels.kt:202`, `ui/ChidoriMonitorScreen.kt`, `coordinator/README.md`; tests `ChidoriApproveApiTest.kt`, `ChidoriNotificationsApiTest.kt`.

**Acceptance criteria:** every endpoint implemented in `OkHttpCoordinatorApi` is either confirmed with matching shape or flagged as unsupported; `DESKTOP_HANDOFF.md` §0 copy-paste prompt, §6 runs and §9 checklist match `WIRE_CONTRACT.md`; §2.4 and §5 accurately describe KMA-129/288 and node registration without authorising `POST /runs`, PTY, or arbitrary remote file writes.

**Governance:** §1.3 notify + §2.3 explicit `lclreason` ack; MINOR bump to **1.3.0** (bundled with B1) if §2 text is amended, §5 amendment row; reconcile `WIRE_CONTRACT.md` + `DESKTOP_HANDOFF.md`.

---

### B3 · Desktop → phone screen viewing, Stage A (still frame)

**Why:** Unlocks the already-shipped, feature-flagged phone viewer for inspecting a blocked `needs_you` gate before approving. **Stage B (MJPEG / `WS /screen/stream`) is explicitly deferred** — do not build it in this round.

**Exact Stage A contract (proposal):**

```
GET /screen/frame?max_edge=960&format=jpeg&quality=75
  Authorization: Bearer <paired auth_token>
  X-Chidori-Protocol-Version: 1.3.0
  -> 200 Content-Type: image/jpeg
     X-Chidori-Screen: width=<int>,height=<int>,scale=<float>,captured_at_ms=<epoch millis>
     <JPEG bytes; <= 250 KB>
  -> 401/403 invalid or revoked token; 404/501 no capture support; 409 no display / locked / capture denied
```

**Caps the phone already enforces** (`coordinator/media/DesktopScreenLease.kt`, `DesktopScreenCapability.kt`): `max_edge` ≤ 1280 (default 960, never upscale); JPEG quality 65–80 (default 75); single frame ≤ 250 KB; user-tapped, ≤ 1 frame / 2 s; 30 s idle timeout, 5 min hard expiry, one in-flight frame, foreground-only lease, no FGS/WakeLock.

**Capability advertisement at 1.3.0:** no new mDNS TXT key and no bespoke capability field is required by the shipped phone code. `GET /version` must advertise **`1.3.0`** in `recommended` and `supported` (`DESKTOP_SCREEN_MIN_PROTOCOL_VERSION = 1.3.0`); `desktopScreenCapability(offer, ...)` derives `SUPPORTED` purely from that semver offer plus version compatibility. A 1.2.0-only desktop yields `REQUIRES_DESKTOP_UPDATE`, so no `/screen/frame` call is made (no 404 storms).

**Security gate (must be answered before enabling):** desktop screen content over cleartext `http://` on port 8027 is **not acceptable by default** (`docs/SECURITY-TELEMETRY.md` flags app-wide `cleartextTrafficPermitted="true"`). `lclreason` and CINDI must agree on TLS on the companion port (or an equivalent LAN-only protection) before `DESKTOP_SCREEN_VIEWER_ENABLED` is flipped from `false`.

**Stage B — deferred, for planning only:** `WS /screen/stream?max_edge=960&fps=2&quality=70` binary `[1B ver][1B codec=JPEG][4B BE seq][8B BE ts][2B BE w][2B BE h][JPEG]` plus text `state`/`stop`/`set_fps` (or `multipart/x-mixed-replace` MJPEG), default 2 fps, hard cap 5 fps, ≤ 1.5 Mbps, one stream per `instance_id`. Not an ask for this round.

**Phone-side consumers:** `coordinator/media/DesktopScreenCapability.kt` (`desktopScreenCapability`, `canRequestDesktopScreenFrame`), `DesktopScreenLease.kt` (`DesktopScreenBudget`, `checkDesktopScreenFrame`, `DesktopScreenLease`), `ui/DesktopScreenViewer.kt` (`DesktopScreenFrameRequest`, `DesktopFrameResult`, `DesktopFrameSource`), `ui/DesktopScreenViewerLauncher.kt` (`DESKTOP_SCREEN_VIEWER_ENABLED = false`), future `CoordinatorApi` frame source.

**Acceptance criteria:** 1.3.0 in `/version` `recommended` + `supported`; `GET /screen/frame` returns a valid ≤250 KB JPEG with `X-Chidori-Screen` matching measured dimensions and `captured_at_ms`; 404/501 maps to "Requires chidori desktop update", 409 to capture-denied; TLS posture signed off in writing; desktop shows a "Phone is viewing screen" indicator and blacks out/refuses locked or DRM surfaces.

**Governance:** §1.3 notify + §2.3 explicit ack; MINOR bump to **1.3.0** if bundled with B1/B2 (otherwise a later MINOR); §5 amendment row; new media section in `WIRE_CONTRACT.md` + `DESKTOP_HANDOFF.md`.

---

### B4 · Remaining media / capability endpoints — lower priority, future MINOR amendments

Separate, additive follow-ups after B1/B2/B3; each needs its own notification, explicit §2.3 ack, MINOR bump and §5 row. No existing endpoint changes shape.

| Ask (proposal) | Exact additive wire shape | Phone-side consumer |
|---|---|---|
| **B4a · Attachments in remote chat** | Optional `attachments: [{id, mime, size, sha256}]` on `WS /chat/stream` client and server frames; `GET /attachments/{id}` bearer-auth, ≤ 10 MB, `image/jpeg` \| `image/png`, server quota + short-lived ids (prefer id + GET over base64 in JSON) | `coordinator/model/ChidoriModels.kt` (`RemoteChatMessage`), `CoordinatorApi.observeRemoteChat` / `sendRemoteChatMessage`, `ui/ChidoriChatScreen.kt`, `ui/RemoteChatCoalesce.kt` |
| **B4b · Proposed edits on run detail** | Optional `proposed_edits: [ProposedEdit]` on `GET /runs/{id}` (`path`, `kind`, `after`, optional `before`, `id`, `summary`) so `/edits/accept\|reject` receives real payloads | `ChidoriModels.kt` (`AgentRunDetail`, `ProposedEdit`), `CoordinatorApi.getRunDetail`, `ui/ChidoriViewModel.kt:1275` (currently posts `ApplyEditsRequest(edits = emptyList())`), `ui/RunGatePresentation.kt` |
| **B4c · Read-only file / diff review** | `GET /files?path=`, `GET /files/{path}`, `GET /runs/{id}/diff`, bearer-auth, workspace path confinement, text/image only, no write endpoints | `CoordinatorApi.kt` (new methods), `CoordinatorRepository.kt`, `ui/ChidoriMonitorScreen.kt` (future diff panel) |
| **B4d · Chat history / session resume** | Optional `session_id` on `WS /chat/stream` frames + `GET /chat/history?session_id=&limit=&before_id=` returning `{id, from_user, text, sent_at}` in stable order for dedupe | `CoordinatorApi.kt`, `ui/RemoteChatHistoryCache.kt`, `ui/ChatSession.kt`, `ui/RemoteChatCoalesce.kt`, `coordinator/pairing/data/RemoteChatDao.kt` |

**Acceptance criteria (per slice):** older desktops omitting the new fields must continue to work with text-only chat and empty edit lists; optional fields are never required; auth, size and path-confinement limits enforced desktop-side.

---

## 3. Single recommended next step

**Do B1 + B2 together as one MINOR `1.3.0` amendment.** Desktop implements one-time link/QR minting + `/pairing/confirm` pre-seeded code semantics (B1) and confirms the authoritative server surface (B2); CINDI then amends `CHIDORI_PROTOCOL.md` §2.4/§5, `WIRE_CONTRACT.md` and `DESKTOP_HANDOFF.md` in the same change and gets the explicit §2.3 ack before merging or signing any release (`TEST_PLAN.md` §5). Keep B3 (screen frame + TLS decision) and B4 as separate follow-on amendments so the pairing work is not gated on a security review of desktop screen capture.

**On `lclreason` acknowledgement, CINDI will:**
1. Bump `ProtocolVersion.CURRENT` from `1.2.0` to `1.3.0` (`coordinator/model/ChidoriModels.kt`) and keep graceful degradation against 1.2.0 desktops.
2. Enable QR/paste/deep-link E2E: run the physical-device smoke checklist in `PAIRING-LINK-QR-SPEC.md` §5 and `COMPANION-NEXT-PHASE-PLAN.md` §4 (paste + `adb am start` deep link + camera scan; expired/used/secret/pv-mismatch errors; no `/pairing/begin` in desktop logs; token revocation → `AUTH_LOST` → re-pair).
3. Update `WIRE_CONTRACT.md`, `DESKTOP_HANDOFF.md`, `CHIDORI_PROTOCOL.md` §2.4 + §5 amendment row (`1.3.0`), and stale "read-only" kdocs (`ChidoriModels.kt:202`, `ChidoriMonitorScreen.kt`, `coordinator/README.md`).
4. Leave `DESKTOP_SCREEN_VIEWER_ENABLED = false` until B3's TLS/capture decision is signed off.

---

## 4. Open decisions requiring an answer from `lclreason`

| # | Decision | Phone-side default / constraint |
|---|---|---|
| 1 | **Token TTL & configurability** — is ~30 days enforced? Configurable? Does it renew on use? What status code on expiry (401 vs 403)? Optional `expires_at` on `/pairing/confirm`? | `AUTH_LOST` on 401/403 → "Re-pair"; no expiry clock or renewal yet; immediate revocation required on `DELETE /pairing/{id}` |
| 2 | **Canonical link scheme** — `chidori://pair` (current) or `chidori-nagasa://pair`? | `AndroidManifest.xml` intent filter already uses `chidori://pair` and `PairingLink.kt` rejects any other scheme |
| 3 | **403 `error` token strings** — will desktop emit a JSON body on 403 `/pairing/confirm`? Confirm or replace `pairing_code_expired`, `pairing_code_used`, `pairing_code_invalid`, `pairing_code_wrong_instance`. | Whitelisted in `CoordinatorApi.kt:118-129`; any other string is ignored → generic 403 wording; optional body is additive |
| 4 | **TLS posture on port 8027** — cleartext LAN v1, TLS on companion port, or TLS required only before screen viewing? | Phone currently builds `http://<host>:8027` and `ws://`; cleartext is permitted app-wide; B3 must not ship without an explicit decision |
| 5 | **Screen-capture permission / indicator UX** — which OS capture API per platform, what user consent, what desktop "Phone is viewing screen" indicator, how lock/secure-input/DRM is honored? | Viewer is foreground-only with 30 s idle / 5 min hard lease, no FGS/WakeLock, no disk persistence; desktop indicator and lock handling are required before enabling |
| 6 | **1.3.0 vs separate amendments** — bundle B1+B2 into one 1.3.0 amendment (recommended), treat B1 as UI-only 1.2.0, or split B1/B2/B3 into separate MINOR bumps? | `lclreason` owns `protocol_version` (§2.3); CINDI will not bump `ProtocolVersion.CURRENT` or alter §2 until ack |
