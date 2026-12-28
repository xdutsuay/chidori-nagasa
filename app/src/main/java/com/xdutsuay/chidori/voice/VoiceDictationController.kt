package com.xdutsuay.chidori.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat

/**
 * Android SpeechRecognizer-backed controller for [VoiceDictationStateMachine].
 *
 * Created on the main thread and owned by the chat composable. Call
 * [dispose] when the surface leaves composition, and [onBackground] when the
 * screen goes to the background — dictation is foreground-only.
 *
 * The only output is [onTranscript], which appends to the caller's draft.
 * Nothing here sends a message over the companion connection.
 */
class VoiceDictationController(
    context: Context,
    private val onTranscript: (String) -> Unit,
    private val onSnapshotChanged: (VoiceDictationSnapshot) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val machine = VoiceDictationStateMachine()
    private var recognizer: SpeechRecognizer? = null
    private var disposed = false

    fun snapshot(): VoiceDictationSnapshot = machine.snapshot

    fun onMicTap(hasPermission: Boolean): VoiceDictationEffect = apply(machine.onMicTap(hasPermission))

    fun onPermissionResult(granted: Boolean, permanentlyDenied: Boolean): VoiceDictationEffect =
        apply(machine.onPermissionResult(granted, permanentlyDenied))

    fun onCancel(): VoiceDictationEffect = apply(machine.cancel())

    /**
     * Foreground-only stop when the screen leaves. Unlike [onCancel], this
     * preserves a pending permission request so the runtime permission dialog
     * (which pauses the Activity) does not swallow the user's answer.
     */
    fun onBackground(): VoiceDictationEffect =
        if (snapshot().state == VoiceDictationState.LISTENING) onCancel()
        else VoiceDictationEffect.None

    fun onDismiss(): VoiceDictationEffect = apply(machine.dismiss())

    /** Tear down the recognizer; the controller must not be used afterwards. */
    fun dispose() {
        disposed = true
        machine.dispose()
        stopRecognizer()
        onSnapshotChanged(machine.snapshot)
    }

    private fun apply(effect: VoiceDictationEffect): VoiceDictationEffect {
        onSnapshotChanged(machine.snapshot)
        when (effect) {
            VoiceDictationEffect.None,
            VoiceDictationEffect.RequestPermission -> Unit
            VoiceDictationEffect.StartListening -> startRecognizer()
            VoiceDictationEffect.StopListening -> stopRecognizer()
            is VoiceDictationEffect.AppendTranscript -> onTranscript(effect.text)
        }
        return effect
    }

    private fun startRecognizer() {
        stopRecognizer()
        if (disposed) return
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            apply(machine.onError(VoiceDictationError.PERMISSION_DENIED))
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            apply(machine.onError(VoiceDictationError.RECOGNIZER_UNAVAILABLE))
            return
        }

        val rec = try {
            SpeechRecognizer.createSpeechRecognizer(appContext)
        } catch (_: RuntimeException) {
            apply(machine.onError(VoiceDictationError.API))
            return
        } ?: run {
            apply(machine.onError(VoiceDictationError.RECOGNIZER_UNAVAILABLE))
            return
        }

        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onPartialResults(partialResults: Bundle?) {
                if (!isCurrent(rec)) return
                val hypothesis = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                apply(machine.onPartialResult(hypothesis))
            }

            override fun onResults(results: Bundle?) {
                if (!isCurrent(rec)) return
                val hypothesis = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                apply(machine.onFinalResult(hypothesis))
            }

            override fun onError(error: Int) {
                if (!isCurrent(rec)) return
                apply(machine.onError(classifySpeechError(error)))
            }
        }
        recognizer = rec
        rec.setRecognitionListener(listener)

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try {
            rec.startListening(intent)
        } catch (_: SecurityException) {
            apply(machine.onError(VoiceDictationError.PERMISSION_DENIED))
        } catch (_: RuntimeException) {
            apply(machine.onError(VoiceDictationError.API))
        }
    }

    private fun stopRecognizer() {
        val rec = recognizer ?: return
        recognizer = null
        runCatching {
            rec.setRecognitionListener(null)
        }
        runCatching { rec.cancel() }
        runCatching { rec.destroy() }
    }

    private fun isCurrent(rec: SpeechRecognizer): Boolean = !disposed && recognizer === rec
}

/** Maps Android SpeechRecognizer error codes to honest UI categories. */
internal fun classifySpeechError(code: Int): VoiceDictationError = when (code) {
    SpeechRecognizer.ERROR_NETWORK,
    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
    SpeechRecognizer.ERROR_SERVER -> VoiceDictationError.NETWORK

    SpeechRecognizer.ERROR_NO_MATCH,
    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceDictationError.NO_SPEECH

    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceDictationError.PERMISSION_DENIED

    SpeechRecognizer.ERROR_AUDIO,
    SpeechRecognizer.ERROR_CLIENT,
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> VoiceDictationError.API

    else -> VoiceDictationError.API
}
