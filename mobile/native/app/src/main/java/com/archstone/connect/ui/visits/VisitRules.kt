package com.archstone.connect.ui.visits

import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.projects.DatePresets
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.Visit
import com.archstone.connect.ui.projects.matchesSearch
import java.time.Duration
import java.time.Instant

/** The site-visit rules of web Visits.tsx, kept as plain functions so they are tested on the JVM. */
object VisitRules {
    /** The visit pipeline, in order. No Show and Cancelled share the last column. */
    val STAGES = listOf("Scheduled", "Confirmed", "Checked In", "Completed", "No Show", "Cancelled")
    val OPEN = setOf("Scheduled", "Confirmed", "Checked In")

    data class Column(val title: String, val statuses: Set<String>, val hint: String, val tone: Tone)

    val COLUMNS = listOf(
        Column("Scheduled", setOf("Scheduled"), "Booked, not yet confirmed by the customer", Tone.Brand),
        Column("Confirmed", setOf("Confirmed"), "Customer said they are coming", Tone.Brand),
        Column("At site", setOf("Checked In"), "Checked in with the code", Tone.Warn),
        Column("Completed", setOf("Completed"), "Visit done", Tone.Ok),
        Column("No show / cancelled", setOf("No Show", "Cancelled"), "Reschedule to bring them back", Tone.Danger),
    )

    val NEXT_STEPS = mapOf("" to "Not decided", "follow_up" to "Follow-up", "revisit" to "Revisit", "negotiation" to "Negotiation")
    val FOLLOW_UP_TYPES = listOf("Call back", "WhatsApp", "Meeting", "Send cost sheet", "Send documents")

    fun statusTone(status: String): Tone = when (status) {
        "Scheduled", "Confirmed" -> Tone.Brand
        "Checked In" -> Tone.Warn
        "Completed" -> Tone.Ok
        "No Show" -> Tone.Danger
        else -> Tone.Slate
    }

    private fun at(v: Visit) = CrmTime.parse(v.scheduledAt)

    /** A visit whose time has passed (by 30 minutes) without the customer arriving. */
    fun isLate(v: Visit, now: Instant): Boolean {
        val t = at(v) ?: return false
        return v.status in setOf("Scheduled", "Confirmed") && t.isBefore(now.minus(Duration.ofMinutes(30)))
    }

    /** Coming up in the next 48 hours, and the customer has not confirmed yet. */
    fun needsConfirming(v: Visit, now: Instant): Boolean {
        val t = at(v) ?: return false
        return v.status == "Scheduled" && Duration.between(now, t) < Duration.ofHours(48) && !isLate(v, now)
    }

    fun noNextStep(v: Visit): Boolean = v.status == "Completed" && v.nextStep.isNullOrEmpty() && v.leadStage !in setOf("Booked", "Working Deal")

    // ---------- What a person may do (web `actions`) ----------
    fun canConfirm(v: Visit, works: Boolean) = works && v.status == "Scheduled"
    fun canCheckIn(v: Visit, works: Boolean, checkInRight: Boolean) = works && checkInRight && v.status in setOf("Scheduled", "Confirmed")
    fun canReschedule(v: Visit, works: Boolean) = works && v.status in setOf("Scheduled", "Confirmed", "No Show")
    fun canClose(v: Visit, works: Boolean) = works && v.status in OPEN
    fun canAddToCalendar(v: Visit) = v.status in setOf("Scheduled", "Confirmed")
    /** Only an admin or a site head may check a customer in without their code (the server checks again). */
    fun canOverride(role: String) = role in setOf("admin", "site_head")

    /** Closing: Completed only after check-in; revisit and negotiation follow a completed visit. */
    fun closeOutcomes(v: Visit) = (if (v.status == "Checked In") listOf("Completed") else emptyList()) + listOf("No Show", "Cancelled")
    fun nextSteps(outcome: String) = if (outcome == "Completed") listOf("", "follow_up", "revisit", "negotiation") else listOf("", "follow_up")
    fun needsTime(step: String) = step == "follow_up" || step == "revisit"
    fun nextStepLabel(step: String) = when (step) { "" -> "None yet"; "negotiation" -> "Negotiation (Working Deal)"; else -> NEXT_STEPS[step] ?: step }

    /** A time in the future (a minute's grace, as on the web). */
    fun inFuture(t: Instant?, now: Instant) = t != null && t.isAfter(now.minusSeconds(60))

    // ---------- The summary tiles (web Summary) ----------
    data class Summary(
        val today: Int, val week: Int, val toConfirm: Int, val late: Int, val doneMonth: Int,
        val noShowRate: String, val bookingRate: String, val booked: Int, val completed: Int,
    )

    fun summary(rows: List<Visit>, now: Instant): Summary {
        val today = SalesFormat.today(now)
        val month = today.withDayOfMonth(1)
        fun day(v: Visit) = SalesFormat.istDay(v.scheduledAt)
        val todays = rows.count { day(it) == today && it.status != "Cancelled" }
        val week = rows.count { v -> val t = at(v); v.status in OPEN && t != null && !t.isBefore(now) && t.isBefore(now.plus(Duration.ofDays(7))) }
        val thisMonth = rows.filter { v -> day(v)?.let { it.year == month.year && it.month == month.month } == true }
        val done = thisMonth.count { it.status in setOf("Checked In", "Completed") }
        val noShow = thisMonth.count { it.status == "No Show" }
        val completed = rows.filter { it.status == "Completed" }
        val booked = completed.count { it.leadStage == "Booked" }
        return Summary(
            today = todays, week = week, toConfirm = rows.count { needsConfirming(it, now) }, late = rows.count { isLate(it, now) },
            doneMonth = done,
            noShowRate = if (done + noShow > 0) "${Math.round(noShow * 100.0 / (done + noShow))}%" else "—",
            bookingRate = if (completed.isNotEmpty()) "${Math.round(booked * 100.0 / completed.size)}%" else "—",
            booked = booked, completed = completed.size,
        )
    }

    // ---------- Filters (web useFilters keys) ----------
    data class Filters(
        val q: String = "", val stage: String = "", val project: String = "", val host: String = "", val bookedBy: String = "",
        val kind: String = "", val rating: String = "", val leadStage: String = "", val source: String = "", val attention: String = "",
        val next: String = "", val date: String = "",
    ) {
        /** Filters on, not counting the search or the stage tab. */
        val active get() = listOf(project, host, bookedBy, kind, rating, leadStage, source, attention, next, date).count { it.isNotEmpty() }

        fun with(key: String, value: String): Filters = when (key) {
            "project" -> copy(project = value); "host" -> copy(host = value); "booked_by" -> copy(bookedBy = value)
            "kind" -> copy(kind = value); "rating" -> copy(rating = value); "lead_stage" -> copy(leadStage = value)
            "source" -> copy(source = value); "attention" -> copy(attention = value); "next" -> copy(next = value)
            "date" -> copy(date = value); "stage" -> copy(stage = value); else -> this
        }

        fun values() = mapOf(
            "project" to project, "host" to host, "booked_by" to bookedBy, "kind" to kind, "rating" to rating, "lead_stage" to leadStage,
            "source" to source, "attention" to attention, "next" to next, "date" to date,
        )
    }

    /** Every filter except the stage, so the stage tabs can show how many each would give. */
    fun filter(all: List<Visit>, f: Filters, now: Instant): List<Visit> = all.filter { v ->
        matchesSearch(f.q, listOf(v.leadName, v.projectName, v.hostName, v.bookedBy, v.feedback)) &&
            (f.project.isEmpty() || v.projectName == f.project) &&
            (f.host.isEmpty() || v.hostName == f.host) &&
            (f.bookedBy.isEmpty() || v.bookedBy == f.bookedBy) &&
            (f.leadStage.isEmpty() || v.leadStage == f.leadStage) &&
            (f.source.isEmpty() || v.leadSource == f.source) &&
            (f.next.isEmpty() || (v.nextStep?.takeIf { it.isNotEmpty() } ?: "none") == f.next) &&
            (f.rating.isEmpty() || (v.rating?.toString() ?: "none") == f.rating) &&
            DatePresets.inRange(f.date, v.scheduledAt, now) &&
            (f.kind.isEmpty() || when (f.kind) {
                "pickup" -> v.pickup
                "revisit" -> v.previousVisits > 0
                "rescheduled" -> v.reschedules > 0
                else -> v.previousVisits == 0
            }) &&
            (f.attention.isEmpty() || when (f.attention) {
                "late" -> isLate(v, now)
                "confirm" -> needsConfirming(v, now)
                else -> noNextStep(v)
            })
    }

    fun byTime(rows: List<Visit>) = rows.sortedBy { at(it) ?: Instant.MAX }

    /** A column's visits: open ones soonest first; once a visit is over, newest first. */
    fun column(rows: List<Visit>, c: Column): List<Visit> {
        val items = byTime(rows.filter { it.status in c.statuses })
        return if (c.statuses.any { it in OPEN }) items else items.reversed()
    }
}
