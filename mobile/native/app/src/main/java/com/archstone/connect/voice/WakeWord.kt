package com.archstone.connect.voice

/**
 * "Hey CRM" wake word: finds the phrase in what a speech recogniser heard. Ported from shared/wakeWord.ts (same word
 * lists, same rules). Recognisers spell it many ways ("hey c r m", "hey see are em", "a crm", Devanagari), so this
 * checks word by word. "crm" alone never counts: a greeting word must come right before it.
 */
object WakeWord {
    const val LABEL = "Hey CRM"

    /** Greeting words that may come right before "crm" anywhere in what was heard. */
    private val GREETINGS = setOf("hey", "hay", "hei", "hi", "hii", "ok", "okay", "okey", "हे", "हाय", "ओके", "ओकै")
    /**
     * Recognisers often hear "hey" as "a". It only counts at the very start and with nothing after it, so "create a crm
     * report" and "a crm update went out" never wake it.
     */
    private val START_ONLY_GREETINGS = setOf("a", "ae", "eh")

    private val C = setOf("c", "see", "sea", "si", "cee", "सी")
    private val R = setOf("r", "are", "ar", "aar", "आर")
    private val M = setOf("m", "em", "am", "एम")
    private val CR = setOf("cr")
    private val RM = setOf("rm")
    private val WHOLE = setOf("crm", "सीआरएम", "सीआरम")

    // Letters, marks (Devanagari vowel signs) and digits make words; everything else splits them.
    private val WORD = Regex("""[\p{L}\p{M}\p{N}]+""")
    private val LEADING = Regex("""^[^\p{L}\p{M}\p{N}₹]+""")
    private val TRAILING = Regex("""[^\p{L}\p{M}\p{N}]+$""")

    data class Match(val heard: Boolean, val rest: String)

    /** How many words, from position i, spell "crm"; 0 when they do not. */
    private fun crmAt(words: List<String>, i: Int): Int {
        fun w(k: Int) = words.getOrElse(i + k) { "" }
        if (w(0) in WHOLE) return 1
        if (w(0) in CR && w(1) in M) return 2
        if (w(0) in C && w(1) in RM) return 2
        if (w(0) in C && w(1) in R && w(2) in M) return 3
        return 0
    }

    /**
     * Was the wake phrase heard? `rest` is what was said after it in the same transcript
     * ("hey crm how many leads today" gives "how many leads today"), without punctuation at the ends.
     */
    fun match(text: String?): Match {
        val said = text ?: ""
        val found = WORD.findAll(said).toList()
        val words = found.map { it.value.lowercase() }
        for (i in words.indices) {
            val startOnly = words[i] !in GREETINGS
            val greet = !startOnly || (i == 0 && words[i] in START_ONLY_GREETINGS)
            if (!greet) continue
            val n = crmAt(words, i + 1)
            if (n == 0) continue
            val last = found[i + n]
            val after = said.substring(last.range.last + 1)
            // Keep the words as said ("5.5 lakh" stays), only trim punctuation at the ends.
            val rest = TRAILING.replace(LEADING.replace(after, ""), "").trim()
            if (startOnly && rest.isNotEmpty()) continue
            return Match(true, rest)
        }
        return Match(false, "")
    }

    /** The admin's voice settings allow "Hey CRM": voice on and the wake word not switched off (web wakeAllowedByConfig). */
    fun allowedByConfig(enabled: Boolean?, wakeWord: Boolean?): Boolean = enabled == true && wakeWord != false
}

/**
 * Decides when a heard phrase counts (web wake.ts wakeDecider). A question of 2+ words after it acts at once; "Hey CRM"
 * alone waits until no new words come for [SETTLE_MS] (or the recogniser says it is done), so words said right after it
 * are not lost. The same phrase is never acted on twice within [DEBOUNCE_MS]. Clock and timer are the caller's.
 */
class WakeDecider(private val act: (String) -> Unit) {
    private var pending: String? = null
    private var due = 0L
    private var lastWake: Long? = null

    /** What was heard so far; [done] = the recogniser finished this turn. Returns ms until [tick] should run, or null. */
    fun heard(text: String, done: Boolean, now: Long): Long? {
        val m = WakeWord.match(text)
        if (!m.heard) { pending = null; return null }
        if (done || wordCount(m.rest) >= 2) { pending = null; fire(m.rest, now); return null }
        pending = m.rest
        due = now + SETTLE_MS
        return SETTLE_MS
    }

    /** The settle timer ran out. */
    fun tick(now: Long) {
        val p = pending ?: return
        if (now < due) return
        pending = null
        fire(p, now)
    }

    /** Acts now if something is waiting (the recogniser ended, so no more words will come). */
    fun flush(now: Long) {
        val p = pending ?: return
        pending = null
        fire(p, now)
    }

    fun cancel() { pending = null }

    val waiting get() = pending != null

    private fun fire(rest: String, now: Long) {
        val last = lastWake
        if (last != null && now - last < DEBOUNCE_MS) return
        lastWake = now
        act(rest)
    }

    companion object {
        const val SETTLE_MS = 1200L
        const val DEBOUNCE_MS = 3000L
        fun wordCount(s: String) = s.split(Regex("""\s+""")).count { it.isNotEmpty() }
    }
}

/** The 1.5 MainActivity wake loop's timing and error rules, kept apart so they can be tested without a phone. */
object WakePolicy {
    // android.speech.SpeechRecognizer error codes (the same numbers on every Android version).
    const val ERROR_NETWORK_TIMEOUT = 1
    const val ERROR_NETWORK = 2
    const val ERROR_AUDIO = 3
    const val ERROR_SERVER = 4
    const val ERROR_CLIENT = 5
    const val ERROR_SPEECH_TIMEOUT = 6
    const val ERROR_NO_MATCH = 7
    const val ERROR_RECOGNIZER_BUSY = 8
    const val ERROR_INSUFFICIENT_PERMISSIONS = 9
    const val ERROR_TOO_MANY_REQUESTS = 10
    const val ERROR_SERVER_DISCONNECTED = 11
    const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
    const val ERROR_LANGUAGE_UNAVAILABLE = 13

    /** No callback at all from the speech service for this long: rebuild the listener. */
    const val WATCHDOG_MS = 8000L
    /** While a phone call goes on, check again this often (the wake word never listens during a call). */
    const val CALL_RECHECK_MS = 5000L

    /** Listen again soon after a quiet turn; slower after 3+ quiet turns in a row. */
    fun quietDelay(quietTurns: Int): Long = if (quietTurns >= 3) 2000L else 250L

    private val FAIL_STEPS = longArrayOf(1000, 2000, 5000, 10000)

    /** Back off 1, 2, 5, then 10 s after real errors in a row. */
    fun failDelay(fails: Int): Long = FAIL_STEPS[(fails - 1).coerceIn(0, FAIL_STEPS.size - 1)]

    enum class OnError {
        /** The mic permission was taken away: stop for good and say so. */
        Denied,
        /** Normal silence: listen again (see [quietDelay]). */
        Quiet,
        /** Another recogniser holds the mic: drop ours and try again after 1 s. */
        Busy,
        /** The on-device recogniser lacks this language: use the normal one. */
        UseNormalRecognizer,
        /** The phone cannot listen in this language at all: say so and stop. */
        Unsupported,
        /** Anything else: back off (see [failDelay]). */
        Retry,
    }

    fun onError(code: Int, onDevice: Boolean): OnError = when (code) {
        ERROR_INSUFFICIENT_PERMISSIONS -> OnError.Denied
        ERROR_NO_MATCH, ERROR_SPEECH_TIMEOUT -> OnError.Quiet
        ERROR_RECOGNIZER_BUSY -> OnError.Busy
        ERROR_LANGUAGE_NOT_SUPPORTED, ERROR_LANGUAGE_UNAVAILABLE -> if (onDevice) OnError.UseNormalRecognizer else OnError.Unsupported
        else -> OnError.Retry
    }

    /** The top result trimmed to 500 characters (1.5 topResult). */
    fun topResult(list: List<String?>?): String {
        val top = list?.firstOrNull()?.trim() ?: return ""
        return if (top.length > 500) top.substring(0, 500) else top
    }
}
