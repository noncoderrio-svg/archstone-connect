package com.archstone.connect.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.io.FileOutputStream

/**
 * THE ONLY PLACE IN THE APP THAT USES AudioRecord (owner-approved exception, contract section E).
 *
 * It captures the person's spoken question for the AI assistant, and nothing else:
 * - only while the assistant screen is open and the mic button is active (started by the person's tap or hold, or by
 *   "Hey CRM" while the app is on screen); the assistant stops it when the screen goes away;
 * - never during a phone call: [start] refuses when [CallGuard] says a call is ringing or going on;
 * - never for calls, never in the background, never in a service; call sync never uses it;
 * - 16 kHz mono, at most the admin's clip length, kept in memory only (never written to a file) and handed to the
 *   assistant, which sends it to the CRM's own speech-to-text and then drops it.
 * The static test (VoiceCaptureTest) fails the build if AudioRecord appears in any other file.
 */
class AudioCapture(context: Context, private val guard: CallGuard) {
    enum class Start { Ok, InCall, Denied, Failed }

    interface Frames {
        /** Every ~20 ms on the main thread: the level (rms 0..1) and the clock. */
        fun onFrame(rms: Double, nowMs: Long)
        /** The admin's clip length was reached; [stop] gives the clip. */
        fun onFull()
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    private val effects = mutableListOf<AudioEffect>()
    @Volatile private var running = false
    private var buffer = ShortArray(0)
    @Volatile private var filled = 0
    private var pipe: FileOutputStream? = null

    val active get() = running

    private fun micAllowed() = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * Starts capturing. [share] (Android 13+) is the write end of a pipe the phone's recogniser reads, so both listen to
     * the one microphone. [bluetooth] = a Bluetooth headset's mic is open (uses the call-style source it needs).
     */
    @SuppressLint("MissingPermission")
    fun start(maxSeconds: Int, preferred: AudioDeviceInfo?, bluetooth: Boolean, share: ParcelFileDescriptor?, frames: Frames): Start {
        stop()
        if (guard.inCall()) return Start.InCall
        if (!micAllowed()) return Start.Denied
        val rate = Wav.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return Start.Failed
        val source = if (bluetooth) SOURCE_VOICE_COMMUNICATION else SOURCE_VOICE_RECOGNITION
        val r = try {
            AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, rate / 5 * 2))
        } catch (e: RuntimeException) {
            return Start.Failed
        }
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return Start.Failed }
        if (preferred != null) runCatching { r.setPreferredDevice(preferred) }
        cleanAudio(r.audioSessionId)
        try {
            r.startRecording()
        } catch (e: RuntimeException) {
            releaseEffects(); r.release(); return Start.Failed
        }
        if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { releaseEffects(); r.release(); return Start.Failed }
        record = r
        buffer = ShortArray(Wav.maxSamples(maxSeconds))
        filled = 0
        pipe = share?.let { ParcelFileDescriptor.AutoCloseOutputStream(it) }
        running = true
        thread = Thread({ loop(r, frames) }, "assistant-mic").also { it.start() }
        return Start.Ok
    }

    /** Noise suppression, echo cancelling and automatic gain, where the phone has them. */
    private fun cleanAudio(session: Int) {
        if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(session)?.also { it.enabled = true; effects.add(it) } }
        if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(session)?.also { it.enabled = true; effects.add(it) } }
        if (AutomaticGainControl.isAvailable()) runCatching { AutomaticGainControl.create(session)?.also { it.enabled = true; effects.add(it) } }
    }

    private fun loop(r: AudioRecord, frames: Frames) {
        val chunk = ShortArray(Wav.SAMPLE_RATE / 50) // 20 ms
        val bytes = ByteArray(chunk.size * 2)
        while (running) {
            val n = try { r.read(chunk, 0, chunk.size) } catch (e: RuntimeException) { -1 }
            if (n < 0) break
            if (n == 0) continue
            val room = buffer.size - filled
            val take = minOf(room, n)
            if (take > 0) { System.arraycopy(chunk, 0, buffer, filled, take); filled += take }
            pipe?.let { out ->
                for (i in 0 until n) { val s = chunk[i].toInt(); bytes[i * 2] = s.toByte(); bytes[i * 2 + 1] = (s shr 8).toByte() }
                // The recogniser stopped reading (it finished or failed): stop feeding it, keep the clip.
                runCatching { out.write(bytes, 0, n * 2) }.onFailure { closePipe() }
            }
            val rms = Levels.rms(chunk, n)
            val now = SystemClock.elapsedRealtime()
            val full = filled >= buffer.size
            main.post { if (running) { frames.onFrame(rms, now); if (full) frames.onFull() } }
            if (full) break
        }
    }

    private fun closePipe() {
        val p = pipe ?: return
        pipe = null
        runCatching { p.close() }
    }

    /** Stops and returns what was captured (empty when nothing). The clip is only in memory. */
    fun stop(): ShortArray {
        val r = record
        running = false
        thread?.let { t -> runCatching { t.join(300) } }
        thread = null
        closePipe()
        if (r != null) {
            runCatching { r.stop() }
            runCatching { r.release() }
        }
        record = null
        releaseEffects()
        val out = buffer.copyOf(filled)
        buffer = ShortArray(0)
        filled = 0
        return out
    }

    /** Stops and forgets the clip. */
    fun cancel() { stop() }

    private fun releaseEffects() {
        effects.forEach { runCatching { it.release() } }
        effects.clear()
    }

    companion object {
        // MediaRecorder.AudioSource values, written as numbers (the same on every Android version).
        const val SOURCE_VOICE_RECOGNITION = 6
        const val SOURCE_VOICE_COMMUNICATION = 7
    }
}
