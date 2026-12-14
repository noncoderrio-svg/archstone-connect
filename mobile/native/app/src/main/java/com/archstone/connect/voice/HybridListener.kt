package com.archstone.connect.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.archstone.connect.R
import com.archstone.connect.data.ApiError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** Why listening could not give words. Each has one plain sentence on the screen. */
enum class VoiceProblem { InCall, MicBlocked, NoRecognizer, TooNoisy, NotHeard, Busy, Failed }

/**
 * One spoken question, heard two ways at once (contract section E.1):
 * - live words on screen from the phone's SpeechRecognizer (on-device when it has the language, partial results,
 *   offline preferred), and
 * - the clip from [AudioCapture] for the CRM's speech-to-text (POST /api/ai/voice/transcribe), used when the admin's
 *   engine says so or the phone's words are weak ([SttChoice]).
 * On Android 13+ both share one microphone (the recogniser reads our audio through a pipe). Older phones use one or
 * the other ([SttChoice.plan]). Before listening: never during a call, audio focus (music pauses), the headset mic when
 * one is connected. Ends on the admin's silence time (with a countdown), when the hold is let go, on Done, or at the
 * clip limit. Main thread only.
 */
class HybridListener(
    context: Context,
    private val server: VoiceServer?,
    private val guard: CallGuard = PhoneCallGuard(context),
) {
    data class Options(
        val lang: VoiceLang,
        val setting: SttSetting,
        val geminiReady: Boolean,
        val silenceSeconds: Double?,
        val maxClipSeconds: Int,
        /** Tap-to-talk ends on silence; hold-to-talk ends when the finger lifts. */
        val autoStop: Boolean,
    )

    interface Events {
        fun onListening() {}
        /** 0..1 for the level meter. */
        fun onLevel(level: Float) {}
        fun onPartial(text: String) {}
        /** Quiet time left before it stops by itself (ms), or null while the person speaks. */
        fun onCountdown(ms: Long?) {}
        /** A plain note that is not an error ("No internet — trying on-phone recognition"). */
        fun onNote(text: String) {}
        /** Writing the clip down on the server. */
        fun onTranscribing() {}
        /** The words ("" = nothing heard) and the language they were in, when known. */
        fun onWords(text: String, lang: VoiceLang?)
        fun onProblem(problem: VoiceProblem, message: String)
    }

    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val route = AudioRoute(app)
    private val capture = AudioCapture(app, guard)

    private var job: Job? = null
    private var turn = 0
    private var recognizer: SpeechRecognizer? = null
    private var readEnd: ParcelFileDescriptor? = null
    private var stopNow: CompletableDeferred<Unit>? = null
    private var phoneFinal: CompletableDeferred<SttChoice.Heard?>? = null
    private var lastPartial = ""

    val recognizerAvailable: Boolean get() = runCatching { SpeechRecognizer.isRecognitionAvailable(app) }.getOrDefault(false)
    fun micAllowed() = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val listening get() = job?.isActive == true

    /** Can this phone listen at all (its recogniser, or a recorder plus the server)? */
    fun canListen(geminiReady: Boolean): Boolean = recognizerAvailable || (geminiReady && server != null)

    fun start(o: Options, ev: Events) {
        cancel()
        val t = ++turn
        job = scope.launch {
            try {
                run(t, o, ev)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (t == turn) ev.onProblem(VoiceProblem.Failed, str(R.string.voice_failed))
            } finally {
                cleanup()
            }
        }
    }

    /** Stop now and use what was heard (Done, the hold was let go). */
    fun finish() { stopNow?.complete(Unit) }

    /** Stop and forget: no words come. */
    fun cancel() {
        turn++
        job?.cancel()
        job = null
        cleanup()
    }

    private suspend fun run(t: Int, o: Options, ev: Events) {
        if (guard.inCall()) { ev.onProblem(VoiceProblem.InCall, str(R.string.voice_in_call)); return }
        if (!micAllowed()) { ev.onProblem(VoiceProblem.MicBlocked, str(R.string.voice_mic_blocked)); return }
        val online = route.online()
        val shareAudio = Build.VERSION.SDK_INT >= 33
        var plan = SttChoice.plan(o.setting, o.lang, recognizerAvailable, shareAudio, o.geminiReady && server != null, online)
        if (!plan.usable) {
            ev.onProblem(VoiceProblem.NoRecognizer, str(if (!online) R.string.voice_no_recognizer_offline else R.string.voice_no_recognizer))
            return
        }
        if (!online) ev.onNote(str(R.string.voice_offline))

        val stop = CompletableDeferred<Unit>().also { stopNow = it }
        // An incoming call (or another app) takes the audio focus: stop at once.
        var lostToCall = false
        route.requestFocus {
            if (guard.inCall()) lostToCall = true
            stop.complete(Unit)
        }
        val headset = route.headset()
        val bluetooth = headset == AudioRoute.Headset.Bluetooth && route.connectBluetooth()
        if (t != turn) return
        route.earcon(true)
        delay(160) // the start tone is not part of the question

        val gate = SpeechGate(o.silenceSeconds)
        var full = false
        var pipeWrite: ParcelFileDescriptor? = null
        if (plan.record) {
            if (plan.live && shareAudio) {
                val pair = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull()
                if (pair != null) { readEnd = pair[0]; pipeWrite = pair[1] }
            }
            val started = capture.start(o.maxClipSeconds, route.preferredInput(), bluetooth, pipeWrite, object : AudioCapture.Frames {
                override fun onFrame(rms: Double, nowMs: Long) {
                    if (t != turn) return
                    ev.onLevel(Levels.meter(rms))
                    val e = gate.push(rms, nowMs)
                    ev.onCountdown(if (o.autoStop) gate.remainingMs(nowMs) else null)
                    if (o.autoStop && (e == GateEvent.End || e == GateEvent.NoSpeech)) stop.complete(Unit)
                }

                override fun onFull() { full = true; stop.complete(Unit) }
            })
            when (started) {
                AudioCapture.Start.Ok -> Unit
                AudioCapture.Start.InCall -> { ev.onProblem(VoiceProblem.InCall, str(R.string.voice_in_call)); return }
                AudioCapture.Start.Denied -> { ev.onProblem(VoiceProblem.MicBlocked, str(R.string.voice_mic_blocked)); return }
                AudioCapture.Start.Failed -> {
                    closeFd(pipeWrite); closeFd(readEnd); readEnd = null
                    if (!plan.live) { ev.onProblem(VoiceProblem.Busy, str(R.string.voice_mic_busy)); return }
                    plan = plan.copy(record = false, serverFirst = false)
                }
            }
        }
        if (plan.live) {
            val shared = readEnd
            if (!startRecognizer(t, o, plan, shared, gate, ev, stop)) {
                if (!plan.record) { ev.onProblem(VoiceProblem.NoRecognizer, str(R.string.voice_service_failed)); return }
                plan = plan.copy(live = false, serverFirst = true)
            }
        }
        ev.onListening()

        // Wait for the end: silence, Done / release, the clip limit, a lost focus, or the recogniser finishing alone.
        val phoneDone = phoneFinal
        withTimeoutOrNull((o.maxClipSeconds + 2) * 1000L) {
            if (plan.record) stop.await()
            else select<Unit> {
                stop.onAwait { }
                phoneDone?.onAwait { }
            }
        }
        if (t != turn) return
        ev.onCountdown(null)
        route.earcon(false)
        val clip = if (plan.record) capture.stop() else ShortArray(0)
        if (lostToCall) { ev.onProblem(VoiceProblem.InCall, str(R.string.voice_in_call)); return }

        // The phone's final words (it gets a moment to finish after the audio ends).
        recognizer?.let { r -> runCatching { r.stopListening() } }
        closeFd(readEnd); readEnd = null
        val phone: SttChoice.Heard? = phoneDone?.let { d -> withTimeoutOrNull(1500) { d.await() } }
            ?: lastPartial.takeIf { it.isNotBlank() }?.let { SttChoice.Heard(it) }
        destroyRecognizer()
        if (t != turn) return

        if (plan.record && !gate.heard && phone?.text.isNullOrBlank()) {
            if (gate.tooNoisy) ev.onProblem(VoiceProblem.TooNoisy, str(R.string.voice_too_noisy)) else ev.onWords("", null)
            return
        }
        var serverWords: Transcript? = null
        if (SttChoice.askServer(plan, phone, o.lang) && clip.isNotEmpty() && gate.heard && server != null) {
            ev.onTranscribing()
            try {
                serverWords = server.transcribe(Wav.encode(clip), o.lang)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (t != turn) return
                // The phone's own words still count when the server can't help.
                if (phone == null || phone.text.isBlank()) { ev.onProblem(VoiceProblem.Failed, VoiceServer.problem(e)); return }
                ev.onNote(VoiceServer.problem(e))
            }
        }
        if (t != turn) return
        val words = SttChoice.pick(plan, phone, serverWords?.text, o.lang).orEmpty()
        val lang = if (serverWords != null && words == serverWords.text.trim()) VoiceLang.of(serverWords.language) else VoiceLanguages.detect(words, o.lang)
        if (full) ev.onNote(str(R.string.voice_clip_full, o.maxClipSeconds))
        ev.onWords(words, lang)
    }

    private fun startRecognizer(
        t: Int, o: Options, plan: SttPlan, shared: ParcelFileDescriptor?, gate: SpeechGate, ev: Events, stop: CompletableDeferred<Unit>,
    ): Boolean {
        val onDevice = Build.VERSION.SDK_INT >= 33 && runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(app) }.getOrDefault(false)
        val r = runCatching {
            if (onDevice && Build.VERSION.SDK_INT >= 33) SpeechRecognizer.createOnDeviceSpeechRecognizer(app) else SpeechRecognizer.createSpeechRecognizer(app)
        }.getOrNull() ?: return false
        recognizer = r
        lastPartial = ""
        val final = CompletableDeferred<SttChoice.Heard?>().also { phoneFinal = it }
        var triedNormal = !onDevice
        r.setRecognitionListener(object : RecognitionListener {
            private fun live() = recognizer === r && t == turn
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                // Our own meter runs when we capture; otherwise the recogniser's level drives it.
                if (live() && !plan.record) ev.onLevel(Levels.meterFromRecognizerDb(rmsdB))
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                if (!live()) return
                val top = WakePolicy.topResult(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
                if (top.isNotEmpty()) { lastPartial = top; ev.onPartial(top) }
            }
            override fun onResults(results: Bundle?) {
                if (!live()) return
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val conf = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)?.firstOrNull()
                val top = WakePolicy.topResult(list).ifEmpty { lastPartial }
                if (top.isNotEmpty()) ev.onPartial(top)
                final.complete(SttChoice.Heard(top, conf))
            }
            override fun onError(error: Int) {
                if (!live()) return
                when (error) {
                    WakePolicy.ERROR_INSUFFICIENT_PERMISSIONS -> { ev.onProblem(VoiceProblem.MicBlocked, str(R.string.voice_mic_blocked)); cancel() }
                    WakePolicy.ERROR_LANGUAGE_NOT_SUPPORTED, WakePolicy.ERROR_LANGUAGE_UNAVAILABLE -> {
                        // The on-device recogniser lacks the language: the normal one (its own mic) when we don't record.
                        if (!triedNormal && !plan.record) {
                            triedNormal = true
                            destroyRecognizer()
                            val n = runCatching { SpeechRecognizer.createSpeechRecognizer(app) }.getOrNull()
                            if (n != null) { recognizer = n; n.setRecognitionListener(this); runCatching { n.startListening(intent(o, plan, null)) }; return }
                        }
                        if (!plan.record) ev.onNote(str(R.string.voice_lang_missing, o.lang.label))
                        final.complete(null)
                        if (!plan.record) stop.complete(Unit)
                    }
                    WakePolicy.ERROR_NETWORK, WakePolicy.ERROR_NETWORK_TIMEOUT, WakePolicy.ERROR_SERVER_DISCONNECTED -> {
                        if (!plan.record) ev.onNote(str(R.string.voice_needs_internet))
                        final.complete(null)
                        if (!plan.record) stop.complete(Unit)
                    }
                    else -> {
                        // No match, silence, busy: the clip (when there is one) still decides.
                        final.complete(null)
                        if (!plan.record) stop.complete(Unit)
                    }
                }
            }
        })
        return runCatching { r.startListening(intent(o, plan, shared)) }.isSuccess
    }

    private fun intent(o: Options, plan: SttPlan, shared: ParcelFileDescriptor?): Intent {
        // When we capture, our own silence timer ends the question; the recogniser must not stop first.
        val silence = if (plan.record) 15_000L else (effectiveSilenceSeconds(o.silenceSeconds) * 1000).toLong()
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, VoiceLanguages.recognizerTag(o.lang))
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.packageName)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silence)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silence)
        if (shared != null && Build.VERSION.SDK_INT >= 33) {
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, shared)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Wav.SAMPLE_RATE)
        }
        return i
    }

    private fun destroyRecognizer() {
        val r = recognizer ?: return
        recognizer = null
        runCatching { r.cancel() }
        runCatching { r.destroy() }
    }

    private fun closeFd(fd: ParcelFileDescriptor?) { runCatching { fd?.close() } }

    private fun cleanup() {
        stopNow = null
        phoneFinal = null
        if (capture.active) capture.cancel()
        destroyRecognizer()
        closeFd(readEnd); readEnd = null
        route.release()
    }

    fun dispose() {
        cancel()
    }

    private fun str(id: Int, vararg args: Any): String = app.getString(id, *args)
}
