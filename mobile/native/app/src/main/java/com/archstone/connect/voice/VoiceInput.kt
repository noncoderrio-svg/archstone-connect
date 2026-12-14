package com.archstone.connect.voice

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
 * One spoken question (or one spoken yes / no for a card), heard by the phone's own speech recogniser. Nothing is
 * recorded by this app: no MediaRecorder, no AudioRecord, no audio file; only the recogniser's words come back.
 * Started only by the person (mic button) or right after "Hey CRM", and only while the app is on screen.
 */
class VoiceInput(context: Context) {
    private val app = context.applicationContext
    private var recognizer: SpeechRecognizer? = null

    val available: Boolean get() = runCatching { SpeechRecognizer.isRecognitionAvailable(app) }.getOrDefault(false)
    fun micAllowed(): Boolean = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val listening get() = recognizer != null

    interface Callbacks {
        fun onReady() {}
        fun onPartial(text: String) {}
        /** What was said; "" when nothing was heard. */
        fun onResult(text: String)
        /** A plain sentence for the screen; [denied] = the mic permission is off. */
        fun onError(message: String, denied: Boolean)
    }

    fun start(langTag: String, silenceMs: Long, cb: Callbacks) {
        cancel()
        if (!micAllowed()) { cb.onError("Allow the microphone for Archstone to ask by voice.", true); return }
        if (!available) { cb.onError("This phone has no speech recognition. Type your question instead.", false); return }
        val r = runCatching { SpeechRecognizer.createSpeechRecognizer(app) }.getOrNull()
            ?: run { cb.onError("The phone's speech service could not start. Type your question instead.", false); return }
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            private fun live() = recognizer === r
            override fun onReadyForSpeech(params: Bundle?) { if (live()) cb.onReady() }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                if (!live()) return
                val top = WakePolicy.topResult(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
                if (top.isNotEmpty()) cb.onPartial(top)
            }
            override fun onResults(results: Bundle?) {
                if (!live()) return
                val top = WakePolicy.topResult(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
                release()
                cb.onResult(top)
            }
            override fun onError(error: Int) {
                if (!live()) return
                release()
                when (error) {
                    WakePolicy.ERROR_NO_MATCH, WakePolicy.ERROR_SPEECH_TIMEOUT -> cb.onResult("")
                    WakePolicy.ERROR_INSUFFICIENT_PERMISSIONS -> cb.onError("Allow the microphone for Archstone to ask by voice.", true)
                    WakePolicy.ERROR_NETWORK, WakePolicy.ERROR_NETWORK_TIMEOUT, WakePolicy.ERROR_SERVER_DISCONNECTED ->
                        cb.onError("The phone's speech service needs the internet. Check your connection or type instead.", false)
                    WakePolicy.ERROR_LANGUAGE_NOT_SUPPORTED, WakePolicy.ERROR_LANGUAGE_UNAVAILABLE ->
                        cb.onError("This phone can't listen in that language yet. Pick another language or type instead.", false)
                    WakePolicy.ERROR_RECOGNIZER_BUSY -> cb.onError("The microphone is busy. Try again in a moment.", false)
                    else -> cb.onError("Couldn't hear that. Tap the mic and try again, or type instead.", false)
                }
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.packageName)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
        runCatching { r.startListening(intent) }.onFailure {
            release()
            cb.onError("The phone's speech service could not start. Type your question instead.", false)
        }
    }

    /** Stop listening and use what was heard so far (the recogniser still sends its result). */
    fun finish() { runCatching { recognizer?.stopListening() } }

    /** Stop and forget: no result comes. */
    fun cancel() = release()

    private fun release() {
        val r = recognizer ?: return
        recognizer = null
        runCatching { r.cancel() }
        runCatching { r.destroy() }
    }
}
