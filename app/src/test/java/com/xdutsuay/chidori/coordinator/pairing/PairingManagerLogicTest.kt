package com.xdutsuay.chidori.coordinator.pairing

import com.xdutsuay.chidori.coordinator.model.DiscoveredInstance
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic coverage for the pairing record bookkeeping: keeping a paired
 * endpoint in sync with mDNS (DHCP moves desktops) and rolling back the
 * optimistic row when /pairing/begin fails.
 */
class PairingManagerLogicTest {

    private val id = InstanceId("srv-1")

    private fun discovered(
        host: String = "192.168.1.5",
        port: Int = 8027,
        name: String = "Desk",
    ) = DiscoveredInstance(
        instanceId = id,
        displayName = name,
        host = host,
        port = port,
        protocolVersion = ProtocolVersion.CURRENT,
        pairingRequired = true,
    )

    private fun paired(
        host: String = "192.168.1.5",
        port: Int = 8027,
        name: String = "Desk",
    ) = PairedInstance(
        instanceId = id,
        displayName = name,
        lastKnownHost = host,
        lastKnownPort = port,
        pairingState = PairingState.PAIRED,
    )

    @Test
    fun `merged endpoint returns null when nothing changed`() {
        assertNull(mergedDiscoveredEndpoint(paired(), discovered()))
    }

    @Test
    fun `merged endpoint follows a moved desktop and keeps the pairing state`() {
        val merged = mergedDiscoveredEndpoint(paired(), discovered(host = "192.168.1.9"))

        assertEquals("192.168.1.9", merged?.lastKnownHost)
        assertEquals(8027, merged?.lastKnownPort)
        assertEquals(PairingState.PAIRED, merged?.pairingState)
        assertEquals(id, merged?.instanceId)
    }

    @Test
    fun `merged endpoint updates port and display name`() {
        val merged = mergedDiscoveredEndpoint(paired(), discovered(port = 9000, name = "Kitchen PC"))

        assertEquals(9000, merged?.lastKnownPort)
        assertEquals("Kitchen PC", merged?.displayName)
    }

    @Test
    fun `blank discovered name keeps the stored display name`() {
        val merged = mergedDiscoveredEndpoint(paired(), discovered(host = "10.0.0.2", name = ""))

        assertEquals("Desk", merged?.displayName)
        assertEquals("10.0.0.2", merged?.lastKnownHost)
    }

    @Test
    fun `unknown instance is not created by discovery refresh`() {
        assertNull(mergedDiscoveredEndpoint(null, discovered()))
    }

    @Test
    fun `auth lost flags a paired record for repair exactly once`() {
        val flagged = requiresRepairRecord(paired())

        assertEquals(PairingState.REQUIRES_REPAIR, flagged?.pairingState)
        assertEquals(id, flagged?.instanceId)
        assertEquals("192.168.1.5", flagged?.lastKnownHost)

        // Idempotent: an already-flagged record (or no record) writes nothing.
        assertNull(requiresRepairRecord(flagged))
        assertNull(requiresRepairRecord(null))
    }

    @Test
    fun `begin failure removes a first-time placeholder but restores an existing record`() {
        val remove = beginPairingRollback(previous = null, attempted = id)
        assertTrue(remove is BeginPairingRollback.Remove)
        assertEquals(id, (remove as BeginPairingRollback.Remove).instanceId)

        val existing = paired()
        val restore = beginPairingRollback(previous = existing, attempted = id)
        assertTrue(restore is BeginPairingRollback.Restore)
        assertEquals(existing, (restore as BeginPairingRollback.Restore).previous)
    }
}
