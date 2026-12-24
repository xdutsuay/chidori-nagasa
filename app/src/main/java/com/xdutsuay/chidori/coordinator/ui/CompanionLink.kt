package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.ProtocolCompatibility
import com.xdutsuay.chidori.coordinator.model.ProtocolOffer
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import com.xdutsuay.chidori.coordinator.model.protocolCompatibility

/**
 * UI-level connection state for one paired desktop on the Companion screen.
 *
 * Nothing here goes over the wire: it is derived from discovery, pairing
 * actions and lightweight `/version` probes so the screen shows one honest
 * state instead of several independent flags.
 */
enum class CompanionLinkState {
    /** Discovery is running and nothing is paired yet. */
    DISCOVERING,

    /** Paired, but the desktop isn't reachable (or hasn't been probed yet). */
    DISCONNECTED,

    /** A pairing handshake is in flight. */
    PAIRING,

    /** The last probe (or monitor poll) reached the desktop. */
    CONNECTED,

    /** Probes are failing, but we haven't given up yet. */
    RECONNECTING,

    /** Repeated probe failure. */
    ERROR,

    /**
     * The desktop answered 401/403: the token expired or the pairing was
     * revoked. Retrying cannot help; the only action is Re-pair (protocol §2.2).
     */
    AUTH_LOST,

    /**
     * The desktop answered /version but doesn't speak our protocol (protocol
     * §2.3): show "update required", never pretend it's a network problem.
     */
    UPDATE_REQUIRED,
}

data class CompanionLinkInfo(
    val state: CompanionLinkState = CompanionLinkState.DISCONNECTED,
    val detail: String? = null,
    val consecutiveFailures: Int = 0,
    val lastCheckedAtEpochMillis: Long? = null,
)

/** Probe failures in a row before the link is shown as ERROR, not RECONNECTING. */
internal const val LINK_ERROR_AFTER_FAILURES = 3

/** 401/403 is not a network blip: say what the user has to do. */
internal const val AUTH_LOST_DETAIL =
    "Pairing expired or was revoked by the desktop. Re-pair to reconnect."

internal fun linkAfterProbeSuccess(now: Long): CompanionLinkInfo =
    CompanionLinkInfo(
        state = CompanionLinkState.CONNECTED,
        detail = null,
        consecutiveFailures = 0,
        lastCheckedAtEpochMillis = now,
    )

internal fun linkAfterProbeFailure(
    previous: CompanionLinkInfo?,
    detail: String?,
    now: Long,
    errorAfter: Int = LINK_ERROR_AFTER_FAILURES,
    authLost: Boolean = false,
): CompanionLinkInfo {
    val failures = (previous?.consecutiveFailures ?: 0) + 1
    return CompanionLinkInfo(
        state = when {
            // 401/403 is terminal until the user re-pairs: never show it as
            // an ordinary retry state (protocol §2.2 revocation semantics).
            authLost -> CompanionLinkState.AUTH_LOST
            failures >= errorAfter -> CompanionLinkState.ERROR
            else -> CompanionLinkState.RECONNECTING
        },
        detail = detail,
        consecutiveFailures = failures,
        lastCheckedAtEpochMillis = now,
    )
}

/** The desktop answered, but its protocol versions don't include ours. */
internal fun linkWithVersionMismatch(previous: CompanionLinkInfo?, detail: String, now: Long): CompanionLinkInfo =
    CompanionLinkInfo(
        state = CompanionLinkState.UPDATE_REQUIRED,
        detail = detail,
        consecutiveFailures = previous?.consecutiveFailures ?: 0,
        lastCheckedAtEpochMillis = now,
    )

/**
 * One-line state for the Companion summary card. Pairing wins over probe
 * results (the row being paired isn't the one being reported on), then any
 * live link, then in-between retries, then hard errors, then "nothing paired
 * yet" (discovery is the only thing running).
 */
internal fun summarizeCompanionLink(
    pairingInProgress: Boolean,
    pairedCount: Int,
    links: Collection<CompanionLinkInfo>,
): CompanionLinkState = when {
    pairingInProgress -> CompanionLinkState.PAIRING
    // Auth loss is the most urgent thing to surface: it needs a user action,
    // while "connected" may belong to a different desktop in a multi-pair set.
    links.any { it.state == CompanionLinkState.AUTH_LOST } -> CompanionLinkState.AUTH_LOST
    links.any { it.state == CompanionLinkState.CONNECTED } -> CompanionLinkState.CONNECTED
    links.any { it.state == CompanionLinkState.UPDATE_REQUIRED } -> CompanionLinkState.UPDATE_REQUIRED
    links.any { it.state == CompanionLinkState.RECONNECTING } -> CompanionLinkState.RECONNECTING
    links.any { it.state == CompanionLinkState.ERROR } -> CompanionLinkState.ERROR
    pairedCount > 0 -> CompanionLinkState.DISCONNECTED
    else -> CompanionLinkState.DISCOVERING
}

/**
 * Non-null when the desktop's advertised versions don't include the one this
 * app speaks (protocol §2.3: show "update required", never fail silently).
 * An empty `supported` list means an older desktop that only sent
 * `recommended`; don't claim a mismatch we can't prove.
 */
internal fun protocolUpdateDetail(offer: ProtocolOffer, client: ProtocolVersion = ProtocolVersion.CURRENT): String? {
    if (protocolCompatibility(offer, client) != ProtocolCompatibility.UNSUPPORTED) return null
    return unsupportedVersionDetail(offer.recommended, client) +
        " Desktop supports ${offer.supported.joinToString { it.value }}."
}

/**
 * "Update required" text when negotiation already told us the desktop's
 * version (e.g. from `CoordinatorApi.negotiateProtocolVersion`) but not its
 * full supported list.
 */
internal fun unsupportedVersionDetail(
    serverVersion: ProtocolVersion?,
    client: ProtocolVersion = ProtocolVersion.CURRENT,
): String {
    val server = serverVersion?.value?.takeIf { it.isNotBlank() }
    return if (server != null) {
        "Update required: this app speaks protocol ${client.value}, but the desktop uses $server."
    } else {
        "Update required: this app speaks protocol ${client.value}, which this desktop doesn't offer."
    }
}

/**
 * Pairing failure text: keep the transport detail (it names the actual
 * exception/HTTP code) and add an actionable hint for the common cases.
 * Shown in the pairing-failed dialog, so it stays short and never includes
 * tokens or request bodies.
 */
internal fun pairingFailureText(displayName: String, detail: String?): String {
    val head = "Could not reach $displayName."
    if (detail.isNullOrBlank()) {
        return "$head Check that chidori desktop is running with the Companion listener on, " +
            "and that both devices are on the same network."
    }
    return "$head $detail ${pairingFailureHint(detail)}"
}

internal fun pairingFailureHint(detail: String): String = when {
    detail.contains("HTTP 404") ->
        "Nothing answered at that companion port. Use the companion port (default 8027), not the IDE port (8080)."
    detail.contains("HTTP 401") || detail.contains("HTTP 403") ->
        "The desktop refused the request. Check its Companion settings."
    detail.contains("HTTP 5") ->
        "The desktop companion listener returned an error. Check chidori desktop."
    detail.contains("CLEARTEXT", ignoreCase = true) ->
        "Android blocked the cleartext HTTP request. Check the app's network configuration."
    detail.contains("timeout", ignoreCase = true) ->
        "The desktop didn't answer in time. Check the address and that the companion port is reachable."
    else ->
        "Check that the desktop is on the same network and the address is correct."
}

/** Code-entry feedback: a wrong/expired code keeps the dialog open for a retry. */
internal fun pairingCodeFailureText(detail: String?): String = when {
    detail.isNullOrBlank() -> "Pairing code didn't match. Try again from the desktop app."
    detail.contains("HTTP 403") ->
        "That code didn't match or has expired. Check the code on the desktop and try again."
    detail.contains("HTTP 404") ->
        "The desktop no longer has a pairing in progress. Start pairing again."
    else -> detail
}
