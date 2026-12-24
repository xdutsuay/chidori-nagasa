# Pairing link / QR spec (S6a paste-link, S6b QR scan)

**Status:** Proposal for review. Phone-side design is ready to implement; **every desktop-side item in §1 is a proposal requiring explicit `lclreason` sign-off** under `CHIDORI_PROTOCOL.md` §1.3 (notify) and §2.3 (acknowledgement for §2 changes).
**Date:** 2026-12-24.
**Scope:** How `lclreason` mints a one-time pairing link/QR (~5 min expiry) and how `chidori-nagasa` consumes it via paste (S6a) or camera scan (S6b), landing in the staged pairing sheet.
**Related:** `COMPANION-CONNECTION-UX-PLAN.md` §4 (S6a/S6b), §7 decisions; `WIRE_CONTRACT.md` §Pairing; `CHIDORI_PROTOCOL.md` §1.3/§2.2/§2.3/§3; `DESKTOP_HANDOFF.md` §4; `MULTI-DESKTOP-COMPANION-PLAN.md` §9 (desktop-side work out of scope); `TEST_PLAN.md` §2.2/§4.

---

## 0. Reference: opencode's pairing model

From `https://opencode.ai/mobile` (canonical): on the computer, `opencode pair` (or `opencode pair --remote`) "prints a one-time link and a QR code. They work once and expire in 5 minutes. Scan the code with the app, or paste the link. Your computer's recent sessions open on your phone." On the same Wi-Fi, `opencode service set hostname 0.0.0.0` then `opencode pair`; `--remote` uses an OpenTunnel address. Sessions last ~30 days and require re-pair after expiry or password change. Desktop Settings → Pairing → Show details displays the same QR.

CINDI's LAN-only v1 constraint (`CHIDORI_PROTOCOL.md` §2.1: cleartext HTTP/WS on companion port 8027, no cloud relay, tunnel is KMA-21) means we mirror the **one-time link/QR + 5-min expiry + single-use + 30-day token** pattern without `--remote` / tunnels.

---

## 1. Desktop-side wire-contract amendment — **PROPOSAL, needs `lclreason` sign-off**

### 1.1 Invariant that constrains the design

`CHIDORI_PROTOCOL.md` §2.2: *"lclreason displays a short pairing code or QR code, the phone confirms it. No silent/automatic trust of a newly-discovered instance."*

Therefore **`POST /pairing/begin` must NOT return a usable code in its response body.** `begin` is an unauthenticated LAN endpoint; if it handed back a redeemable challenge, any device on the Wi-Fi could call `begin` + `confirm` and pair without the human ever seeing the desktop screen. The current contract is correct in returning only `pairing_code_hint`.

The link/QR challenge must instead be **minted by the desktop UI itself** (Settings → Companion App → "Pair device" / Show QR, or a `chidori pair` CLI command) as a user-initiated out-of-band action, exactly like displaying the 6-digit code. The phone never calls `/pairing/begin` on the link path.

### 1.2 Pairing link payload — **PROPOSAL**

```
chidori://pair?v=1&host=<host>&port=<port>&instance_id=<uuid>&name=<url-encoded>&pv=<semver>&exp=<epoch-seconds>&code=<one-time-code>
```

Concrete example (values illustrative):

```
chidori://pair?v=1&host=192.168.1.23&port=8027&instance_id=4f3a9c12-8b6e-4d05-9a11-2c7e6b8f1d03&name=Studio-MacBook&pv=1.3.0&exp=1798064100&code=k9VvQ2mR7xL4bN8wT1pZ0A
```

| Field | Required | Meaning / constraint |
|---|---|---|
| scheme / authority | yes | `chidori://pair` (format version `v=1`; matches `COMPANION-CONNECTION-UX-PLAN.md` S6a). |
| `v` | yes | Payload format version, currently `1`. **Not** `protocol_version`. |
| `host` | yes | LAN-reachable IPv4 of the desktop (or single-label mDNS host). Desktop must **never** emit loopback (`127.0.0.1`, `::1`), unspecified (`0.0.0.0`), or a public/tunnel hostname in v1. |
| `port` | yes | Companion listen port, default **8027** — never IDE port 8080 (`WIRE_CONTRACT.md` §Transport binding). |
| `instance_id` | yes | Stable desktop UUID, identical to mDNS TXT `instance_id` and `/pairing/confirm`'s `instance_id` (protocol §2.2). |
| `name` | no | `display_name` from mDNS TXT, UTF-8 percent-encoded, for the pre-confirm sheet. |
| `pv` | no | Desktop `protocol_version`; pre-flight hint only. `GET /version` remains authoritative (protocol §2.3). |
| `exp` | yes | Expiry as **epoch seconds** (compact in QR). Desktop sets `mint + 300` (~5 min). Phone treats desktop clock as authoritative within ±60 s clock skew. |
| `code` | yes | One-time pairing challenge: **≥128 bits CSPRNG**, base64url without padding (22+ chars, `[A-Za-z0-9_-]`). Distinct from the human 6-digit code. **No `auth_token`, API key, password, or node data-plane token.** |

Payload length is ~180–220 chars, which encodes comfortably as a QR at error-correction level M (same `QrBitmap.encode` hints used in `computer/api/WifiApiPlatform.kt`). The desktop prints the same link next to the QR for CLI users and for paste when no camera is available.

### 1.3 Mapping onto existing `/pairing/begin` and `/pairing/confirm` — **PROPOSAL**

**No new endpoint is required.** Both pairing paths converge on the existing `/pairing/confirm`; the desktop holds one challenge table with two challenge kinds.

| Path | Phone calls | Desktop state |
|---|---|---|
| Nearby / manual 6-digit (existing, unchanged) | `POST /pairing/begin` → `{}`; user types 6-digit code; `POST /pairing/confirm {"code": "123456"}` | `begin` generates a 6-digit code, displays it in Settings → Companion App, stores `(code, instance_id, exp)` with `requires_begin=true`. |
| Link / QR (new) | **No `/pairing/begin`**; parse link; `POST http://<host>:<port>/pairing/confirm {"code": "<one-time-code>"}` to the link's `host:port` | Desktop UI minted the challenge at "Pair device" time: `(code, instance_id, host, port, exp=now+300s)` with `requires_begin=false`. |

Confirm response stays wire-compatible:

```
POST /pairing/confirm
  body: { "code": "<one-time code>" }
  -> 200 { "instance_id": "<stable uuid>", "auth_token": "<bearer token>", "protocol_version": "1.3.0" }
  -> 403 { "error": "pairing_code_expired" | "pairing_code_used" | "pairing_code_invalid" | "pairing_code_wrong_instance" }
```

`error` is an additive, optional JSON body on 403; older phones that only read the status code still work. Phone already treats any non-2xx confirm as a pairing failure (`CoordinatorApi.kt` `confirmPairing`).

Desktop challenge rules (**PROPOSAL**):

1. Single-use: consume atomically on the **first successful** `/pairing/confirm` for that code; a second redemption gets `403 pairing_code_used`. Rate-limit failed confirm attempts per client IP (e.g. 10/min) so a captured link cannot be brute-forced or used to DoS an active desktop session.
2. TTL 300 s from mint; expiry returns `403 pairing_code_expired`.
3. One active link challenge at a time: minting a new link/QR invalidates prior outstanding link challenges (matching opencode: "Run `opencode pair` again for a new one"). Do **not** invalidate an in-flight 6-digit `begin` challenge from a Nearby pairing.
4. Bind the challenge to the minting `instance_id`; optional phone hardening is to include `"instance_id": "<link.instance_id>"` in the confirm body and have the desktop reject a mismatch (`pairing_code_wrong_instance`). This is additive/optional.
5. `cfg.auth` API key must not gate `/pairing/begin` or `/pairing/confirm` (existing rule in `WIRE_CONTRACT.md`).
6. Issued bearer `auth_token` is scoped to `instance_id`, lasts ~30 days (decision §7.3, desktop-owned; configurable), and is invalidated on the phone's **next request** after unpair or desktop-side revocation (`DELETE /pairing/{instance_id}` / Settings). Expired or revoked token returns 401 on protected endpoints → phone's `AUTH_LOST` → "Re-pair" CTA.

### 1.4 Exact desktop ask (`lclreason` sign-off checklist)

- [ ] **Acknowledge** this §2 change per `CHIDORI_PROTOCOL.md` §1.3 (issue/comment/review) before any `chidori-nagasa` S6 PR merges or any release is signed (`TEST_PLAN.md` §5).
- [ ] Add a "Pair device / Show QR" action in Settings → Companion App (and optional `chidori pair` CLI command) that mints a single-use ≥128-bit code with `exp = now + 300s`, renders the QR of the §1.2 URI, and prints the same link.
- [ ] Choose a LAN-reachable non-loopback IPv4 (`net.Interface` / active Wi-Fi address) plus `companion.port` (default 8027) for the link. Never emit `127.0.0.1`, `0.0.0.0`, `::1`, or the IDE port.
- [ ] Accept `POST /pairing/confirm` with link codes **without a preceding `/pairing/begin`**, while keeping the existing 6-digit `begin` flow unchanged.
- [ ] Enforce single-use (atomic consume on first success), 5-min expiry, one active link challenge, rate-limited failures, and optional machine-readable `error` string on 403.
- [ ] Return the existing `{ instance_id, auth_token, protocol_version }` with the true stable `instance_id`; enforce ~30-day token lifetime and immediate revocation on unpair.
- [ ] Fold the settled shapes into `WIRE_CONTRACT.md` §Pairing and log a `CHIDORI_PROTOCOL.md` §2 amendment row (see §1.5).

### 1.5 Amendment bookkeeping

- **Recommended:** MINOR bump `1.2.0 → 1.3.0` (additive confirm behavior + optional 403 `error` field); phone bumps `ProtocolVersion.CURRENT` to `1.3.0` and keeps working against 1.2.0 desktops via the 6-digit path. Per §1.3, a §2 change still requires explicit `lclreason` acknowledgement, not just notification.
- **Alternative if desktop treats this as UI-only:** keep `1.2.0` (a link code is just a longer code pre-seeded into the desktop's existing challenge store), document the behavior in `WIRE_CONTRACT.md`, and still obtain §1.3 acknowledgement for the clarified `/pairing/confirm` contract.

---

## 2. Phone-side UX (S6a paste-link, S6b QR scan)

### 2.1 Entry points and integration surface

- **Companion hub (`ChidoriScreen.kt`, "Manual connection" section):** add a `Paste pairing link` field + `Scan QR` button alongside the existing `Host or IP` / `Port (8027)` / `Pair` controls. Manual `host:port` stays first-class (`CHIDORI_PROTOCOL.md` §2.1). Pasted text may be a full `chidori://pair?...` URI or the raw QR payload, with leading/trailing whitespace stripped.
- **Deep link (`AndroidManifest.xml` / `MainActivity.kt`):** `chidori://pair?...` arrives via `ACTION_VIEW` in `onCreate` / `onNewIntent`, is parsed once, `intent.data = null` is set immediately (same pattern as `handleNeedsYouIntent`), the raw link is held in a pending-link holder (mirroring `NeedsYouPendingHold`), `nav.navigate(R.id.nav_chidori)` is posted, and `ChidoriViewModel.acceptPairingLink(raw)` consumes it into the staged sheet.
- **QR scan:** scanner passes the decoded string to the same `ChidoriViewModel.acceptPairingLink(raw)` entry point.
- **Module boundary (`CHIDORI_PROTOCOL.md` §3.4):** UI never touches `CoordinatorApi`. Add `PairingLink.kt` under `coordinator/pairing/` and expose `CoordinatorRepository.acceptPairingLink(link)` → `PairingManager.confirmPairingLink(link)`.

### 2.2 `PairingLink` parser (`coordinator/pairing/PairingLink.kt`, new)

Pure, JVM-testable; returns `PairingLink?` or a sealed `LinkParseError`:

1. Scheme `chidori`, authority `pair`, `v=1`; total length ≤ 2048 chars; UTF-8 percent-decoding of values; reject duplicate parameter keys and malformed encoding.
2. Required: `host` non-blank, `port` in `1..65535`, `instance_id` non-blank, `code` matching `[A-Za-z0-9_-]{16,}` (accepts ≥128-bit base64url; liberal floor so a desktop choosing 24 hex chars still works), `exp` as positive epoch seconds.
3. Optional: `name`, `pv` (parsed as `ProtocolVersion`).
4. **Reject secret-bearing links:** if any key in `{auth_token, token, password, api_key, secret, data_plane_token}` is present → `LinkParseError.ContainsSecret` ("This link contains a secret — don't paste or share it"). Never use or log the payload.
5. **Reject impossible hosts:** `127.0.0.1`, `::1`, `0.0.0.0`, `localhost`, and `https://` origins → `LinkParseError.UnreachableHost` ("This address can't be reached from the phone on the LAN").
6. **Local expiry check:** `exp < now - 60s` → `LinkParseError.Expired`. Within ±60 s, still attempt confirm and let the desktop's clock decide.
7. **Already-paired ID:** if `instance_id` matches an existing `PAIRED` row, show a confirmation line "You're already paired with <name>; confirming replaces its token" before proceeding. Never silently overwrite.

### 2.3 Staged pairing sheet (replaces `PairingCodeDialog`)

**Extend the S2 staged sheet, do not introduce a parallel state type.** S2 lands `coordinator/ui/PairingSheet.kt` with `PairingStage` (`CONTACTING`, `ENTER_CODE`, `VERIFYING`, `CONNECTED`), `PairingSheetState.Hidden/Active`, `PairingTarget` (`origin: PairingOrigin` = `NEARBY | MANUAL | EXISTING`), and `PairingOutcome.Success(pairingCodeHint)`. S6 adds `PairingOrigin.LINK`, extends `PairingStage` with `CONFIRMING_LINK` and `FAILED` (or adds a `failureReason` field on `Active`), and adds a `link: PairingLink?` / `error: String?` on `PairingSheetState.Active`; `ChidoriScreen.kt` renders the new stages. `PairingOrigin.LINK` follows decision §7.5 (no auto-open; show "Open" on `CONNECTED`).

| Stage | Trigger | Sheet content | Primary / secondary action |
|---|---|---|---|
| `CONTACTING` | Nearby/manual Pair → `/pairing/begin` in flight | Desktop name, address, spinner | Cancel |
| `ENTER_CODE` | `/pairing/begin` succeeded | Desktop name, address, `pairing_code_hint` if present, 6 digit boxes, auto-submit at length 6 | Confirm / Cancel |
| `CONFIRMING_LINK` *(new)* | Paste/scan/deep link → `POST /pairing/confirm` in flight | Desktop name (from `name` or `host:port`), address, spinner | – |
| `VERIFYING` | 6-digit code submitted | Disabled sheet + spinner | – |
| `CONNECTED` | Confirm returned `auth_token` | Desktop name + protocol version + "Connected · <name>" | **Open monitor**; auto-open only for `PairingOrigin.NEARBY` (decision §7.5) |
| `FAILED` *(new)* | Parse error / expired / used / 403 / IO / missing token / version mismatch | Inline reason (table §2.4) | "Get a new link" / "Scan or paste link" / "Enter code instead" / "Edit address" / "Retry" |

**Link confirm sequence (no `/pairing/begin`):**

1. Parse link → if invalid, jump straight to `Failed` with parse error (no network call).
2. Upsert optimistic row `PairedInstance(instanceId = link.instanceId, displayName = link.name ?: host:port, lastKnownHost = link.host, lastKnownPort = link.port, pairingState = PAIRING_IN_PROGRESS)` using existing `RoomPairedInstanceStore.upsert`.
3. `CoordinatorApi.confirmPairing(host, port, code)` (new overload; existing `confirmPairing(instanceId, code)` uses `endpointProvider` and stays for 6-digit path) → `POST http://<host>:<port>/pairing/confirm {"code": ...}` on IO dispatcher.
4. On success: reuse `PairingManagerImpl.confirmPairingCode`'s re-key + `SecretStore.put(PairingSecretKeys.authToken(confirmedId), result.authToken)` + `PAIRED` logic, then `markConnected` / `markUsed` / record `lastProtocolVersion`, and feed `CompanionLink` `CONNECTED`. On failure: roll back the optimistic row with existing `beginPairingRollback(previous, link.instanceId)` so no ghost "pairing" entry remains.
5. Clear pending-link holder and paste field on both success and failure.

### 2.4 Error states and recovery

| Condition | Detection | Inline message (user-facing) | Recovery |
|---|---|---|---|
| Expired | `exp < now - 60s`, or 403 `pairing_code_expired` | "This pairing link expired (5-minute limit). Generate a new one on the desktop." | Fresh QR / paste / enter 6-digit code |
| Already used | 403 `pairing_code_used`, or generic 403 after a prior successful confirm | "This link was already used to pair. Generate a new one on the desktop." (if already paired to that `instance_id`: "Already paired with <name> — open it or re-pair.") | Fresh link / Open monitor |
| Wrong network / unreachable | `IOException` (connect timeout, `UnknownHostException`, `ECONNREFUSED`), 404 on companion port | "Can't reach <host>:<port>. Both devices must be on the same Wi-Fi, with the desktop Companion listener on (port 8027 — not IDE port 8080)." | Edit address / Enter code / Retry |
| Version mismatch | `pv` unsupported, or `GET /version` `supported` excludes `ProtocolVersion.CURRENT` | "Update required: desktop uses protocol <pv>, this app speaks <current>." → `UPDATE_REQUIRED` (not `ERROR`) | Unpair / update app; never crash (§2.3) |
| Token missing | 200 without `auth_token` | "The desktop didn't return a pairing token." | Re-pair |
| Malformed link | `PairingLink.parse` failure | "That isn't a valid chidori pairing link." | Re-paste / scan |
| Secret in link | `LinkParseError.ContainsSecret` | "This link contains a secret — don't share it or paste it into other apps." | Reject, do not call network |
| Wrong/expired 6-digit code | 403 on `/pairing/confirm` (existing path) | Existing `pairingCodeFailureText` in `CompanionLink.kt` | Keep sheet open for retry |

Note: generic 403 (older desktop without `error` body) maps to the combined "code didn't match or expired — generate a new link or enter the code on the desktop" wording, reusing `pairingCodeFailureText`.

### 2.5 Camera permission request flow (S6b)

- Request `android.permission.CAMERA` **only** when the user taps "Scan QR" — never on Companion screen entry or app start. Use the existing `rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission())` pattern from `settings/ApprovalNotificationPermission.kt` (no Accompanist).
- Pre-check `packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)` (pattern in `conversation/ConversationFragment.kt`). If absent, disable/hide "Scan QR" and keep "Paste pairing link" + 6-digit code entry visible.
- **First denial (rationale available):** show a rationale dialog — "Camera is used only to scan a chidori desktop pairing QR code. You can paste the link instead." Buttons: "Allow camera" (re-request), "Paste link".
- **Permanent denial (`!shouldShowRequestPermissionRationale` after a denial):** no re-request loop; show "Camera access is off. Enable it in Android settings, or paste the pairing link." Buttons: "Open settings" (`ACTION_APPLICATION_DETAILS_SETTINGS` for the package), "Paste link", "Enter code".
- **Permission granted:** open the scanner composable; bind camera only while the scanner is in the foreground, `ProcessCameraProvider.unbindAll()` in `DisposableEffect.onDispose`. No camera use in background.

### 2.6 Scanner screen

- Full-screen Compose scanner: `Preview` + `ImageAnalysis` (`STRATEGY_KEEP_ONLY_LATEST`, target rotation from display), optional torch toggle, framed QR guide with TalkBack description, Close button, "Paste link instead" button.
- Decode only `BarcodeFormat.QR_CODE` using existing `zxing-core` (`QRCodeReader` / `MultiFormatReader` over a normalized Y-plane `PlanarYUVLuminanceSource`; respect `rowStride`/`pixelStride` and `imageRotation`, always `image.close()` in `finally`). Throttle to one decode in flight.
- On decode: feed `ChidoriViewModel.acceptPairingLink(text)`, stop analysis and release camera immediately. Non-`chidori://pair` QR → inline "That QR isn't a chidori pairing code. Try again or paste the link." and resume scanning (no navigation). Expired/already-used link → close camera and show the staged `Failed` sheet.

### 2.7 Files to add / edit

- New: `coordinator/pairing/PairingLink.kt`, scanner composable (e.g. `coordinator/ui/PairingQrScanner.kt`), `PairingLinkTest.kt`.
- Edit: `AndroidManifest.xml`, `app/build.gradle.kts`, `gradle/libs.versions.toml`, `MainActivity.kt`, `CoordinatorRepository.kt`, `coordinator/pairing/PairingManager.kt`, `coordinator/transport/CoordinatorApi.kt`, `coordinator/ui/PairingSheet.kt` (S2), `coordinator/ui/ChidoriViewModel.kt`, `coordinator/ui/ChidoriScreen.kt`, `res/values/strings.xml`, `WIRE_CONTRACT.md` (after desktop sign-off), `CHIDORI_PROTOCOL.md` §2 amendment (after sign-off).

---

## 3. Security analysis

| Concern | Assessment / mitigation |
|---|---|
| **Secrets in QR/link** | The only credential is `code`: a ≥128-bit CSPRNG, single-use, 5-min challenge bound to one `instance_id`, redeemed only on that desktop's LAN companion port. It is **not** `auth_token`, an API key, or a node data-plane token. Worst case is equivalent to shoulder-surfing the 6-digit code with a shorter window: someone who photographs/copies the QR within 5 min and is on the same LAN can pair once. Desktop should label the QR "single-use, expires in 5 minutes — don't share". Never log the link or code (`CoordinatorApi.kt`'s `describeForUi()` and `PairingOutcome.Failure.reason` must stay secret-free); exclude it from crash reporting. |
| **Clipboard exposure** | A pasted link remains in the Android clipboard (and OEM/Gboard clipboard history or cross-device sync). Mitigated by: no long-lived secret in the link, 5-min TTL, single-use, and never writing link/code to Room, SharedPrefs, or logs. Do **not** silently clear the clipboard (Android 10+ restricts background clipboard access and clearing is surprising); offer an optional "Clear copied link" button while foreground, and clear the Compose text field state on leaving the sheet. |
| **Deep-link intent handling** | `chidori://pair` with `DEFAULT` + `BROWSABLE` is invocable by any app or web page — that is required for QR-scanner/browser-paste interop. Defenses: strict `PairingLink.parse` (scheme, authority, `v`, port bounds, charset, length cap, secret-key rejection, loopback rejection); `intent.data = null` immediately after capture to prevent replay on rotation/cold start; staged sheet always shows desktop name + `host:port` before user taps Confirm; no auto-confirm; server enforces single-use/TTL. A malicious link pointing at an attacker LAN host can only produce a token scoped to that attacker's `instance_id` — it cannot overwrite trust for another desktop unless the `instance_id` matches (in which case the sheet warns before replacing the token). |
| **Token exchange over LAN only** | `http://<host>:8027/pairing/confirm` (cleartext, `network_security_config.xml` `cleartextTrafficPermitted="true"`, protocol §2.1). No TLS, no cloud relay, no `https` tunnel URLs in links in v1 (KMA-21 out of scope). A hostile Wi-Fi can sniff the bearer token in transit; bounded by LAN-only scope, 30-day token lifetime, and immediate revocation on unpair. Phone rejects non-LAN/loopback hosts in the link; desktop must emit a site-local IPv4. |
| **Backup exclusion** | Already covered by the Keystore slice (`AndroidKeystoreSecretStore.kt`, Room v1→v2 migration in `CoordinatorDatabase.kt`): `authToken` lives in `SecretStore` (`companion_secrets.xml`), not Room; `backup_rules.xml` and `data_extraction_rules.xml` exclude `companion_secrets.xml*` and `chidori_coordinator.db*` from Auto Backup, cloud backup and device transfer; a missing/unreadable token fails closed to `PairingState.REQUIRES_REPAIR`. S6 adds **no new persisted secrets** — link/code live only in memory during the sheet — so no new backup rules are needed. Verify no regression in these exclusions in the S6 PR. |
| **Brute-force / replay** | 128-bit code makes guessing infeasible; desktop rate-limits failed `/pairing/confirm` attempts; single-use consumption blocks replay of the QR. |

---

## 4. Dependencies and manifest additions

### 4.1 Current state (verified in `app/build.gradle.kts` and `gradle/libs.versions.toml`)

- `implementation(libs.zxing.core)` = `com.google.zxing:core:3.5.3` — **already present**, used for QR encoding by `computer/api/QrBitmap` (`WifiApiPlatform.kt`). It also ships `QRCodeReader` / `MultiFormatReader` / `PlanarYUVLuminanceSource`, so **decoding needs no new library**.
- **CameraX is NOT present**: no `androidx.camera:*` entries in `libs.versions.toml` or `app/build.gradle.kts`.
- `minSdk 30`, `targetSdk 35`, `compileSdk 36`, AGP 8.13.2, Compose BOM 2025.12.00, `isMinifyEnabled = true` on release.
- No `CAMERA` permission in `AndroidManifest.xml` (lines 28–31 explicitly document its absence); `android.hardware.camera.any` with `required="false"` already declared (line 32), so adding `CAMERA` does not restrict Play/F-Droid availability.
- `accompanist-permissions 0.32.0` exists in the version catalog but is not used; not needed.

### 4.2 Required additions

**`gradle/libs.versions.toml`** — add a CameraX version entry (e.g. `androidx-camera = "1.4.2"`; pin exact version at implementation time) and library aliases:

```kotlin
androidx-camera-core       = { module = "androidx.camera:camera-core", version.ref = "androidx-camera" }
androidx-camera-camera2    = { module = "androidx.camera:camera-camera2", version.ref = "androidx-camera" }
androidx-camera-lifecycle  = { module = "androidx.camera:camera-lifecycle", version.ref = "androidx-camera" }
androidx-camera-compose    = { module = "androidx.camera:camera-compose", version.ref = "androidx-camera" }
```

**`app/build.gradle.kts`** — add the four `implementation(...)` lines. Use `camera-compose` if the pinned version provides `AndroidView`-free `CameraPreview`; otherwise substitute `camera-view` + `AndroidView`. `zxing-core` stays as-is.

**Fallback if ZXing Y-plane decoding proves unreliable on Realme/OEM rotation quirks (do not start here):** add `androidx.camera:camera-mlkit-vision` and/or `com.google.mlkit:barcode-scanning` (bundled model, F-Droid-compatible, ~1–2 MB extra APK) and follow its ProGuard rules. Keep `camera-core/camera2/lifecycle`.

**`app/src/main/AndroidManifest.xml`**:

1. Replace the comment at lines 28–31 and add:
   ```xml
   <!-- Camera for S6b: one-time desktop pairing QR scan only; requested at tap time. -->
   <uses-permission android:name="android.permission.CAMERA" />
   ```
   Keep `<uses-feature android:name="android.hardware.camera.any" android:required="false" />`.
2. Add an intent filter to `MainActivity` (already `exported="true"`, `launchMode="singleTop"`):
   ```xml
   <intent-filter>
       <action android:name="android.intent.action.VIEW" />
       <category android:name="android.intent.category.DEFAULT" />
       <category android:name="android.intent.category.BROWSABLE" />
       <data android:scheme="chidori" android:host="pair" />
   </intent-filter>
   ```
   `MainActivity.onNewIntent` must be called with `singleTop` so `chidori://pair` arriving while the app is open reaches the pending-link handler. No `autoVerify` for custom schemes; no new services/receivers/providers.

---

## 5. Device smoke-test checklist

Run on a physical phone on home Wi-Fi with a real `lclreason` desktop (record model/OS in the PR per `CHIDORI_PROTOCOL.md` §3.1; supplement with MockWebServer tests below). Two desktops (A and B) required for items 8–9.

**Pairing entry paths**
- [ ] **Nearby (mDNS):** A advertises `_chidori._tcp` on 8027 → appears under "Nearby on this network"; tap Pair → staged `Contacting` → `AwaitingCode` with 6-digit code on desktop; wrong code shows inline error and keeps sheet open; right code → `Connected` → `PAIRED` row, token in Keystore.
- [ ] **Manual host:port:** on guest network / mDNS blocked, enter LAN IP + 8027 (also try IDE port 8080 → clean "nothing answered at that companion port" hint); confirm re-keys `manual:<host>:<port>` placeholder to desktop's real `instance_id`; row shows `display_name`, not raw IP.
- [ ] **Paste link (S6a) — desktop must emit a link per §1:** paste into field → `ConfirmingLink` → confirm with **no `/pairing/begin` call** (verify in desktop logs) → `Connected`. Also open `chidori://pair?...` via `adb shell am start -a android.intent.action.VIEW -d '<link>'` cold and warm; confirm the sheet opens once and rotation does not replay it.
- [ ] **QR scan (S6b):** grant camera on first tap → scan desktop QR → `Connected`. Deny once → rationale dialog → "Paste link" still works. Permanent denial → settings shortcut + paste/input fallback works. Scan a non-chidori QR → inline error, scanner keeps running, no crash. Airplane/background while scanner open → no camera leak, clean reopen.
- [ ] **Link error states:** expired link (wait 5 min or mint with short TTL) → "expired"; scan/paste the same link twice → second attempt "already used"; link with wrong port or phone on different Wi-Fi → "wrong network / can't reach"; link containing `auth_token=` → rejected with secret warning and no request sent; link with `pv=9.9.9` → "Update required" without crash.

**Persistence, migration, auth lifecycle**
- [ ] **Keystore persistence across app restart:** force-stop and relaunch → paired rows remain, monitor/chat authenticate without re-pair, no `AUTH_LOST`; `adb backup`/Auto Backup inspection confirms `companion_secrets.xml` and `chidori_coordinator.db*` are excluded.
- [ ] **Token migration v1 → v2 → v3:** install a v1 build (Room schema v1 with plaintext `authToken` in `paired_instances`), pair A; upgrade directly to current v3 build → `migration1To2` moves token into Keystore `SecretStore` and drops the plaintext column, `migration2To3` adds `lastSeenAtEpochMillis` / `lastConnectedAtEpochMillis` / `lastProtocolVersion` / `lastUsedAtEpochMillis`; verify A stays paired, monitor + chat work with no re-pair, DB has no plaintext token. Also verify v2 → v3 upgrade path and `PairingState.REQUIRES_REPAIR` fail-closed when the Keystore secret is missing. (`CoordinatorDatabaseMigrationTest.kt` covers the schema paths; this is the on-device check.)
- [ ] **30-day expiry / 401 → Re-pair:** on desktop, expire/revoke A's token (or set 30-day TTL and backdate its issuance); next monitor/probe/chat request returns 401 → `AUTH_LOST` chip + "Re-pair needed" CTA, **no** infinite reconnect loop; re-pair via link or 6-digit code restores `PAIRED` and monitor/chat.
- [ ] **Version mismatch:** desktop returns `/version` with `supported` excluding `ProtocolVersion.CURRENT` (or unparseable body) → `UPDATE_REQUIRED` / "Update required" chip, no crash or hang; `pv` link hint alone never causes a false mismatch if `/version` is compatible.

**Multi-desktop, cleanup, resync**
- [ ] **Multi-desktop status / monitor switching:** pair A and B; one can be off while the other stays `CONNECTED` (no starvation); switch active desktop via "Use for chat" (chat header and draft follow); open monitors for A and B (cap 3), close one without affecting the other; notification from B while A is active opens B's run.
- [ ] **Unpair notification cleanup:** post a `needs_you` notification from A, then unpair A → A's posted notifications cancelled (including after a process restart), badge removed, held deep link discarded, chat socket closed, `connectionStates` entry removed; B's notifications/chips remain unaffected.
- [ ] **Background/foreground resync:** background app for 10 min → no probes, badge poller stops, no camera; toggle Wi-Fi / airplane mode while background; return to foreground → per-desktop probes/resync resume within the scheduler bound, stale data marked during reconnect, chat reconnects, no re-pair needed. Battery saver on/off does not strand the link.
- [ ] **Network/identity edge cases:** DHCP address change for A → discovery reconciliation updates host:port while preserving token; desktop restart with a new `instance_id` → `REQUIRES_REPAIR`, no silent trust; old link minted before restart → 403.

**Automated companions to the device pass**
- `PairingLinkTest` (valid/percent-encoding/port bounds/secret rejection/expiry/loopback), `OkHttpCoordinatorApiTest` (403 `error` parsing, link-code confirm without begin, MockWebServer), `PairingManagerSecretsTest` / `PairingManagerLogicTest` (link confirm re-key + rollback + token in `SecretStore`), QR encode→decode round-trip test using `QrBitmap.encode`, existing `CoordinatorDatabaseMigrationTest`.

---

## 6. Blocking unknowns / decisions needed

1. **`lclreason` sign-off (hard block for S6a/S6b shipping):** desktop must confirm it will mint the single-use link/QR, accept `/pairing/confirm` without `/pairing/begin`, enforce 5-min TTL + single-use, and emit a LAN-reachable IPv4 + companion port; §1.3 acknowledgement required before merging a §2 amendment. Without this, paste-link and QR scan have nothing to consume (decision §7.1).
2. **Protocol version choice:** MINOR bump to `1.3.0` vs. treating link codes as a UI-only 1.2.0 behavior (§1.5). Desktop owns `protocol_version` (`CHIDORI_PROTOCOL.md` §2.3).
3. **Exact QR URI scheme:** spec uses `chidori://pair` per S6a; `chidori-nagasa://pair` would match the existing manifest intent filters but is longer in the QR. Pick one before desktop renders the QR.
4. **Token lifetime:** 30 days is the decision (§7.3), but the desktop owns enforcement and configurability; confirm the actual TTL and the exact 401/403 behavior on expiry.
5. **403 error-code strings:** `pairing_code_expired` / `pairing_code_used` / `pairing_code_invalid` are proposals; if `lclreason` declines the optional `error` body, the phone degrades to generic 403 wording from `pairingCodeFailureText` (still functional, weaker error UX).
6. **CameraX + ZXing vs ML Kit on low-tier Realme devices:** validate Y-plane/rotation decoding on physical hardware before choosing Option A (§4.2); ML Kit is the fallback.
