package com.archstone.connect.ui.assistant

import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CardView
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.DecideBody
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.voice.VoiceLang
import com.archstone.connect.voice.VoiceText

/**
 * The rules for the AI's prepared changes ("cards"), ported from web Assistant.tsx. Pure, so the JVM tests check them.
 * A card changes nothing until the person answers Yes; the server checks every answer again and gives the real result.
 */
object CardRules {
    data class State(val label: String, val tone: Tone, val text: String)

    private val STATES = mapOf(
        "pending" to State("Waiting for your answer", Tone.Brand, ""),
        "awaiting_approval" to State("Waiting for admin approval", Tone.Warn, "Sent to an admin. Nothing changes until an admin approves it."),
        "running" to State("Working", Tone.Accent, "Doing it now…"),
        "done" to State("Done", Tone.Ok, "Done."),
        "failed" to State("Failed", Tone.Danger, "The CRM could not do this. Nothing was changed."),
        "cancelled" to State("Cancelled", Tone.Slate, "Cancelled. Nothing was changed."),
        "expired" to State("Expired", Tone.Slate, "This card has expired. Nothing was changed. Ask again."),
        "stale" to State("Out of date", Tone.Warn, "The records changed after this card was made. Nothing was changed. Ask again if you still want this."),
        "superseded" to State("Replaced", Tone.Slate, "A newer card replaced this one. Nothing was changed."),
        "rejected" to State("Not approved", Tone.Danger, "An admin did not approve this. Nothing was changed."),
    )

    fun state(status: String): State = STATES[status] ?: State(status, Tone.Slate, "")

    /** What the card says happened: the server's outcome, else the plain meaning of its state. */
    fun result(card: CardView): String = card.outcome.ifBlank { state(card.status).text }

    private val NOUNS = mapOf(
        "assign_leads" to ("lead" to "leads"), "distribute_unassigned" to ("lead" to "leads"),
        "update_lead_stage" to ("lead" to "leads"), "update_lead_temperature" to ("lead" to "leads"),
        "create_followup" to ("lead" to "leads"), "distribute_call_list_batch" to ("number to call" to "numbers to call"),
        "message_staff" to ("person" to "people"), "send_report" to ("person" to "people"),
    )

    fun countWords(card: CardView): String {
        val (one, many) = NOUNS[card.tool] ?: ("record" to "records")
        return "${card.count} ${if (card.count == 1) one else many}"
    }

    /** Milliseconds left before the card expires, or null when the time can't be read. */
    fun msLeft(card: CardView, nowMs: Long): Long? = CrmTime.parse(card.expiresAt)?.toEpochMilli()?.minus(nowMs)

    fun timeLeft(ms: Long): String {
        if (ms <= 0) return "Expires now"
        val s = (ms + 999) / 1000
        if (s < 90) return "Expires in $s s"
        val m = Math.round(s / 60.0)
        if (m < 90) return "Expires in $m min"
        return "Expires in ${Math.round(m / 60.0)} h"
    }

    sealed interface Tap {
        data class Send(val body: DecideBody) : Tap
        data class Invalid(val message: String) : Tap
    }

    /** A tapped "Yes": a reason when the card needs one, the typed number of records for a large change. */
    fun tapConfirm(card: CardView, reason: String, typed: String): Tap {
        var r: String? = null
        var count: Int? = null
        if (card.pending) {
            if (card.needsReason) {
                if (reason.trim().length < 5) return Tap.Invalid("Type a reason of at least 5 characters.")
                r = reason.trim()
            }
            if (card.highRisk) {
                val t = typed.trim()
                if (!t.matches(Regex("[0-9]+"))) return Tap.Invalid("Type the number of records to confirm.")
                count = t.toIntOrNull() ?: return Tap.Invalid("Type the number of records to confirm.")
            }
        }
        return Tap.Send(DecideBody(key = card.key, via = "tap", reason = r, typedCount = count))
    }

    enum class VoiceStep { Confirm, Cancel, AskAgain, LeaveForTap, NotOpen }

    /**
     * A spoken answer to a card that was read out. Only a whole-utterance yes or no counts (confirmWord); anything else
     * asks once more, then leaves the card for a tap. Unclear speech is NEVER taken as Yes. A card the server did not
     * mark `voice_ok` (high risk, needs a reason, voice answers off) is only answered by tap.
     * [tries] = unclear answers so far for this card.
     */
    fun voiceAnswer(card: CardView?, words: String, lang: VoiceLang, tries: Int): VoiceStep {
        if (card == null || !card.pending) return VoiceStep.NotOpen
        if (!card.voiceOk || card.highRisk || card.needsReason) return VoiceStep.LeaveForTap
        if (words.isBlank()) return VoiceStep.LeaveForTap
        val word = if (VoiceText.heardWords(words)) VoiceText.confirmWord(words, lang) else null
        return when (word) {
            VoiceText.Answer.Yes -> VoiceStep.Confirm
            VoiceText.Answer.No -> VoiceStep.Cancel
            null -> if (tries + 1 >= 2) VoiceStep.LeaveForTap else VoiceStep.AskAgain
        }
    }

    /** Whether a card may be offered a spoken yes/no at all. */
    fun voiceAnswerable(card: CardView): Boolean = card.pending && card.voiceOk && !card.highRisk && !card.needsReason
}

/** Plain words for a failed question, shown under the error (web Assistant.tsx errorHint). */
object AskErrors {
    const val CHAT_TIME_LIMIT = "This chat has reached its time limit. Start a new chat."

    fun timedOut(e: ApiError) = e.status == 409 && e.message == CHAT_TIME_LIMIT

    fun hint(e: ApiError): String = when {
        e.status == 429 -> "Wait a moment, then ask again."
        e.status == 401 -> "Sign in again, then ask."
        e.status == 403 -> "Ask your admin if you need this."
        e.status >= 500 || e.status == 0 -> "The AI is slow or down just now. Please try again in a minute."
        timedOut(e) -> "Tap New chat to carry on."
        else -> ""
    }
}

/** Suggested questions by role (web assistantLogic.ts SUGGEST); a tap asks at once. */
object Suggestions {
    fun forRole(role: String): List<String> = when (role) {
        "admin" -> listOf("What should I look at first today?", "How many new leads came in today, by source?", "Which hot leads have overdue follow-ups?", "Bookings this month by project", "How is the team doing this week?")
        "site_head" -> listOf("What should my team do first today?", "Overdue follow-ups by person", "Site visits booked this week", "Hot leads with no call in 3 days", "Bookings this month")
        "sourcing_manager" -> listOf("What should I do first today?", "New leads I have not called yet", "My follow-ups due today", "Site visits I booked this week", "Write a WhatsApp follow-up for a new lead")
        "telecaller" -> listOf("Who should I call first?", "My follow-ups due today", "How many calls are left on my list?", "My hot leads", "Write a short call opener")
        "payment_followup" -> listOf("Which payments are overdue?", "Bookings this month", "What should I follow up today?", "Write a polite payment reminder")
        else -> listOf("What should I do first today?", "My hot leads with overdue follow-ups", "My site visits today and tomorrow", "Who is close to booking?", "How do I answer \"the price is too high\"?")
    }
}
