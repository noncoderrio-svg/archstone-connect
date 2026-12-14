package com.archstone.connect.ui.lead

import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.TimelineItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The lead history's rules from web components/ActivityTimeline.tsx: the "Show activity" groups, the search, India
 * day headings and the "No contact for N days" notes between contacts 7+ days apart. Pure, tested.
 */
object TimelineRules {
    private val IST: ZoneId = ZoneId.of("Asia/Kolkata")
    private val SAME_YEAR = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val OTHER_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    data class Group(val value: String, val label: String, val types: Set<String>)

    /** "Changes" takes every other type: stage, assignment, documents, payments and so on. */
    val GROUPS = listOf(
        Group("call", "Calls", setOf("call", "phone_call", "recording", "ai_call")),
        Group("whatsapp", "Messages", setOf("whatsapp", "bot", "automation")),
        Group("note", "Notes", setOf("note", "manager_note")),
        Group("visit", "Visits", setOf("visit")),
        Group("task", "Follow-ups", setOf("task")),
        Group("change", "Changes", emptySet()),
    )

    /** Events that count as talking to the customer, for the "no contact" marker. */
    val CONTACT = setOf("call", "phone_call", "whatsapp", "visit")
    const val GAP_DAYS = 7

    fun groupOf(type: String) = GROUPS.firstOrNull { type in it.types }?.value ?: "change"

    /** The chips with their counts; groups with nothing in them are left out (web). */
    fun chips(all: List<TimelineItem>): List<Pair<Group, Int>> =
        GROUPS.map { g -> g to all.count { groupOf(it.type) == g.value } }.filter { it.second > 0 }

    fun filter(all: List<TimelineItem>, kind: String, q: String): List<TimelineItem> {
        val needle = q.trim().lowercase()
        return all.filter { a ->
            (kind.isEmpty() || groupOf(a.type) == kind) && (needle.isEmpty() || "${a.title} ${a.body.orEmpty()} ${a.actor.orEmpty()}".lowercase().contains(needle))
        }
    }

    fun day(s: String?): LocalDate? = CrmTime.parse(s)?.atZone(IST)?.toLocalDate()

    fun dayHeading(s: String?, now: Instant): String {
        val d = day(s) ?: return ""
        val today = now.atZone(IST).toLocalDate()
        return when (d) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> if (d.year == today.year) SAME_YEAR.format(d) else OTHER_YEAR.format(d)
        }
    }

    /** Whole days between two times (web dayGap: floor of the millisecond difference). */
    fun dayGap(newer: Instant, older: Instant): Int = (ChronoUnit.MILLIS.between(older, newer) / 86_400_000L).toInt()

    sealed interface Row {
        data class Day(val label: String) : Row
        data class Gap(val days: Int, val tail: String) : Row
        data class Entry(val item: TimelineItem) : Row
    }

    /**
     * Rows newest first: a day heading whenever the India day changes; while not filtering, a gap note at the top when
     * the latest contact is 7+ days old, and between two contacts 7+ days apart.
     */
    fun rows(all: List<TimelineItem>, kind: String, q: String, now: Instant): List<Row> {
        val shown = filter(all, kind, q)
        val filtering = kind.isNotEmpty() || q.isNotBlank()
        val out = mutableListOf<Row>()
        if (!filtering) {
            val latest = all.firstOrNull { it.type in CONTACT }?.let { CrmTime.parse(it.createdAt) }
            if (latest != null) {
                val since = dayGap(now, latest)
                if (since >= GAP_DAYS) out += Row.Gap(since, "since the last call, message or visit")
            }
        }
        var lastDay: LocalDate? = null
        var lastContact: Instant? = null
        for (e in shown) {
            val d = day(e.createdAt)
            if (d != lastDay) { lastDay = d; out += Row.Day(dayHeading(e.createdAt, now)) }
            if (!filtering && e.type in CONTACT) {
                val at = CrmTime.parse(e.createdAt)
                if (lastContact != null && at != null) {
                    val gap = dayGap(lastContact, at)
                    if (gap >= GAP_DAYS) out += Row.Gap(gap, "before this")
                }
                if (at != null) lastContact = at
            }
            out += Row.Entry(e)
        }
        return out
    }

    fun gapText(g: Row.Gap) = "No contact for ${g.days} ${if (g.days == 1) "day" else "days"} ${g.tail}"
}
