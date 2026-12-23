package com.xdutsuay.chidori.coordinator.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Active-desktop derivation (M2, MULTI-DESKTOP-COMPANION-PLAN §2.4): last used
 * wins, never-used rows fall back to most-recently paired, unpairing the active
 * desktop moves the selection, and an empty list has none.
 */
class ActiveDesktopResolverTest {

    private fun desktop(
        id: String,
        pairedAt: Long = 0L,
        usedAt: Long? = null,
    ) = PairedInstance(
        instanceId = InstanceId(id),
        displayName = id,
        lastKnownHost = "10.0.0.1",
        lastKnownPort = 8027,
        pairingState = PairingState.PAIRED,
        pairedAtEpochMillis = pairedAt,
        lastUsedAtEpochMillis = usedAt,
    )

    @Test
    fun `nothing paired has no active desktop`() {
        assertNull(resolveActiveDesktop(emptyList()))
    }

    @Test
    fun `last used desktop wins`() {
        val paired = listOf(
            desktop("old-use", pairedAt = 100, usedAt = 1_000),
            desktop("new-use", pairedAt = 200, usedAt = 2_000),
            desktop("never-used", pairedAt = 900),
        )

        assertEquals("new-use", resolveActiveDesktop(paired)?.instanceId?.value)
    }

    @Test
    fun `never used rows fall back to most recently paired`() {
        val paired = listOf(
            desktop("older", pairedAt = 100),
            desktop("newer", pairedAt = 200),
        )

        assertEquals("newer", resolveActiveDesktop(paired)?.instanceId?.value)
    }

    @Test
    fun `a used desktop beats a more recently paired one`() {
        val paired = listOf(
            desktop("used", pairedAt = 100, usedAt = 1_000),
            desktop("just-paired", pairedAt = 900),
        )

        assertEquals("used", resolveActiveDesktop(paired)?.instanceId?.value)
    }

    @Test
    fun `unpairing the active desktop moves the selection to the next candidate`() {
        val paired = listOf(
            desktop("a", pairedAt = 100, usedAt = 1_000),
            desktop("b", pairedAt = 300, usedAt = 500),
            desktop("c", pairedAt = 200),
        )

        assertEquals("a", resolveActiveDesktop(paired)?.instanceId?.value)
        assertEquals(
            "b",
            resolveActiveDesktop(paired.filterNot { it.instanceId.value == "a" })?.instanceId?.value,
        )
        assertEquals(
            "c",
            resolveActiveDesktop(paired.filterNot { it.instanceId.value in setOf("a", "b") })
                ?.instanceId?.value,
        )
    }

    @Test
    fun `mixed used and unused rows compare by their effective recency key`() {
        // Plan §3.1 defines the key as lastUsedAt ?: pairedAt per row.
        val paired = listOf(
            desktop("used-long-ago", pairedAt = 10, usedAt = 50),
            desktop("paired-recently", pairedAt = 100),
        )

        assertEquals("paired-recently", resolveActiveDesktop(paired)?.instanceId?.value)
    }
}
