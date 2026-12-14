package com.archstone.connect.ui.bookings

import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.projects.BookingDetail
import com.archstone.connect.ui.projects.BookingRow
import com.archstone.connect.ui.projects.HandoverBody
import com.archstone.connect.ui.projects.Payment
import com.archstone.connect.ui.projects.ReasonBody
import com.archstone.connect.ui.projects.ReferenceBody
import com.archstone.connect.ui.projects.SalesViewModel
import com.archstone.connect.ui.projects.ScheduleBody
import com.archstone.connect.ui.projects.ScheduleItem
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BookingsUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val bookings: List<BookingRow> = emptyList(),
    val filters: BookingRules.Filters = BookingRules.Filters(),
)

/** Bookings list (web /bookings): GET /api/bookings, re-read on 'bookings'. */
@OptIn(FlowPreview::class)
class BookingsViewModel(graph: AppGraph, val session: Session) : SalesViewModel(graph) {
    private val _ui = MutableStateFlow(BookingsUi())
    val ui: StateFlow<BookingsUi> = _ui.asStateFlow()
    private var job: Job? = null
    val payments get() = session.on("payments")

    init {
        load()
        viewModelScope.launch { graph.live.topics.about("bookings", "inventory").debounce(500).collect { load(quiet = true) } }
    }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        job?.cancel()
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            call { api.bookings() }
                .onSuccess { r -> _ui.update { it.copy(loading = false, refreshing = false, error = null, bookings = r.bookings) } }
                .onFailure { e -> val m = failed(e); _ui.update { it.copy(loading = false, refreshing = false, error = m) } }
        }
    }

    fun setQuery(q: String) = _ui.update { it.copy(filters = it.filters.copy(q = q)) }
    fun setFilter(key: String, value: String) = _ui.update { it.copy(filters = it.filters.with(key, value)) }
    fun clearFilters() = _ui.update { it.copy(filters = BookingRules.Filters()) }
}

data class BookingUi(
    val loading: Boolean = true,
    val error: String? = null,
    val detail: BookingDetail? = null,
    /** The buyer-page link just made (shown once; the server keeps only its hash). */
    val portal: String = "",
)

/** One booking (web BookingModal): GET /api/bookings/:id and its changes. */
@OptIn(FlowPreview::class)
class BookingViewModel(graph: AppGraph, val session: Session, val id: Long) : SalesViewModel(graph) {
    private val _ui = MutableStateFlow(BookingUi())
    val ui: StateFlow<BookingUi> = _ui.asStateFlow()
    /** Loose-JSON calls for the admin erase flow (same session). */
    val ops = com.archstone.connect.ui.admin.workplace.OpsApi(graph)

    /** After an erase the booking is gone: lists and inventory re-read. */
    fun erased() { graph.live.emit("bookings"); graph.live.emit("inventory"); graph.live.emit("leads") }

    init {
        load()
        viewModelScope.launch { graph.live.topics.about("bookings").debounce(500).collect { load() } }
    }

    fun load() {
        viewModelScope.launch {
            call { api.booking(id) }
                .onSuccess { r -> _ui.update { it.copy(loading = false, error = null, detail = r) } }
                .onFailure { e -> val m = failed(e); _ui.update { it.copy(loading = false, error = m) } }
        }
    }

    private fun changed() { graph.live.emit("bookings"); load() }

    fun handover(status: String) = act(null, { api.setHandover(id, HandoverBody(status)) }) { changed() }

    fun record(p: Payment, reference: String, onResult: (Boolean) -> Unit) =
        act(null, { api.markPaid(p.id, ReferenceBody(reference.trim())) }, onResult) { r -> say("Payment recorded. Receipt ${r.receiptNumber}"); changed() }

    fun saveSchedule(items: List<BookingRules.Item>, onResult: (Boolean) -> Unit) =
        act("Schedule saved", {
            api.saveSchedule(id, ScheduleBody(items.map { ScheduleItem(it.label.trim(), it.dueDate, it.amount.toDouble()) }))
        }, onResult) { changed() }

    fun cancel(reason: String, onResult: (Boolean) -> Unit) =
        act("Booking cancelled", { api.cancelBooking(id, ReasonBody(reason.trim())) }, onResult) { graph.live.emit("inventory"); changed() }

    fun makePortal() = act(null, { api.makePortal(id) }) { r -> _ui.update { it.copy(portal = r.url) }; load() }

    fun stopPortal() = act("Buyer page turned off", { api.stopPortal(id) }) { _ui.update { it.copy(portal = "") }; load() }
}
