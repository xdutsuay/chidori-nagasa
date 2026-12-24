package com.xdutsuay.chidori.coordinator.transport

import android.util.Log
import com.xdutsuay.chidori.coordinator.model.AgentMode
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.ApplyEditsRequest
import com.xdutsuay.chidori.coordinator.model.ApplyEditsResult
import com.xdutsuay.chidori.coordinator.model.CompanionNotificationEvent
import com.xdutsuay.chidori.coordinator.model.CoordinatorConnectionState
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatusInfo
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.NotificationsPage
import com.xdutsuay.chidori.coordinator.model.ProtocolCompatibility
import com.xdutsuay.chidori.coordinator.model.ProtocolOffer
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import com.xdutsuay.chidori.coordinator.model.protocolCompatibility
import com.xdutsuay.chidori.coordinator.model.ProposedEdit
import com.xdutsuay.chidori.coordinator.model.RemoteChatMessage
import com.xdutsuay.chidori.coordinator.model.RunPR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val TAG = "CoordinatorApi"

private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403

/**
 * Surfaces *why* a pairing attempt failed (protocol §2.2's handshake is the
 * one place a silent failure is actively harmful to debug — see
 * CHIDORI_PROTOCOL.md's discussion of the mDNS/cleartext outage this was
 * added for). [Failure.reason] is shown directly in the pairing-failed
 * dialog (ChidoriScreen.kt), so keep it short and free of anything
 * sensitive (no auth tokens, no full request bodies).
 */
sealed interface PairingOutcome {
    /**
     * [pairingCodeHint] is the optional `pairing_code_hint` from
     * WIRE_CONTRACT.md §2.2: descriptive guidance shown next to the code
     * entry field (never the code itself).
     */
    data class Success(val pairingCodeHint: String? = null) : PairingOutcome
    data class Failure(val reason: String) : PairingOutcome
}

sealed interface PairingConfirmResult {
    data class Success(val confirmation: PairingConfirmation) : PairingConfirmResult
    data class Failure(
        val reason: String,
        /** HTTP status when the desktop answered; null for transport failures. */
        val statusCode: Int? = null,
        /** Optional machine-readable error from the 403 body (spec §1.3), whitelisted. */
        val errorCode: String? = null,
        /** True for an IOException/timeout, as opposed to a desktop response. */
        val isNetworkError: Boolean = false,
    ) : PairingConfirmResult
}

/**
 * Non-success HTTP response from an authenticated call. [code] is the status.
 *
 * 401/403 means the stored bearer token is no longer accepted (it expired, or
 * the pairing was revoked from the desktop's Settings) and the UI must show
 * "Re-pair", not a generic "disconnected": retrying with the same token can
 * never succeed (protocol §2.2). Every other code is a retryable transport
 * problem.
 */
class CoordinatorHttpException(
    val code: Int,
    message: String,
) : IOException(message) {
    val isAuthLost: Boolean
        get() = code == HTTP_UNAUTHORIZED || code == HTTP_FORBIDDEN
}

/** True when [this] failure means the pairing token is gone (see [CoordinatorHttpException]). */
fun Throwable.isAuthLost(): Boolean = this is CoordinatorHttpException && isAuthLost

private fun httpFailure(methodAndPath: String, code: Int): CoordinatorHttpException =
    CoordinatorHttpException(code, "$methodAndPath → HTTP $code")

/**
 * Parses the optional `pairing_code_hint` from a POST /pairing/begin body
 * (WIRE_CONTRACT.md §2.2). Absent, blank or malformed JSON yields null so an
 * older desktop that returns an empty body still pairs normally.
 */
internal fun parsePairingCodeHint(body: String?): String? {
    if (body.isNullOrBlank()) return null
    return runCatching {
        JSONObject(body).optString("pairing_code_hint").trim().takeIf { it.isNotBlank() }
    }.getOrNull()
}

/**
 * Whitelisted machine-readable `error` from a 403 /pairing/confirm body
 * (spec §1.3). Any other value is ignored so an arbitrary server string can
 * never reach the UI or logs.
 */
private val KNOWN_PAIRING_ERROR_CODES = setOf(
    "pairing_code_expired",
    "pairing_code_used",
    "pairing_code_invalid",
    "pairing_code_wrong_instance",
)

internal fun parsePairingErrorCode(body: String?): String? {
    if (body.isNullOrBlank()) return null
    val code = runCatching { JSONObject(body).optString("error") }.getOrNull() ?: return null
    return code.takeIf { it in KNOWN_PAIRING_ERROR_CODES }
}

/**
 * Parses a GET /version body (protocol §2.3). Null when the desktop didn't
 * report a usable `recommended` version at all. `supported` is optional so an
 * older desktop that only sends `recommended` still negotiates.
 */
internal fun parseProtocolOffer(body: String?): ProtocolOffer? {
    if (body.isNullOrBlank()) return null
    val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
    val recommended = json.optString("recommended").takeIf { it.isNotBlank() } ?: return null
    val supported = json.optJSONArray("supported")?.let { arr ->
        (0 until arr.length()).mapNotNull { i ->
            arr.optString(i).takeIf { it.isNotBlank() }?.let(::ProtocolVersion)
        }
    } ?: emptyList()
    return ProtocolOffer(ProtocolVersion(recommended), supported)
}

/** Short, UI-safe description of a caught exception — e.g. the platform's
 * `CLEARTEXT_NOT_PERMITTED` IOException, whose message alone identifies the
 * root cause. */
private fun Throwable.describeForUi(): String {
    val name = javaClass.simpleName
    return if (message != null) "$name: $message" else name
}

/**
 * Result of a successful `/pairing/confirm` call — see WIRE_CONTRACT.md.
 * [instanceId] is the server-asserted identity: for manual host:port pairing
 * the client only knows a placeholder id until this response, so callers
 * must re-key their pairing record to this value when it differs.
 */
data class PairingConfirmation(
    val authToken: String,
    val protocolVersion: ProtocolVersion,
    val instanceId: InstanceId?,
)

/**
 * The actual HTTP(S)/WebSocket client against one paired `lclreason`
 * instance (protocol §2.1, §2.3, §2.4). This is client-mode only — node
 * mode (protocol §2.5) has its own registration surface, see
 * `coordinator.node`.
 *
 * Every call here is a live wire-contract usage: if you're changing a
 * method signature in a way that changes what goes over the network,
 * that's a CHIDORI_PROTOCOL.md §2 change and needs the notify/acknowledge
 * process in §1.3.
 */
interface CoordinatorApi {
    fun observeConnectionState(instanceId: InstanceId): Flow<CoordinatorConnectionState>

    /**
     * Drops every in-memory transport entry for [instanceId] (connection state
     * and any open chat socket). Called on unpair so a later re-pair starts
     * clean instead of inheriting a stale AUTH_LOST/chat stream. Default is a
     * no-op so simple fakes don't have to implement it.
     */
    suspend fun disconnect(instanceId: InstanceId) {}

    suspend fun negotiateProtocolVersion(instanceId: InstanceId, clientVersion: ProtocolVersion): ProtocolVersion

    /**
     * Lightweight reachability probe for the Companion screen (GET /version,
     * protocol §2.3). Unlike [negotiateProtocolVersion] it never swallows a
     * failure: throws IOException when the desktop can't be reached, so the
     * caller can distinguish "offline" from "answered with an old version".
     * Runs with short timeouts because it is repeated while the screen is open.
     */
    suspend fun probeVersion(instanceId: InstanceId): ProtocolOffer

    suspend fun beginPairing(instanceId: InstanceId, host: String, port: Int): PairingOutcome

    suspend fun confirmPairing(instanceId: InstanceId, code: String): PairingConfirmResult

    /**
     * S6a link/QR path: POST /pairing/confirm directly to the link's
     * [host]:[port] with the desktop pre-seeded one-time challenge — no
     * `/pairing/begin` call (spec §1.3). Default keeps existing fakes
     * backward compatible.
     */
    suspend fun confirmPairingAt(host: String, port: Int, code: String): PairingConfirmResult =
        error("Link pairing is not implemented by this CoordinatorApi")

    suspend fun revokePairing(instanceId: InstanceId)

    suspend fun getStatus(instanceId: InstanceId): CoordinatorStatusInfo

    suspend fun listRuns(instanceId: InstanceId): List<AgentRunSummary>

    /** GET /notifications?since=<cursor>&wait_ms=<ms> — companion long-poll
     * for run-state events (KMA-288). Always sends BOTH query params
     * (explicitly, even when zero). HTTP errors surface as IOException,
     * same posture as [listRuns]. */
    suspend fun pollNotifications(instanceId: InstanceId, since: Long, waitMs: Long): NotificationsPage

    suspend fun getRunDetail(instanceId: InstanceId, runId: String): AgentRunDetail

    /** POST /runs/{run_id}/cancel — stop an in-flight desktop run (KMA-129). */
    suspend fun cancelRun(instanceId: InstanceId, runId: String)

    /** POST /runs/{run_id}/messages — inject a follow-up prompt (KMA-129). */
    suspend fun injectRunMessage(instanceId: InstanceId, runId: String, text: String): String

    /**
     * POST /runs/{run_id}/approve — resume a paused workflow gate (KMA-288).
     * Body carries [workflowRunId] (separate namespace from companion [runId]).
     * HTTP 200 and 202 are both success (completed vs still paused).
     */
    suspend fun approveRun(instanceId: InstanceId, runId: String, workflowRunId: String)

    /**
     * POST /runs/{run_id}/reject — explicit gate reject ack (KMA-288).
     * Never resumes the workflow run; body still carries [workflowRunId] for audit.
     */
    suspend fun rejectRun(instanceId: InstanceId, runId: String, workflowRunId: String)

    /**
     * POST /runs/{run_id}/edits/accept — apply a proposed edit set (KMA-288).
     * Wire shape matches IDE POST /api/agent/apply-edits.
     */
    suspend fun acceptRunEdits(
        instanceId: InstanceId,
        runId: String,
        request: ApplyEditsRequest,
    ): ApplyEditsResult

    /**
     * POST /runs/{run_id}/edits/reject — drop a proposed edit set (KMA-288).
     * Explicit ack only; nothing is written to disk.
     */
    suspend fun rejectRunEdits(instanceId: InstanceId, runId: String, request: ApplyEditsRequest)

    fun observeRemoteChat(instanceId: InstanceId): Flow<RemoteChatMessage>

    suspend fun sendRemoteChatMessage(instanceId: InstanceId, text: String)

    /** Node mode (NODE_MODE_SPIKE.md): register this phone as an inference worker. */
    suspend fun registerAsNode(instanceId: InstanceId, payload: NodeRegisterPayload)

    suspend fun nodeHeartbeat(
        instanceId: InstanceId,
        nodeId: String,
        load: Double,
        available: Boolean,
        models: List<String>?,
    )

    suspend fun unregisterAsNode(instanceId: InstanceId, nodeId: String)
}

/** Companion POST /node/register body. */
data class NodeRegisterPayload(
    val nodeId: String,
    val displayName: String,
    val apiBase: String,
    val models: List<String>,
    val contextLength: Int?,
    val approxTokensPerSec: Double?,
    val batteryPct: Int?,
    val charging: Boolean?,
    val available: Boolean,
    val dataPlaneToken: String,
    /** Single-use id so desktop can reject captured HTTP replays (CP5). */
    val registerNonce: String,
)

private const val JSON_MEDIA_TYPE = "application/json; charset=utf-8"

/**
 * OkHttp-backed implementation (this app already depends on okhttp3 for
 * downloads — no new networking dependency needed for this module) against
 * WIRE_CONTRACT.md's draft REST shape. Uses `org.json` for request/response
 * bodies rather than adding a new serialization dependency, since the
 * payloads here are small and hand-rolled parsing keeps the diff to
 * existing `libs.versions.toml` entries at zero.
 *
 * IMPORTANT: WIRE_CONTRACT.md is an unreconciled draft (see that file's
 * closing section) — every endpoint path and field name below is a
 * proposal, not a confirmed contract with `lclreason`. Do not treat a
 * successful compile of this file as confirmation the endpoints exist;
 * that only happens once `internal/api` on the `lclreason` side is
 * checked against this draft (ROADMAP.md Phase 1) and reconciled into a
 * `CHIDORI_PROTOCOL.md` amendment.
 *
 * Status/run streaming (WS) is left as REST polling for this first draft
 * (`getStatus`/`listRuns` are plain suspend calls, not Flows) — the
 * `/coordinator/status/stream` and `/runs/{id}/stream` WebSocket upgrades
 * in WIRE_CONTRACT.md aren't implemented yet; `observeRemoteChat` is the
 * one path that does use a live OkHttp WebSocket since chat has no
 * meaningful polling fallback.
 */
class OkHttpCoordinatorApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build(),
    /** Supplies the bearer token for a paired instance; wired to PairedInstanceStore by the caller. */
    private val authTokenProvider: suspend (InstanceId) -> String? = { null },
    /** Resolves a paired instance's current host:port; wired to PairedInstanceStore by the caller. */
    private val endpointProvider: suspend (InstanceId) -> Pair<String, Int>? = { null },
) : CoordinatorApi {

    private val connectionStates = mutableMapOf<String, MutableStateFlow<CoordinatorConnectionState>>()

    private fun connectionStateFlow(instanceId: InstanceId) =
        connectionStates.getOrPut(instanceId.value) { MutableStateFlow(CoordinatorConnectionState.DISCONNECTED) }

    override fun observeConnectionState(instanceId: InstanceId): Flow<CoordinatorConnectionState> =
        connectionStateFlow(instanceId).asStateFlow()

    /**
     * Unpair cleanup (M7): close and forget that desktop's chat socket, then
     * drop its connection state. A later observe/stream for the id recreates
     * a fresh DISCONNECTED entry instead of resurrecting AUTH_LOST.
     */
    override suspend fun disconnect(instanceId: InstanceId) {
        synchronized(chatSockets) {
            chatSockets.remove(instanceId.value)?.close(NORMAL_CLOSURE, null)
        }
        connectionStates.remove(instanceId.value)
    }

    private suspend fun baseUrl(instanceId: InstanceId): String? {
        val (host, port) = endpointProvider(instanceId) ?: return null
        return "http://$host:$port"
    }

    private suspend fun authedRequest(instanceId: InstanceId, path: String): Request.Builder? {
        val base = baseUrl(instanceId) ?: return null
        val builder = Request.Builder().url("$base$path")
        authTokenProvider(instanceId)?.let { builder.header("Authorization", "Bearer $it") }
        return builder
    }

    // Every blocking OkHttp execute() must run here, never on the caller's
    // context: ChidoriViewModel invokes these from viewModelScope (the main
    // thread), and Android's default thread policy kills network-on-main
    // with NetworkOnMainThreadException — which runCatching below then
    // reported as a generic "couldn't reach the desktop" failure, making
    // pairing fail on real devices even on a healthy LAN.
    private suspend fun <T> onIo(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    override suspend fun negotiateProtocolVersion(
        instanceId: InstanceId,
        clientVersion: ProtocolVersion,
    ): ProtocolVersion {
        val request = authedRequest(instanceId, "/version")
            ?.header("X-Chidori-Protocol-Version", clientVersion.value)
            ?.build()
            ?: return clientVersion // no endpoint known yet; caller will surface DISCONNECTED separately

        return runCatching {
            onIo {
                client.newCall(request).execute().use { response ->
                    if (response.code == HTTP_UNAUTHORIZED || response.code == HTTP_FORBIDDEN) {
                        connectionStateFlow(instanceId).value = CoordinatorConnectionState.AUTH_LOST
                        return@use clientVersion
                    }
                    if (!response.isSuccessful) {
                        connectionStateFlow(instanceId).value = CoordinatorConnectionState.DISCONNECTED
                        return@use clientVersion
                    }
                    val offer = parseProtocolOffer(response.body?.string())
                    if (offer == null) {
                        // Answered, but with nothing we can negotiate against.
                        connectionStateFlow(instanceId).value = CoordinatorConnectionState.UNSUPPORTED_VERSION
                        return@use clientVersion
                    }
                    when (protocolCompatibility(offer, clientVersion)) {
                        ProtocolCompatibility.UNSUPPORTED -> {
                            // The desktop is the source of truth (protocol §2.3):
                            // keep its version so the UI can say which one it uses.
                            connectionStateFlow(instanceId).value =
                                CoordinatorConnectionState.UNSUPPORTED_VERSION
                            offer.recommended
                        }
                        ProtocolCompatibility.SUPPORTED,
                        ProtocolCompatibility.UNKNOWN -> {
                            connectionStateFlow(instanceId).value = CoordinatorConnectionState.CONNECTED
                            offer.recommended
                        }
                    }
                }
            }
        }.getOrElse {
            // Degrade gracefully per protocol §2.3 — never throw out of this
            // call just because the network hiccupped.
            connectionStateFlow(instanceId).value = CoordinatorConnectionState.DISCONNECTED
            clientVersion
        }
    }

    // The Companion list probes every few seconds, so a dead host must fail
    // fast. The shared client's 10 s connect / 30 s read budget would keep a
    // probe hanging long after the next one is due; 3 s is generous for a LAN.
    private val probeClient by lazy {
        client.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    override suspend fun probeVersion(instanceId: InstanceId): ProtocolOffer {
        val request = authedRequest(instanceId, "/version")
            ?.header("X-Chidori-Protocol-Version", ProtocolVersion.CURRENT.value)
            ?.build()
            ?: throw IOException("No known endpoint for ${instanceId.value}")
        return onIo {
            probeClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    // 401/403 carries isAuthLost so the Companion screen can show
                    // "Re-pair" instead of a generic offline state.
                    throw httpFailure("GET /version", response.code)
                }
                parseProtocolOffer(response.body?.string())
                    ?: throw IOException("Desktop did not report a protocol version")
            }
        }
    }

    override suspend fun beginPairing(instanceId: InstanceId, host: String, port: Int): PairingOutcome {
        val request = Request.Builder()
            .url("http://$host:$port/pairing/begin")
            .post("{}".toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            .build()
        return runCatching {
            onIo {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        PairingOutcome.Success(parsePairingCodeHint(response.body?.string()))
                    } else {
                        PairingOutcome.Failure("Desktop returned HTTP ${response.code} for /pairing/begin")
                    }
                }
            }
        }.getOrElse { e ->
            Log.w(TAG, "beginPairing to $host:$port failed", e)
            PairingOutcome.Failure(e.describeForUi())
        }
    }

    override suspend fun confirmPairing(instanceId: InstanceId, code: String): PairingConfirmResult {
        val base = baseUrl(instanceId)
            ?: return PairingConfirmResult.Failure("No known address for this instance")
        return postPairingConfirm("$base/pairing/confirm", code, "confirmPairing for ${instanceId.value}")
    }

    override suspend fun confirmPairingAt(host: String, port: Int, code: String): PairingConfirmResult =
        postPairingConfirm("http://$host:$port/pairing/confirm", code, "confirmPairingAt $host:$port")

    private suspend fun postPairingConfirm(
        url: String,
        code: String,
        logContext: String,
    ): PairingConfirmResult {
        val body = JSONObject().put("code", code).toString()
        val request = Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            .build()
        return runCatching {
            onIo {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        // 403/404 on the link path means expired / already used;
                        // keep the status (and whitelisted error code) for the UI.
                        val errorCode = parsePairingErrorCode(runCatching { response.body?.string() }.getOrNull())
                        return@use PairingConfirmResult.Failure(
                            reason = "Desktop returned HTTP ${response.code} for /pairing/confirm",
                            statusCode = response.code,
                            errorCode = errorCode,
                        )
                    }
                    val bodyString = response.body?.string()
                        ?: return@use PairingConfirmResult.Failure("Empty response body from /pairing/confirm")
                    val json = JSONObject(bodyString)
                    // WIRE_CONTRACT.md: the bearer token arrives as "auth_token"
                    // in this response; the mobile client treats a confirm
                    // reply without one as a failed pairing.
                    val token = (if (json.has("auth_token")) json.getString("auth_token") else null)
                        ?: return@use PairingConfirmResult.Failure("Response missing auth_token field")
                    val version = if (json.has("protocol_version")) json.getString("protocol_version") else ProtocolVersion.CURRENT.value
                    val serverInstanceId = if (json.has("instance_id")) InstanceId(json.getString("instance_id")) else null
                    PairingConfirmResult.Success(
                        PairingConfirmation(
                            authToken = token,
                            protocolVersion = ProtocolVersion(version),
                            instanceId = serverInstanceId,
                        )
                    )
                }
            }
        }.getOrElse { e ->
            Log.w(TAG, "$logContext failed", e)
            PairingConfirmResult.Failure(e.describeForUi(), isNetworkError = true)
        }
    }

    override suspend fun revokePairing(instanceId: InstanceId) {
        // DELETE /pairing/{id} is bearer-authenticated like every other
        // post-pairing call (WIRE_CONTRACT.md) — the desktop 401s an
        // unauthenticated revoke, which used to leave its copy of the token
        // valid after the phone thought it had unpaired.
        val request = authedRequest(instanceId, "/pairing/${instanceId.value}")
            ?.delete()
            ?.build()
            ?: return
        runCatching { onIo { client.newCall(request).execute().close() } }
        connectionStateFlow(instanceId).value = CoordinatorConnectionState.DISCONNECTED
    }

    override suspend fun getStatus(instanceId: InstanceId): CoordinatorStatusInfo {
        val request = authedRequest(instanceId, "/coordinator/status")?.build()
            ?: throw IOException("No known endpoint for ${instanceId.value}")
        return onIo {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    // Auth failures must be distinguishable from "desktop is
                    // busy/erroring": the monitor maps them to Re-pair, while
                    // other codes stay a soft ERROR status.
                    if (response.code == HTTP_UNAUTHORIZED || response.code == HTTP_FORBIDDEN) {
                        throw httpFailure("GET /coordinator/status", response.code)
                    }
                    return@use CoordinatorStatusInfo(
                        CoordinatorStatus.ERROR,
                        "HTTP ${response.code}",
                    )
                }
                val json = JSONObject(response.body?.string() ?: "{}")
                val status = when (json.optString("status")) {
                    "running" -> CoordinatorStatus.RUNNING
                    "error" -> CoordinatorStatus.ERROR
                    else -> CoordinatorStatus.IDLE
                }
                val err = json.optString("error_message").takeIf { it.isNotBlank() }
                CoordinatorStatusInfo(status, err)
            }
        }
    }

    override suspend fun listRuns(instanceId: InstanceId): List<AgentRunSummary> {
        val request = authedRequest(instanceId, "/runs?limit=50")?.build()
            ?: throw IOException("No known endpoint for ${instanceId.value}")
        return onIo {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw httpFailure("GET /runs", response.code)
                }
                val json = JSONObject(response.body?.string() ?: "{}")
                val runsArray = json.optJSONArray("runs") ?: return@use emptyList()
                (0 until runsArray.length()).map { i ->
                    val run = runsArray.getJSONObject(i)
                    run.toAgentRunSummary()
                }
            }
        }
    }

    override suspend fun pollNotifications(instanceId: InstanceId, since: Long, waitMs: Long): NotificationsPage {
        val request = authedRequest(instanceId, "/notifications?since=$since&wait_ms=$waitMs")?.build()
            ?: throw IOException("No known endpoint for ${instanceId.value}")
        // Per-call read timeout (KMA-288): the shared client's default read
        // timeout (30 s) EQUALS the desktop's own long-poll clamp (30 s), so
        // a max-budget poll races the socket read and dies with
        // SocketTimeoutException before the server answers. Derive this
        // call's timeout from wait_ms plus a 5 s margin for connect /
        // headers / server handling so the socket always outlives the
        // server-side hold. waitMs == 0 is an ordinary poll — shared client
        // is fine.
        val callClient = if (waitMs > 0) {
            client.newBuilder()
                .readTimeout(waitMs + POLL_READ_TIMEOUT_MARGIN_MS, TimeUnit.MILLISECONDS)
                .build()
        } else {
            client
        }
        return onIo {
            callClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw httpFailure("GET /notifications", response.code)
                }
                val json = JSONObject(response.body?.string() ?: "{}")
                val events = json.optJSONArray("events")?.let { arr ->
                    (0 until arr.length()).map { i ->
                        val event = arr.getJSONObject(i)
                        CompanionNotificationEvent(
                            id = event.getLong("id"),
                            runId = event.getString("run_id"),
                            state = event.getString("state"),
                            reason = event.optString("reason"),
                            ts = event.getLong("ts"),
                        )
                    }
                } ?: emptyList()
                NotificationsPage(events = events, cursor = json.optLong("cursor", since))
            }
        }
    }

    override suspend fun getRunDetail(instanceId: InstanceId, runId: String): AgentRunDetail {
        val request = authedRequest(instanceId, "/runs/$runId")?.build()
            ?: throw IOException("No known endpoint for $instanceId")
        return onIo {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw httpFailure("GET /runs/$runId", response.code)
                val json = JSONObject(response.body?.string() ?: throw IOException("Empty run detail response"))
                val summary = json.getJSONObject("summary").toAgentRunSummary()
                val logTailArray = json.optJSONArray("log_tail")
                val logTail = logTailArray?.let { arr -> (0 until arr.length()).map { arr.getString(it) } } ?: emptyList()
                AgentRunDetail(
                    summary = summary,
                    currentStep = if (json.has("current_step")) json.getString("current_step") else null,
                    logTail = logTail,
                )
            }
        }
    }

    override suspend fun cancelRun(instanceId: InstanceId, runId: String) {
        val request = authedRequest(instanceId, "/runs/$runId/cancel")
            ?.post("{}".toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            ?.build()
            ?: throw IOException("No known endpoint for ${instanceId.value}")
        onIo {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw httpFailure("POST /runs/$runId/cancel", response.code)
                }
            }
        }
    }

    override suspend fun injectRunMessage(instanceId: InstanceId, runId: String, text: String): String {
        val body = JSONObject().put("text", text).toString()
        val request = authedRequest(instanceId, "/runs/$runId/messages")
            ?.post(body.toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            ?.build()
            ?: throw IOException("No known endpoint for ${instanceId.value}")
        return onIo {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw httpFailure("POST /runs/$runId/messages", response.code)
                }
                val json = JSONObject(response.body?.string() ?: "{}")
                json.optString("status", "accepted")
            }
        }
    }

    override suspend fun approveRun(instanceId: InstanceId, runId: String, workflowRunId: String) {
        val body = JSONObject().put("workflow_run_id", workflowRunId).toString()
        val request = authedRequest(instanceId, "/runs/$runId/approve")
            ?.post(body.toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            ?.build()
            ?: throw IOException("No known endpoint for ${instanceId.value}")
        onIo {
            client.newCall(request).execute().use { response ->
                // 200 = completed, 202 = still paused — both are success for
                // the phone (mirrors IDE approve / companion contract).
                if (response.code != 200 && response.code != 202) {
                    throw httpFailure("POST /runs/$runId/approve", response.code)
                }
            }
        }
    }

    override suspend fun rejectRun(instanceId: InstanceId, runId: String, workflowRunId: String) {
        val body = JSONObject().put("workflow_run_id", workflowRunId).toString()
        val request = authedRequest(instanceId, "/runs/$runId/reject")
            ?.post(body.toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            ?.build()
            ?: throw IOException("No known endpoint for ${instanceId.value}")
        onIo {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw httpFailure("POST /runs/$runId/reject", response.code)
                }
            }
        }
    }

    override suspend fun acceptRunEdits(
        instanceId: InstanceId,
        runId: String,
        request: ApplyEditsRequest,
    ): ApplyEditsResult {
        val httpRequest = authedRequest(instanceId, "/runs/$runId/edits/accept")
            ?.post(request.toJsonBody().toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            ?.build()
            ?: throw IOException("No known endpoint for ${instanceId.value}")
        return onIo {
            client.newCall(httpRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    throw httpFailure("POST /runs/$runId/edits/accept", response.code)
                }
                val json = JSONObject(response.body?.string() ?: "{}")
                ApplyEditsResult(
                    applied = json.stringList("applied"),
                    failed = json.stringList("failed"),
                )
            }
        }
    }

    override suspend fun rejectRunEdits(
        instanceId: InstanceId,
        runId: String,
        request: ApplyEditsRequest,
    ) {
        val httpRequest = authedRequest(instanceId, "/runs/$runId/edits/reject")
            ?.post(request.toJsonBody().toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            ?.build()
            ?: throw IOException("No known endpoint for ${instanceId.value}")
        onIo {
            client.newCall(httpRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    throw httpFailure("POST /runs/$runId/edits/reject", response.code)
                }
            }
        }
    }

    private fun JSONObject.toAgentRunSummary() = AgentRunSummary(
        runId = getString("run_id"),
        mode = when (optString("mode")) {
            "agent" -> AgentMode.AGENT
            "plan" -> AgentMode.PLAN
            "debug" -> AgentMode.DEBUG
            else -> AgentMode.ASK
        },
        startedAtEpochMillis = optLong("started_at", 0L),
        state = when (optString("state")) {
            "completed" -> AgentRunState.COMPLETED
            "failed" -> AgentRunState.FAILED
            // needs_you must never degrade to RUNNING (KMA-288) — the phone
            // would hide a blocked-on-user run behind an ordinary spinner.
            "needs_you" -> AgentRunState.NEEDS_YOU
            else -> AgentRunState.RUNNING
        },
        currentStep = optString("current_step").takeIf { it.isNotBlank() },
        reason = optString("reason").takeIf { it.isNotBlank() },
        branch = optString("branch").takeIf { it.isNotBlank() },
        pr = optJSONObject("pr")?.toRunPR(),
        workflowRunId = optString("workflow_run_id").takeIf { it.isNotBlank() },
    )

    private fun JSONObject.toRunPR() = RunPR(
        state = optString("state"),
        number = if (has("number") && !isNull("number")) getInt("number") else null,
        url = optString("url").takeIf { it.isNotBlank() },
        checksStatus = optString("checks_status").takeIf { it.isNotBlank() },
        checksUrl = optString("checks_url").takeIf { it.isNotBlank() },
    )

    private fun ApplyEditsRequest.toJsonBody(): String {
        val json = JSONObject()
        sessionId?.takeIf { it.isNotBlank() }?.let { json.put("session_id", it) }
        val editsArray = org.json.JSONArray()
        for (edit in edits) {
            editsArray.put(edit.toJson())
        }
        json.put("edits", editsArray)
        return json.toString()
    }

    private fun ProposedEdit.toJson(): JSONObject {
        val json = JSONObject()
            .put("path", path)
            .put("kind", kind)
            .put("after", after)
        if (before.isNotEmpty()) json.put("before", before)
        id?.takeIf { it.isNotBlank() }?.let { json.put("id", it) }
        summary?.takeIf { it.isNotBlank() }?.let { json.put("summary", it) }
        return json
    }

    private fun JSONObject.stringList(key: String): List<String> {
        val arr = optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).map { arr.getString(it) }
    }

    // One live chat socket per instance ("one logical stream per paired
    // instance" — WIRE_CONTRACT.md). Owned by observeRemoteChat's collector:
    // opened on collect, closed on cancel; sendRemoteChatMessage rides
    // whatever socket is currently open for that instance.
    private val chatSockets = mutableMapOf<String, WebSocket>()

    /** Test hook: how many chat sockets this client currently holds open. */
    internal fun openChatSocketCount(): Int = synchronized(chatSockets) { chatSockets.size }

    override fun observeRemoteChat(instanceId: InstanceId): Flow<RemoteChatMessage> = callbackFlow {
        val request = authedRequest(instanceId, "/chat/stream")?.build()
        if (request == null) {
            // No known endpoint (unpaired / no stored host) — surface as
            // DISCONNECTED and end the stream rather than throwing.
            connectionStateFlow(instanceId).value = CoordinatorConnectionState.DISCONNECTED
            close()
            return@callbackFlow
        }
        connectionStateFlow(instanceId).value = CoordinatorConnectionState.CONNECTING

        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                connectionStateFlow(instanceId).value = CoordinatorConnectionState.CONNECTED
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = runCatching {
                    val json = JSONObject(text)
                    RemoteChatMessage(
                        id = json.getString("id"),
                        fromUser = json.optBoolean("from_user", false),
                        text = json.getString("text"),
                        sentAtEpochMillis = json.optLong("sent_at", System.currentTimeMillis()),
                    )
                }.getOrNull() ?: return // tolerate unknown frames per protocol §2.3
                trySend(message)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // The upgrade can be rejected with 401/403 when the token is
                // gone; that is not a drop to retry, it is a re-pair.
                val code = response?.code
                connectionStateFlow(instanceId).value =
                    if (code == HTTP_UNAUTHORIZED || code == HTTP_FORBIDDEN) {
                        CoordinatorConnectionState.AUTH_LOST
                    } else {
                        CoordinatorConnectionState.DISCONNECTED
                    }
                close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                connectionStateFlow(instanceId).value = CoordinatorConnectionState.DISCONNECTED
                close()
            }
        })
        synchronized(chatSockets) { chatSockets[instanceId.value] = socket }

        awaitClose {
            synchronized(chatSockets) {
                if (chatSockets[instanceId.value] === socket) chatSockets.remove(instanceId.value)
            }
            socket.close(NORMAL_CLOSURE, null)
        }
    }

    override suspend fun sendRemoteChatMessage(instanceId: InstanceId, text: String) {
        val socket = synchronized(chatSockets) { chatSockets[instanceId.value] }
            ?: throw IOException("No open chat stream for ${instanceId.value}")
        val payload = JSONObject().put("text", text).toString()
        if (!socket.send(payload)) {
            // send() returns false when the socket is closing/closed or its
            // outbound buffer is unavailable — surface it so the caller can
            // keep the draft and show the disconnected state (PRD §6.4:
            // never silently drop a message).
            throw IOException("Chat stream to ${instanceId.value} is not writable")
        }
    }

    override suspend fun registerAsNode(instanceId: InstanceId, payload: NodeRegisterPayload) {
        val body = JSONObject()
            .put("node_id", payload.nodeId)
            .put("display_name", payload.displayName)
            .put("api_base", payload.apiBase)
            .put("models", org.json.JSONArray(payload.models))
            .put("available", payload.available)
            .put("data_plane_token", payload.dataPlaneToken)
            .put("register_nonce", payload.registerNonce)
        payload.contextLength?.let { body.put("context_length", it) }
        payload.approxTokensPerSec?.let { body.put("approx_tokens_per_sec", it) }
        payload.batteryPct?.let { body.put("battery_pct", it) }
        payload.charging?.let { body.put("charging", it) }
        val request = authedRequest(instanceId, "/node/register")
            ?.post(body.toString().toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            ?.build()
            ?: throw IOException("No endpoint for ${instanceId.value}")
        onIo {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw httpFailure("POST /node/register", response.code)
                }
            }
        }
    }

    override suspend fun nodeHeartbeat(
        instanceId: InstanceId,
        nodeId: String,
        load: Double,
        available: Boolean,
        models: List<String>?,
    ) {
        val body = JSONObject()
            .put("node_id", nodeId)
            .put("load", load)
            .put("available", available)
        if (models != null) body.put("models", org.json.JSONArray(models))
        val request = authedRequest(instanceId, "/node/heartbeat")
            ?.post(body.toString().toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            ?.build()
            ?: throw IOException("No endpoint for ${instanceId.value}")
        onIo {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw httpFailure("POST /node/heartbeat", response.code)
                }
            }
        }
    }

    override suspend fun unregisterAsNode(instanceId: InstanceId, nodeId: String) {
        val body = JSONObject().put("node_id", nodeId).toString()
        val request = authedRequest(instanceId, "/node/register")
            ?.delete(body.toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            ?.build()
            ?: return
        onIo {
            client.newCall(request).execute().use { /* best-effort */ }
        }
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000

        /** Slack added on top of a long-poll's wait_ms when deriving the
         * per-call read timeout (see [pollNotifications]). */
        const val POLL_READ_TIMEOUT_MARGIN_MS = 5_000L
    }
}

/** Not currently used by [OkHttpCoordinatorApi] but reserved for pairing-code UUID generation on the UI side. */
internal fun newClientNonce(): String = UUID.randomUUID().toString()
