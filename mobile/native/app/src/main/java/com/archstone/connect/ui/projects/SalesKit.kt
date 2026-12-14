package com.archstone.connect.ui.projects

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.call
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Plain rules shared by the sales screens (visits, calendar, bookings, payments, projects), ported from the web's
 * lib/format.ts and components/Filters.tsx so numbers, dates and filters read the same on the phone.
 */
object SalesFormat {
    /** India: every "today" and "this month" on these screens is the Indian calendar, as on the web. */
    val IST: ZoneId = ZoneId.of("Asia/Kolkata")
    private val PRETTY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
    private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val DAY_LONG = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
    private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)

    private fun trim2(v: Double) = String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')

    /** web lakhs(): "₹45 L", "₹1.2 Cr", "—" when unknown. Zero shows as "₹0 L" (a real amount). */
    fun lakhs(v: Double?): String = when {
        v == null -> "—"
        v >= 100 -> "₹${trim2(v / 100)} Cr"
        else -> "₹${trim2(v)} L"
    }

    /** web fullRupees(): the whole rupee figure with Indian grouping (₹12,50,000), for receipts. */
    fun fullRupees(lakhs: Double): String {
        return "₹" + indian(Math.round(lakhs * 100000))
    }

    /** 1250000 → "12,50,000": the last three digits, then pairs (Indian grouping, the same on every phone). */
    fun indian(n: Long): String {
        val neg = n < 0
        val d = kotlin.math.abs(n).toString()
        if (d.length <= 3) return (if (neg) "-" else "") + d
        val head = d.dropLast(3)
        val pairs = head.reversed().chunked(2).joinToString(",").reversed()
        return (if (neg) "-" else "") + pairs + "," + d.takeLast(3)
    }

    /** web inr(): whole rupees with Indian grouping, "—" when unknown. */
    fun inr(v: Double?): String = if (v == null) "—" else "₹" + indian(Math.round(v))

    /** web rateText(): the basic rate, or one worked out from the price and area. */
    fun rateText(ratePsf: Double?, priceLakhs: Double?, saleable: Double?, carpet: Double?): String {
        if (ratePsf != null && ratePsf > 0) return "${inr(ratePsf)} / sq ft"
        val sqft = saleable?.takeIf { it > 0 } ?: carpet?.takeIf { it > 0 }
        return if (priceLakhs != null && priceLakhs > 0 && sqft != null) "≈ ${inr(priceLakhs * 100000 / sqft)} / sq ft (from price)" else "—"
    }

    fun today(now: Instant): LocalDate = now.atZone(IST).toLocalDate()

    /** The Indian date of a stored UTC time ("2026-12-14 05:30:00" → 2026-12-14 in India). */
    fun istDay(utc: String?): LocalDate? = CrmTime.parse(utc)?.atZone(IST)?.toLocalDate()

    /** "2026-12-14" → "14 Dec 2026" (web prettyDate). */
    fun prettyDate(d: String?): String = d?.let { runCatching { PRETTY.format(LocalDate.parse(it.take(10))) }.getOrNull() } ?: ""

    fun shortDate(d: LocalDate): String = SHORT.format(d)
    fun dayLong(d: LocalDate): String = DAY_LONG.format(d)
    fun month(d: LocalDate): String = MONTH.format(d)

    /** "11:30 am" in the phone's zone (web timeOnly). */
    fun time(utc: String?, zone: ZoneId = ZoneId.systemDefault()): String =
        CrmTime.parse(utc)?.let { TIME.format(it.atZone(zone)).replace("AM", "am").replace("PM", "pm") } ?: ""

    /** "14 Dec, 11:30 am" (web dateTime). */
    fun dateTime(utc: String?): String = CrmTime.friendly(utc)

    /** For sending a moment to the server (UTC "YYYY-MM-DD HH:MM:SS"). */
    fun toServer(t: Instant): String = CrmTime.toDb(t)

    fun plural(n: Int, one: String, many: String = one + "s") = if (n == 1) "$n $one" else "$n $many"
}

/** One choice in a filter (web Option). */
data class Choice(val value: String, val label: String)

/** web optionsFrom(): the distinct, non-empty values of a column, sorted. */
fun <T> optionsFrom(rows: List<T>, read: (T) -> String?): List<Choice> =
    rows.mapNotNull { read(it)?.takeIf { v -> v.isNotBlank() } }.distinct().sorted().map { Choice(it, it) }

fun choices(vararg values: String): List<Choice> = values.map { Choice(it, it) }

/** web filterRows() search: every word typed, together, inside the joined fields. */
fun matchesSearch(q: String, fields: List<String?>): Boolean {
    val words = q.trim().lowercase()
    if (words.isEmpty()) return true
    return fields.filterNotNull().joinToString(" ").lowercase().contains(words)
}

/** The web's date presets (Filters.tsx DATE_PRESETS, FUTURE_PRESETS), as Indian-calendar day ranges. */
object DatePresets {
    val PAST = listOf(
        Choice("today", "Today"), Choice("yesterday", "Yesterday"), Choice("last_7", "Last 7 days"), Choice("last_30", "Last 30 days"),
        Choice("last_90", "Last 90 days"), Choice("this_month", "This month"), Choice("last_month", "Last month"),
    )
    val FUTURE = listOf(Choice("tomorrow", "Tomorrow"), Choice("next_7", "Next 7 days"))

    /** [from, to) for a preset, or null for no limit. */
    fun bounds(preset: String?, now: Instant): Pair<Instant, Instant>? {
        if (preset.isNullOrEmpty()) return null
        val today = SalesFormat.today(now)
        fun at(d: LocalDate) = d.atStartOfDay(SalesFormat.IST).toInstant()
        return when (preset) {
            "today" -> at(today) to at(today.plusDays(1))
            "yesterday" -> at(today.minusDays(1)) to at(today)
            "tomorrow" -> at(today.plusDays(1)) to at(today.plusDays(2))
            "next_7" -> at(today) to at(today.plusDays(7))
            "last_7" -> at(today.minusDays(6)) to at(today.plusDays(1))
            "last_30" -> at(today.minusDays(29)) to at(today.plusDays(1))
            "last_90" -> at(today.minusDays(89)) to at(today.plusDays(1))
            "this_month" -> at(today.withDayOfMonth(1)) to at(today.withDayOfMonth(1).plusMonths(1))
            "last_month" -> at(today.withDayOfMonth(1).minusMonths(1)) to at(today.withDayOfMonth(1))
            else -> null
        }
    }

    fun inRange(preset: String?, utc: String?, now: Instant): Boolean {
        val b = bounds(preset, now) ?: return true
        val t = CrmTime.parse(utc) ?: return false
        return !t.isBefore(b.first) && t.isBefore(b.second)
    }
}

/**
 * The common parts of a sales screen's view model: plain-word messages for the toast, sign-out on a 401 and one
 * action at a time ([busy]).
 */
abstract class SalesViewModel(protected val graph: AppGraph) : ViewModel() {
    protected val api: SalesApi = Sales.api(graph)
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()

    protected fun say(text: String) { _messages.tryEmit(text) }

    protected suspend fun failed(e: Throwable): String {
        if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
        return e.message ?: "Something went wrong. Please try again."
    }

    /**
     * Runs one change on the server. Success shows [done] (when given) only after the server confirmed, then
     * [after] runs; a failure shows the server's words and returns false to the caller through [onResult].
     */
    protected fun <T> act(done: String?, block: suspend () -> T, onResult: (Boolean) -> Unit = {}, after: (T) -> Unit = {}) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            call { block() }
                .onSuccess { r -> done?.let(::say); after(r); onResult(true) }
                .onFailure { e -> say(failed(e)); onResult(false) }
            _busy.value = false
        }
    }
}
