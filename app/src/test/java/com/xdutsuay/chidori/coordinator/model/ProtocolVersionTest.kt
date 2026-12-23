package com.xdutsuay.chidori.coordinator.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ProtocolVersionTest {

    @Test
    fun `CURRENT protocol version is 1_2_0`() {
        assertEquals("1.2.0", ProtocolVersion.CURRENT.value)
    }

    @Test
    fun `DEFAULT_COMPANION_PORT is 8027`() {
        assertEquals(8027, ProtocolVersion.DEFAULT_COMPANION_PORT)
    }

    @Test
    fun `compatibility is supported when the desktop lists our version`() {
        val offer = ProtocolOffer(
            recommended = ProtocolVersion("1.3.0"),
            supported = listOf(ProtocolVersion("1.2.0"), ProtocolVersion("1.3.0")),
        )

        assertEquals(ProtocolCompatibility.SUPPORTED, protocolCompatibility(offer))
    }

    @Test
    fun `compatibility is unsupported when the desktop excludes our version`() {
        val offer = ProtocolOffer(
            recommended = ProtocolVersion("2.0.0"),
            supported = listOf(ProtocolVersion("2.0.0")),
        )

        assertEquals(ProtocolCompatibility.UNSUPPORTED, protocolCompatibility(offer))
    }

    @Test
    fun `an older desktop that only sends recommended is unknown, never unsupported`() {
        val offer = ProtocolOffer(recommended = ProtocolVersion("1.0.0"))

        assertEquals(ProtocolCompatibility.UNKNOWN, protocolCompatibility(offer))
    }

    @Test
    fun `compatibility is evaluated against the client version passed in`() {
        val offer = ProtocolOffer(
            recommended = ProtocolVersion("1.2.0"),
            supported = listOf(ProtocolVersion("1.2.0")),
        )

        assertEquals(
            ProtocolCompatibility.SUPPORTED,
            protocolCompatibility(offer, client = ProtocolVersion("1.2.0")),
        )
        assertEquals(
            ProtocolCompatibility.UNSUPPORTED,
            protocolCompatibility(offer, client = ProtocolVersion("9.9.9")),
        )
    }
}
