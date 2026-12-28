package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.ProtocolOffer
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure state-machine coverage for the Companion connection surface. */
class CompanionLinkTest {

    @Test
    fun `first probe failure is reconnecting and repeated failures become error`() {
        val first = linkAfterProbeFailure(null, "IOException: timeout", now = 1L)
        assertEquals(CompanionLinkState.RECONNECTING, first.state)
        assertEquals(1, first.consecutiveFailures)
        assertEquals("IOException: timeout", first.detail)
        assertEquals(1L, first.lastCheckedAtEpochMillis)

        val second = linkAfterProbeFailure(first, "IOException: timeout", now = 2L)
        assertEquals(CompanionLinkState.RECONNECTING, second.state)
        assertEquals(2, second.consecutiveFailures)

        val third = linkAfterProbeFailure(second, "IOException: timeout", now = 3L)
        assertEquals(CompanionLinkState.ERROR, third.state)
        assertEquals(3, third.consecutiveFailures)
    }

    @Test
    fun `monitor poll can use a lower error threshold`() {
        val first = linkAfterProbeFailure(null, "timeout", now = 1L, errorAfter = 2)
        assertEquals(CompanionLinkState.RECONNECTING, first.state)

        val second = linkAfterProbeFailure(first, "timeout", now = 2L, errorAfter = 2)
        assertEquals(CompanionLinkState.ERROR, second.state)
    }

    @Test
    fun `probe success clears failures and detail`() {
        val success = linkAfterProbeSuccess(now = 2L)

        assertEquals(CompanionLinkState.CONNECTED, success.state)
        assertEquals(0, success.consecutiveFailures)
        assertNull(success.detail)
        assertEquals(2L, success.lastCheckedAtEpochMillis)
    }

    @Test
    fun `summary prefers pairing then connected then reconnecting then error`() {
        val connected = linkAfterProbeSuccess(1L)
        val reconnecting = linkAfterProbeFailure(null, "x", 1L)
        val error = linkAfterProbeFailure(
            linkAfterProbeFailure(linkAfterProbeFailure(null, "x", 1L), "x", 2L),
            "x",
            3L,
        )

        assertEquals(CompanionLinkState.PAIRING, summarizeCompanionLink(true, 1, listOf(connected)))
        assertEquals(
            CompanionLinkState.CONNECTED,
            summarizeCompanionLink(false, 2, listOf(reconnecting, connected)),
        )
        assertEquals(CompanionLinkState.RECONNECTING, summarizeCompanionLink(false, 1, listOf(reconnecting)))
        assertEquals(CompanionLinkState.ERROR, summarizeCompanionLink(false, 1, listOf(error)))
        assertEquals(CompanionLinkState.DISCONNECTED, summarizeCompanionLink(false, 1, emptyList()))
        assertEquals(CompanionLinkState.DISCOVERING, summarizeCompanionLink(false, 0, emptyList()))
    }

    @Test
    fun `protocol update detail is only shown when the supported list excludes the client`() {
        val current = ProtocolVersion.CURRENT

        assertNull(protocolUpdateDetail(ProtocolOffer(current, listOf(current))))
        // Older desktop that only sent recommended: no provable mismatch.
        assertNull(protocolUpdateDetail(ProtocolOffer(current, emptyList())))

        val detail = protocolUpdateDetail(
            ProtocolOffer(
                recommended = ProtocolVersion("2.0.0"),
                supported = listOf(ProtocolVersion("2.0.0"), ProtocolVersion("1.3.0")),
            ),
        )
        assertNotNull(detail)
        val text = detail!!
        assertTrue(text.contains("Update required"))
        assertTrue(text.contains(current.value))
        assertTrue(text.contains("2.0.0"))
    }

    @Test
    fun `pairing failure text keeps the detail and hints at the common causes`() {
        val generic = pairingFailureText("Kitchen PC", null)
        assertTrue(generic.contains("Kitchen PC"))

        val wrongPort = pairingFailureText("Kitchen PC", "Desktop returned HTTP 404 for /pairing/begin")
        assertTrue(wrongPort.contains("HTTP 404"))
        assertTrue(wrongPort.contains("8027"))

        val timeout = pairingFailureText("Kitchen PC", "IOException: timeout")
        assertTrue(timeout.contains("timeout"))
        assertTrue(timeout.contains("didn't answer"))
    }

    @Test
    fun `code failure text explains 403 and 404`() {
        assertTrue(pairingCodeFailureText("Desktop returned HTTP 403 for /pairing/confirm").contains("expired"))
        assertTrue(pairingCodeFailureText("Desktop returned HTTP 404 for /pairing/confirm").contains("no longer"))
        assertEquals("boom", pairingCodeFailureText("boom"))
        assertTrue(pairingCodeFailureText(null).contains("didn't match"))
    }

    @Test
    fun `auth lost failure maps to its own state instead of a retry state`() {
        val lost = linkAfterProbeFailure(
            previous = null,
            detail = "CoordinatorHttpException: GET /version → HTTP 401",
            now = 1L,
            authLost = true,
        )

        assertEquals(CompanionLinkState.AUTH_LOST, lost.state)
        assertEquals(1, lost.consecutiveFailures)

        // Stays AUTH_LOST on later failures, never degrades into ERROR/retrying.
        val again = linkAfterProbeFailure(lost, "still 401", now = 2L, authLost = true)
        assertEquals(CompanionLinkState.AUTH_LOST, again.state)
        assertEquals(2, again.consecutiveFailures)
    }

    @Test
    fun `summary surfaces auth lost ahead of a connected desktop`() {
        val connected = linkAfterProbeSuccess(1L)
        val lost = linkAfterProbeFailure(null, "401", 1L, authLost = true)

        assertEquals(
            CompanionLinkState.AUTH_LOST,
            summarizeCompanionLink(false, 2, listOf(connected, lost)),
        )
    }

    @Test
    fun `version mismatch is update required, not a generic error`() {
        val mismatch = linkWithVersionMismatch(
            previous = null,
            detail = "Update required",
            now = 1L,
        )

        assertEquals(CompanionLinkState.UPDATE_REQUIRED, mismatch.state)
        assertEquals(
            CompanionLinkState.UPDATE_REQUIRED,
            summarizeCompanionLink(false, 1, listOf(mismatch)),
        )
    }

    @Test
    fun `unsupported version detail names both versions`() {
        val detail = unsupportedVersionDetail(ProtocolVersion("2.0.0"))

        assertTrue(detail.contains("Update required"))
        assertTrue(detail.contains(ProtocolVersion.CURRENT.value))
        assertTrue(detail.contains("2.0.0"))
    }
}
