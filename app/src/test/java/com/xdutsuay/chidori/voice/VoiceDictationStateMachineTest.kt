package com.xdutsuay.chidori.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Pure dictation transitions — no Android runtime required. */
class VoiceDictationStateMachineTest {

    @Test
    fun `starts idle and tap with permission starts listening`() {
        val machine = VoiceDictationStateMachine()
        assertEquals(VoiceDictationState.IDLE, machine.snapshot.state)
        assertNull(machine.snapshot.error)

        assertSame(VoiceDictationEffect.StartListening, machine.onMicTap(hasPermission = true))
        assertEquals(VoiceDictationState.LISTENING, machine.snapshot.state)
        assertNull(machine.snapshot.error)
    }

    @Test
    fun `tap without permission requests it then granted starts listening`() {
        val machine = VoiceDictationStateMachine()
        assertSame(VoiceDictationEffect.RequestPermission, machine.onMicTap(hasPermission = false))
        assertEquals(VoiceDictationState.IDLE, machine.snapshot.state)

        assertSame(
            VoiceDictationEffect.StartListening,
            machine.onPermissionResult(granted = true, permanentlyDenied = false),
        )
        assertEquals(VoiceDictationState.LISTENING, machine.snapshot.state)
    }

    @Test
    fun `permission denied and permanent denial are distinct errors`() {
        val machine = VoiceDictationStateMachine()
        machine.onMicTap(hasPermission = false)

        assertSame(
            VoiceDictationEffect.StopListening,
            machine.onPermissionResult(granted = false, permanentlyDenied = false),
        )
        assertEquals(VoiceDictationState.ERROR, machine.snapshot.state)
        assertEquals(VoiceDictationError.PERMISSION_DENIED, machine.snapshot.error)

        // A later tap with permanent denial surfaces the Settings hint category.
        machine.onMicTap(hasPermission = false)
        assertSame(
            VoiceDictationEffect.StopListening,
            machine.onPermissionResult(granted = false, permanentlyDenied = true),
        )
        assertEquals(VoiceDictationError.PERMISSION_PERMANENTLY_DENIED, machine.snapshot.error)
    }

    @Test
    fun `permission result without a pending request is ignored`() {
        val machine = VoiceDictationStateMachine()
        assertSame(
            VoiceDictationEffect.None,
            machine.onPermissionResult(granted = true, permanentlyDenied = false),
        )
        assertEquals(VoiceDictationState.IDLE, machine.snapshot.state)

        machine.onMicTap(hasPermission = true)
        assertSame(
            VoiceDictationEffect.None,
            machine.onPermissionResult(granted = true, permanentlyDenied = false),
        )
        assertEquals(VoiceDictationState.LISTENING, machine.snapshot.state)
    }

    @Test
    fun `partial results only update while listening and final result emits append`() {
        val machine = VoiceDictationStateMachine()
        assertSame(VoiceDictationEffect.None, machine.onPartialResult("ignored"))
        assertEquals("", machine.snapshot.partialText)

        machine.onMicTap(hasPermission = true)
        machine.onPartialResult("  hello  ")
        assertEquals("hello", machine.snapshot.partialText)
        assertEquals(VoiceDictationState.LISTENING, machine.snapshot.state)

        assertEquals(
            VoiceDictationEffect.AppendTranscript("hello world"),
            machine.onFinalResult(" hello world "),
        )
        assertEquals(VoiceDictationState.RESULT, machine.snapshot.state)
        assertEquals("hello world", machine.snapshot.lastTranscript)
        assertEquals("", machine.snapshot.partialText)
        assertNull(machine.snapshot.error)

        // Late partials after a final result do not mutate the snapshot.
        machine.onPartialResult("late")
        assertEquals("", machine.snapshot.partialText)
    }

    @Test
    fun `blank final result reports no speech`() {
        val machine = VoiceDictationStateMachine()
        machine.onMicTap(hasPermission = true)
        assertSame(VoiceDictationEffect.StopListening, machine.onFinalResult("   "))
        assertEquals(VoiceDictationState.ERROR, machine.snapshot.state)
        assertEquals(VoiceDictationError.NO_SPEECH, machine.snapshot.error)
    }

    @Test
    fun `recognizer unavailable network and api errors all stop listening`() {
        val errors = listOf(
            VoiceDictationError.RECOGNIZER_UNAVAILABLE,
            VoiceDictationError.NETWORK,
            VoiceDictationError.API,
        )
        for (error in errors) {
            val machine = VoiceDictationStateMachine()
            machine.onMicTap(hasPermission = true)
            assertSame(VoiceDictationEffect.StopListening, machine.onError(error))
            assertEquals(VoiceDictationState.ERROR, machine.snapshot.state)
            assertEquals(error, machine.snapshot.error)
        }
    }

    @Test
    fun `cancel clears error and pending permission and stops listening`() {
        val machine = VoiceDictationStateMachine()
        machine.onMicTap(hasPermission = false)
        assertSame(VoiceDictationEffect.StopListening, machine.cancel())
        assertSame(
            VoiceDictationEffect.None,
            machine.onPermissionResult(granted = true, permanentlyDenied = false),
        )
        assertEquals(VoiceDictationState.IDLE, machine.snapshot.state)

        machine.onMicTap(hasPermission = true)
        assertSame(VoiceDictationEffect.StopListening, machine.onError(VoiceDictationError.NETWORK))
        assertSame(VoiceDictationEffect.StopListening, machine.cancel())
        assertEquals(VoiceDictationState.IDLE, machine.snapshot.state)
        assertNull(machine.snapshot.error)
    }

    @Test
    fun `tapping mic while listening stops dictation`() {
        val machine = VoiceDictationStateMachine()
        machine.onMicTap(hasPermission = true)
        assertSame(VoiceDictationEffect.StopListening, machine.onMicTap(hasPermission = true))
        assertEquals(VoiceDictationState.IDLE, machine.snapshot.state)
        assertSame(VoiceDictationEffect.None, machine.onFinalResult("too late"))
    }

    @Test
    fun `dismiss clears transient error and result but not listening`() {
        val machine = VoiceDictationStateMachine()
        assertEquals(VoiceDictationEffect.None, machine.dismiss())

        machine.onMicTap(hasPermission = true)
        machine.onError(VoiceDictationError.API)
        assertSame(VoiceDictationEffect.None, machine.dismiss())
        assertEquals(VoiceDictationState.IDLE, machine.snapshot.state)
        assertNull(machine.snapshot.error)

        machine.onMicTap(hasPermission = true)
        machine.onFinalResult("dictated")
        assertSame(VoiceDictationEffect.None, machine.dismiss())
        assertEquals(VoiceDictationState.IDLE, machine.snapshot.state)
        assertEquals("", machine.snapshot.lastTranscript)

        machine.onMicTap(hasPermission = true)
        assertSame(VoiceDictationEffect.None, machine.dismiss())
        assertEquals(VoiceDictationState.LISTENING, machine.snapshot.state)
    }

    @Test
    fun `dispose tears down listening and ignores later callbacks`() {
        val machine = VoiceDictationStateMachine()
        machine.onMicTap(hasPermission = false)
        assertSame(VoiceDictationEffect.StopListening, machine.dispose())
        assertEquals(VoiceDictationState.IDLE, machine.snapshot.state)

        assertSame(VoiceDictationEffect.None, machine.onPermissionResult(true, false))
        assertSame(VoiceDictationEffect.None, machine.onPartialResult("x"))
        assertSame(VoiceDictationEffect.None, machine.onFinalResult("x"))
        assertSame(VoiceDictationEffect.None, machine.onError(VoiceDictationError.API))
        assertEquals(VoiceDictationState.IDLE, machine.snapshot.state)
    }

    @Test
    fun `draft joining never sends and preserves spacing`() {
        assertEquals("hello", joinDictationDraft("", " hello "))
        assertEquals("hello world", joinDictationDraft("hello", "world"))
        assertEquals("hello world", joinDictationDraft("hello ", "world"))
        assertEquals("hello", joinDictationDraft("hello", "   "))
        assertEquals("hello", joinDictationDraft("  hello  ", ""))
    }
}
