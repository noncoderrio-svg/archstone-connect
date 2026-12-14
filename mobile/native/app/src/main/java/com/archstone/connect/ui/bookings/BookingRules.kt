package com.archstone.connect.ui.bookings

import com.archstone.connect.data.Session
import com.archstone.connect.ui.projects.BookingInfo
import com.archstone.connect.ui.projects.BookingRow
import com.archstone.connect.ui.projects.DatePresets
import com.archstone.connect.ui.projects.Payment
import com.archstone.connect.ui.projects.PlanStep
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.matchesSearch
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.round

/** The rules of web Bookings.tsx and shared/domain.ts, kept plain so they are tested on the JVM. */
object BookingRules {
    val HANDOVER_STAGES = listOf("Booking", "Agreement", "Registration", "Possession", "Handed Over")
    /** Roles that see Bookings (shared BOOKING_ROLES). */
    val ROLES = setOf("admin", "site_head", "sourcing_manager", "closing_manager", "payment_followup")
    const val COMPANY = "Archstone"

    fun visible(s: Session) = s.user.role in ROLES && s.on("bookings")

    /** Can change the schedule, handover and buyer page: the booking right, on an active booking. */
    fun canManage(s: Session, b: BookingInfo) = s.can("booking.manage") && b.status == "active"
    fun canRecord(s: Session, b: BookingInfo) = s.can("payment.record") && b.status == "active"
    /** Cancelling needs settings.manage on the server; the web shows it to the admin only. */
    fun canCancel(s: Session, b: BookingInfo) = s.user.role == "admin" && b.status == "active"

    /** web Bookings.tsx EraseButton: admins only, active or cancelled (the server refuses everyone else). */
    fun canErase(s: Session) = s.user.role == "admin"

    /** A payment is overdue once its due date has passed on the Indian calendar. */
    fun overdue(p: Payment, today: LocalDate) = p.paidAt == null && p.dueDate < today.toString()

    data class Filters(
        val q: String = "", val status: String = "", val project: String = "", val handover: String = "",
        val payment: String = "", val date: String = "", val sort: String = "",
    ) {
        val active get() = listOf(status, project, handover, payment, date).count { it.isNotEmpty() } + (if (sort.isNotEmpty()) 1 else 0)
        fun with(key: String, value: String) = when (key) {
            "status" -> copy(status = value); "project" -> copy(project = value); "handover" -> copy(handover = value)
            "payment" -> copy(payment = value); "date" -> copy(date = value); "sort" -> copy(sort = value); else -> this
        }
        fun values() = mapOf("status" to status, "project" to project, "handover" to handover, "payment" to payment, "date" to date, "sort" to sort)
    }

    fun filter(all: List<BookingRow>, f: Filters, now: Instant): List<BookingRow> {
        val rows = all.filter { b ->
            matchesSearch(f.q, listOf(b.leadName, b.projectName, b.unitNumber, b.tower)) &&
                (f.status.isEmpty() || b.status == f.status) &&
                (f.project.isEmpty() || b.projectName == f.project) &&
                (f.handover.isEmpty() || b.handoverStatus == f.handover) &&
                DatePresets.inRange(f.date, b.createdAt, now) &&
                (f.payment.isEmpty() || when (f.payment) {
                    "overdue" -> b.overdue > 0
                    "none" -> b.milestones == 0
                    else -> b.milestones > 0 && b.overdue == 0
                })
        }
        return when (f.sort) {
            "value" -> rows.sortedByDescending { it.amountLakhs }
            "balance" -> rows.sortedByDescending { it.amountLakhs - it.collectedLakhs }
            else -> rows
        }
    }

    data class Totals(val active: Int, val value: Double, val collected: Double, val withOverdue: Int) {
        val collectedPercent get() = if (value > 0) Math.round(collected / value * 100).toInt() else null
    }

    fun totals(rows: List<BookingRow>): Totals {
        val active = rows.filter { it.status == "active" }
        return Totals(active.size, active.sumOf { it.amountLakhs }, active.sumOf { it.collectedLakhs }, active.count { it.overdue > 0 })
    }

    // ---------- The payment schedule editor (web ScheduleEditor) ----------
    data class Item(val label: String, val dueDate: String, val amount: String)

    private fun r2(v: Double) = round(v * 100) / 100

    /** What the editor starts with: the unpaid milestones; else the company plan; else one "Booking amount". */
    fun startItems(b: BookingInfo, payments: List<Payment>, plan: List<PlanStep>): List<Item> {
        val paid = payments.filter { it.paidAt != null }.sumOf { it.amountLakhs }
        val open = payments.filter { it.paidAt == null }
        if (open.isNotEmpty()) return open.map { Item(it.label, it.dueDate, num(it.amountLakhs)) }
        if (plan.isNotEmpty()) return plan.map { Item(it.label, "", num(r2(b.amountLakhs * it.percent / 100))) }
        return listOf(Item("Booking amount", "", num(r2(b.amountLakhs - paid))))
    }

    fun num(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else String.format(java.util.Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')

    fun paid(payments: List<Payment>) = payments.filter { it.paidAt != null }.sumOf { it.amountLakhs }

    /** The total the server checks: the milestones plus what is already paid, to the paisa. */
    fun total(items: List<Item>, payments: List<Payment>) = r2(items.sumOf { it.amount.toDoubleOrNull() ?: 0.0 } + paid(payments))

    /** Why the schedule can't be saved yet, in plain words, or null when it can (mirrors the server's checks). */
    fun scheduleProblem(items: List<Item>, payments: List<Payment>, bookingAmount: Double): String? {
        if (items.isEmpty()) return "Add at least one milestone."
        if (items.any { it.label.trim().length < 2 }) return "Give each milestone a name."
        if (items.any { !Regex("""\d{4}-\d{2}-\d{2}""").matches(it.dueDate) }) return "Each milestone needs a due date."
        if (items.any { (it.amount.toDoubleOrNull() ?: 0.0) <= 0 }) return "Each milestone needs an amount."
        val total = total(items, payments)
        if (abs(total - bookingAmount) > 0.01) return "Milestones add up to ${SalesFormat.lakhs(total)}, but the booking is ${SalesFormat.lakhs(bookingAmount)}."
        return null
    }
}
