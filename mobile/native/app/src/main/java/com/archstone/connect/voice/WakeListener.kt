package com.archstone.connect.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat

/**
 * The "Hey CRM" listening loop (port of app 1.5 MainActivity startWake / listenForWake / createWakeRecognizer).
 * Only while the person switched it on, only while the app is on screen: never in the background, never in a service,
 * never at app start by itself. The phone's own speech service listens; this app records nothing (no MediaRecorder,
 * no AudioRecord) and nothing reaches the CRM until the phrase is heard. Main thread only.
 */
class WakeListener(context: Context, private val events: Events) {
    enum class State { Listening, Stopped, Denied, Unsupported, Error }

    interface Events {
        fun onState(state: State)
        /** Words heard; [final] = the recogniser finished this turn. */
        fun onHeard(text: String, final: Boolean)
        /** A turn ended with nothing more to come (silence or an error). */
        fun onTurnEnd()
    }

    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val restart = Runnable { listen() }
    private val stoppedReport = Runnable { events.onState(State.Stopped) }
    /** Never listens during a phone call (the mic belongs to the call). */
    private val guard: CallGuard = PhoneCallGuard(context)
    /**
     * Some phones' speech services hang without any callback after a busy moment. If nothing is heard back within
     * [WakePolicy.WATCHDOG_MS] the listener is rebuilt and started again with the usual back-off.
     */
    private val watchdog = Runnable {
        if (!wanted || !visible) return@Runnable
        destroyRecognizer()
        fails++
        again(WakePolicy.failDelay(fails))
    }

    val canListen: Boolean by lazy { runCatching { SpeechRecognizer.isRecognitionAvailable(app) }.getOrDefault(false) }

    private var wanted = false
    private var visible = false
    private var lang = "en-IN"
    private var recognizer: SpeechRecognizer? = null
    /** Try the on-device listener first (private, often no beep); drop to the normal one if it lacks the language. */
    private var onDevicePreferred = true
    private var quiet = 0
    private var fails = 0

    val running get() = wanted

    private fun micAllowed() = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Turns listening on (the permission must already be granted: the switch asks for it right after the tap). */
    fun start(langTag: String) {
        handler.removeCallbacks(stoppedReport)
        if (!canListen) { events.onState(State.Unsupported); return }
        if (!micAllowed()) { wanted = false; events.onState(State.Denied); return }
        val newLang = langTag != lang
        lang = langTag
        // Already on: keep its rhythm (a pending retry or back-off stays as it is).
        if (wanted && !newLang) return
        if (newLang) destroyRecognizer()
        wanted = true
        quiet = 0
        fails = 0
        if (visible) listen()
    }

    /** Turns listening off. The mic is let go a moment before "stopped" is told, so the assistant can use it. */
    fun stop() {
        val was = wanted || recognizer != null
        wanted = false
        handler.removeCallbacks(restart)
        handler.removeCallbacks(watchdog)
        destroyRecognizer()
        if (was) {
            handler.removeCallbacks(stoppedReport)
            handler.postDelayed(stoppedReport, 150)
        }
    }

    /** The app came on screen or went away (1.5 onResume / onPause). The wish to listen is kept. */
    fun setVisible(on: Boolean) {
        if (visible == on) return
        visible = on
        if (on) {
            handler.removeCallbacks(restart)
            if (wanted) handler.postDelayed(restart, 500)
        } else {
            handler.removeCallbacks(restart)
            handler.removeCallbacks(watchdog)
            destroyRecognizer()
            if (wanted) events.onState(State.Stopped)
        }
    }

    private fun listen() {
        handler.removeCallbacks(restart)
        handler.removeCallbacks(watchdog)
        if (!wanted || !visible) return
        if (guard.inCall()) { again(WakePolicy.CALL_RECHECK_MS); return }
        if (!micAllowed()) {
            wanted = false
            destroyRecognizer()
            events.onState(State.Denied)
            return
        }
        try {
            val r = recognizer ?: createRecognizer().also { recognizer = it }
            r.startListening(intent())
            handler.postDelayed(watchdog, WakePolicy.WATCHDOG_MS)
        } catch (e: RuntimeException) {
            destroyRecognizer()
            fails++
            again(WakePolicy.failDelay(fails))
        }
    }

    private fun createRecognizer(): SpeechRecognizer {
        // The same check picks the recogniser and later tells which one failed.
        val onDevice = onDevicePreferred && Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(app)
        val r = if (onDevice && Build.VERSION.SDK_INT >= 33) SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
        else SpeechRecognizer.createSpeechRecognizer(app)
        r.setRecognitionListener(object : RecognitionListener {
            // Every event checks it is still the live listener: an old one may report late after being stopped.
            private fun live() = (r === recognizer && wanted).also { if (it) handler.removeCallbacks(watchdog) }

            override fun onReadyForSpeech(params: Bundle?) { if (live()) events.onState(State.Listening) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                if (!live()) return
                val top = WakePolicy.topResult(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
                if (top.isNotEmpty()) events.onHeard(top, false)
            }

            override fun onResults(results: Bundle?) {
                if (!live()) return
                val top = WakePolicy.topResult(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
                fails = 0
                if (top.isEmpty()) quiet++ else { quiet = 0; events.onHeard(top, true) }
                if (!wanted) return // The phrase was heard and listening stopped.
                events.onTurnEnd()
                again(WakePolicy.quietDelay(quiet))
            }

            override fun onError(error: Int) {
                if (!live()) return
                when (WakePolicy.onError(error, onDevice)) {
                    WakePolicy.OnError.Denied -> {
                        wanted = false
                        destroyRecognizer()
                        events.onState(State.Denied)
                    }
                    WakePolicy.OnError.Quiet -> {
                        // Normal silence: listen again, slower after a run of quiet turns.
                        quiet++
                        events.onTurnEnd()
                        again(WakePolicy.quietDelay(quiet))
                    }
                    WakePolicy.OnError.Busy -> {
                        destroyRecognizer()
                        again(1000)
                    }
                    WakePolicy.OnError.UseNormalRecognizer -> {
                        destroyRecognizer()
                        onDevicePreferred = false
                        again(250)
                    }
                    WakePolicy.OnError.Unsupported -> {
                        events.onState(State.Unsupported)
                        stop()
                    }
                    WakePolicy.OnError.Retry -> {
                        destroyRecognizer()
                        fails++
                        events.onTurnEnd()
                        again(WakePolicy.failDelay(fails))
                    }
                }
            }
        })
        return r
    }

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.packageName)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)

    private fun again(delayMs: Long) {
        handler.removeCallbacks(restart)
        if (wanted && visible) handler.postDelayed(restart, delayMs)
    }

    private fun destroyRecognizer() {
        val r = recognizer ?: return
        recognizer = null
        runCatching { r.cancel() }
        runCatching { r.destroy() }
    }
}
