package com.xdutsuay.chidori.coordinator.media

import com.xdutsuay.chidori.coordinator.model.ProtocolCompatibility
import com.xdutsuay.chidori.coordinator.model.ProtocolOffer
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import com.xdutsuay.chidori.coordinator.model.protocolCompatibility

/**
 * Pure capability gate for desktop -> phone screen viewing, derived only from
 * the existing `GET /version` [ProtocolOffer] — no new wire fields and no live
 * `/screen/frame` call (COMPANION-FEATURE-GAPS.md §3.2 / §3.4 items 1-2).
 *
 * A 1.2.0 desktop does not advertise screen support, so we must never probe
 * `/screen/frame` against it (that would produce 404 storms). The first MINOR
 * version that carries the screen media plane is 1.3.0 per §3.
 */
val DESKTOP_SCREEN_MIN_PROTOCOL_VERSION = ProtocolVersion("1.3.0")

/** Honest capability state; [REQUIRES_DESKTOP_UPDATE] maps to the viewer's update message. */
enum class DesktopScreenCapability {
    /** No offer received yet (offline or not probed): do not call the endpoint. */
    UNKNOWN,

    /** Desktop advertises screen support and a protocol version we can speak. */
    SUPPORTED,

    /** Desktop advertised only 1.2.0 or older: "Requires chidori desktop update". */
    REQUIRES_DESKTOP_UPDATE,

    /** Desktop advertises screen support but not our protocol version: app update required. */
    REQUIRES_APP_UPDATE,
}

/** Comparable semver triple; null for malformed/unparseable protocol versions. */
data class DesktopScreenSemver(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<DesktopScreenSemver> {
    override fun compareTo(other: DesktopScreenSemver): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
}

private val SEMVER = Regex("""(\d+)\.(\d+)\.(\d+)""")

fun parseDesktopScreenSemver(version: ProtocolVersion): DesktopScreenSemver? {
    val match = SEMVER.matchEntire(version.value.trim()) ?: return null
    return DesktopScreenSemver(
        major = match.groupValues[1].toIntOrNull() ?: return null,
        minor = match.groupValues[2].toIntOrNull() ?: return null,
        patch = match.groupValues[3].toIntOrNull() ?: return null,
    )
}

/**
 * Conservative gate: SUPPORTED only when the strongest version the desktop
 * advertises is at least [minimumVersion] AND either it explicitly lists a
 * version compatible with [client] or (older desktop with `supported` absent)
 * its `recommended` is in the same major family as [client].
 *
 * An unparseable offer or null offer is never treated as support.
 */
fun desktopScreenCapability(
    offer: ProtocolOffer?,
    minimumVersion: ProtocolVersion = DESKTOP_SCREEN_MIN_PROTOCOL_VERSION,
    client: ProtocolVersion = ProtocolVersion.CURRENT,
): DesktopScreenCapability {
    if (offer == null) return DesktopScreenCapability.UNKNOWN
    val minimum = parseDesktopScreenSemver(minimumVersion) ?: return DesktopScreenCapability.UNKNOWN
    val clientSemver = parseDesktopScreenSemver(client) ?: return DesktopScreenCapability.UNKNOWN
    val advertised = (listOf(offer.recommended) + offer.supported).mapNotNull(::parseDesktopScreenSemver)
    if (advertised.isEmpty() || advertised.max() < minimum) {
        return DesktopScreenCapability.REQUIRES_DESKTOP_UPDATE
    }
    val clientListed = protocolCompatibility(offer, client) == ProtocolCompatibility.SUPPORTED
    val gracefulMajorMatch = offer.supported.isEmpty() &&
        parseDesktopScreenSemver(offer.recommended)?.major == clientSemver.major
    return if (clientListed || gracefulMajorMatch) {
        DesktopScreenCapability.SUPPORTED
    } else {
        DesktopScreenCapability.REQUIRES_APP_UPDATE
    }
}

/**
 * Final pre-flight gate before a frame request may be issued. The caller must
 * also hold an active foreground [DesktopScreenLease]; this check prevents any
 * call to `/screen/frame` against an unadvertising desktop or in background.
 */
fun canRequestDesktopScreenFrame(
    capability: DesktopScreenCapability,
    isForeground: Boolean,
    leaseAllowsFrame: Boolean,
): Boolean = capability == DesktopScreenCapability.SUPPORTED && isForeground && leaseAllowsFrame
