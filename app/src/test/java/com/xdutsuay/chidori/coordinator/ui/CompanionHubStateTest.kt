package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic coverage for the M3 hub/detail: relative-age buckets, durable
 * metadata selection, one desktop's effective chip state and the aggregate
 * counts (MULTI-DESKTOP-COMPANION-PLAN §2.2–§2.7).
 */
class CompanionHubStateTest {

    private fun desktop(
        id: String,
        pairedAt: Long = 0L,
        lastSeen: Long? = null,
        lastConnected: Long? = null,
        version: String? = null,
        lastUsed: Long? = null,
        pairingState: PairingState = PairingState.PAIRED,
    ) = PairedInstance(
        instanceId = InstanceId(id),
        displayName = id,
        lastKnownHost = "192.168.1.10",
        lastKnownPort = 8027,
        pairingState = pairingState,
        pairedAtEpochMillis = pairedAt,
        lastSeenAtEpochMillis = lastSeen,
        lastConnectedAtEpochMillis = lastConnected,
        lastProtocolVersion = version,
        lastUsedAtEpochMillis = lastUsed,
    )

    @Test
    fun `relative age buckets seconds minutes hours and days`() {
        val now = 10_000_000_000L
        assertNull(relativeAge(now, null))
        assertNull(relativeAge(now, 0L))
        assertEquals(RelativeAge.JustNow, relativeAge(now, now - 30_000L))
        assertEquals(RelativeAge.Minutes(5), relativeAge(now, now - 5 * 60_000L))
        assertEquals(RelativeAge.Minutes(59), relativeAge(now, now - 59 * 60_000L))
        assertEquals(RelativeAge.Hours(2), relativeAge(now, now - 2 * 3_600_000L))
        assertEquals(RelativeAge.Hours(23), relativeAge(now, now - 23 * 3_600_000L))
        assertEquals(RelativeAge.Days(3), relativeAge(now, now - 3 * 86_400_000L))
    }

    @Test
    fun `a future stamp reads as just now instead of a negative age`() {
        assertEquals(RelativeAge.JustNow, relativeAge(nowEpochMillis = 1_000L, thenEpochMillis = 5_000L))
    }

    @Test
    fun `metadata hides last seen when it is not newer than last connected`() {
        // markConnected writes both stamps; showing both would be noise.
        val same = desktop("a", lastSeen = 1_000L, lastConnected = 1_000L)
        val metadata = desktopMetadata(same, nowEpochMillis = 1_000L + 120_000L)
        assertNull(metadata.lastSeen)
        assertEquals(RelativeAge.Minutes(2), metadata.lastConnected)

        // A probe after the last connection makes last-seen the fresher fact.
        val probed = desktop("a", lastSeen = 1_000_000L, lastConnected = 1_000L)
        val fresher = desktopMetadata(probed, nowEpochMillis = 1_000_000L + 60_000L)
        assertEquals(RelativeAge.Minutes(1), fresher.lastSeen)
        assertEquals(RelativeAge.Minutes(17), fresher.lastConnected)
    }

    @Test
    fun `metadata carries a non-blank protocol version only`() {
        assertNull(desktopMetadata(desktop("a", version = " "), 1L).protocolVersion)
        assertEquals("1.2.0", desktopMetadata(desktop("a", version = "1.2.0"), 1L).protocolVersion)
        assertTrue(desktopMetadata(desktop("a"), 1L).isEmpty)
    }

    @Test
    fun `pairing wins over every other chip state`() {
        val row = desktopRowState(
            desktop("a", pairingState = PairingState.REQUIRES_REPAIR),
            link = CompanionLinkInfo(state = CompanionLinkState.AUTH_LOST),
            isPairing = true,
        )
        assertEquals(CompanionLinkState.PAIRING, row.state)
        assertFalse(row.canReconnect)
    }

    @Test
    fun `a requires-repair record reads as auth lost and needs repair`() {
        val row = desktopRowState(
            desktop("a", pairingState = PairingState.REQUIRES_REPAIR),
            link = null,
            isPairing = false,
        )
        assertEquals(CompanionLinkState.AUTH_LOST, row.state)
        assertTrue(row.needsRepair)
        assertTrue(row.requiresRepairRecord)
        assertFalse(row.canReconnect)
        assertFalse(row.hasProbe)
    }

    @Test
    fun `reconnect is offered only for paired rows that are not connected or terminal`() {
        val paired = desktop("a")
        assertTrue(desktopRowState(paired, null, false).canReconnect)
        assertFalse(
            desktopRowState(paired, CompanionLinkInfo(state = CompanionLinkState.CONNECTED), false)
                .canReconnect
        )
        assertFalse(
            desktopRowState(paired, CompanionLinkInfo(state = CompanionLinkState.AUTH_LOST), false)
                .canReconnect
        )
        assertFalse(
            desktopRowState(paired, CompanionLinkInfo(state = CompanionLinkState.UPDATE_REQUIRED), false)
                .canReconnect
        )
        assertFalse(
            desktopRowState(
                paired.copy(pairingState = PairingState.PAIRING_IN_PROGRESS),
                null,
                false,
            ).canReconnect
        )
    }

    @Test
    fun `counts summarize mixed links honestly`() {
        val desktops = listOf(
            desktop("connected"),
            desktop("lost"),
            desktop("retrying"),
            desktop("never"),
            desktop("update"),
        )
        val links = mapOf(
            "connected" to CompanionLinkInfo(state = CompanionLinkState.CONNECTED),
            "lost" to CompanionLinkInfo(state = CompanionLinkState.AUTH_LOST),
            "retrying" to CompanionLinkInfo(
                state = CompanionLinkState.RECONNECTING,
                consecutiveFailures = 2,
            ),
            "update" to CompanionLinkInfo(state = CompanionLinkState.UPDATE_REQUIRED),
        )

        val counts = desktopCounts(desktops, links)

        assertEquals(5, counts.total)
        assertEquals(1, counts.online)
        assertEquals(1, counts.needsRepair)
        assertEquals(1, counts.reconnecting)
        assertEquals(1, counts.updateRequired)
        assertEquals(1, counts.unchecked)
        assertEquals(0, counts.offline)
    }

    @Test
    fun `a pairing row counts as pairing not unchecked`() {
        val counts = desktopCounts(
            paired = listOf(desktop("a")),
            links = emptyMap(),
            pairingInProgressFor = InstanceId("a"),
        )
        assertEquals(1, counts.pairing)
        assertEquals(0, counts.unchecked)
    }

    @Test
    fun `a stored pairing in progress row reads as pairing instead of unchecked`() {
        val orphaned = desktop("a", pairingState = PairingState.PAIRING_IN_PROGRESS)
        val row = desktopRowState(orphaned, link = null, isPairing = false)

        assertEquals(CompanionLinkState.PAIRING, row.state)
        assertTrue(row.isPairing)
        assertFalse(row.canReconnect)

        val counts = desktopCounts(listOf(orphaned), emptyMap())
        assertEquals(1, counts.pairing)
        assertEquals(0, counts.unchecked)
        assertEquals(
            CompanionLinkState.PAIRING,
            summaryLinks(listOf(orphaned), emptyMap()).single().state,
        )
    }

    @Test
    fun `summary links fold a requires-repair record into auth lost`() {
        val links = summaryLinks(
            paired = listOf(desktop("a", pairingState = PairingState.REQUIRES_REPAIR)),
            links = emptyMap(),
        )

        assertEquals(CompanionLinkState.AUTH_LOST, links.single().state)
        assertEquals(
            CompanionLinkState.AUTH_LOST,
            summarizeCompanionLink(false, 1, links),
        )
    }
}
