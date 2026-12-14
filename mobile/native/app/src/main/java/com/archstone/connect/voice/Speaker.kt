package com.archstone.connect.voice

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Reads answers aloud with the phone's own speech engine (port of app 1.5 MainActivity speakAloud). No microphone.
 * Only while the app is on screen: going to the background stops it, and nothing starts while hidden.
 * The text must already have gone through [VoiceText.speakable] (the sensitive-details rule).
 */
class Speaker(context: Context) {
    enum class Event { Start, End, Error, NoVoice }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var failed = false
    private var waiting: Pending? = null
    private val listeners = HashMap<String, (Event) -> Unit>()
    private var counter = 0

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /** Set by the screen: false stops speech at once (1.5: never speak in the background). */
    var visible = true
        set(value) { field = value; if (!value) stop() }

    private class Pending(val id: String, val text: String, val tag: String, val rate: Float)

    /** Speaks [text] in [langTag] (en-IN, hi-IN, mr-IN). [onEvent] runs on the main thread. */
    fun speak(text: String, langTag: String, rate: Double, onEvent: (Event) -> Unit = {}) {
        val words = text.trim().take(MAX_CHARS)
        val id = "say-${++counter}"
        if (words.isEmpty() || !visible) { onEvent(Event.End); return }
        stop()
        listeners[id] = onEvent
        say(Pending(id, words, langTag, rate.toFloat()))
    }

    private fun say(p: Pending) {
        // An engine that failed to start (none enabled, or updating) is tried again: the person may have fixed it.
        if (failed) { failed = false; tts = null; ready = false }
        val engine = tts
        if (engine == null || !ready) {
            waiting = p
            if (engine == null) start()
            return
        }
        if (!chooseLanguage(engine, p.tag)) { report(p.id, Event.NoVoice); return }
        engine.setSpeechRate(p.rate.coerceIn(0.5f, 2f))
        val params = Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC) }
        if (engine.speak(p.text, TextToSpeech.QUEUE_FLUSH, params, p.id) != TextToSpeech.SUCCESS) {
            // The engine went away (updated or killed): start it fresh next time.
            runCatching { engine.shutdown() }
            tts = null
            ready = false
            report(p.id, Event.Error)
        }
    }

    private fun start() {
        val engine = TextToSpeech(app) { status ->
            main.post {
                if (status != TextToSpeech.SUCCESS) {
                    failed = true
                    runCatching { tts?.shutdown() }
                    tts = null
                    waiting?.let { report(it.id, Event.NoVoice) }
                    waiting = null
                    return@post
                }
                ready = true
                waiting?.let { w -> waiting = null; if (visible) say(w) else report(w.id, Event.End) }
            }
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { main.post { id?.let { _speaking.value = true; listeners[it]?.invoke(Event.Start) } } }
            override fun onDone(id: String?) { main.post { id?.let { report(it, Event.End) } } }
            override fun onStop(id: String?, interrupted: Boolean) { main.post { id?.let { report(it, Event.End) } } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { main.post { id?.let { report(it, Event.Error) } } }
            override fun onError(id: String?, code: Int) {
                main.post { id?.let { report(it, if (code == TextToSpeech.ERROR_NOT_INSTALLED_YET) Event.NoVoice else Event.Error) } }
            }
        })
        tts = engine
    }

    /** The answer's language, else (Marathi) Hindi, else no voice. English falls back to any English voice (1.5 chooseLanguage). */
    private fun chooseLanguage(engine: TextToSpeech, tag: String): Boolean {
        val wanted = Locale.forLanguageTag(tag.ifEmpty { "en-IN" })
        if (usable(engine.setLanguage(wanted))) return true
        if (wanted.language == "mr" && usable(engine.setLanguage(Locale.forLanguageTag("hi-IN")))) return true
        if (wanted.language == "en") {
            if (usable(engine.setLanguage(Locale.UK))) return true
            if (usable(engine.setLanguage(Locale.US))) return true
        }
        return false
    }

    private fun usable(result: Int) = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED

    private fun report(id: String, event: Event) {
        if (event != Event.Start) _speaking.value = false
        val cb = if (event == Event.Start) listeners[id] else listeners.remove(id)
        cb?.invoke(event)
    }

    /** Stops speaking; an answer still waiting for the engine ends quietly. */
    fun stop() {
        waiting?.let { report(it.id, Event.End) }
        waiting = null
        if (ready) runCatching { tts?.stop() }
        // Anyone still waiting for "end" hears it now (onStop may not come for an utterance that never started).
        listeners.keys.toList().forEach { report(it, Event.End) }
        _speaking.value = false
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }

    companion object {
        const val MAX_CHARS = 4000
    }
}
