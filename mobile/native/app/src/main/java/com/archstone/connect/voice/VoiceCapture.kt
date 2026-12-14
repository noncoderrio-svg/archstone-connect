package com.archstone.connect.voice

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * The assistant's voice capture rules (contract section E), kept free of Android so the JVM tests check them.
 * The Android parts (AudioCapture, AudioRoute, HybridListener) only feed these numbers and follow their answers.
 */

// ---------- End of speech (port of shared/voiceCapture.ts createSpeechGate) ----------

/** The device never waits less than this after speech before it ends a question (web MIN_SILENCE_SECONDS). */
const val MIN_SILENCE_SECONDS = 2.0
const val DEFAULT_SILENCE_SECONDS = 2.5
private const val MAX_SILENCE_SECONDS = 5.0

/** The admin's silence setting as it is used: at least 2.0 s, at most 5 s; missing or unreadable gives 2.5 s. */
fun effectiveSilenceSeconds(saved: Double?): Double {
    if (saved == null || !saved.isFinite() || saved <= 0) return DEFAULT_SILENCE_SECONDS
    return min(MAX_SILENCE_SECONDS, max(MIN_SILENCE_SECONDS, saved))
}

enum class GateEvent { Calibrating, Waiting, SpeechStart, Speaking, Pause, End, NoSpeech }

/**
 * Decides when a spoken question starts and ends, from sound levels (root mean square, 0 to 1), the same way the web
 * does: the room level comes from the first frames; speech counts after ~250 ms of loud sound; the question ends only
 * after the silence setting (at least 2 s) of quiet AFTER speech, and never sooner than 1.2 s after the first speech.
 * [remainingMs] is what the screen counts down while the person is quiet.
 */
class SpeechGate(
    silenceSeconds: Double?,
    noSpeechSeconds: Double = 8.0,
    private val calibrateMs: Long = 350,
    private val speechMs: Long = 250,
    private val minSpeechMs: Long = 1200,
) {
    val silenceMs: Long = (effectiveSilenceSeconds(silenceSeconds) * 1000).toLong()
    private val noSpeechMs: Long = (max(1.0, noSpeechSeconds) * 1000).toLong()

    private var startedAt: Long? = null
    private var lastAt = 0L
    var noise = 0.0
        private set
    private var calibrated = 0.0
    private var measured = false
    private var loudMs = 0L
    private var dipMs = 0L
    private var runStartedAt = 0L
    var heard = false
        private set
    private var firstSpeechAt = 0L
    private var quietSince = 0L
    private var finished: GateEvent? = null
    /** The loudest level heard so far (for "too noisy"). */
    var peak = 0.0
        private set

    val done get() = finished != null
    val threshold get() = max(MIN_THRESHOLD, noise * SPEECH_RATIO)

    fun push(rawRms: Double, nowMs: Long): GateEvent {
        finished?.let { return it }
        val rms = if (rawRms.isFinite() && rawRms > 0) rawRms else 0.0
        peak = max(peak, rms)
        val start = startedAt ?: nowMs.also { startedAt = it; lastAt = it }
        val dt = min(MAX_FRAME_MS, max(0L, nowMs - lastAt))
        lastAt = nowMs
        val elapsed = nowMs - start

        if (elapsed < calibrateMs || !measured) {
            if (rms >= SILENT_FRAME) {
                noise = max(MIN_NOISE, if (measured) min(noise, rms) else rms)
                calibrated = noise
                measured = true
            }
            if (elapsed < calibrateMs) return GateEvent.Calibrating
            if (!measured) { noise = MIN_NOISE; calibrated = MIN_NOISE }
        }

        val loud = rms > threshold
        if (loud) {
            if (loudMs == 0L) runStartedAt = nowMs - dt
            loudMs += dt
            dipMs = 0
            quietSince = 0
        } else {
            dipMs += dt
            if (dipMs > DIP_MS) loudMs = 0
            if (rms < noise) noise = max(MIN_NOISE, noise + (rms - noise) * 0.2)
            else if (dipMs > DIP_MS) noise = min(max(calibrated * 2, MIN_NOISE), noise + (rms - noise) * 0.002)
            if (heard && quietSince == 0L) quietSince = nowMs
        }

        if (!heard) {
            if (loudMs >= speechMs) {
                heard = true
                firstSpeechAt = runStartedAt
                return GateEvent.SpeechStart
            }
            if (elapsed >= noSpeechMs) return GateEvent.NoSpeech.also { finished = it }
            return GateEvent.Waiting
        }
        if (loud) return GateEvent.Speaking
        if (quietSince != 0L && nowMs - quietSince >= silenceMs && nowMs - firstSpeechAt >= minSpeechMs) return GateEvent.End.also { finished = it }
        return GateEvent.Pause
    }

    /** Milliseconds of quiet left before the question ends, or null while speaking / before speech. */
    fun remainingMs(nowMs: Long): Long? {
        if (!heard || quietSince == 0L || finished != null) return null
        return max(0L, silenceMs - (nowMs - quietSince))
    }

    /** No speech was heard but the room was loud all along: tell the person it is too noisy. */
    val tooNoisy: Boolean get() = !heard && noise >= NOISY_ROOM

    companion object {
        private const val MIN_THRESHOLD = 0.015
        private const val MIN_NOISE = 0.002
        private const val SPEECH_RATIO = 3.0
        private const val DIP_MS = 150L
        private const val SILENT_FRAME = 1e-4
        private const val MAX_FRAME_MS = 100L
        /** A room this loud (traffic, a crowd, a fan next to the phone) hides normal speech. */
        const val NOISY_ROOM = 0.06
    }
}

// ---------- Sound levels ----------

object Levels {
    /** Root mean square of 16-bit samples, 0 to 1. */
    fun rms(samples: ShortArray, count: Int = samples.size): Double {
        if (count <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until count) { val s = samples[i] / 32768.0; sum += s * s }
        return sqrt(sum / count)
    }

    /** The meter's height (0 to 1) for a level: logarithmic, so quiet speech still moves it. -60 dBFS is the floor. */
    fun meter(rms: Double): Float {
        if (rms <= 0 || !rms.isFinite()) return 0f
        val db = 20 * log10(rms)
        return ((db + 60) / 60).coerceIn(0.0, 1.0).toFloat()
    }

    /** The recogniser's own level (onRmsChanged, about -2 to 10 dB) as a meter height, for phones that can't share audio. */
    fun meterFromRecognizerDb(db: Float): Float = ((db + 2f) / 12f).coerceIn(0f, 1f)
}

// ---------- The clip sent to the server ----------

/**
 * 16-bit PCM WAV, the format the server's voiceClipType accepts ("RIFF....WAVE"). 16 kHz mono = 32 KB a second,
 * under the server's 64 KB-a-second clip limit.
 */
object Wav {
    const val SAMPLE_RATE = 16_000
    const val HEADER_BYTES = 44
    const val MIME = "audio/wav"

    fun encode(pcm: ShortArray, count: Int = pcm.size, sampleRate: Int = SAMPLE_RATE, channels: Int = 1): ByteArray {
        val dataBytes = count * 2
        val out = ByteArray(HEADER_BYTES + dataBytes)
        fun str(at: Int, s: String) = s.forEachIndexed { i, ch -> out[at + i] = ch.code.toByte() }
        fun u32(at: Int, v: Int) { out[at] = v.toByte(); out[at + 1] = (v shr 8).toByte(); out[at + 2] = (v shr 16).toByte(); out[at + 3] = (v shr 24).toByte() }
        fun u16(at: Int, v: Int) { out[at] = v.toByte(); out[at + 1] = (v shr 8).toByte() }
        str(0, "RIFF"); u32(4, 36 + dataBytes); str(8, "WAVE")
        str(12, "fmt "); u32(16, 16); u16(20, 1); u16(22, channels); u32(24, sampleRate)
        u32(28, sampleRate * channels * 2); u16(32, channels * 2); u16(34, 16)
        str(36, "data"); u32(40, dataBytes)
        var o = HEADER_BYTES
        for (i in 0 until count) { val s = pcm[i].toInt(); out[o++] = s.toByte(); out[o++] = (s shr 8).toByte() }
        return out
    }

    /** The server's limit for a clip of [maxSeconds] (server/routes/aiExec.ts maxClipBytes). */
    fun serverLimitBytes(maxSeconds: Int): Int = 64 * 1024 * maxSeconds + 64 * 1024

    /** Samples that fit in [maxSeconds] at 16 kHz mono. */
    fun maxSamples(maxSeconds: Int): Int = SAMPLE_RATE * maxSeconds.coerceIn(1, 60)
}

// ---------- Which engine turns speech into words ----------

enum class SttSetting { Auto, Gemini, Browser;
    companion object {
        fun of(s: String?): SttSetting = when (s?.lowercase()) { "gemini" -> Gemini; "browser" -> Browser; else -> Auto }
    }
}

/**
 * How one question is heard.
 * - [live]: the phone's recogniser shows words while the person speaks (and may give the final words).
 * - [record]: the clip is kept (AudioRecord) so the server can write it down.
 * - [serverFirst]: the server's words are used whenever it answers; otherwise only when the phone's words are weak.
 */
data class SttPlan(val live: Boolean, val record: Boolean, val serverFirst: Boolean) {
    val usable get() = live || record

    companion object {
        val NONE = SttPlan(live = false, record = false, serverFirst = false)
    }
}

object SttChoice {
    /**
     * - gemini: the server writes every question down; live words on screen when the phone can share its audio.
     * - browser: the phone's recogniser; the server only when the phone heard nothing usable.
     * - auto: the phone for English and Hindi, checked for weak results; Marathi goes to the server (the phone's
     *   Marathi is often poor), as the web does.
     * Offline: the phone's recogniser alone ("No internet — trying on-phone recognition").
     * [shareAudio] = the recogniser can listen to our own audio (Android 13+), so both can run on one microphone.
     */
    fun plan(
        setting: SttSetting,
        lang: VoiceLang,
        recognizer: Boolean,
        shareAudio: Boolean,
        geminiReady: Boolean,
        online: Boolean,
    ): SttPlan {
        val server = geminiReady && online
        if (!server) return if (recognizer) SttPlan(live = true, record = false, serverFirst = false) else SttPlan.NONE
        if (!recognizer) return SttPlan(live = false, record = true, serverFirst = true)
        val serverFirst = setting == SttSetting.Gemini || (setting == SttSetting.Auto && lang == VoiceLang.Mr)
        return when {
            // One microphone feeds both: live words and a clip for the server.
            shareAudio -> SttPlan(live = true, record = true, serverFirst = serverFirst)
            // Older phones: one or the other. The server when it comes first, else the phone (no clip to check against).
            serverFirst -> SttPlan(live = false, record = true, serverFirst = true)
            else -> SttPlan(live = true, record = false, serverFirst = false)
        }
    }

    /** The phone's words for a question. */
    data class Heard(val text: String, val confidence: Float? = null)

    private val DEVANAGARI = Regex("[\\u0900-\\u097F]")
    private val LATIN = Regex("[A-Za-z]")
    private val DIGITS_OR_NUMBER_WORDS = Regex(
        "\\d|\\b(zero|one|two|three|four|five|six|seven|eight|nine|ten|hundred|thousand|lakh|lac|crore|teen|chaar|paanch|panch|chhe|chah|saat|aath|nau|das|shunya)\\b",
        RegexOption.IGNORE_CASE,
    )
    /** Hinglish words a recogniser writes in Latin letters while the person speaks Hindi or Marathi. */
    private val HINGLISH = Regex(
        "\\b(kya|kitne|kitna|mera|meri|mere|mujhe|aaj|kal|wala|wali|hai|hain|nahi|karo|kar|batao|dikhao|bhejo|kaun|kab|kaha|kahan|aur|lekin|abhi|kaise|majha|majhe|aahe|kiti|sang|dakhva)\\b",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The phone's words are too weak to trust: nothing, a fragment, low confidence, mixed Hindi-English ("Hinglish"),
     * Hindi/Marathi chosen but only Latin letters came back, or numbers (phone numbers, amounts) that recognisers often
     * split. Then the server is asked (when there is a clip). The phone's words are never "fixed" by guessing.
     */
    fun weak(heard: Heard, lang: VoiceLang): Boolean {
        val t = heard.text.trim()
        if (t.isEmpty() || isFragment(t)) return true
        if (heard.confidence != null && heard.confidence in 0f..1f && heard.confidence > 0f && heard.confidence < LOW_CONFIDENCE) return true
        val dev = DEVANAGARI.containsMatchIn(t)
        val lat = LATIN.containsMatchIn(t)
        if (dev && lat) return true
        if (lang != VoiceLang.En && !dev && lat) return true
        if (lang == VoiceLang.En && HINGLISH.containsMatchIn(t)) return true
        if (DIGITS_OR_NUMBER_WORDS.containsMatchIn(t)) return true
        return false
    }

    const val LOW_CONFIDENCE = 0.6f

    /**
     * The words to use: the server's when it should come first or the phone's were weak and the server gave some;
     * else the phone's. Null = nothing usable was heard.
     */
    fun pick(plan: SttPlan, phone: Heard?, server: String?, lang: VoiceLang): String? {
        val s = server?.trim().orEmpty()
        val p = phone?.text?.trim().orEmpty()
        if (plan.serverFirst && s.isNotEmpty()) return s
        if (p.isNotEmpty() && !weak(phone!!, lang)) return p
        if (s.isNotEmpty()) return s
        return p.ifEmpty { null }
    }

    /** Does the server need asking for this question? */
    fun askServer(plan: SttPlan, phone: Heard?, lang: VoiceLang): Boolean =
        plan.record && (plan.serverFirst || phone == null || weak(phone, lang))

    /** A transcript too short to be a question (shared/voiceCapture.ts isFragment). */
    fun isFragment(text: String?): Boolean {
        val words = (text ?: "").split(Regex("\\s+")).map { it.replace(Regex("[^\\p{L}\\p{M}\\p{N}]"), "") }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        if (words.size > 1) return false
        val w = words[0]
        val letters = if (DEVANAGARI.containsMatchIn(w)) Regex("[\\p{L}\\p{M}]").findAll(w).count() else Regex("\\p{L}").findAll(w).count()
        return letters < 4 && !w.all { it.isDigit() }
    }
}

// ---------- Languages ----------

object VoiceLanguages {
    /** The recogniser's language tag (EXTRA_LANGUAGE) and the server's ?lang= code for each language. */
    fun recognizerTag(l: VoiceLang): String = l.tag
    fun serverCode(l: VoiceLang): String = l.code

    /**
     * The order to try when the person did not pick one: their pick, then the admin's default, then the rest of the
     * admin's languages. Only languages the admin switched on.
     */
    fun tryOrder(picked: VoiceLang?, defaultCode: String?, allowed: List<String>): List<VoiceLang> {
        val on = allowed.mapNotNull { VoiceLang.of(it) }.ifEmpty { listOf(VoiceLang.En) }
        return (listOfNotNull(picked, VoiceLang.of(defaultCode)) + on).distinct().filter { it in on }
    }

    /** The language the words are in, from their script (server answers carry it; this is for the phone's words). */
    fun detect(text: String, fallback: VoiceLang): VoiceLang {
        if (!Regex("[\\u0900-\\u097F]").containsMatchIn(text)) return if (Regex("[A-Za-z]").containsMatchIn(text)) VoiceLang.En else fallback
        // Marathi-only words and endings; otherwise Devanagari is taken as Hindi unless Marathi was chosen.
        val marathi = Regex("(आहे|आहेत|माझ|तुम्ही|कोणत|किती|सांग|दाखव|करा|नाही\\b|च्या|ला\\b)")
        return if (marathi.containsMatchIn(text) || fallback == VoiceLang.Mr) VoiceLang.Mr else VoiceLang.Hi
    }
}

// ---------- Numbers said as words (only for searching) ----------

/**
 * "nau aath do" -> "982". Used ONLY to search (a phone number or lead number said digit by digit); the question
 * itself is shown and sent as said. A digit is only written where a digit word was heard: nothing is invented.
 */
object SpokenNumbers {
    private val DIGITS = mapOf(
        // English
        "zero" to '0', "oh" to '0', "one" to '1', "two" to '2', "three" to '3', "four" to '4', "five" to '5',
        "six" to '6', "seven" to '7', "eight" to '8', "nine" to '9',
        // Hindi in Latin letters
        "shunya" to '0', "ek" to '1', "do" to '2', "teen" to '3', "char" to '4', "chaar" to '4', "paanch" to '5',
        "panch" to '5', "chhe" to '6', "chhah" to '6', "che" to '6', "saat" to '7', "aath" to '8', "aat" to '8', "nau" to '9', "no" to '9',
        // Hindi in Devanagari
        "शून्य" to '0', "एक" to '1', "दो" to '2', "तीन" to '3', "चार" to '4', "पांच" to '5', "पाँच" to '5', "छह" to '6', "छः" to '6',
        "सात" to '7', "आठ" to '8', "नौ" to '9',
        // Marathi
        "दोन" to '2', "सहा" to '6', "नऊ" to '9',
        // Devanagari digits
        "०" to '0', "१" to '1', "२" to '2', "३" to '3', "४" to '4', "५" to '5', "६" to '6', "७" to '7', "८" to '8', "९" to '9',
    )
    /** Words that may stand for a digit but are ordinary words alone ("do", "no", "oh", "che", "one"): need neighbours. */
    private val AMBIGUOUS = setOf("do", "no", "oh", "che", "one", "ek", "aat")
    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+")

    /** Runs of 3+ digit words (or digits) in a row, as digit strings. "nau aath do" -> ["982"]. */
    fun digitRuns(text: String): List<String> {
        val runs = mutableListOf<String>()
        val cur = StringBuilder()
        var words = 0
        var ambiguousOnly = true
        fun flush() {
            if (words >= 3 && !ambiguousOnly) runs.add(cur.toString())
            cur.clear(); words = 0; ambiguousOnly = true
        }
        for (m in WORD.findAll(text.lowercase())) {
            val w = m.value
            when {
                w.all { it.isDigit() } && w.all { it in '0'..'9' } -> { cur.append(w); words += w.length; ambiguousOnly = false }
                DIGITS.containsKey(w) -> { cur.append(DIGITS.getValue(w)); words++; if (w !in AMBIGUOUS) ambiguousOnly = false }
                else -> flush()
            }
        }
        flush()
        return runs
    }

    private val SEARCH = Regex(
        "\\b(search|find|look ?up|lookup|number|phone|mobile|lead no|lead number|dhundo|dhoondo|khojo|shodha|nambar|namber)\\b|(नंबर|नम्बर|ढूंढ|ढूँढ|खोज|शोध|मोबाइल|फोन|फ़ोन)",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The words to send for a spoken question: digits are written for spoken digit runs only when the question
     * searches (a phone or lead number); any other question goes as said.
     */
    fun forQuestion(text: String): String = if (SEARCH.containsMatchIn(text)) forSearch(text) ?: text else text

    /** The search words: the text with each run of spoken digits written as digits. Null when there was none. */
    fun forSearch(text: String): String? {
        if (digitRuns(text).isEmpty()) return null
        val out = StringBuilder()
        val tokens = WORD.findAll(text).toList()
        // Rebuild: replace each qualifying run of digit words with its digits; keep everything else as said.
        var i = 0
        var at = 0
        while (i < tokens.size) {
            var j = i
            val digits = StringBuilder()
            var anyClear = false
            while (j < tokens.size) {
                val w = tokens[j].value.lowercase()
                val d = when {
                    w.all { it in '0'..'9' } -> w
                    DIGITS.containsKey(w) -> DIGITS.getValue(w).toString().also { if (w !in AMBIGUOUS) anyClear = true }
                    else -> null
                } ?: break
                if (w.all { it in '0'..'9' }) anyClear = true
                digits.append(d)
                j++
            }
            if (j - i >= 3 && anyClear) {
                out.append(text, at, tokens[i].range.first).append(digits)
                at = tokens[j - 1].range.last + 1
                i = j
            } else i++
        }
        out.append(text.substring(at))
        return out.toString()
    }
}

// ---------- Questions that would change data ----------

/**
 * A spoken question that asks to CHANGE something (assign, move a stage, add a follow-up, send a message...). Its
 * words are shown for editing before it is sent, so a mis-heard name or number can be fixed first. Questions that only
 * look things up are sent at once. The server still makes a change card that needs a Yes either way.
 */
object ChangeIntent {
    private val EN = Regex(
        "\\b(assign|reassign|move|change|update|set|mark|add|create|schedule|remind|book|cancel|delete|remove|send|message|whatsapp|sms|email|distribute|transfer|close|reopen|snooze|complete|log)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val HI_MR = Regex(
        "(असाइन|बदल|बदलो|बदला|भेज|भेजो|पाठव|पाठवा|जोड़|जोडा|बनाओ|बनवा|हटाओ|हटवा|डिलीट|रिमाइंड|याद दिला|शेड्यूल|बुक|कैंसल|रद्द|मार्क|अपडेट|सेट|ट्रांसफर|बंद कर)" +
            "|\\b(karo|kar do|bhejo|badlo|badal do|hatao|banao|daal do|dalo|pathva|kara|asign)\\b",
        RegexOption.IGNORE_CASE,
    )
    /** Questions about changes ("how many leads were assigned today?") are look-ups, not changes. */
    private val QUESTION = Regex("^\\s*(how|what|which|who|when|where|why|show|list|did|is|are|was|were|kitne|kya|kaun|कितने|क्या|कौन|किती|कोण)\\b", RegexOption.IGNORE_CASE)

    fun looksLikeChange(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        if (QUESTION.containsMatchIn(t) && !Regex("\\b(can you|please)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)) return false
        return EN.containsMatchIn(t) || HI_MR.containsMatchIn(t)
    }
}

// ---------- Never during a phone call ----------

object CallCheck {
    // android.media.AudioManager modes and TelephonyManager call states (the same numbers on every Android version).
    const val MODE_NORMAL = 0
    const val MODE_RINGTONE = 1
    const val MODE_IN_CALL = 2
    const val MODE_IN_COMMUNICATION = 3
    const val MODE_CALL_SCREENING = 4
    const val MODE_CALL_REDIRECT = 5
    const val MODE_COMMUNICATION_REDIRECT = 6
    const val CALL_STATE_IDLE = 0

    /**
     * A phone call (or a WhatsApp / video call) is ringing or going on: the assistant must not open the microphone.
     * [callState] is null when the phone would not say (no phone permission).
     */
    fun inCall(audioMode: Int, callState: Int?): Boolean =
        audioMode == MODE_RINGTONE || audioMode == MODE_IN_CALL || audioMode == MODE_IN_COMMUNICATION ||
            audioMode == MODE_CALL_SCREENING || audioMode == MODE_CALL_REDIRECT || audioMode == MODE_COMMUNICATION_REDIRECT ||
            (callState != null && callState != CALL_STATE_IDLE)
}
