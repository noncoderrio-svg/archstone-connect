package com.archstone.connect.ui.followups

import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.Session
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The web Follow-ups page's rules (web/src/pages/FollowUps.tsx, components/Filters.tsx), kept pure so the JVM tests
 * check them. The office works on India days: "today", "tomorrow" and "Tomorrow 10 am" never shift with the phone's
 * time zone.
 */
object FollowUpRules {

    /** The web's "Due" choices: FUTURE_PRESETS first, then DATE_PRESETS, then a custom range. */
    enum class Due(val key: String, val label: String) {
        All("", "All time"),
        Tomorrow("tomorrow", "Tomorrow"),
        Next7("next_7", "Next 7 days"),
        Today("today", "Today"),
        Yesterday("yesterday", "Yesterday"),
        Last7("last_7", "Last 7 days"),
        Last30("last_30", "Last 30 days"),
        Last90("last_90", "Last 90 days"),
        ThisMonth("this_month", "This month"),
        LastMonth("last_month", "Last month"),
        Custom("custom", "Custom range");

        companion object {
            /** What the Due sheet lists before the custom range (web DatePill order). */
            val CHOICES = listOf(All, Tomorrow, Next7, Today, Yesterday, Last7, Last30, Last90, ThisMonth, LastMonth)
            fun of(key: String?) = entries.firstOrNull { it.key == key } ?: All
        }
    }

    /** Every filter of the page. `view` is the status (Overdue / Today / Upcoming / Done). */
    data class Filters(
        val q: String = "",
        val owner: Long? = null,
        val project: Long? = null,
        val type: String? = null,
        val due: Due = Due.All,
        /** Custom range, India days (inclusive). */
        val from: LocalDate? = null,
        val to: LocalDate? = null,
    ) {
        /** Filters other than the status and the search box (web activeCount counts the pills). */
        val activeCount: Int get() = listOf(owner != null, project != null, type != null, due != Due.All).count { it }
        val any: Boolean get() = activeCount > 0 || q.isNotBlank()
    }

    private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).withZone(ZoneOffset.UTC)
    private const val DAY = 86_400_000L

    /** JS `new Date(ms).toISOString()`. */
    fun iso(ms: Long): String = ISO.format(Instant.ofEpochMilli(ms))

    /** Start of an India day, as epoch ms. */
    private fun istStart(d: LocalDate): Long = d.atStartOfDay(Domain.IST).toInstant().toEpochMilli()

    /**
     * web dateBounds(): `from` = the first India day's start, `to` = one millisecond before the last day ends, both as
     * ISO instants; the server compares them with the follow-up's due time.
     */
    fun dueBounds(due: Due, from: LocalDate?, to: LocalDate?, now: Instant): Pair<String?, String?> {
        val today = now.atZone(Domain.IST).toLocalDate()
        val t = istStart(today)
        fun range(start: Long, end: Long) = iso(start) to iso(end - 1)
        return when (due) {
            Due.All -> null to null
            Due.Today -> range(t, t + DAY)
            Due.Yesterday -> range(t - DAY, t)
            Due.Tomorrow -> range(t + DAY, t + 2 * DAY)
            Due.Next7 -> range(t, t + 7 * DAY)
            Due.Last7 -> range(t - 6 * DAY, t + DAY)
            Due.Last30 -> range(t - 29 * DAY, t + DAY)
            Due.Last90 -> range(t - 89 * DAY, t + DAY)
            Due.ThisMonth -> range(istStart(today.withDayOfMonth(1)), istStart(today.withDayOfMonth(1).plusMonths(1)))
            Due.LastMonth -> range(istStart(today.withDayOfMonth(1).minusMonths(1)), istStart(today.withDayOfMonth(1)))
            Due.Custom -> (from?.let { iso(istStart(it)) }) to (to?.let { iso(istStart(it) + DAY - 1) })
        }
    }

    /** The query GET /api/followups takes: view, q, owner, project, type, due_from, due_to (web FollowUps.tsx). */
    fun query(view: FollowView, f: Filters, now: Instant): Map<String, String> = buildMap {
        put("view", view.key)
        f.q.trim().takeIf { it.isNotEmpty() }?.let { put("q", it) }
        f.owner?.let { put("owner", it.toString()) }
        f.project?.let { put("project", it.toString()) }
        f.type?.takeIf { it.isNotBlank() }?.let { put("type", it) }
        val (a, b) = dueBounds(f.due, f.from, f.to, now)
        a?.let { put("due_from", it) }
        b?.let { put("due_to", it) }
    }

    /** What the Due chip says: a preset's name, "16 Nov to 20 Nov" for a custom range. */
    fun dueText(f: Filters): String {
        if (f.due != Due.Custom) return f.due.label
        val short = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        return "${f.from?.format(short) ?: "…"} to ${f.to?.format(short) ?: "…"}"
    }

    /** "Assigned to" lists people who work leads (web `isLeadRole`), and only managers see the filter. */
    fun ownerChoices(users: List<DirectoryUser>): List<DirectoryUser> = users.filter { it.role in Session.LEAD_ROLES }

    /** Morning (before 12 pm), Afternoon (12 to 5 pm), Evening (after 5 pm), by the India clock. */
    enum class DayPart(val label: String, val hint: String) {
        Morning("Morning", "Before 12 pm"),
        Afternoon("Afternoon", "12 to 5 pm"),
        Evening("Evening", "After 5 pm"),
    }

    fun dayPart(dueAt: String?): DayPart {
        val hour = CrmTime.parse(dueAt)?.atZone(Domain.IST)?.hour ?: 0
        return when {
            hour < 12 -> DayPart.Morning
            hour < 17 -> DayPart.Afternoon
            else -> DayPart.Evening
        }
    }

    /** Today's follow-ups grouped by part of the day, empty parts left out (web groups the Today tab this way). */
    fun <T> byDayPart(items: List<T>, dueAt: (T) -> String?): List<Pair<DayPart, List<T>>> =
        DayPart.entries.map { p -> p to items.filter { dayPart(dueAt(it)) == p } }.filter { it.second.isNotEmpty() }

    /** Tomorrow at 10:00 India time (web tomorrowMorning). */
    fun tomorrowMorning(now: Instant): Instant =
        now.atZone(Domain.IST).toLocalDate().plusDays(1).atTime(10, 0).atZone(Domain.IST).toInstant()

    /** The web's Snooze menu: 30 minutes, 1 hour, 3 hours, Tomorrow 10 am; then "Choose date and time". */
    fun snoozeChoices(now: Instant): List<Domain.Snooze> = listOf(
        Domain.Snooze("30 minutes", minutes = 30),
        Domain.Snooze("1 hour", minutes = 60),
        Domain.Snooze("3 hours", minutes = 180),
        Domain.Snooze("Tomorrow 10 am", at = tomorrowMorning(now)),
    )

    /** web: a chosen time more than a minute in the past can't be used. */
    fun pastTime(at: Instant?, now: Instant): Boolean = at != null && at.isBefore(now.minus(Duration.ofMinutes(1)))

    /** The due badge's tone: late = danger, due within the hour = warn, else neutral (web dueLabel tones). */
    fun dueTone(due: Instant?, now: Instant): Domain.Tone = when {
        due == null -> Domain.Tone.Slate
        due.isBefore(now) -> Domain.Tone.Danger
        !due.isAfter(now.plus(Duration.ofMinutes(60))) -> Domain.Tone.Warn
        else -> Domain.Tone.Slate
    }

    fun count(n: Int) = "$n ${if (n == 1) "follow-up" else "follow-ups"}"

    /** Toasts in the web's words. */
    fun doneText(n: Int) = if (n == 1) "Follow-up completed" else "${count(n)} completed"
    fun pendingDoneText(n: Int) = if (n == 1) "Marking it done…" else "Marking ${count(n)} done…"
    fun movedTomorrowText(n: Int) = "${count(n)} moved to tomorrow"

    /** Shown under the search: "Showing 12 follow-ups". */
    fun shownText(n: Int) = "Showing ${count(n)}"

    /** The selection after a tap: add or remove one id. */
    fun toggle(picked: Set<Long>, id: Long): Set<Long> = if (id in picked) picked - id else picked + id

    /** Only ids still in the list count as chosen (web `chosen`). */
    fun chosen(picked: Set<Long>, visible: List<Long>): Set<Long> = picked.intersect(visible.toSet())
}
