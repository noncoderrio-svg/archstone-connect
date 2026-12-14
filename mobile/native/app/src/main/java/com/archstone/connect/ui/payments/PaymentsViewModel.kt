package com.archstone.connect.ui.payments

import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.projects.PaymentBooking
import com.archstone.connect.ui.projects.PaymentFollowup
import com.archstone.connect.ui.projects.PaymentFollowupBody
import com.archstone.connect.ui.projects.PaymentStage
import com.archstone.connect.ui.projects.PaymentsDashboard
import com.archstone.connect.ui.projects.ReferenceBody
import com.archstone.connect.ui.projects.SalesViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

/** The rules of web Payments.tsx, plain so they are tested on the JVM. */
object PaymentRules {
    val STATES = listOf("Overdue", "Due in 7 days", "Upcoming", "Received")
    /** Shared PAYMENT_OUTCOMES, used when an older server sends none. */
    val OUTCOMES = listOf("Promised to pay", "Asked for more time", "No answer", "Loan in process", "Dispute", "Other")

    fun visible(s: Session) = s.can("payment.followup")

    fun filter(all: List<PaymentBooking>, q: String, state: String, stage: String): List<PaymentBooking> {
        val words = q.trim().lowercase()
        return all.filter { b ->
            (words.isEmpty() || b.leadName.lowercase().contains(words) || "${b.tower.orEmpty()}-${b.unitNumber.orEmpty()}".lowercase().contains(words) || b.phone.contains(words)) &&
                (stage.isEmpty() || b.currentStage == stage) &&
                (state.isEmpty() || b.stages.any { it.state == state })
        }
    }

    fun hasOverdue(b: PaymentBooking) = b.stages.any { it.state == "Overdue" }

    /** A promised date is needed for "Promised to pay", and none may be in the past (the server checks too). */
    fun followupProblem(outcome: String, promised: LocalDate?, today: LocalDate): String? = when {
        outcome == "Promised to pay" && promised == null -> "Add the date they promised to pay."
        promised != null && promised.isBefore(today) -> "The promised date cannot be in the past."
        else -> null
    }

    fun stateTone(state: String) = when (state) {
        "Received" -> com.archstone.connect.data.Domain.Tone.Ok
        "Overdue" -> com.archstone.connect.data.Domain.Tone.Danger
        "Due in 7 days" -> com.archstone.connect.data.Domain.Tone.Warn
        else -> com.archstone.connect.data.Domain.Tone.Slate
    }

    fun outcomeTone(outcome: String) = when (outcome) {
        "Dispute" -> com.archstone.connect.data.Domain.Tone.Danger
        "Promised to pay" -> com.archstone.connect.data.Domain.Tone.Ok
        else -> com.archstone.connect.data.Domain.Tone.Slate
    }
}

data class PaymentsUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val data: PaymentsDashboard? = null,
    val project: Long? = null,
    val q: String = "",
    val state: String = "",
    val stage: String = "",
    /** The follow-up history of the payment whose sheet is open. */
    val history: List<PaymentFollowup>? = null,
)

/** Payment follow-up (web /payments): GET /api/payments/dashboard?project=, re-read on 'bookings'. */
@OptIn(FlowPreview::class)
class PaymentsViewModel(graph: AppGraph, val session: Session) : SalesViewModel(graph) {
    private val _ui = MutableStateFlow(PaymentsUi())
    val ui: StateFlow<PaymentsUi> = _ui.asStateFlow()
    private var job: Job? = null

    val canFollowUp get() = session.can("payment.followup")
    val canRecord get() = session.can("payment.record")

    init {
        load()
        viewModelScope.launch { graph.live.topics.about("bookings").debounce(500).collect { load(quiet = true) } }
    }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        job?.cancel()
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            call { api.paymentsDashboard(_ui.value.project) }
                .onSuccess { r -> _ui.update { it.copy(loading = false, refreshing = false, error = null, data = r) } }
                .onFailure { e -> val m = failed(e); _ui.update { it.copy(loading = false, refreshing = false, error = m) } }
        }
    }

    fun setProject(id: Long) { _ui.update { it.copy(project = id, stage = "") }; load() }
    fun setQuery(q: String) = _ui.update { it.copy(q = q) }
    fun setState(s: String) = _ui.update { it.copy(state = s) }
    fun setStage(s: String) = _ui.update { it.copy(stage = if (it.stage == s) "" else s) }
    fun clear() = _ui.update { it.copy(q = "", state = "", stage = "") }

    fun loadHistory(p: PaymentStage) {
        _ui.update { it.copy(history = null) }
        viewModelScope.launch {
            call { api.paymentFollowups(p.id) }
                .onSuccess { r -> _ui.update { it.copy(history = r.followups) } }
                .onFailure { _ui.update { it.copy(history = emptyList()) } }
        }
    }

    private fun changed() { graph.live.emit("bookings"); load(quiet = true) }

    fun followUp(p: PaymentStage, outcome: String, notes: String, promised: LocalDate?, onResult: (Boolean) -> Unit) =
        act("Follow-up saved", { api.addPaymentFollowup(p.id, PaymentFollowupBody(outcome, notes.trim(), promised?.toString().orEmpty())) }, onResult) { changed() }

    /** Records the payment; [onReceipt] then opens its receipt (the web opens it in a new tab). */
    fun receive(p: PaymentStage, reference: String, onResult: (Boolean) -> Unit, onReceipt: (Long, Long) -> Unit) =
        act("Payment recorded", { api.markPaid(p.id, ReferenceBody(reference.trim())) }, onResult) { changed(); onReceipt(p.bookingId, p.id) }
}
