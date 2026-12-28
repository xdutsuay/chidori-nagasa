package com.xdutsuay.chidori.coordinator.media

/**
 * Pure lease + frame-budget rules for desktop -> phone screen viewing
 * (docs/plans/COMPANION-FEATURE-GAPS.md §3.2 / §3.4 item 2).
 *
 * Nothing here touches Android, Compose, coroutines or the network: every
 * decision is driven by an injected clock so battery/lifecycle rules can be
 * proven in plain JVM unit tests before any real desktop bytes exist.
 */

/** No user interaction for this long ends the viewing lease. */
const val DESKTOP_SCREEN_IDLE_TIMEOUT_MILLIS = 30_000L

/** Absolute viewing ceiling, no matter how often the user interacts. */
const val DESKTOP_SCREEN_HARD_EXPIRY_MILLIS = 5L * 60_000L

/** Hard cap on the long edge of a decoded frame (never upscale). */
const val DESKTOP_SCREEN_MAX_EDGE_PX = 1280

/** Recommended default long edge (§3.1 Stage A). */
const val DESKTOP_SCREEN_DEFAULT_MAX_EDGE_PX = 960

/** Hard cap on a single JPEG frame. */
const val DESKTOP_SCREEN_MAX_FRAME_BYTES = 250 * 1024

/** JPEG quality floor / ceiling / default from §3.2. */
const val DESKTOP_SCREEN_MIN_QUALITY = 65
const val DESKTOP_SCREEN_MAX_QUALITY = 80
const val DESKTOP_SCREEN_DEFAULT_QUALITY = 75

/** Default and hard-cap frame rates from §3.2. */
const val DESKTOP_SCREEN_DEFAULT_FPS = 2
const val DESKTOP_SCREEN_MAX_FPS = 5

/**
 * Bounded request/acceptance budget for one desktop screen viewer.
 * Construction rejects values beyond the §3.2 caps; use [clamped] when
 * normalising values coming from a caller or a future desktop hint.
 */
data class DesktopScreenBudget(
    val maxEdgePx: Int = DESKTOP_SCREEN_DEFAULT_MAX_EDGE_PX,
    val maxFrameBytes: Int = DESKTOP_SCREEN_MAX_FRAME_BYTES,
    val quality: Int = DESKTOP_SCREEN_DEFAULT_QUALITY,
    val fps: Int = DESKTOP_SCREEN_DEFAULT_FPS,
) {
    init {
        require(maxEdgePx in 1..DESKTOP_SCREEN_MAX_EDGE_PX) {
            "maxEdgePx must be in 1..$DESKTOP_SCREEN_MAX_EDGE_PX"
        }
        require(maxFrameBytes in 1..DESKTOP_SCREEN_MAX_FRAME_BYTES) {
            "maxFrameBytes must be in 1..$DESKTOP_SCREEN_MAX_FRAME_BYTES"
        }
        require(quality in DESKTOP_SCREEN_MIN_QUALITY..DESKTOP_SCREEN_MAX_QUALITY) {
            "quality must be in $DESKTOP_SCREEN_MIN_QUALITY..$DESKTOP_SCREEN_MAX_QUALITY"
        }
        require(fps in 1..DESKTOP_SCREEN_MAX_FPS) {
            "fps must be in 1..$DESKTOP_SCREEN_MAX_FPS"
        }
    }

    /** Minimum spacing between frame requests for [fps]. */
    val frameIntervalMillis: Long get() = 1_000L / fps

    val idleTimeoutMillis: Long get() = DESKTOP_SCREEN_IDLE_TIMEOUT_MILLIS
    val hardExpiryMillis: Long get() = DESKTOP_SCREEN_HARD_EXPIRY_MILLIS

    companion object {
        /** Clamp untrusted caller values into the non-negotiable §3.2 budget. */
        fun clamped(
            maxEdgePx: Int = DESKTOP_SCREEN_DEFAULT_MAX_EDGE_PX,
            maxFrameBytes: Int = DESKTOP_SCREEN_MAX_FRAME_BYTES,
            quality: Int = DESKTOP_SCREEN_DEFAULT_QUALITY,
            fps: Int = DESKTOP_SCREEN_DEFAULT_FPS,
        ): DesktopScreenBudget = DesktopScreenBudget(
            maxEdgePx = maxEdgePx.coerceIn(1, DESKTOP_SCREEN_MAX_EDGE_PX),
            maxFrameBytes = maxFrameBytes.coerceIn(1, DESKTOP_SCREEN_MAX_FRAME_BYTES),
            quality = quality.coerceIn(DESKTOP_SCREEN_MIN_QUALITY, DESKTOP_SCREEN_MAX_QUALITY),
            fps = fps.coerceIn(1, DESKTOP_SCREEN_MAX_FPS),
        )
    }
}

/** Metadata carried alongside a JPEG frame (no pixel payload in pure logic). */
data class DesktopScreenFrameMeta(
    val width: Int,
    val height: Int,
    val byteCount: Int,
    val capturedAtEpochMillis: Long = 0L,
    val sequence: Long = 0L,
)

/** Pure acceptance decision for one incoming frame. */
enum class DesktopScreenFrameDecision {
    ACCEPT,
    INVALID_DIMENSIONS,
    DIMENSIONS_EXCEED_EDGE,
    TOO_LARGE,
    /** Source failed or returned a non-frame result (budget slot still freed). */
    ERROR,
}

/**
 * Enforce §3.2 caps on a frame before it is decoded or rendered.
 * [now], when non-null, additionally rejects frames captured more than
 * [maxAgeMillis] ago or stamped in the future.
 */
fun checkDesktopScreenFrame(
    meta: DesktopScreenFrameMeta,
    budget: DesktopScreenBudget = DesktopScreenBudget(),
    now: Long? = null,
    maxAgeMillis: Long = DESKTOP_SCREEN_IDLE_TIMEOUT_MILLIS,
): DesktopScreenFrameDecision = when {
    meta.width <= 0 || meta.height <= 0 || meta.byteCount <= 0 -> DesktopScreenFrameDecision.INVALID_DIMENSIONS
    maxOf(meta.width, meta.height) > budget.maxEdgePx -> DesktopScreenFrameDecision.DIMENSIONS_EXCEED_EDGE
    meta.byteCount > budget.maxFrameBytes -> DesktopScreenFrameDecision.TOO_LARGE
    now != null && (meta.capturedAtEpochMillis > now || now - meta.capturedAtEpochMillis > maxAgeMillis) ->
        DesktopScreenFrameDecision.ERROR
    else -> DesktopScreenFrameDecision.ACCEPT
}

enum class DesktopScreenLeaseState {
    /** No active viewing session (initial, or after a close was acknowledged). */
    IDLE,
    ACTIVE,
    CLOSED,
}

/** Why an active viewing lease ended; drives the viewer's honest close message. */
enum class DesktopScreenLeaseCloseReason {
    USER_STOP,
    IDLE_TIMEOUT,
    HARD_EXPIRY,
    BACKGROUND,
    DISCONNECT,
    CAPABILITY_UNAVAILABLE,
}

data class DesktopScreenLeaseSnapshot(
    val state: DesktopScreenLeaseState = DesktopScreenLeaseState.IDLE,
    val startedAtEpochMillis: Long? = null,
    val lastInteractionAtEpochMillis: Long? = null,
    val closeReason: DesktopScreenLeaseCloseReason? = null,
    val frameInFlight: Boolean = false,
    val framesAccepted: Int = 0,
    val framesDropped: Int = 0,
    val lastFrameRequestedAtEpochMillis: Long? = null,
) {
    val isActive: Boolean get() = state == DesktopScreenLeaseState.ACTIVE
    val idleClosesAtEpochMillis: Long?
        get() = lastInteractionAtEpochMillis?.plus(DESKTOP_SCREEN_IDLE_TIMEOUT_MILLIS)
    val hardExpiresAtEpochMillis: Long?
        get() = startedAtEpochMillis?.plus(DESKTOP_SCREEN_HARD_EXPIRY_MILLIS)
}

/**
 * Foreground-only, explicitly started viewing lease with at most one frame in
 * flight (§3.2). Frame arrival is deliberately NOT an interaction: otherwise a
 * live source would keep the 30 s idle timer alive forever.
 *
 * Not thread-safe; drive from the viewer's main/coroutine scope.
 */
class DesktopScreenLease(
    private val budget: DesktopScreenBudget = DesktopScreenBudget(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val isForeground: () -> Boolean = { true },
) {
    private var current = DesktopScreenLeaseSnapshot()

    /** Current state; also applies any idle/hard/foreground expiry at [now]. */
    fun snapshot(now: Long = clock()): DesktopScreenLeaseSnapshot {
        check(now)
        return current
    }

    /** Explicit user start. Refused while backgrounded or already active. */
    fun start(now: Long = clock()): Boolean {
        if (!isForeground() || current.isActive) return false
        current = DesktopScreenLeaseSnapshot(
            state = DesktopScreenLeaseState.ACTIVE,
            startedAtEpochMillis = now,
            lastInteractionAtEpochMillis = now,
        )
        return true
    }

    /** Explicit user Stop (or stop sent to the desktop). */
    fun stop(now: Long = clock()): DesktopScreenLeaseCloseReason? = close(now, DesktopScreenLeaseCloseReason.USER_STOP)

    /** Backgrounding the app immediately terminates the lease (no FGS/WakeLock). */
    fun onBackground(now: Long = clock()): DesktopScreenLeaseCloseReason? =
        close(now, DesktopScreenLeaseCloseReason.BACKGROUND)

    /** Desktop went away or refused to keep serving frames. */
    fun onDisconnect(now: Long = clock()): DesktopScreenLeaseCloseReason? =
        close(now, DesktopScreenLeaseCloseReason.DISCONNECT)

    /** Capability probe no longer advertises screen support. */
    fun onCapabilityUnavailable(now: Long = clock()): DesktopScreenLeaseCloseReason? =
        close(now, DesktopScreenLeaseCloseReason.CAPABILITY_UNAVAILABLE)

    /** User tap/gesture: refreshes the 30 s idle window, never the 5 min cap. */
    fun onInteraction(now: Long = clock()): DesktopScreenLeaseCloseReason? {
        val reason = check(now)
        if (reason != null) return reason
        current = current.copy(lastInteractionAtEpochMillis = now)
        return null
    }

    /**
     * Apply idle timeout, hard expiry and foreground gate. Returns the close
     * reason on the tick that ends an active lease, null otherwise.
     */
    fun check(now: Long = clock()): DesktopScreenLeaseCloseReason? {
        // Only report the reason on the tick that closes an active lease;
        // subsequent ticks are idempotent (the host reads closeReason from the snapshot).
        if (!current.isActive) return null
        val reason: DesktopScreenLeaseCloseReason? = when {
            !isForeground() -> DesktopScreenLeaseCloseReason.BACKGROUND
            now - (current.startedAtEpochMillis ?: now) >= budget.hardExpiryMillis ->
                DesktopScreenLeaseCloseReason.HARD_EXPIRY
            now - (current.lastInteractionAtEpochMillis ?: now) >= budget.idleTimeoutMillis ->
                DesktopScreenLeaseCloseReason.IDLE_TIMEOUT
            else -> null
        }
        if (reason != null) {
            current = current.copy(
                state = DesktopScreenLeaseState.CLOSED,
                closeReason = reason,
                frameInFlight = false,
            )
        }
        return reason
    }

    /**
     * Reserve the single in-flight frame slot if the lease is active,
     * foregrounded, no frame is pending and the fps interval has elapsed.
     */
    fun beginFrame(now: Long = clock()): Boolean {
        if (check(now) != null || current.frameInFlight) return false
        val last = current.lastFrameRequestedAtEpochMillis
        if (last != null && now - last < budget.frameIntervalMillis) return false
        current = current.copy(frameInFlight = true, lastFrameRequestedAtEpochMillis = now)
        return true
    }

    /** Release the in-flight slot and record whether the frame fit the budget. */
    fun endFrame(decision: DesktopScreenFrameDecision = DesktopScreenFrameDecision.ACCEPT): Boolean {
        if (!current.frameInFlight) return false
        val accepted = decision == DesktopScreenFrameDecision.ACCEPT
        current = current.copy(
            frameInFlight = false,
            framesAccepted = current.framesAccepted + if (accepted) 1 else 0,
            framesDropped = current.framesDropped + if (accepted) 0 else 1,
        )
        return true
    }

    /** How long until the next frame request is legal (0 when not active). */
    fun millisUntilNextFrame(now: Long = clock()): Long {
        if (!current.isActive) return 0L
        val last = current.lastFrameRequestedAtEpochMillis ?: return 0L
        return (last + budget.frameIntervalMillis - now).coerceAtLeast(0L)
    }

    /** Reset back to [DesktopScreenLeaseState.IDLE] after the host dismissed the viewer. */
    fun reset() {
        current = DesktopScreenLeaseSnapshot()
    }

    private fun close(now: Long, reason: DesktopScreenLeaseCloseReason): DesktopScreenLeaseCloseReason? {
        if (!current.isActive) return null
        check(now)
        if (!current.isActive) return current.closeReason
        current = current.copy(
            state = DesktopScreenLeaseState.CLOSED,
            closeReason = reason,
            frameInFlight = false,
        )
        return reason
    }
}
