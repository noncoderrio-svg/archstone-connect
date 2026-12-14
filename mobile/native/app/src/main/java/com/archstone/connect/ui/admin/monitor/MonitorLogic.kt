@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.monitor

import com.archstone.connect.data.Domain
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

/** Pure rules of web pages/Monitor.tsx (and Filters dateBounds), unit-tested. */
object MonitorLogic {
    val DATE_PRESETS = listOf(
        "today" to "Today", "yesterday" to "Yesterday", "last_7" to "Last 7 days", "last_30" to "Last 30 days",
        "last_90" to "Last 90 days", "this_month" to "This month", "last_month" to "Last month",
    )

    /** web dateBounds: Indian days, ISO instants; `to` is the last millisecond of the range. */
    fun dateBounds(preset: String, now: Instant = Instant.now()): Pair<String?, String?> {
        if (preset.isEmpty()) return null to null
        val today: LocalDate = now.atZone(Domain.IST).toLocalDate()
        fun start(d: LocalDate): ZonedDateTime = d.atStartOfDay(Domain.IST)
        fun range(a: LocalDate, b: LocalDate) = start(a).toInstant().toString() to start(b).toInstant().minusMillis(1).toString()
        return when (preset) {
            "today" -> range(today, today.plusDays(1))
            "yesterday" -> range(today.minusDays(1), today)
            "last_7" -> range(today.minusDays(6), today.plusDays(1))
            "last_30" -> range(today.minusDays(29), today.plusDays(1))
            "last_90" -> range(today.minusDays(89), today.plusDays(1))
            "this_month" -> range(today.withDayOfMonth(1), today.withDayOfMonth(1).plusMonths(1))
            "last_month" -> range(today.withDayOfMonth(1).minusMonths(1), today.withDayOfMonth(1))
            else -> null to null
        }
    }

    /** GET /conversations?number=&status=&staff=&q=&from=&to=&limit= (empty values left out, like the web). */
    fun conversationsPath(number: String, status: String, staff: String, q: String, date: String, limit: Int, now: Instant = Instant.now()): String {
        val (from, to) = dateBounds(date, now)
        val parts = listOf("number" to number, "status" to status, "staff" to staff, "q" to q.trim(), "from" to from.orEmpty(), "to" to to.orEmpty(), "limit" to limit.toString())
            .filter { it.second.isNotEmpty() }
            .joinToString("&") { (k, v) -> "$k=" + java.net.URLEncoder.encode(v, "UTF-8") }
        return "/conversations?$parts"
    }

    /** "Show more" goes up by 100 to 500 (web). */
    fun nextLimit(limit: Int) = minOf(limit + 100, 500)

    data class Tab(val value: String, val label: String, val count: Int)

    fun tabs(all: Int, awaiting: Int, slow: Int, unassigned: Int, failed: Int, slowMinutes: Int): List<Tab> = listOf(
        Tab("", "All", all), Tab("awaiting", "Waiting for reply", awaiting),
        Tab("slow", "Waiting over ${formatHours(slowMinutes)} hour", slow),
        Tab("unassigned", "Not assigned", unassigned), Tab("failed", "Failed", failed),
    )

    private fun formatHours(mins: Int): String { val h = mins / 60.0; return if (h % 1.0 == 0.0) h.toInt().toString() else h.toString() }

    /** web Who: who sent an outgoing message. */
    fun who(source: String?, sender: String?, campaignId: Long?): String = when {
        source == "phone" -> "Phone" + (sender?.let { " · $it" } ?: "")
        campaignId != null -> "Broadcast"
        sender != null -> sender
        else -> "Automatic"
    }

    /** Broadcast use bar: brand, then warn at 80 %, danger at the limit. */
    fun limitTone(sent: Int, limit: Int): Domain.Tone = when {
        limit > 0 && sent >= limit -> Domain.Tone.Danger
        limit > 0 && sent >= limit * 0.8 -> Domain.Tone.Warn
        else -> Domain.Tone.Brand
    }

    fun tick(status: String?): String = when (status) {
        "queued" -> "Queued"; "sent" -> "Sent"; "delivered" -> "Delivered"; "read" -> "Read"; "failed" -> "Failed"; else -> ""
    }
}
