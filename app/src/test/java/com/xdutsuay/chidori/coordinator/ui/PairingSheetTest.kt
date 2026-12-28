package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure coverage for slice S2: staged pairing-sheet transitions, plan §7
 * decision #5 (auto-open only from Nearby), code entry and
 * PAIRING_IN_PROGRESS recovery.
 */
class PairingSheetTest {

    private val target = PairingTarget(
        instanceId = InstanceId("desk-1"),
        displayName = "Kitchen PC",
        host = "192.168.1.44",
        port = 8027,
        origin = PairingOrigin.NEARBY,
    )

    private fun orphanedPairing(
        id: InstanceId = target.instanceId,
        state: PairingState = PairingState.PAIRING_IN_PROGRESS,
    ) = PairedInstance(
        instanceId = id,
        displayName = "Kitchen PC",
        lastKnownHost = "192.168.1.44",
        lastKnownPort = 8027,
        pairingState = state,
    )

    @Test
    fun `stage progression walks contacting enter verifying connected`() {
        val contacting = PairingSheetState.Hidden.start(target)
        assertEquals(PairingStage.CONTACTING, contacting.stage)
        assertEquals(PairingStage.CONTACTING.stepNumber, 1)
        assertEquals(R.string.chidori_pairing_stage_contacting, PairingStage.CONTACTING.labelRes)

        val enterCode = contacting.beginSucceeded("Shown on desktop")
        assertEquals(PairingStage.ENTER_CODE, enterCode.stage)
        assertEquals("Shown on desktop", enterCode.codeHint)
        assertEquals(2, enterCode.stage.stepNumber)
        assertEquals(R.string.chidori_pairing_stage_enter_code, PairingStage.ENTER_CODE.labelRes)

        val verifying = enterCode.confirmStarted()
        assertEquals(PairingStage.VERIFYING, verifying.stage)
        assertNull(verifying.codeError)
        assertEquals(3, verifying.stage.stepNumber)

        val connected = verifying.confirmSucceeded("1.2.0")
        assertEquals(PairingStage.CONNECTED, connected.stage)
        assertEquals("1.2.0", connected.protocolVersion)
        assertEquals(4, connected.stage.stepNumber)
    }

    @Test
    fun `wrong code returns to enter code with an inline error without re-beginning`() {
        val verifying = PairingSheetState.Hidden.start(target)
            .beginSucceeded("Shown on desktop")
            .confirmStarted()

        val retry = verifying.confirmFailed("That code didn't match or has expired.")

        assertEquals(PairingStage.ENTER_CODE, retry.stage)
        assertEquals("That code didn't match or has expired.", retry.codeError)
        // The hint survives the retry so /pairing/begin is never re-run.
        assertEquals("Shown on desktop", retry.codeHint)

        val verifyingAgain = retry.confirmStarted()
        assertNull(verifyingAgain.codeError)
        val connected = verifyingAgain.confirmSucceeded()
        assertNull(connected.codeError)
        assertEquals(PairingStage.CONNECTED, connected.stage)
    }

    @Test
    fun `invalid stage transitions are ignored`() {
        val contacting = PairingSheetState.Hidden.start(target)
        assertEquals(contacting, contacting.confirmStarted())
        assertEquals(contacting, contacting.confirmFailed("no"))
        assertEquals(contacting, contacting.confirmSucceeded())

        val enterCode = contacting.beginSucceeded(null)
        assertEquals(enterCode, enterCode.beginSucceeded("late hint"))
        assertEquals(enterCode, enterCode.confirmSucceeded())

        val connected = enterCode.confirmStarted().confirmSucceeded()
        assertEquals(connected, connected.beginSucceeded("ignored"))
        assertEquals(connected, connected.confirmStarted())
        assertEquals(connected, connected.confirmFailed("ignored"))
    }

    @Test
    fun `blank or whitespace hint is treated as absent`() {
        val sheet = PairingSheetState.Hidden.start(target).beginSucceeded("   ")
        assertNull(sheet.codeHint)
        val trimmed = PairingSheetState.Hidden.start(target).beginSucceeded("  check desktop  ")
        assertEquals("check desktop", trimmed.codeHint)
    }

    @Test
    fun `auto-open is decided only by Nearby origin so manual entry keeps its banner`() {
        assertTrue(shouldAutoOpenMonitor(PairingOrigin.NEARBY))
        assertFalse(shouldAutoOpenMonitor(PairingOrigin.MANUAL))
        assertFalse(shouldAutoOpenMonitor(PairingOrigin.EXISTING))

        assertFalse(shouldShowPairingSuccessBanner(PairingOrigin.NEARBY))
        assertTrue(shouldShowPairingSuccessBanner(PairingOrigin.MANUAL))
        assertTrue(shouldShowPairingSuccessBanner(PairingOrigin.EXISTING))
    }

    @Test
    fun `pairing code is digits only capped at six and auto-submits at length`() {
        assertEquals("123456", normalizePairingCode("12a3456b789"))
        assertEquals("", normalizePairingCode("abc"))
        assertFalse(shouldAutoSubmitPairingCode("12345"))
        assertTrue(shouldAutoSubmitPairingCode("123456"))
    }

    @Test
    fun `orphaned pairing in progress offers resume and cancel`() {
        val recovery = pairingRecoveryFor(orphanedPairing(), activePairingFor = null)
        assertTrue(recovery.canResume)
        assertTrue(recovery.canCancel)
        assertTrue(recovery.isAvailable)
    }

    @Test
    fun `an actively driven pairing is not offered a duplicate recovery`() {
        val recovery = pairingRecoveryFor(orphanedPairing(), activePairingFor = target.instanceId)
        assertFalse(recovery.isAvailable)
    }

    @Test
    fun `only pairing in progress records get recovery actions`() {
        assertFalse(pairingRecoveryFor(null).isAvailable)
        assertFalse(pairingRecoveryFor(orphanedPairing(state = PairingState.PAIRED)).isAvailable)
        assertFalse(pairingRecoveryFor(orphanedPairing(state = PairingState.REQUIRES_REPAIR)).isAvailable)
        assertFalse(pairingRecoveryFor(orphanedPairing(state = PairingState.NOT_PAIRED)).isAvailable)
    }
}
