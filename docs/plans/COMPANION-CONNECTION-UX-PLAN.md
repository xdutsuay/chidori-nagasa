# Companion connection UX plan

**Status:** Proposal for review.
**Date:** 2026-12-23.
**Scope:** How the phone presents, establishes and maintains its connection to a chidori desktop
(`lclreason`), inspired by how opencode presents its mobile companion.
**Related docs:** `WIRE_CONTRACT.md`, `CHIDORI_PROTOCOL.md` §2–§3, `DESKTOP_HANDOFF.md`,
`TEST_PLAN.md` §2.2/§4, `docs/plans/CP6-CP10-POST-V3-PLAN.md`.
**No code changes in this plan**; file pointers below are the intended edit surface.

---

## 0. Research basis (opencode)

Web access was available; findings below come from the official mobile page
(`opencode.ai/mobile.md`) and the OpenCode Mobile docs (`getopencode.app/docs/*`), corroborated by
several community clients. Treat the official page as authoritative if they disagree.

What opencode does that the user is reacting to:

- **Pairing is a one-time link/QR minted on the computer.** `opencode pair` (or
  `opencode pair --remote` for its tunnel) prints a one-time link and a QR code. They work once and
  expire in ~5 minutes. In the app: scan QR, paste the link, enter the code, or use host + password
  (API v1).
- **Pairing ends in a usable session, not a settings row.** After scanning, the computer's recent
  sessions open immediately on the phone. The app is described as "a remote for OpenCode on your
  computer".
- **Saved server profiles, long-lived renewable sessions.** The pairing token is stored per server;
  the session lasts ~30 days and renews as it is used. Re-pair only after 30 days idle or when the
  server password changes. Multiple servers are saved and switched from the session list.
- **Same-network discovery as an alternative to QR.** Nearby servers appear under "Found on this
  network" (client apps use mDNS; the official app also supports host/password).
- **The app detects the server API version after connecting** and adapts (v1 vs v2).
- **Reconnect is expected behavior.** Clients reconnect automatically and refresh state from the
  server after a drop; some switch automatically between LAN and the remote tunnel.
- **Desktop side has a pairing surface too.** Settings → Pairing → Show details shows the QR; the
  `Pair device` command opens the same page.

---

## 1. Current state in this repo

### 1.1 Code map

| Area | Files / classes |
|---|---|
| Entry point | `coordinator/CoordinatorRepository.kt` — the only API the UI may use (protocol §3.4) |
| Discovery | `coordinator/discovery/InstanceDiscovery.kt` — `InstanceDiscovery`, `NsdInstanceDiscovery`; mDNS `_chidori._tcp`, multicast lock, TXT parse, `GET /version` probe when TXT is empty |
| Pairing flow | `coordinator/pairing/PairingManager.kt` — `PairingManager`, `PairingManagerImpl`, `PairedInstanceStore`, `RoomPairedInstanceStore` |
| Pairing storage | `coordinator/pairing/data/PairedInstanceEntity.kt`, `PairedInstanceDao.kt`, `CoordinatorDatabase.kt` — Room DB `chidori_coordinator.db` |
| Transport | `coordinator/transport/CoordinatorApi.kt` — `CoordinatorApi`, `OkHttpCoordinatorApi`, `PairingOutcome`, `PairingConfirmResult`, `PairingConfirmation` |
| Models | `coordinator/model/ChidoriModels.kt` — `DiscoveredInstance`, `PairedInstance`, `PairingState`, `CoordinatorConnectionState`, `ProtocolVersion`, … |
| UI | `coordinator/ui/ChidoriFragment.kt`, `ChidoriScreen.kt` (`ChidoriScreen`, `ChidoriDetailContent`, `ChidoriBody`, `PairedInstanceRow`, `DiscoveredInstanceRow`, `PairingCodeDialog`), `ChidoriViewModel.kt`, `ChidoriMonitorScreen.kt`, `ChidoriChatScreen.kt`, `ChidoriMonitorPoll.kt`, `RemoteChatCoalesce.kt` |
| Notifications | `coordinator/notifications/*` — needs_you notification, badge store, badge poller (20 s foreground poll of all paired desktops) |
| Node mode | `coordinator/node/*` — registration, heartbeat, foreground service, notification |

### 1.2 Flow today

```
Settings → Chidori Desktop (nav_chidori / ChidoriDetailContent)
   ChidoriViewModel.init { startDiscovery(); observe paired from Room }
        │
        ├── Paired list ── tap row ──► openMonitor(instance)
        │                               ├─ poll GET /coordinator/status + /runs every 3 s
        │                               │    (2 consecutive double-failures → DISCONNECTED)
        │                               ├─ long-poll GET /notifications?since&wait_ms
        │                               ├─ tap run → RunDetailDialog (stop/inject/gate/edits)
        │                               └─ Chat → WS /chat/stream (open on demand)
        │
        ├── Nearby list (mDNS) ── Pair ──► beginPairing()
        │                               POST /pairing/begin  → desktop shows 6-digit code
        │                               PairingCodeDialog (manual code entry)
        │                               POST /pairing/confirm → auth_token in Room
        │                               → row appears under Paired (monitor NOT opened)
        │
        └── Manual host:port ── Pair ──► synthetic DiscoveredInstance("manual:host:port")
                                        same begin/confirm; confirm re-keys to real instance_id
```

Key facts that drive the gaps:

- `PairedInstanceEntity` stores `instanceId`, `displayName`, `lastKnownHost`, `lastKnownPort`,
  `pairingState`, `nodeModeEnabled`, `authToken`, `pairedAtEpochMillis`. There is **no** last-seen,
  last-connected or protocol-version column.
- `CoordinatorConnectionState` exists (`DISCONNECTED/CONNECTING/CONNECTED/UNSUPPORTED_VERSION`) but
  `OkHttpCoordinatorApi` keeps it in an in-memory map that is only updated by
  `negotiateProtocolVersion`, `revokePairing` and the chat WebSocket. The monitor does not use it;
  the chat subscribes to it; the paired list ignores it.
- `negotiateProtocolVersion` is **never called** from the ViewModel or UI, so "update required"
  (protocol §2.3, `DESKTOP_HANDOFF.md` §3) never surfaces.
- After a successful confirm, `PairingCodeDialog` just closes. The user must tap the row to learn
  whether the connection actually works.
- The 3 s monitor loop has no backoff; chat has no auto-reconnect (the socket closes and the
  surface shows "disconnected" until the user leaves/reopens).
- Discovery never refreshes the stored host/port of an already-paired instance; a DHCP change
  leaves the record pointing at a stale address.
- `beginPairing` ignores `pairing_code_hint` from the `/pairing/begin` response.
- Error strings are the only failure detail (`lastPairingError`, `monitorStatusMessage`); 401/403,
  4xx and IO errors are not distinguished.

### 1.3 Pain points

1. **No single answer to "is my desktop connected?"** Four different notions exist: `pairingState`,
   monitor `CoordinatorStatus`, chat `CoordinatorConnectionState`, and the API's in-memory map.
2. **Pairing feels like a form, not a connection.** Code entry → dialog disappears → nothing visible
   happens.
3. **No reconnect story.** A Wi-Fi blip leaves the monitor stale and the chat dead.
4. **Paired rows are inert.** They show "Paired" forever even when the desktop is off or the token
   was revoked.
5. **Version/auth problems are invisible.** 401 looks like a network error; unsupported protocol
   looks like "disconnected".

---

## 2. Comparison: opencode-like pattern vs CINDI today

| # | Opencode-like pattern | CINDI today | Gap to close |
|---|---|---|---|
| 1 | Desktop mints a one-time link + QR (`opencode pair`), 5-min expiry | 6-digit code typed by the user; no link, no QR, no expiry UX | Add a pairing payload/link the phone can ingest (paste first, scan later) |
| 2 | Many entry paths: QR, code, host+password, tunnel | mDNS, manual host:port, code | Add paste-link; QR scan; tunnel is KMA-21 (out of scope) |
| 3 | Pairing ends with sessions usable immediately | Dialog closes; user must tap the row | End pairing in the monitor (or a success sheet with "Open") |
| 4 | Saved servers, multiple, switchable | Multiple paired rows, but no active/connection state | Per-row status chip + explicit active instance |
| 5 | Nearby servers on the same network | Already: "Nearby on this network" | Add version/online chip; keep manual path first-class |
| 6 | Long-lived renewable session (~30 days) | Bearer token lives until unpair; 401 has no dedicated UX | `AuthLost` state → "Re-pair" CTA; token-lifetime decision is desktop-owned |
| 7 | Auto-reconnect + refresh state after drop | Monitor polls without backoff; chat never reconnects | Central reconnect policy with backoff and stale marking |
| 8 | App detects server API version after connect | `/version` implemented but never called | Wire negotiation; show version chip / update-required |
| 9 | Connection status is a first-class UI element | Status is scattered across three surfaces | One `CompanionConnection` model rendered everywhere |

---

## 3. Target UX

### 3.1 One connection model

Introduce a single state type in `coordinator/model/ChidoriModels.kt` (or a new
`coordinator/connection/CompanionConnection.kt`), owned by a tracker that is fed by
`CoordinatorApi` outcomes and exposed through `CoordinatorRepository`:

```kotlin
sealed interface CompanionConnection {
    data object NotPaired : CompanionConnection
    data object Discovering : CompanionConnection                  // mDNS active, no address yet
    data class Pairing(val stage: PairingStage) : CompanionConnection
    data object Connecting : CompanionConnection                    // token present, first probe
    data class Connected(val protocolVersion: String, val sinceEpochMillis: Long) : CompanionConnection
    data class Reconnecting(val attempt: Int, val reason: String?) : CompanionConnection
    data class AuthLost(val reason: String) : CompanionConnection   // 401/403 → re-pair
    data class UnsupportedVersion(val serverVersion: String?) : CompanionConnection
    data class Unreachable(val detail: String?, val lastSeenEpochMillis: Long?) : CompanionConnection
}

sealed interface PairingStage {
    data object AwaitingCode : PairingStage
    data object Confirming : PairingStage
    data class Failed(val reason: String, val canRetry: Boolean) : PairingStage
}
```

Rules:

- Any successful authed call/stream → `Connected`.
- `IOException`/timeout/unknown host → `Reconnecting` (exponential backoff 1, 2, 4, 8, 15 s cap,
  jitter), then `Unreachable` after N attempts; a network-available callback or "Retry" resets it.
- HTTP 401/403 → `AuthLost` (never silently retry; the token is gone or the desktop revoked it).
- `/version` says the client is unsupported → `UnsupportedVersion`.
- The monitor, chat and paired-list chips all render from this one model. `CoordinatorApi` must
  throw typed errors (`CoordinatorHttpException(code)`, `CoordinatorIoException`) instead of
  collapsing everything into `IOException`, so the tracker can classify.

### 3.2 States and transitions

```
NotPaired ──Pair──► Pairing(AwaitingCode) ──confirm──► Pairing(Confirming) ──ok──► Connecting
    ▲                    │  ▲                              │                            │
    │                    │  └── code rejected (403) ────────┘                            │
    │                    └── begin failed ──► Pairing(Failed)                            │
    │                                                                                     ▼
    │                                                                              Connected ◄──┐
    │                                                                                  │        │
    │                                                                  IO error        │        │ success
    │                                                                                  ▼        │
    │                                                                           Reconnecting ───┘
    │                                                                                  │
    │                                                                      N failures│
    │                                                                                  ▼
    │                                                                            Unreachable ──Retry/network──► Connecting
    │
    ├◄── Unpair ────────────────────────────────────────────────────────────────────────────────┐
    │                                                                                            │
    └◄── Re-pair ── AuthLost ◄── 401/403 anywhere ────────────────────────────────────────────────┘
                              UnsupportedVersion ◄── /version mismatch
```

### 3.3 What the Companion screen shows

| State | Header / chip | Paired row | Nearby section | Primary action |
|---|---|---|---|---|
| NotPaired | "Not connected" | "Not paired" | Pair button | Pair |
| Discovering | "Looking for desktops…" | "Searching…" (only if that instance is not resolved) | Spinner if empty | Manual entry |
| Pairing(AwaitingCode) | Sheet: desktop name + address | "Pairing…" | Row disabled | Enter 6-digit code / Cancel |
| Pairing(Confirming) | Sheet: spinner | "Verifying…" | disabled | – |
| Pairing(Failed) | Sheet: inline reason | "Pair failed" | Pair enabled | Retry (new code) / Edit address |
| Connecting | "Connecting to \<name\>…" | "Connecting…" | – | Cancel |
| Connected | Green dot + "Connected · v1.2.0" | "Connected · just now" | – | Open monitor / Chat |
| Reconnecting | Amber dot + "Reconnecting… (attempt 2)" | same | – | Retry now |
| Unreachable | Gray/red dot + "Offline · seen 2 h ago" | same | discovered row may still appear | Retry / Unpair |
| AuthLost | Red dot + "Pairing expired or revoked" | "Re-pair needed" | – | Re-pair |
| UnsupportedVersion | Red dot + "Update required" | "Desktop uses v1.4.0" | – | Unpair / update app |

Pairing sheet stages (replaces `PairingCodeDialog`):

1. **Contacting desktop** — after Pair, before `/pairing/begin` answers.
2. **Enter code** — shows desktop name, address, hint from `pairing_code_hint` when present, six
   digit boxes, auto-submit at length, Cancel.
3. **Verifying** — disabled sheet + spinner.
4. **Connected** — desktop name + protocol version + "Open" (or auto-open the monitor after a
   short success beat).
5. **Failed** — inline reason ("Code didn't match", "Desktop unreachable", "Token missing in
   response") with Retry (calls `beginPairing` again) and Edit address.

Chat and monitor keep their own content but take their banners from `CompanionConnection`:
monitor shows a "stale data" badge while `Reconnecting`; chat shows the reconnect banner and
automatically reopens its WebSocket while the surface is open.

### 3.4 Layout sketch (phone Companion screen)

```
┌ Chidori Desktop ─────────────────────────────┐
│ ● Connected to Studio-MacBook · v1.2.0       │  ← status card (only when paired)
│                                              │
│ Paired                                       │
│ ┌──────────────────────────────────────────┐ │
│ │ 🖥 Studio-MacBook   ● Connected · now     │ │
│ │ 🖥 Lab-PC           ◐ Reconnecting (2)   │ │
│ │ 🖥 Old-Desktop      ○ Offline · 2 d ago  ⋮│ │
│ └──────────────────────────────────────────┘ │
│                                              │
│ Nearby on this network                       │
│ ┌──────────────────────────────────────────┐ │
│ │ 📶 Office-PC  192.168.1.9:8027  v1.2.0    │ │
│ │                              [ Pair ]     │ │
│ └──────────────────────────────────────────┘ │
│                                              │
│ Manual connection                            │
│ [ Host or IP        ] [ Port (8027) ]         │
│ [ Paste pairing link …            ] [ Pair ] │
└──────────────────────────────────────────────┘
```

---

## 4. Implementation slices

Ordered for reviewability. S1–S5 are phone-only (no wire-contract change); S6 needs the desktop.

| # | Slice | Files (primary) | Effort |
|---|---|---|---|
| **S1** | **Connection model + status chips.** Add `CompanionConnection`, `CompanionConnectionTracker`, typed transport errors. Feed the tracker from monitor polls, chat socket, pairing, revoke. Render a chip on `PairedInstanceRow` and a header status card. Persist `lastSeenAtEpochMillis` / `lastConnectedAtEpochMillis` / `lastProtocolVersion` (Room migration in `CoordinatorDatabase.kt`, entity + DAO + store). | `coordinator/model/ChidoriModels.kt`, new `coordinator/connection/CompanionConnectionTracker.kt`, `coordinator/transport/CoordinatorApi.kt`, `coordinator/CoordinatorRepository.kt`, `coordinator/pairing/data/*`, `coordinator/ui/ChidoriViewModel.kt`, `coordinator/ui/ChidoriScreen.kt`, `res/values/strings.xml` | 3–4 d |
| **S2** | **Pairing flow as a staged sheet.** `PairingUiState` in the ViewModel; replace `PairingCodeDialog`; parse `pairing_code_hint`; auto-submit; retry re-begins; success auto-opens the monitor. | `coordinator/ui/ChidoriScreen.kt`, `coordinator/ui/ChidoriViewModel.kt`, `coordinator/transport/CoordinatorApi.kt`, `coordinator/pairing/PairingManager.kt`, `strings.xml` | 2 d |
| **S3** | **Reconnect policy.** Extract a `ReconnectPolicy` (+ backoff) used by the monitor loop and the chat socket. Mark monitor data stale while reconnecting; add "Retry now"; reset backoff on `Connected`. Keep the draft on send failure. | new `coordinator/connection/ReconnectPolicy.kt`, `coordinator/ui/ChidoriViewModel.kt`, `ChidoriMonitorScreen.kt`, `ChidoriChatScreen.kt`, `ChidoriMonitorPoll.kt` | 3 d |
| **S4** | **Wire version negotiation.** Call `negotiateProtocolVersion` after pairing and on monitor open; parse `supported` as well as `recommended`; render version chip / "Update required"; add `AuthLost` → Re-pair CTA on 401/403. | `coordinator/transport/CoordinatorApi.kt`, `coordinator/model/ChidoriModels.kt`, `coordinator/ui/ChidoriViewModel.kt`, `ChidoriScreen.kt`, `ChidoriMonitorScreen.kt` | 1–2 d |
| **S5** | **Address reconciliation.** When discovery resolves an already-paired `instance_id`, update its stored host/port (preserve token); allow editing a paired endpoint; use the fresh address on the next request. | `coordinator/CoordinatorRepository.kt`, `coordinator/discovery/InstanceDiscovery.kt`, `coordinator/pairing/PairingManager.kt`, `coordinator/pairing/data/*` | 1–2 d |
| **S6a** | **Paste pairing link.** Define the payload (`chidori://pair?v=1&host=…&port=…&code=…&instance_id=…&name=…`), parse/validate, prefill the pairing sheet. **Needs desktop QR/link output + a `WIRE_CONTRACT.md` amendment (protocol §1.3 ack).** | new `coordinator/pairing/PairingLink.kt`, `WIRE_CONTRACT.md`, `ChidoriScreen.kt` | 1–2 d + desktop |
| **S6b** | **Camera QR scan.** Add CameraX + barcode decoding (zxing-core is already a dependency; `QrBitmap` in `computer/api/WifiApiPlatform.kt` shows the encode side). Permission flow, scanner screen, fall back to paste. | `AndroidManifest.xml`, `app/build.gradle.kts`, new scanner composable, `ChidoriScreen.kt` | 3–5 d |
| **S7** | **Token at rest (security, optional now).** Move `authToken` out of plaintext Room into a Keystore-backed store; migration keeps existing pairings. | `coordinator/pairing/data/*`, `coordinator/pairing/PairingManager.kt` | 2–3 d |

Suggested sequencing: **S1 + S2** first (they deliver most of the "feels like opencode" change),
then **S3 + S4**, then **S5**, then **S6** once the desktop is ready, **S7** when security review
allows.

**Do not duplicate CP6–CP10 work:** the provenance bar and needs-you inbox are CP6; `@Desktop`
peer and hybrid routing are CP10; multi-desktop pairing is explicitly "Later" there. This plan
only adds connection state, pairing flow and reconnect behavior; it complements those.

---

## 5. Test plan

### Unit (JVM, `app/src/test/java/com/xdutsuay/chidori/coordinator/…`)

- `CompanionConnectionTrackerTest` (new): outcome → state table; backoff sequence/cap/jitter
  bounds; success resets; 401 → `AuthLost`; version mismatch → `UnsupportedVersion`.
- `PairingLinkTest` (new, S6a): valid link, percent-encoding, port bounds, version mismatch,
  reject any payload carrying a token.
- `PairingManagerTest` (new, fake store + fake API): begin failure leaves `NOT_PAIRED`; confirm
  re-keys a manual placeholder; confirm without `auth_token` fails; unpair while offline still
  removes locally.
- Extend `OkHttpCoordinatorApiTest` (MockWebServer): classify 401 vs 500 vs IO; `/version`
  `supported`/`recommended` parsing; `/pairing/begin` hint parsing.
- Extend `ChidoriMonitorPollTest`: backoff progression, recovery reset, stale flag.
- Extend `ProtocolVersionTest`: client 1.2 vs server 1.0/1.3/unknown → degrade, never crash.
- `ReconnectPolicyTest` (new): deterministic clock, max attempts, network-available reset.

### Instrumented (`app/src/androidTest`)

- Room migration (`MigrationTestHelper`): previous schema → new schema preserves rows, tokens and
  ordering; new columns default to null.
- Compose UI test for `ChidoriScreen` driven by a fake state holder: each chip, pairing sheet
  stage, reconnect banner, update-required, TalkBack descriptions on status dots.
- `PairingE2eTest` with MockWebServer: pair → connected → 401 → re-pair; socket drop →
  `Reconnecting` → `Connected`.

### Manual device matrix (record in the PR, protocol §3.1; TEST_PLAN §2.2/§4)

Realme device on home Wi-Fi: desktop killed mid-monitor; Wi-Fi toggled; desktop restarted with a
new `instance_id`; token revoked on desktop; mDNS blocked (guest network) → manual pairing; IPv6
host; two desktops paired; airplane mode; battery saver. Confirm no crash, no lost draft, stale
data clearly marked.

---

## 6. Risks

| Risk | Impact | Mitigation |
|---|---|---|
| Wire-contract drift | Pairing/status breaks against real desktop | S1–S5 add no wire fields; S6a needs a §2 amendment and `lclreason` ack before merge (§1.3). Never add endpoints the desktop does not serve |
| Plaintext bearer token in Room | Token theft on a rooted/backup-exposed device | S7 Keystore-backed storage; keep DB out of backups (already app-private) |
| Pairing-code brute force | Unauthorized pairing on the LAN | Desktop must rate-limit/expire `/pairing/confirm`; phone should not auto-retry indefinitely; QR link codes should be high-entropy, single-use, short TTL |
| Cleartext HTTP on LAN | Eavesdropping/MITM on hostile networks | Documented v1 constraint (protocol §2.1); do not add tunnel/remote access before KMA-21; QR must never contain the bearer token |
| mDNS OEM flakiness (KMA-27) | Instance never appears | Manual host:port stays first-class; status must not depend on discovery |
| Duplicate connection state | Contradictory UI (list says paired, chat says disconnected) | S1 makes the tracker the only source; migrate monitor/chat to it in the same slice |
| Battery/background churn | Drain from new pollers | Reuse the existing 3 s monitor poll only while visible; keep the existing needs-you poller; no new always-on loops |
| Stale host after DHCP change | Paired instance unreachable | S5 reconciles discovery → stored endpoint |
| Unknown protocol version | Crash on future desktop | Degrade to `UnsupportedVersion`, show "update required" (protocol §2.3) |

---

## 7. Decisions (2026-12-23)

1. **QR direction and timing.** Camera permission: approved. The desktop displays the QR; paste-link
   can ship before QR scanning, and QR scanning waits until `lclreason` emits a pairing link.
2. **Multi-desktop semantics.** Multi-desktop: several paired desktops are supported at once.
   Status for all; monitoring more than one is planned (multi-desktop addendum).
3. **Session lifetime.** 30-day token expiry (opencode-like), configurable if the desktop allows
   it. The desktop owns token lifetime; the phone must handle expiry and re-pair.
4. **Token storage.** S7 approved: Keystore-backed storage on Android. Keep it behind a portable
   interface because the codebase targets multiple OSes.
5. **Auto-open after pairing.** Still open. Default for now: only auto-open when pairing started
   from the Nearby list.
6. **Naming/IA.** The surface is named **CIDE (Chidori Desktop)**.
7. **Background reconnect.** Foreground only; resync/reconnect when the app returns to the
   foreground.
