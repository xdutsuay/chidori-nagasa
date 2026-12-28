package com.xdutsuay.chidori.voice

/**
 * Phases of one dictation attempt into a chat draft. Pure JVM model — no
 * Android or Compose dependency so transitions can be unit tested directly.
 */
enum class VoiceDictationState {
    IDLE,
    LISTENING,
    RESULT,
    ERROR,
}

/** Honest, user-presentable failure categories. */
enum class VoiceDictationError {
    PERMISSION_DENIED,
    PERMISSION_PERMANENTLY_DENIED,
    RECOGNIZER_UNAVAILABLE,
    NO_SPEECH,
    NETWORK,
    API,
}

/** Side effects the platform controller performs after a state transition. */
sealed interface VoiceDictationEffect {
    data object None : VoiceDictationEffect
    data object RequestPermission : VoiceDictationEffect
    data object StartListening : VoiceDictationEffect
    data object StopListening : VoiceDictationEffect
    data class AppendTranscript(val text: String) : VoiceDictationEffect
}

/** Immutable view of the state machine for UI rendering. */
data class VoiceDictationSnapshot(
    val state: VoiceDictationState = VoiceDictationState.IDLE,
    val error: VoiceDictationError? = null,
    val partialText: String = "",
    val lastTranscript: String = "",
)

/**
 * Decision logic for mic dictation (COMPANION-FEATURE-GAPS.md §4 P2-1).
 *
 * Recognized text is only ever emitted as [VoiceDictationEffect.AppendTranscript]
 * so the caller can place it in a reviewed draft; this class never sends a
 * message and knows nothing about the transport.
 */
class VoiceDictationStateMachine {

    private var current = VoiceDictationSnapshot()
    private var permissionPending = false

    val snapshot: VoiceDictationSnapshot get() = current

    /** Tap the mic. Tapping while listening stops dictation. */
    fun onMicTap(hasPermission: Boolean): VoiceDictationEffect {
        if (current.state == VoiceDictationState.LISTENING) return cancel()
        permissionPending = false
        return if (hasPermission) {
            startListening()
        } else {
            current = VoiceDictationSnapshot()
            permissionPending = true
            VoiceDictationEffect.RequestPermission
        }
    }

    /** Result of the runtime RECORD_AUDIO prompt launched at tap time. */
    fun onPermissionResult(granted: Boolean, permanentlyDenied: Boolean): VoiceDictationEffect {
        if (!permissionPending) return VoiceDictationEffect.None
        permissionPending = false
        return if (granted) {
            startListening()
        } else {
            fail(
                if (permanentlyDenied) VoiceDictationError.PERMISSION_PERMANENTLY_DENIED
                else VoiceDictationError.PERMISSION_DENIED,
            )
        }
    }

    fun onPartialResult(text: String): VoiceDictationEffect {
        if (current.state != VoiceDictationState.LISTENING) return VoiceDictationEffect.None
        current = current.copy(partialText = text.trim())
        return VoiceDictationEffect.None
    }

    /** Final hypothesis from the recognizer; blank speech is reported as NO_SPEECH. */
    fun onFinalResult(text: String): VoiceDictationEffect {
        if (current.state != VoiceDictationState.LISTENING) return VoiceDictationEffect.None
        val transcript = text.trim()
        return if (transcript.isEmpty()) {
            fail(VoiceDictationError.NO_SPEECH)
        } else {
            current = current.copy(
                state = VoiceDictationState.RESULT,
                error = null,
                partialText = "",
                lastTranscript = transcript,
            )
            VoiceDictationEffect.AppendTranscript(transcript)
        }
    }

    /** Recognizer error, unavailable service, or denied permission at start. */
    fun onError(error: VoiceDictationError): VoiceDictationEffect {
        // Late callbacks after cancel/dispose (IDLE) or after a final result
        // must not resurrect an error state or emit another StopListening.
        if (current.state != VoiceDictationState.LISTENING) return VoiceDictationEffect.None
        return fail(error)
    }

    /** Cancel an in-flight attempt (user stop, background, or dispose). */
    fun cancel(): VoiceDictationEffect {
        permissionPending = false
        current = VoiceDictationSnapshot()
        return VoiceDictationEffect.StopListening
    }

    /** Clear a transient error or result indicator. */
    fun dismiss(): VoiceDictationEffect {
        permissionPending = false
        if (current.state != VoiceDictationState.ERROR &&
            current.state != VoiceDictationState.RESULT
        ) return VoiceDictationEffect.None
        current = VoiceDictationSnapshot()
        return VoiceDictationEffect.None
    }

    /** Dispose the owning surface: reset state and tear down the recognizer. */
    fun dispose(): VoiceDictationEffect {
        permissionPending = false
        current = VoiceDictationSnapshot()
        return VoiceDictationEffect.StopListening
    }

    private fun startListening(): VoiceDictationEffect {
        current = VoiceDictationSnapshot(state = VoiceDictationState.LISTENING)
        return VoiceDictationEffect.StartListening
    }

    private fun fail(error: VoiceDictationError): VoiceDictationEffect {
        current = VoiceDictationSnapshot(state = VoiceDictationState.ERROR, error = error)
        return VoiceDictationEffect.StopListening
    }
}

/** Appends dictated text to an existing draft with a single separating space. */
fun joinDictationDraft(existing: String, addition: String): String {
    val transcript = addition.trim()
    if (transcript.isEmpty()) return existing.trim()
    val draft = existing.trim()
    return if (draft.isEmpty()) transcript else "$draft $transcript"
}
