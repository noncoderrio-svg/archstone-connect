package com.archstone.connect.ui.assistant

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.R
import com.archstone.connect.data.AiRepository
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.AppPrefs
import com.archstone.connect.data.CardView
import com.archstone.connect.data.ConverseRequest
import com.archstone.connect.data.ConverseResult
import com.archstone.connect.data.DecideBody
import com.archstone.connect.data.JobView
import com.archstone.connect.data.ToolUse
import com.archstone.connect.data.toApiError
import com.archstone.connect.voice.ChangeIntent
import com.archstone.connect.voice.HybridListener
import com.archstone.connect.voice.Speaker
import com.archstone.connect.voice.SpokenNumbers
import com.archstone.connect.voice.VoiceProblem
import com.archstone.connect.voice.VoiceHub
import com.archstone.connect.voice.VoiceLang
import com.archstone.connect.voice.VoiceText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatLine(
    val id: Long,
    val mine: Boolean,
    val text: String,
    val card: CardView? = null,
    val job: JobView? = null,
    val tools: List<ToolUse> = emptyList(),
    val error: Boolean = false,
    val hint: String = "",
)

enum class Phase { Idle, Listening, Thinking, Speaking, AwaitingAnswer, Review }

data class AssistantUi(
    val lines: List<ChatLine> = emptyList(),
    val phase: Phase = Phase.Idle,
    /** The look-up the server is doing now ("Checking follow-ups…"). */
    val step: String? = null,
    /** Words heard so far while listening. */
    val partial: String = "",
    /** A short status line (what the voice said, why it stopped). */
    val status: String = "",
    val muted: Boolean = false,
    val reading: Long? = null,
    val cardBusy: Map<Long, String> = emptyMap(),
    val cardErrors: Map<Long, String> = emptyMap(),
    /** The screen should show Android's microphone prompt (only after the person's own tap). */
    val askMic: Boolean = false,
    val conversationId: Long? = null,
    /** Section E: the live level meter (0..1) while listening. */
    val level: Float = 0f,
    /** Quiet time left before listening stops by itself, or null. */
    val countdownMs: Long? = null,
    /** Hold-to-talk is on (the finger is down): listening ends when it lifts. */
    val holding: Boolean = false,
    /** Words heard for a question that would change data, shown for editing before they are sent. */
    val review: String? = null,
    /** The microphone is blocked: the status line offers "Open settings". */
    val micBlocked: Boolean = false,
    /** The clip is being written down by the CRM's speech to text. */
    val transcribing: Boolean = false,
)

/**
 * The native AI assistant (web components/Assistant.tsx): typed or spoken questions, streamed look-up steps, answers read
 * aloud under the read-aloud rule, and change cards that need an explicit Yes. Every answer to a card goes to the server,
 * which decides; the screen only shows what the server says.
 */
class AssistantViewModel(
    private val ai: AiRepository,
    val voice: VoiceHub,
    private val prefs: AppPrefs,
    val role: String,
    private val leadId: Long? = null,
) : ViewModel() {
    private val _ui = MutableStateFlow(AssistantUi())
    val ui: StateFlow<AssistantUi> = _ui.asStateFlow()

    private var nextId = 1L
    private var asking: Job? = null
    /** A spoken turn is going on (listening, thinking about a spoken question, reading the reply, waiting for yes/no). */
    private var session = 0
    private var mutedPref: Boolean? = null

    /** The card that was read out and is waiting for a spoken yes or no. */
    private data class Awaiting(val cardId: Long, val key: String, val tries: Int)
    private var awaiting: Awaiting? = null

    /** The app left the screen: end the spoken turn (the typed chat and a question being answered stay). */
    private val hidden: () -> Unit = { endVoice() }

    init {
        voice.onHidden = hidden
        viewModelScope.launch {
            prefs.voiceMuted.collect { m -> mutedPref = m; refreshMuted() }
        }
        viewModelScope.launch { voice.config.collect { refreshMuted() } }
    }

    private fun refreshMuted() {
        val c = voice.config.value
        _ui.update { it.copy(muted = mutedPref ?: (c != null && !c.speakReplies)) }
    }

    private val lang get() = voice.lang
    private val speakNames get() = voice.config.value?.speakNames ?: true
    private val rate get() = voice.config.value?.rate ?: 1.0

    fun setMuted(on: Boolean) {
        viewModelScope.launch { prefs.setVoiceMuted(on) }
        if (on) stopReading()
    }

    fun newChat() {
        stop()
        _ui.update { AssistantUi(muted = it.muted) }
    }

    /**
     * A past chat was picked (web openPast): its lines and cards replace the chat on screen, and the next question
     * carries on in that conversation. Cards keep their state from the server; open ones can still be answered.
     */
    fun openConversation(view: ConversationView) {
        stop()
        val lines = PastChatRules.withCards(view.lines, view.actions).map { l ->
            ChatLine(nextId++, mine = l.mine, text = l.text, card = l.card)
        }
        _ui.update { AssistantUi(muted = it.muted, lines = lines, conversationId = view.id) }
    }

    // ---------- Asking ----------

    /** A typed question (or a suggestion tapped). */
    fun askTyped(text: String) {
        endVoice()
        ask(text, byVoice = false)
    }

    private fun ask(question: String, byVoice: Boolean) {
        val q = question.trim().take(4000)
        if (q.isEmpty() || asking?.isActive == true) { if (byVoice) finishVoice(); return }
        stopReading()
        add(ChatLine(nextId++, mine = true, text = q))
        _ui.update { it.copy(phase = Phase.Thinking, step = null, partial = "", status = "") }
        val s = session
        asking = viewModelScope.launch {
            val body = ConverseRequest(
                message = q, conversationId = _ui.value.conversationId, leadId = leadId,
                voice = if (byVoice) true else null, lang = if (byVoice) lang.code else null,
            )
            val result = try {
                ai.converse(body) { step -> _ui.update { it.copy(step = step) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val err = e.toApiError()
                if (AskErrors.timedOut(err)) _ui.update { it.copy(conversationId = null) }
                add(ChatLine(nextId++, mine = false, text = err.message, error = true, hint = AskErrors.hint(err)))
                _ui.update { it.copy(phase = Phase.Idle, step = null) }
                if (byVoice && s == session) finishVoice()
                return@launch
            }
            onAnswer(result, byVoice && s == session)
        }
    }

    private fun onAnswer(r: ConverseResult, byVoice: Boolean) {
        val line = ChatLine(nextId++, mine = false, text = r.text, card = r.action, job = r.job, tools = r.tools)
        add(line)
        _ui.update { it.copy(phase = Phase.Idle, step = null, conversationId = r.conversationId ?: it.conversationId) }
        val card = r.action
        if (byVoice) {
            when {
                card != null && card.pending -> sayCard(card)
                else -> sayThen(r.job?.let { jobText(it) } ?: r.text, line.id) { afterReply() }
            }
            return
        }
        if (_ui.value.muted) return
        when {
            r.job != null -> readAloud(jobText(r.job), line.id)
            card != null -> readAloud("${VoiceText.cardSpoken(card.summary, lang, speakNames)} ${VoiceText.ON_SCREEN.getValue(lang)}".trim(), line.id)
            r.text.isNotBlank() -> readAloud(r.text, line.id)
        }
    }

    private fun jobText(j: JobView): String = when (j.status) {
        "done" -> j.finalText.ifBlank { "Done." }
        "failed" -> j.error.ifBlank { "This command could not finish." }
        "cancelled" -> j.error.ifBlank { "Stopped. Nothing more was done." }
        else -> j.progress.ifBlank { "Started. Follow it in the full assistant." }
    }

    /** Stop everything: the question being answered, listening and reading. */
    fun stop() {
        asking?.cancel()
        asking = null
        endVoice()
        stopReading()
        _ui.update { it.copy(phase = Phase.Idle, step = null, partial = "") }
    }

    // ---------- Reading aloud (the sensitive-details rule is applied here, always) ----------

    /** Reads an answer aloud: only [VoiceText.speakable] words, never phone or account numbers. */
    fun readAloud(text: String, lineId: Long) {
        stopReading()
        val l = VoiceText.answerLang(text, lang)
        val said = VoiceText.speakable(text, l, speakNames)
        if (said.isEmpty()) return
        _ui.update { it.copy(reading = lineId) }
        voice.speaker.speak(said, l.tag, rate) { e ->
            when (e) {
                Speaker.Event.Start -> Unit
                Speaker.Event.NoVoice -> _ui.update { it.copy(reading = null, status = "This phone has no voice for that language. The answer is shown as text.") }
                Speaker.Event.Error -> _ui.update { it.copy(reading = null, status = "The answer could not be read aloud; it is shown as text.") }
                Speaker.Event.End -> _ui.update { if (it.reading == lineId) it.copy(reading = null) else it }
            }
        }
    }

    fun stopReading() {
        voice.speaker.stop()
        _ui.update { it.copy(reading = null) }
    }

    /** Says [words] (through the read-aloud rule) unless muted, then carries on. */
    private fun sayThen(words: String, lineId: Long?, after: () -> Unit) {
        val s = session
        val l = VoiceText.answerLang(words, lang)
        val said = VoiceText.speakable(words, l, speakNames)
        if (_ui.value.muted || said.isEmpty()) { after(); return }
        _ui.update { it.copy(phase = Phase.Speaking, reading = lineId) }
        voice.speaker.speak(said, l.tag, rate) { e ->
            if (e == Speaker.Event.Start) return@speak
            _ui.update { it.copy(reading = null, phase = if (it.phase == Phase.Speaking) Phase.Idle else it.phase) }
            if (s == session) after()
        }
    }

    // ---------- Voice ----------

    /** The mic button (tap or [hold]), the floating mic, or "Hey CRM" with nothing after it. */
    fun startListening(fromTap: Boolean = true, hold: Boolean = false) {
        if (!voice.listener.micAllowed()) {
            if (fromTap) _ui.update { it.copy(askMic = true) }
            else _ui.update { it.copy(status = voice.text(R.string.voice_mic_blocked), micBlocked = true) }
            return
        }
        if (!voice.voiceAllowed) {
            _ui.update { it.copy(status = if (voice.config.value?.enabled == false) "Voice is switched off by your admin. Type your question instead." else voice.text(R.string.voice_no_recognizer)) }
            return
        }
        asking?.cancel()
        stopReading()
        session++
        awaiting = null
        voice.setBusy(true)
        listen(hold = hold) { text -> heardQuestion(text) }
    }

    /** Words for a new question: a change is shown for editing first; a look-up is asked at once. */
    private fun heardQuestion(text: String) {
        if (text.isBlank()) {
            _ui.update { it.copy(phase = Phase.Idle, partial = "", status = voice.text(R.string.voice_not_caught)) }
            finishVoice()
        } else if (ChangeIntent.looksLikeChange(text)) {
            _ui.update { it.copy(phase = Phase.Review, review = text, partial = "", status = "") }
            finishVoice()
        } else ask(SpokenNumbers.forQuestion(text), byVoice = true)
    }

    /** The edited words of a change are sent (the server still makes a card that needs a Yes). */
    fun sendReview(text: String) {
        val t = text.trim()
        _ui.update { it.copy(review = null, phase = Phase.Idle) }
        if (t.isEmpty()) return
        session++
        voice.setBusy(true)
        ask(SpokenNumbers.forQuestion(t), byVoice = true)
    }

    fun dropReview() = _ui.update { it.copy(review = null, phase = if (it.phase == Phase.Review) Phase.Idle else it.phase) }

    fun micPromptShown() = _ui.update { it.copy(askMic = false) }

    fun micGranted() = startListening(fromTap = false)

    /** Tap again while listening, or the hold was let go: use what was heard so far. */
    fun finishListening() {
        _ui.update { it.copy(holding = false) }
        voice.listener.finish()
        voice.input.finish()
    }

    /** Swiped away while listening: nothing is sent. */
    fun cancelListening() {
        endVoice()
        _ui.update { it.copy(status = "", holding = false) }
    }

    private fun listen(hold: Boolean = false, onText: (String) -> Unit) {
        val s = session
        _ui.update { it.copy(phase = Phase.Listening, partial = "", status = "", level = 0f, countdownMs = null, holding = hold, micBlocked = false, review = null) }
        viewModelScope.launch {
            // "Hey CRM" lets go of the mic a moment before it is free (1.5 released it ~150 ms before).
            delay(200)
            if (s != session) return@launch
            // Never listen while the app is hidden.
            if (!voice.onScreen) { _ui.update { it.copy(phase = Phase.Idle, partial = "") }; finishVoice(); return@launch }
            val c = voice.config.value
            val x = voice.extras.value
            val opts = HybridListener.Options(
                lang = lang, setting = x.setting, geminiReady = x.geminiReady,
                silenceSeconds = c?.silenceSeconds, maxClipSeconds = x.maxClip, autoStop = !hold,
            )
            voice.listener.start(opts, object : HybridListener.Events {
                private fun live() = s == session
                override fun onLevel(level: Float) { if (live()) _ui.update { it.copy(level = level) } }
                override fun onPartial(text: String) { if (live()) _ui.update { it.copy(partial = text) } }
                override fun onCountdown(ms: Long?) { if (live()) _ui.update { if (it.countdownMs == ms) it else it.copy(countdownMs = ms) } }
                override fun onNote(text: String) { if (live()) _ui.update { it.copy(status = text) } }
                override fun onTranscribing() {
                    if (live()) _ui.update { it.copy(phase = Phase.Thinking, step = voice.text(R.string.voice_writing_down), transcribing = true, level = 0f, countdownMs = null, holding = false) }
                }
                override fun onWords(text: String, lang: VoiceLang?) {
                    if (!live()) return
                    _ui.update { it.copy(transcribing = false, level = 0f, countdownMs = null, holding = false, step = null, partial = text.ifBlank { it.partial }) }
                    onText(text)
                }
                override fun onProblem(problem: VoiceProblem, message: String) {
                    if (!live()) return
                    _ui.update {
                        it.copy(phase = Phase.Idle, partial = "", status = message, level = 0f, countdownMs = null, holding = false,
                            transcribing = false, step = null, micBlocked = problem == VoiceProblem.MicBlocked)
                    }
                    finishVoice()
                }
            })
        }
    }

    /** Reads out a card and, when a spoken answer is allowed, listens once for the yes or no. Otherwise asks for a tap. */
    private fun sayCard(card: CardView) {
        val said = VoiceText.cardSpoken(card.summary, lang, speakNames)
        if (CardRules.voiceAnswerable(card)) {
            val target = Awaiting(card.id, card.key, 0)
            awaiting = target
            val words = "$said ${VoiceText.confirmPrompt(lang)}".trim()
            _ui.update { it.copy(status = words) }
            sayThen(words, null) { listenForCard(target) }
        } else {
            val words = "$said ${VoiceText.ON_SCREEN.getValue(lang)}".trim()
            _ui.update { it.copy(status = words) }
            sayThen(words, null) { finishVoice() }
        }
    }

    private fun listenForCard(target: Awaiting) {
        if (awaiting != target) return
        listen { words -> answerCard(target, words) }
        _ui.update { it.copy(phase = Phase.AwaitingAnswer) }
    }

    /** Only a whole-utterance yes or no counts; anything else asks once more, then leaves the card for a tap. */
    private fun answerCard(target: Awaiting, words: String) {
        val card = cardOnScreen(target.cardId)
        val step = CardRules.voiceAnswer(card, words, lang, target.tries)
        when (step) {
            CardRules.VoiceStep.NotOpen -> {
                awaiting = null
                _ui.update { it.copy(phase = Phase.Idle, partial = "", status = card?.let { c -> CardRules.result(c) } ?: "") }
                finishVoice()
            }
            CardRules.VoiceStep.LeaveForTap -> {
                awaiting = null
                _ui.update { it.copy(phase = Phase.Idle, partial = "", status = VoiceText.TAP_CARD.getValue(lang)) }
                finishVoice()
            }
            CardRules.VoiceStep.AskAgain -> {
                val again = target.copy(tries = target.tries + 1)
                awaiting = again
                val words2 = VoiceText.SAY_YES_NO.getValue(lang)
                _ui.update { it.copy(phase = Phase.Idle, partial = "", status = words2) }
                sayThen(words2, null) { listenForCard(again) }
            }
            CardRules.VoiceStep.Confirm, CardRules.VoiceStep.Cancel -> {
                awaiting = null
                val yes = step == CardRules.VoiceStep.Confirm
                val c = card!!.copy(key = target.key)
                _ui.update { it.copy(phase = Phase.Thinking, partial = "", status = if (yes) "Doing it…" else "Cancelling…") }
                val s = session
                viewModelScope.launch {
                    val (now, error) = decide(c, yes, DecideBody(key = c.key, via = "voice"))
                    if (s != session) return@launch
                    // Only what the server reported is said: its outcome, or why the card could not be answered.
                    val said = if (now != null && !now.open && now.status != "running") CardRules.result(now)
                    else error.ifBlank { now?.let { CardRules.result(it) }.orEmpty() }.ifBlank { VoiceText.TAP_CARD.getValue(lang) }
                    _ui.update { it.copy(phase = Phase.Idle, status = VoiceText.speakable(said, lang, speakNames).ifBlank { said }) }
                    sayThen(said, null) { afterReply() }
                }
            }
        }
    }

    /** After a spoken reply: in "continuous" mode listen again, else the turn is over. */
    private fun afterReply() {
        if (voice.config.value?.continuous == true && voice.input.micAllowed()) {
            val s = session
            listen { text ->
                if (s != session) return@listen
                if (text.isBlank()) { _ui.update { it.copy(phase = Phase.Idle, partial = "") }; finishVoice() } else ask(text, byVoice = true)
            }
        } else finishVoice()
    }

    private fun finishVoice() {
        _ui.update { if (it.phase == Phase.Listening || it.phase == Phase.AwaitingAnswer) it.copy(phase = Phase.Idle) else it }
        voice.setBusy(false)
    }

    private fun endVoice() {
        session++
        awaiting = null
        voice.listener.cancel()
        voice.input.cancel()
        voice.setBusy(false)
        _ui.update {
            val idle = if (it.phase == Phase.Listening || it.phase == Phase.AwaitingAnswer || it.phase == Phase.Speaking) it.copy(phase = Phase.Idle, partial = "") else it
            idle.copy(level = 0f, countdownMs = null, holding = false, transcribing = false)
        }
    }

    /** "Hey CRM" was heard (here or on another screen): ask what came after it, or listen for the question. */
    fun onWake(rest: String) {
        session++
        awaiting = null
        voice.setBusy(true)
        if (rest.isNotBlank()) ask(rest, byVoice = true) else startListening(fromTap = false)
    }

    // ---------- Cards ----------

    private fun cardOnScreen(id: Long): CardView? = _ui.value.lines.lastOrNull { it.card?.id == id }?.card

    private fun replaceCard(card: CardView) = _ui.update { ui ->
        ui.copy(lines = ui.lines.map { if (it.card?.id == card.id) it.copy(card = card) else it })
    }

    /** A tap on "Yes" or "No". Yes needs the reason / typed count the card asks for. */
    fun tap(card: CardView, confirm: Boolean, reason: String = "", typed: String = "") {
        if (_ui.value.cardBusy.containsKey(card.id)) return
        val body = if (confirm) {
            when (val t = CardRules.tapConfirm(card, reason, typed)) {
                is CardRules.Tap.Invalid -> { setCardError(card.id, t.message); return }
                is CardRules.Tap.Send -> t.body
            }
        } else DecideBody(key = card.key, via = "tap")
        if (awaiting?.cardId == card.id) endVoice()
        _ui.update { it.copy(cardBusy = it.cardBusy + (card.id to if (confirm) "confirm" else "cancel")) }
        setCardError(card.id, "")
        viewModelScope.launch {
            val (_, error) = decide(card, confirm, body)
            _ui.update { it.copy(cardBusy = it.cardBusy - card.id) }
            setCardError(card.id, error)
        }
    }

    /** Ask the server what the card's state is now (expired, approved...). */
    fun refresh(card: CardView, showError: Boolean = true) {
        viewModelScope.launch {
            _ui.update { it.copy(cardBusy = it.cardBusy + (card.id to "check")) }
            val now = runCatching { ai.card(card.id).action }.getOrNull()
            _ui.update { it.copy(cardBusy = it.cardBusy - card.id) }
            if (now != null) { replaceCard(now); setCardError(card.id, "") }
            else if (showError) setCardError(card.id, "Could not reach the server to check this card. Try again in a moment.")
        }
    }

    /**
     * Sends the answer. 400 = an input problem (card unchanged); any other failure reads the card back, because the
     * change may have gone through. Returns the card as the server now has it, and an error to show.
     */
    private suspend fun decide(card: CardView, confirm: Boolean, body: DecideBody): Pair<CardView?, String> {
        return try {
            val r = if (confirm) ai.confirm(card, body) else ai.cancel(card, body.via)
            r.action?.let { replaceCard(it) }
            r.action to ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val err: ApiError = e.toApiError()
            if (err.status == 400) return null to err.message
            val now = runCatching { ai.card(card.id).action }.getOrNull()
            if (now != null) replaceCard(now)
            now to if (now == null || now.open || now.status == "running") err.message else ""
        }
    }

    private fun setCardError(id: Long, message: String) = _ui.update {
        it.copy(cardErrors = if (message.isEmpty()) it.cardErrors - id else it.cardErrors + (id to message))
    }

    private fun add(line: ChatLine) = _ui.update { it.copy(lines = it.lines + line) }

    fun pickLang(l: VoiceLang) = voice.pickLang(l)

    override fun onCleared() {
        if (voice.onHidden === hidden) voice.onHidden = null
        asking?.cancel()
        voice.listener.cancel()
        voice.input.cancel()
        voice.speaker.stop()
        voice.setBusy(false)
        super.onCleared()
    }
}
