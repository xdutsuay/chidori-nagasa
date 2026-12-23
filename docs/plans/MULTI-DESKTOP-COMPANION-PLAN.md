# Multi-desktop companion plan

**Status:** Proposal for review.
**Date:** 2026-12-23.
**Scope:** Supporting several paired chidori desktops at once: per-desktop status, one
explicitly selected desktop for chat/monitor, durable selection, polling budget,
notifications, and the implementation slices for each.
**Related docs:** `COMPANION-CONNECTION-UX-PLAN.md` §7 decision 2 (multi-desktop) and
decision 7 (foreground-only reconnect), `WIRE_CONTRACT.md`, `CHIDORI_PROTOCOL.md` §2–§3,
`docs/plans/CP6-CP10-POST-V3-PLAN.md` (where multi-desktop was listed as "Later").
**No code changes in this plan.** The audit below is against the working tree on
2026-12-23 (the CompanionLink rework is uncommitted), not `main`.

---

## 1. Current-state audit

### 1.1 Where desktop state lives today

| Concern | Owner today | Multiplicity |
|---|---|---|
| Paired desktops (durable) | `pairing/data/PairedInstanceEntity` in Room `chidori_coordinator.db` | Many rows, keyed by `instanceId` |
| Which desktop is in use | `ChidoriViewModel.monitoredInstance` + `SavedStateHandle["monitored-instance-id"]` | One |
| Connection chip per desktop | `ChidoriViewModel.linkStates: Map<String, CompanionLinkInfo>` | Many (capped, probed 3 at a time) |
| Monitor data | `ChidoriViewModel.monitorStatus` / `monitorRuns` / `monitorRunDetail` / `monitorRunningSteps` / `monitorLastUpdatedEpochMillis` | One set |
| Monitor poll loop | `ChidoriViewModel.monitorJob` | One |
| needs_you long-poll | `ChidoriViewModel.notifyJob` + `notifySince` | One |
| needs_you cursor per desktop | Not persisted anywhere; reset to 0 on every `startNeedsYouLoop` | One live, none durable |
| Chat stream | `ChidoriViewModel.chatStreamJob` / `chatMessages` / `chatConnectionState` / `chatInput` | One |
| Node offering | `ChidoriViewModel.nodeOffering: Boolean` | One |
| needs_you badge | `NeedsYouBadgeStore.count: Int` | One aggregate |
| needs_you notification | `NeedsYouNotification` channel `chidori_needs_you` | One channel |
| Pending deep link | `NeedsYouPendingHold.pending` | One |
| Pending "Ask desktop" | `ChidoriPendingOpen.openRemoteChat` | One flag |

### 1.2 Single-desktop assumptions, by area

**ViewModel / monitor (`coordinator/ui/ChidoriViewModel.kt`)**

- One monitor session: `_monitoredInstance`, `monitorJob`, `notifyJob`, `notifySince`,
  `consecutivePollFailures`, `detailRunId`, and the six `_monitor*` flows. `openMonitor()`
  replaces the session (cancels the previous job); `closeMonitor()` tears it down.
- Fixed 3 s poll (`POLL_INTERVAL_MILLIS = 3000`) with no backoff. Two consecutive cycles where
  **both** `/coordinator/status` and `/runs` fail mark `DISCONNECTED`
  (`POLL_FAILURES_BEFORE_DISCONNECT = 2`, `ChidoriMonitorPoll.evaluateMonitorPoll`).
- One needs_you long-poll at a time (`NEEDS_YOU_WAIT_MS = 20_000`, retry 5 s). Its cursor is
  in-memory only and resets whenever the monitor switches desktops, so events from the
  previous desktop are silently abandoned.
- Active desktop is not durable: `SavedStateHandle` survives process death but not a fresh
  launch. `restoreMonitoredInstanceIfNeeded()` reopens the saved id (or `paired.first()` if
  that id disappeared); with no saved id nothing is opened, and hub "Ask desktop" falls back
  to `paired.first()` in `maybeOpenPendingRemoteChat()`. `PairedInstanceDao` orders by
  `pairedAtEpochMillis DESC`, so that fallback is "most recently paired", not "most recently
  used".
- Node offering is tied to the monitored desktop (`setNodeOffering()` reads
  `_monitoredInstance`); `closeMonitor()` unregisters it.

**Link probing (`ChidoriViewModel` + `CompanionLink.kt`)**

- `_linkStates` is already keyed per `instanceId`, and `CompanionLinkInfo` already carries
  `consecutiveFailures` and `lastCheckedAtEpochMillis`. This is the multi-ready part.
- But `probeLinksOnce()` is a sequential loop over `probeable.take(MAX_LINK_PROBES)` (3) in
  Room order, every 5 s (`LINK_PROBE_INTERVAL_MILLIS`), with:
  - no priority for the active desktop,
  - no per-desktop backoff (a dead desktop is retried every cycle at full rate),
  - starvation: with more than three paired desktops, rows past the first three are never
    probed at all,
  - no in-flight dedupe beyond the loop being sequential,
  - worst-case cycle time of ~18 s (3 probes × 3 s connect + 3 s read from `probeClient`), so a
    slow desktop delays every later one and the 5 s cadence is not actually met.
- `summarizeCompanionLink()` collapses all desktops to one state and `CompanionStatusCard`
  shows only one "primary" desktop (first connected, else first paired). Per-desktop detail
  beyond a chip in `PairedInstanceRow` does not exist.
- `CompanionLinkState` has no `AUTH_LOST` or `UPDATE_REQUIRED`; a 401 and a version mismatch
  both render as `ERROR` with a free-text detail (`protocolUpdateDetail`,
  `linkWithVersionMismatch`).

**Chat routing**

- `openChat()` requires `_monitoredInstance`; chat is implicitly "the desktop whose monitor
  is open". One socket job, one message list, one draft, one awaiting-reply flag.
- The transport is already multi-capable: `OkHttpCoordinatorApi.chatSockets` is
  `Map<String, WebSocket>` ("one logical stream per paired instance") and
  `connectionStates` is per-instance. The limitation is entirely in the ViewModel/UI.
- The main chat pipeline does not know about desktop chat at all: `data/ChatRoute` only has
  `LOCAL`/`CLOUD`, and `ChidoriChatScreen` carries a `TODO(unify-transports)` to become a
  `DESKTOP` source on the Conversation surface.
- `maybeOpenPendingRemoteChat()` picks `monitoredInstance ?: paired.first()`; with two
  desktops this is effectively arbitrary.

**Pairing store and active-desktop persistence**

- `PairedInstanceEntity`: `instanceId` (PK), `displayName`, `lastKnownHost`, `lastKnownPort`,
  `pairingState`, `nodeModeEnabled`, `authToken`, `pairedAtEpochMillis`. No last-seen,
  last-connected, protocol version, or last-used column.
- `PairedInstanceDao.upsert` uses `@Insert(onConflict = REPLACE)`. Room's `REPLACE` is
  delete-then-insert, so any new metadata column will be reset to its default every time
  pairing state or host/port is written, unless the store re-reads and re-supplies every
  column (the way `authToken` is preserved today).
- `CoordinatorDatabase` is version 1 with `exportSchema = false`, so `MigrationTestHelper`
  cannot test a migration until schema export is enabled.
- `settings/` has no companion or desktop-selection preference. `data/AppDatabase` is a
  separate database and does not know about desktops. The only "active desktop" storage is
  the ViewModel's `SavedStateHandle`.

**Notifications and badge**

- `NeedsYouNotification`: one channel (`chidori_needs_you`), notification id
  `NOTIFICATION_ID xor (runId.hashCode() and 0x7FFF_FFFF)`, `PendingIntent` request code
  `runId.hashCode()`. Neither includes the desktop, so two desktops reporting the same
  `runId` overwrite each other's notification and its intent extras (`FLAG_UPDATE_CURRENT`),
  and a tap can open the wrong desktop. Title/body never name the desktop.
- `NeedsYouBadgePoller` (started in `App.onCreate`, app scope) polls `listRuns` for every
  paired desktop sequentially every 20 s while the app is foreground. No backoff, no cap:
  five offline desktops at a 10 s connect timeout turn one cycle into ~50 s.
- `NeedsYouInboxViewModel` does the same at 15 s while its screen exists.
- Three writers set the same `NeedsYouBadgeStore.count` (badge poller, inbox, and
  `pollMonitorOnce`), with different semantics; last writer wins. Unreachable desktops are
  dropped from the count rather than kept as stale, so a needs-you run can silently disappear.
- Per-desktop long-poll exists only for the monitored desktop. Other desktops rely on the
  20 s badge poll.
- The deep link itself is multi-ready: `NeedsYouDeepLink` carries `instanceId` + `runId`,
  `resolveNeedsYouDeepLink` requires the instance to still be paired, and
  `NeedsYouPendingHold` parks it until the paired list arrives. A pending link that never
  resolves is never cleared.

**Foreground / lifecycle**

- `App.isAppInForeground` exists, but only `NeedsYouBadgePoller` reads it.
- `ChidoriViewModel`'s monitor loop and long-poll keep running while the app is backgrounded
  as long as the ViewModel lives; `linksVisible` is flipped by Composition disposal (screen
  leaves), not by `onStop`, so probes also continue in background. Decision 7
  ("foreground only; resync on return") is therefore not enforced for the Chidori surface.
- `NeedsYouBadgePoller` and the ViewModel pollers can hit the same desktop at the same time.
- `ChidoriViewModel` is instantiated per Fragment (`ChidoriFragment`) and per tablet detail
  pane (`ChidoriDetailContent`). Normally only one exists, but two instances would each run
  their own probe/monitor loops.

**Already multi-capable (no change needed)**

- Room stores many paired desktops; `observePairedInstances()` emits the list.
- `InstanceDiscovery` emits every mDNS instance and `ChidoriViewModel.refreshPairedEndpoints`
  reconciles host/port per `instanceId`.
- `OkHttpCoordinatorApi` is keyed per instance for auth token, endpoint, connection state and
  chat socket (`authTokenProvider`/`endpointProvider` take an `InstanceId`).
- `NeedsYouInboxItem` already carries `instanceId` + `displayName`; the inbox does not group
  by desktop today, but it has the data to.
- `refreshEndpoint` (`PairingManagerImpl.mergedDiscoveredEndpoint`) preserves the token.

### 1.3 Consequences

1. **Status is not actually per desktop.** One chip map is throttled to three desktops and
   one summary card speaks for all of them.
2. **"Active" is implicit and lossy.** It is whichever monitor was opened last, restored from
   saved state, and falls back to "most recently paired" when the hub needs a target after a
   fresh launch (nothing is restored then).
3. **Chat, node offering, and the hub "Ask desktop" action all key off that one monitor**,
   so switching desktops while chatting silently mixes contexts (draft, awaiting reply,
   connection banner).
4. **Notifications cannot tell desktops apart** (id, group, text), and the badge is a
   last-writer-wins integer fed by three pollers.
5. **Network cost scales linearly with paired desktops** in the badge/inbox pollers and is
   capped by starvation in the probe loop, with no backoff anywhere.
6. **Nothing enforces foreground-only polling** except the badge poller.

---

## 2. Target UX

### 2.1 Principles

- The paired list is the hub and the source of truth. Every desktop shows its own status.
- "Active" is an explicit, visible, durable choice that governs where new chat and node
  offering go. It never hides other desktops' status.
- Tapping a desktop opens its detail; the monitor and chat are entered from there (or from
  the row's actions), never implicitly.
- One desktop's failure never changes another desktop's chip.
- No new wire contract: everything here is phone-side against existing per-instance endpoints.

### 2.2 Companion hub (`ChidoriBody` reworked)

```
┌ CIDE ────────────────────────────────────────────┐
│ ● 2 of 3 desktops online · 1 needs you            │  aggregate line, not a single dot
│                                                  │
│ Paired (3)                                       │
│ ┌──────────────────────────────────────────────┐ │
│ │ ◉ Studio-MacBook   ● Connected · v1.2.0      │ │  ◉ = active
│ │   192.168.1.5:8027 · seen just now            │ │
│ │ ○ Lab-PC           ◐ Reconnecting (2)        │ │
│ │   192.168.1.9:8027 · saw 1 min ago            │ │
│ │ ○ Old-Desktop      ○ Offline · 2 d ago        │ │
│ │   10.0.0.4:8027                 [Reconnect] ⋮│ │
│ └──────────────────────────────────────────────┘ │
│                                                  │
│ Nearby on this network …                         │
│ Manual connection …                              │
└──────────────────────────────────────────────────┘
```

- The aggregate header lists counts ("2 of 3 online", "N needs you"), never a green dot that
  implies all are fine.
- Each `PairedInstanceRow` gains: radio/check for active, status chip, needs-you count, and
  an overflow with Set active / Monitor / Chat / Reconnect / Re-pair / Unpair.
- Tapping the row body opens the desktop detail. Tapping the radio only changes the active
  selection (no navigation).
- The old single `CompanionStatusCard` is removed; the aggregate line replaces it.

### 2.3 Desktop detail (in place, like the monitor today)

```
┌ ← Studio-MacBook ───────────────── ● Connected ┐
│ 192.168.1.5:8027 · protocol 1.2.0              │
│ Last connected 2 min ago · last seen just now   │
│ [ Use for chat ✓ ] [ Monitor ] [ Chat ]         │
│ [ Offer as node ]      [Reconnect]  [⋮]         │
│ Needs you (1)                                   │
│  · Agent run #a1b2 · waiting for approval       │
│ Recent runs …                                   │
└─────────────────────────────────────────────────┘
```

- Shows the durable fields (`lastSeenAt`, `lastConnectedAt`, `lastProtocolVersion`) plus the
  live chip and the desktop's needs-you runs.
- "Use for chat" is the explicit active toggle; it is the only place (plus the row radio)
  that changes the selection.
- "Offer as node" is per desktop; turning it off for desktop A must not unregister B.

### 2.4 Active desktop semantics

| Governs | Does not govern |
|---|---|
| New chat session target | Status probing (all desktops are probed) |
| Node offering toggle target | needs-you notifications (all desktops notify) |
| Hub "Ask desktop" entry point | Monitor sessions (any desktop can be monitored) |
| Default monitor target when none is open | Run control (scoped to the open monitor session) |

- Resolution order: last-used desktop (durable) → most recently paired → none.
- Unpairing the active desktop moves the selection to the next candidate.
- Switching active while chat is open closes the current socket, keeps that desktop's draft,
  and reopens chat for the new desktop (or shows "Switch desktop?" if a reply is in flight).
- Switching active while the monitor is open does not close the monitor; the monitor is its
  own session.

### 2.5 Monitor (multi-session)

```
┌ ← Monitor ───────────────────────────────────────┐
│ [ Studio-MacBook ● ] [ Lab-PC ◐ ] [ + Open… ]    │  session chips, max 3
│                                                  │
│ Status card for the visible session              │
│ Runs list for the visible session                │
└──────────────────────────────────────────────────┘
```

- One `MonitorSession` per desktop, cap `MAX_MONITOR_SESSIONS = 3`; "+ Open…" lists remaining
  paired desktops.
- The visible session polls at 3 s; the other open sessions poll at 15 s while the monitor
  screen is open. Each session keeps its own status, runs, detail, failure counter, needs-you
  cursor and backoff; a failure on one never marks another `DISCONNECTED`.
- needs_you long-poll runs for open sessions only (up to 3), each with its own cursor.
- Closing a session cancels only its jobs and unregisters node offering for that desktop only.
- Sessions are in-memory; on process death only the active desktop's monitor is restored
  (today's behavior, made explicit), other chips reappear as "not opened".

### 2.6 Chat

- Chat is a per-desktop surface (`ChatSession` keyed by `instanceId`), opened for the active
  desktop by default, or for a specific desktop from its detail.
- Header names the desktop and shows its live chip: `Chat · Studio-MacBook ● Connected`.
- Per-desktop draft, message list, awaiting-reply and connection banner. Switching desktops
  does not mix lists or drafts.
- Reuses the existing transport: `observeRemoteChat(instanceId)` already owns one socket per
  instance (`OkHttpCoordinatorApi.chatSockets`).

### 2.7 Per-desktop status vocabulary

`CompanionLinkState` gains `AUTH_LOST` and `UPDATE_REQUIRED` (keeping `ERROR` for
unreachable/unknown failures), and `CompanionLinkInfo` gains `lastSuccessAtEpochMillis` and
`protocolVersion`.

| Runtime condition | Chip | Dot | Row action |
|---|---|---|---|
| Probe/monitor succeeded, version ok | `Connected · v1.2.0 · 5 s ago` | primary | Monitor / Chat |
| IOException streak < 3 | `Reconnecting (2)…` | tertiary | Retry now |
| IOException streak ≥ 3 | `Offline · last seen 2 h ago` | outline | Retry |
| 401/403 | `Re-pair needed` | error | Re-pair |
| Protocol mismatch | `Update required` | error | Unpair / update |
| Pairing in progress | `Pairing…` | tertiary | – |
| Never probed | `Not checked yet` | outline | Connect |
| `pairingState == REQUIRES_REPAIR` | `Re-pair needed` (overrides) | error | Re-pair |

Every chip has a TalkBack description ("Studio-MacBook, connected, protocol 1.2.0") because
color alone must not carry the state.

---

## 3. Data model

### 3.1 Durable (Room, `chidori_coordinator.db` v2)

```kotlin
@Entity(tableName = "paired_instances")
data class PairedInstanceEntity(
    @PrimaryKey val instanceId: String,
    val displayName: String,
    val lastKnownHost: String,
    val lastKnownPort: Int,
    val pairingState: String,
    val nodeModeEnabled: Boolean,
    val authToken: String?,
    val pairedAtEpochMillis: Long,
    // new, nullable so v1 rows migrate without rewriting
    val lastSeenAtEpochMillis: Long? = null,
    val lastConnectedAtEpochMillis: Long? = null,
    val lastProtocolVersion: String? = null,
    val lastUsedAtEpochMillis: Long? = null,
)
```

- `PairedInstance` (model) gains `lastSeenAtEpochMillis`, `lastConnectedAtEpochMillis`,
  `lastProtocolVersion`, `lastUsedAtEpochMillis`, and `pairedAtEpochMillis` (the resolver
  needs the fallback ordering key).
- Active desktop is **derived**, not stored separately:
  `activeDesktop(paired) = maxBy(lastUsedAt ?: pairedAt)`. Setting active writes
  `lastUsedAtEpochMillis = now`. This keeps one source of truth, survives process death for free, and
  moves the selection automatically when the active desktop is unpaired. A separate
  preference store was considered and rejected (two sources, sync bugs, no query benefit).
- `PairedInstanceDao`: add `@Query("UPDATE paired_instances SET lastSeenAtEpochMillis = :at WHERE instanceId = :id")`
  (and the connected/version/used variants), plus `getAllOrderedByLastUsed()`.
- **`upsert` must stop using `REPLACE`** (delete+insert resets new columns). Either switch to
  `@Upsert` or read-modify-write in `RoomPairedInstanceStore`, which already preserves
  `authToken` and `pairedAtEpochMillis` this way. Add a unit test that an upsert after a
  pairing-state change keeps `lastSeenAt` / `lastUsedAt` / `lastProtocolVersion`.

### 3.2 Runtime (in memory)

```kotlin
enum class CompanionLinkState {
    DISCOVERING, DISCONNECTED, PAIRING, CONNECTED, RECONNECTING,
    ERROR, AUTH_LOST, UPDATE_REQUIRED,
}

data class CompanionLinkInfo(
    val state: CompanionLinkState = CompanionLinkState.DISCONNECTED,
    val detail: String? = null,
    val consecutiveFailures: Int = 0,
    val lastCheckedAtEpochMillis: Long? = null,
    val lastSuccessAtEpochMillis: Long? = null,
    val protocolVersion: String? = null,
    val nextProbeAtEpochMillis: Long? = null,
)

class MonitorSession(val instance: PairedInstance) {
    val status = MutableStateFlow<CoordinatorStatus?>(null)
    val statusMessage = MutableStateFlow<String?>(null)
    val runs = MutableStateFlow<List<AgentRunSummary>>(emptyList())
    val runDetail = MutableStateFlow<AgentRunDetail?>(null)
    val runningSteps = MutableStateFlow<Map<String, String>>(emptyMap())
    val lastUpdated = MutableStateFlow<Long?>(null)
    var detailRunId: String? = null
    var consecutiveFailures = 0
    var notifySince = 0L
    var monitorJob: Job? = null
    var notifyJob: Job? = null
}

class ChatSession(val instance: PairedInstance) {
    val messages = MutableStateFlow<List<RemoteChatMessage>>(emptyList())
    val connection = MutableStateFlow(CoordinatorConnectionState.DISCONNECTED)
    val input = MutableStateFlow("")
    val awaitingReply = MutableStateFlow(false)
    var streamJob: Job? = null
    var connectionJob: Job? = null
}
```

### 3.3 Ownership and lifecycle

Move the per-desktop runtime state out of `ChidoriViewModel` into a process singleton:

```kotlin
class CompanionSessions(
    private val api: CoordinatorApi,       // via CoordinatorRepository
    private val store: PairedInstanceStore,
    private val scope: CoroutineScope,     // app scope
    private val isForeground: () -> Boolean,
) {
    val links: StateFlow<Map<InstanceId, CompanionLinkInfo>>
    val monitors: StateFlow<Map<InstanceId, MonitorSession>>
    val chats: StateFlow<Map<InstanceId, ChatSession>>

    fun acquire(surface: CompanionSurface): Lease   // hub / monitor(id) / chat(id)
    suspend fun disconnect(instanceId: InstanceId)  // unpair path: cancel all jobs
}

sealed interface CompanionSurface {
    data object Hub : CompanionSurface
    data class Monitor(val instanceId: InstanceId) : CompanionSurface
    data class Chat(val instanceId: InstanceId) : CompanionSurface
}
```

- One prober and one set of sessions per process, regardless of how many
  `ChidoriViewModel` instances exist (phone Fragment, tablet detail pane, config changes).
- Surface leases decide what polls: `Hub` → probes for all desktops; `Monitor(id)` → monitor
  poll + long-poll for that desktop; `Chat(id)` → chat socket. Releasing the last lease for
  a surface cancels its jobs.
- `isForeground` gates every loop. On foreground transition: probe all desktops immediately
  and reopen the chat socket for an open chat (decision 7).
- The ViewModel keeps only UI state (dialogs, manual host/port, selected detail, pairing
  sheet). It becomes a thin observer, which also stops `ChidoriScreen.kt`'s parameter list
  from growing.

### 3.4 Migration from today's shape

- Room v1 → v2: `ALTER TABLE paired_instances ADD COLUMN <each> ...` with null defaults; no
  row rewrite, tokens and pairing intact. Enable `exportSchema = true` in the same slice so
  the migration is testable.
- Active desktop: `lastUsedAtEpochMillis` is null for existing rows, so the resolver falls
  back to `pairedAtEpochMillis DESC` — exactly today's `paired.first()` behavior. The
  `SavedStateHandle["monitored-instance-id"]`, if present, is applied once by writing
  `lastUsedAt` for that id.
- Link state: rebuilt by the first probe; new `CompanionLinkInfo` fields default to null, so
  existing construction sites compile unchanged.
- No re-pairing, no token changes, no wire-contract change.

---

## 4. Polling and network budget

### 4.1 Request costs today

| Loop | Calls per cycle | Timeout | Cadence |
|---|---|---|---|
| Link probe | 1 × `GET /version` per desktop | 3 s connect / 3 s read (`probeClient`) | 5 s, max 3 desktops, sequential |
| Monitor | `GET /coordinator/status` + `GET /runs?limit=50` (+ up to 3 run details + open detail) | 10 s connect / 30 s read (shared client) | 3 s |
| needs_you long-poll | `GET /notifications?since&wait_ms=20000` | wait_ms + 5 s | continuous while monitor open |
| Badge poller | `GET /runs?limit=50` per desktop | shared client | 20 s, sequential, all desktops |
| Inbox | `GET /runs?limit=50` per desktop | shared client | 15 s, sequential, all desktops |
| Chat | `WS /chat/stream` held | – | while chat open |

### 4.2 Rules

1. **Foreground only.** Every loop above (except an OS-mandated foreground service, none of
   which are involved here) stops when `App.isAppInForeground` is false; on return, probe
   immediately and reopen the open chat socket. This is decision 7 and closes the current gap
   where the monitor loop runs in background.
2. **Active desktop gets priority, not exclusivity.** All desktops are probed, but the active
   one is always scheduled first.
3. **Per-desktop backoff.** Failure streak `n` → next probe in `min(60 s, 5 s × 2^(n-1))` with
   ±20 % jitter: 5, 10, 20, 40, 60 s. Success resets to the desktop's baseline.
4. **Two baselines.** Active desktop: 5 s while its hub/detail is visible. Other connected
   desktops: 30 s. Desktops in a failure streak follow the backoff above.
5. **Concurrency cap.** At most `MAX_CONCURRENT_PROBES = 3` probes in flight (`Semaphore`);
   never launch a second probe for a desktop already in flight.
6. **No starvation.** `MAX_LINK_PROBES` stays as a per-cycle cap but the selection is "top 3
   by priority" (active → needs-you > 0 → oldest `lastCheckedAt`) instead of list order.
7. **Auth failures stop probing.** `AUTH_LOST` and `UPDATE_REQUIRED` back off to the 60 s
   ceiling until the user acts; never hammer a 401.
8. **Badge/inbox reuse the same backoff** and skip desktops already known unreachable.
9. **One long-poll per open monitor session**, cap 3, each with its own cursor; no long-poll
   for desktops without an open monitor (the badge poller covers them).

### 4.3 Cadence summary

| Desktop state | Probe |
|---|---|
| Active, visible | 5 s |
| Connected, not active | 30 s |
| Failure streak 1–5 | 5/10/20/40/60 s |
| Auth lost / update required | 60 s until user action |
| Foreground false | none |
| Monitor open (any) | 3 s visible session, 15 s other sessions |
| Chat open (active) | socket only, no extra probe needed |

### 4.4 Worst-case numbers (foreground)

Three desktops, one monitor open, one chat open:

- probes: 12/min (active) + 2/min × 2 = 16/min
- monitor: 2 req / 3 s = 40/min + run details (≤ 4 per cycle only when runs are running)
- long-poll: ~3/min
- badge: one `listRuns` per desktop per 20 s cycle = 3–9/min depending on backoff
- chat: 1 socket, no polling

≈ 70–100 requests/min, versus today's ≈ 36 (probes) + 40 (monitor) + N (badge). With ten
paired desktops the probe cap keeps it at ≤ 36/min; the badge poller with backoff drops to
~10/min once eight are offline. The cap matters more than the exact cadence: no loop may be
O(N) requests every 15–20 s without backoff.

### 4.5 Battery

- No new services or wake locks; everything is app-scoped coroutines gated by foreground.
- Probes are tiny GETs; the long-poll is the only call that holds the radio, and it exists
  only while a monitor is open (same as today, × up to 3).
- Backoff means an offline desktop costs ~1 request/min instead of 12.
- The badge poller currently burns the radio on every paired desktop every 20 s even in
  airplane mode; backoff plus the existing foreground check fixes that.

---

## 5. Notifications

### 5.1 Channel decision: one channel

Keep the single `chidori_needs_you` channel. Android channels are permanent per package (no
runtime delete), user-configured, and creating one per desktop would leave dead channels
forever after unpair. Per-desktop distinction belongs in the notification content and
grouping, not the channel.

### 5.2 Identity, grouping and content

- Title: `Needs you · Studio-MacBook` (desktop display name).
- Text/subtext: reason, desktop name, run id.
- `setGroup("needs_you:${instanceId}")` so one desktop's alerts stack together.
- Notification id: `NOTIFICATION_ID xor instanceId.hashCode() xor runId.hashCode()`.
- `PendingIntent` request code: the same composite, so intents cannot clobber each other.
- `NeedsYouNotification.post` takes `instanceId`, `displayName`, `runId`, `reason`.
- Optional per-desktop group summary later; not required for correctness.

### 5.3 Badge

- `NeedsYouBadgeStore` becomes `counts: StateFlow<Map<String, Int>>` plus `total: Int`
  derived. Keep per-desktop entries when a desktop is unreachable (marked stale) instead of
  dropping them to zero.
- Writers stop fighting: `CompanionSessions` owns updates for opened monitor sessions; the
  badge poller updates only desktops not covered by an open session; the inbox reads,
  it does not write the badge.

### 5.4 needs-you across desktops

- A desktop with an open monitor session: per-session long-poll (authoritative, fast).
- Other desktops: badge poller at 20 s with backoff.
- Inbox: aggregate list grouped by desktop, each row showing desktop name + run + reason;
  tapping offers the existing deep link.
- If a desktop is unreachable, its last known needs-you count stays visible as stale rather
  than disappearing.

### 5.5 Deep link

- Unchanged format (`instanceId` + `runId`); already per desktop.
- If the instance is no longer paired, discard the pending link and open the inbox instead
  of waiting forever (`NeedsYouPendingHold` currently holds indefinitely).
- If the active desktop differs from the notification's desktop, opening the link switches
  the monitor to the notification's desktop and does not change the active chat selection.

---

## 6. Implementation slices

Ordered by value. All are phone-only; none changes the wire contract or
`CHIDORI_PROTOCOL.md` §2, so no `lclreason` acknowledgement is needed. Effort is
engineer-days, rough.

| # | Slice | Primary files | Effort |
|---|---|---|---|
| **M1** | **Foreground gate + per-desktop probe scheduler + typed transport errors.** One prober, priority order, backoff, concurrency cap, no starvation. Classify 401/403 as `AUTH_LOST` and version mismatch as `UPDATE_REQUIRED` via a typed `CoordinatorHttpException(code)` instead of string matching. No UI change beyond chip text. | `ChidoriViewModel.kt`, `CompanionLink.kt`, new `coordinator/ui/CompanionProbeScheduler.kt`, `transport/CoordinatorApi.kt`, `App.kt`, tests `CompanionProbeSchedulerTest.kt` / `CompanionLinkTest.kt` / `OkHttpCoordinatorApiTest.kt` | 2–3 |
| **M2** | **Durable per-desktop metadata + derived active desktop.** Room v2 migration with `lastSeen` / `lastConnected` / `lastProtocolVersion` / `lastUsedAt`; `@Upsert` or read-modify-write; resolver `activeDesktop(paired)`; repository methods `recordSeen`, `recordConnected`, `markUsed`, `observeActiveDesktop`; enable schema export. | `pairing/data/PairedInstanceEntity.kt`, `PairedInstanceDao.kt`, `CoordinatorDatabase.kt`, `pairing/PairingManager.kt`, `model/ChidoriModels.kt`, `CoordinatorRepository.kt`, `ChidoriViewModel.kt`, new `ActiveDesktopResolverTest.kt` + migration test | 3 |
| **M3** | **Hub list + desktop detail with per-desktop status and explicit active selection.** Replace the single summary card; row radio/chip/overflow; detail surface with Use-for-chat / Monitor / Chat / node / reconnect / re-pair / unpair and that desktop's needs-you runs. | `ui/ChidoriScreen.kt`, `ui/ChidoriViewModel.kt`, `res/values/strings.xml`, Compose test | 4 |
| **M4** | **Chat per desktop.** `ChatSession` keyed by instance; active switch closes/reopens; per-desktop draft and connection banner; header names the desktop. | `ui/ChidoriViewModel.kt`, `ui/ChidoriChatScreen.kt`, `ui/ChidoriScreen.kt`, tests for draft preservation | 2–3 |
| **M5** | **Notifications and badge per desktop.** Composite notification id/group/request code, desktop name in content, per-desktop badge map, inbox grouping, stale retention, deep-link fallback. | `notifications/NeedsYouNotification.kt`, `NeedsYouBadgeStore.kt`, `NeedsYouBadgePoller.kt`, `ui/NeedsYouInboxViewModel.kt`, `ui/NeedsYouInboxScreen.kt`, `notifications/NeedsYouDeepLink.kt`, `App.kt`, tests | 2 |
| **M6** | **Multi-monitor sessions.** Extract `MonitorSession`; chip row; cap 3; visible 3 s / hidden 15 s; per-session cursor and failure counter; close only affects its session. | `ui/ChidoriViewModel.kt`, `ui/ChidoriMonitorScreen.kt`, `ui/ChidoriScreen.kt`, `ui/ChidoriMonitorPoll.kt`, new `MonitorSessionRegistryTest.kt` | 4–5 |
| **M7** | **Node offering per desktop + transport cleanup.** `Map<InstanceId, Boolean>` offering; unregister only that desktop; remove `connectionStates` / `chatSockets` entries on unpair. | `ui/ChidoriViewModel.kt`, `ui/ChidoriMonitorScreen.kt`, `node/NodeRegistration.kt`, `transport/CoordinatorApi.kt`, `CoordinatorRepository.kt` | 1–2 |

**Sequencing:** M1 and M2 first (they are invisible but make everything after them safe),
then M3 (the visible multi-desktop hub), then M4/M5 (chat and notifications become correct
per desktop), then M6 (multi-monitor), then M7. M4 and M5 can run in parallel once M2 lands.
M6 depends on M1's scheduler and M2's session metadata.

**Acceptance per slice:** unit tests green, no new always-on loop, and the manual smoke in
the PR description (protocol §3.1) covers two paired desktops.

---

## 7. Test plan

### Unit (JVM, `app/src/test/java/com/xdutsuay/chidori/coordinator/…`)

- `CompanionProbeSchedulerTest` (new): priority order (active first, then needs-you, then
  oldest), backoff 5/10/20/40/60 with jitter bounds, success reset, cap 3, no duplicate
  in-flight, foreground false → no probes, auth-lost ceiling.
- `ActiveDesktopResolverTest` (new): last-used wins; null last-used falls back to pairedAt;
  unpair active picks next; empty list → null.
- `CompanionSessionsTest` (new): failure on A leaves B `CONNECTED`; monitor cap; lease
  release cancels only its session; chat draft preserved per desktop.
- `CompanionLinkTest` (extend): `AUTH_LOST`, `UPDATE_REQUIRED`, stale age.
- `ChidoriMonitorPollTest` (extend): independent failure counters per session.
- `NeedsYouNotificationIdTest` (new): same `runId` on two desktops → distinct notification
  ids, groups and request codes; channel count stays 1.
- `NeedsYouBadgeStoreTest` (new): per-desktop counts aggregate; stale desktop keeps count.
- `OkHttpCoordinatorApiTest` (extend): two MockWebServers, one 401 → only that desktop is
  `AUTH_LOST`; unpair cleans `connectionStates` / `chatSockets`; slow desktop does not delay
  the fast one beyond the concurrency cap.
- `PairingManagerLogicTest` (extend): upsert after pairing-state change preserves
  `lastSeen` / `lastUsed` / `lastProtocolVersion` / token.

### Instrumented (`app/src/androidTest`)

- Room v1 → v2 migration with `MigrationTestHelper` (M2 enables schema export): rows,
  tokens and ordering preserved; new columns null.
- Compose: hub with three desktops (chips, radio, overflow), detail, monitor chip row,
  chat switch; TalkBack descriptions.

### Manual device matrix (record in the PR)

Two desktops (two machines, or two `lclreason` instances on different ports): kill one;
toggle Wi-Fi; DHCP move; unpair the active one; notification from B while A is active opens
B's run; switch active mid-chat with a draft; process death and cold start; background for
10 minutes (no probes, badge stops, chat reconnects on return); airplane mode; battery
saver; ten paired rows to confirm the cap/priority behavior.

---

## 8. Risks

| Risk | Impact | Mitigation |
|---|---|---|
| Duplicate loops from multiple ViewModels / pollers hitting one desktop | Battery, race between writers of `linkStates` / badge | `CompanionSessions` is a process singleton with surface leases; badge poller defers to open sessions |
| Room `REPLACE` wipes new metadata columns | Last-seen/last-used silently reset | Switch to `@Upsert` or read-modify-write in the store; regression test in M2 |
| Threading: N loops on `viewModelScope` (Main) with sequential probes | One slow desktop delays all, jank risk | Single scheduler with `Semaphore(3)`, all network through `onIo` (existing pattern), no fire-and-forget per-instance coroutines |
| Socket / FD / radio limits from many long-polls and chat sockets | Dropped connections, battery | Cap monitor sessions at 3, one long-poll and one chat socket per session, cancel on lease release and unpair |
| UI complexity: `ChidoriScreen.kt` is ~940 lines with ~60 flat parameters | Unreviewable diffs, state bugs | Move runtime state into `CompanionSessions`; ViewModel exposes a grouped `CompanionUiState`; extract `CompanionHub` / `DesktopDetail` / `MonitorPane` composables per slice |
| Wire-contract drift | Pairing/status breaks | M1–M7 add no endpoints or fields; `InstanceId` stays the key; any desktop-side aggregate endpoint is a §2 amendment |
| Migration data loss | Unpaired desktops after update | Nullable columns only, no table rewrite, `MigrationTestHelper`, keep token/pairing columns untouched |
| Notification channel permanence | Unremovable per-desktop channels | One channel, per-desktop grouping instead |
| Token at rest | Existing risk, unchanged | S7 Keystore work from the connection plan remains the follow-up; active selection is not auth |
| Background polling creeping back | Battery regressions | Foreground gate is in `CompanionSessions`, not in each screen; test with `isForeground = false` |
| Stale host after DHCP change | Desktop shows offline | Existing `refreshPairedEndpoint` + mDNS reconciliation, now per desktop |

---

## 9. Out of scope

- Any desktop-side change (aggregate status endpoint, per-desktop push, pairing link/QR).
- Remote control of more than one run at a time (run control stays scoped to one open
  monitor session's detail dialog).
- Node mode for several desktops simultaneously as an inference worker (the toggle becomes
  per desktop, but the node service itself still serves one registration at a time).
- Token storage (S7 in `COMPANION-CONNECTION-UX-PLAN.md`).
- Unifying remote chat into the main Conversation pipeline (`ChatRoute.DESKTOP`); noted in
  `ChidoriChatScreen`'s TODO, not required for multi-desktop.
