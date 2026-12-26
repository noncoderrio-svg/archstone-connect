package com.archstone.connect.ui.visits

import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.projects.CheckInBody
import com.archstone.connect.ui.projects.CloseVisitBody
import com.archstone.connect.ui.projects.Project
import com.archstone.connect.ui.projects.RescheduleBody
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.SalesViewModel
import com.archstone.connect.ui.projects.ScheduleVisitBody
import com.archstone.connect.ui.projects.Visit
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

enum class VisitView { Pipeline, List }

data class VisitsUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val visits: List<Visit> = emptyList(),
    val filters: VisitRules.Filters = VisitRules.Filters(),
    val view: VisitView = VisitView.Pipeline,
    val projects: List<Project> = emptyList(),
)

/** Site visits (web Visits.tsx): GET /api/visits, re-read when the server says 'visits' changed. */
@OptIn(FlowPreview::class)
class VisitsViewModel(graph: AppGraph, val session: Session) : SalesViewModel(graph) {
    private val _ui = MutableStateFlow(VisitsUi())
    val ui: StateFlow<VisitsUi> = _ui.asStateFlow()
    private var job: Job? = null

    /** payment_followup only looks (web isViewOnly). */
    val works get() = !session.viewOnly
    val checkInRight get() = session.can("visit.checkin")
    val isAdmin get() = session.user.role == "admin"
    val canOverride get() = VisitRules.canOverride(session.user.role)

    init {
        load()
        viewModelScope.launch { graph.live.topics.about("visits").debounce(500).collect { load(quiet = true) } }
    }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        job?.cancel()
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            call { api.visits() }
                .onSuccess { r -> _ui.update { it.copy(loading = false, refreshing = false, error = null, visits = r.visits) } }
                .onFailure { e -> val m = failed(e); _ui.update { it.copy(loading = false, refreshing = false, error = m) } }
        }
    }

    fun setQuery(q: String) = _ui.update { it.copy(filters = it.filters.copy(q = q)) }
    fun setFilter(key: String, value: String) = _ui.update { it.copy(filters = it.filters.with(key, value)) }
    fun clearFilters() = _ui.update { it.copy(filters = VisitRules.Filters(stage = it.filters.stage)) }
    fun setView(v: VisitView) = _ui.update { it.copy(view = v) }

    /** The projects to pick from when scheduling (web VisitModal reads /projects). */
    fun loadProjects() {
        if (_ui.value.projects.isNotEmpty()) return
        viewModelScope.launch { call { api.projects() }.onSuccess { r -> _ui.update { it.copy(projects = r.projects) } } }
    }

    private fun changed() { graph.live.emit("visits"); load(quiet = true) }

    fun confirm(v: Visit) = act("Marked confirmed", { api.confirmVisit(v.id) }) { changed() }

    /** With the customer's 6-digit code, or (admin / site head) a reason; the place is added when the phone has one. */
    fun checkIn(v: Visit, otp: String?, reason: String?, place: CheckInLocation.Place?, onResult: (Boolean) -> Unit) =
        act("Customer checked in", {
            api.checkIn(v.id, CheckInBody(otp = otp?.takeIf { reason == null }, overrideReason = reason, latitude = place?.latitude, longitude = place?.longitude))
        }, onResult) { changed() }

    fun reschedule(v: Visit, at: Instant, reason: String, onResult: (Boolean) -> Unit) =
        act("Visit rescheduled", { api.reschedule(v.id, RescheduleBody(SalesFormat.toServer(at), reason.trim())) }, onResult) { changed() }

    fun close(v: Visit, outcome: String, rating: Int?, feedback: String, nextStep: String, nextAt: Instant?, nextType: String, onResult: (Boolean) -> Unit) =
        act("Visit updated", {
            api.closeVisit(v.id, CloseVisitBody(
                status = outcome,
                rating = rating.takeIf { outcome == "Completed" },
                feedback = feedback,
                nextStep = nextStep,
                nextAt = nextAt?.takeIf { VisitRules.needsTime(nextStep) }?.let(SalesFormat::toServer),
                nextType = nextType,
            ))
        }, onResult) { changed() }

    fun erase(v: Visit, onResult: (Boolean) -> Unit) = act("Erased", { api.eraseVisit(v.id) }, onResult) { changed() }

    fun schedule(leadId: Long, projectId: Long, at: Instant, pickup: Boolean, personId: Long? = null, onResult: (Boolean) -> Unit) =
        act(null, { api.scheduleVisit(ScheduleVisitBody(leadId, projectId, SalesFormat.toServer(at), pickup, personId)) }, onResult) { r ->
            say(if (r.whatsappSent) "Visit scheduled. The check-in code was sent on WhatsApp." else "Visit scheduled.")
            changed()
        }
}
