package com.archstone.connect.ui.calendar

import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.projects.CalendarEvent
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.SalesViewModel
import com.archstone.connect.ui.projects.matchesSearch
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate

/** The month grid and its rules (web Calendar.tsx), plain so they are tested on the JVM. */
object CalendarRules {
    /** 6 weeks of days, starting on the Monday on or before the 1st (weeks start on Monday). */
    fun grid(month: LocalDate): List<LocalDate> {
        val first = month.withDayOfMonth(1)
        val start = first.minusDays(((first.dayOfWeek.value - DayOfWeek.MONDAY.value) % 7).toLong())
        return (0 until 42).map { start.plusDays(it.toLong()) }
    }

    /** The events on each Indian day, earliest first. */
    fun byDay(events: List<CalendarEvent>): Map<LocalDate, List<CalendarEvent>> =
        events.mapNotNull { e -> SalesFormat.istDay(e.at)?.let { it to e } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, list) -> list.sortedBy { it.at } }

    fun filter(events: List<CalendarEvent>, q: String, kind: String): List<CalendarEvent> =
        events.filter { e -> matchesSearch(q, listOf(e.leadName, e.title, e.owner)) && (kind.isEmpty() || e.kind == kind) }
}

data class CalendarUi(
    val month: LocalDate,
    val selected: LocalDate,
    val loading: Boolean = true,
    val error: String? = null,
    val events: List<CalendarEvent> = emptyList(),
    val q: String = "",
    val kind: String = "",
)

/** GET /api/calendar?from&to for the 6 weeks shown; re-read on 'leads' / 'visits' changes, like the web. */
@OptIn(FlowPreview::class)
class CalendarViewModel(graph: AppGraph, today: LocalDate = LocalDate.now()) : SalesViewModel(graph) {
    private val _ui = MutableStateFlow(CalendarUi(month = today.withDayOfMonth(1), selected = today))
    val ui: StateFlow<CalendarUi> = _ui.asStateFlow()
    private var job: Job? = null
    private val today = today

    init {
        load()
        viewModelScope.launch { graph.live.topics.about("leads", "visits", "tasks").debounce(600).collect { load(quiet = true) } }
    }

    fun load(quiet: Boolean = false) {
        job?.cancel()
        val days = CalendarRules.grid(_ui.value.month)
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            call { api.calendar(days.first().toString(), days.last().toString()) }
                .onSuccess { r -> _ui.update { it.copy(loading = false, error = null, events = r.events) } }
                .onFailure { e -> val m = failed(e); _ui.update { it.copy(loading = false, error = m) } }
        }
    }

    fun shift(months: Long) {
        _ui.update { s ->
            val m = s.month.plusMonths(months)
            s.copy(month = m, selected = if (m.year == today.year && m.month == today.month) today else m, events = emptyList())
        }
        load()
    }

    fun goToday() {
        val moved = _ui.value.month != today.withDayOfMonth(1)
        _ui.update { it.copy(month = today.withDayOfMonth(1), selected = today) }
        if (moved) load()
    }

    fun select(d: LocalDate) {
        if (d.month != _ui.value.month.month) { _ui.update { it.copy(month = d.withDayOfMonth(1), selected = d, events = emptyList()) }; load() }
        else _ui.update { it.copy(selected = d) }
    }

    fun setQuery(q: String) = _ui.update { it.copy(q = q) }
    fun setKind(k: String) = _ui.update { it.copy(kind = k) }
}
