package com.archstone.connect.ui.approvals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.account.Choice
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.account.ManageNav
import com.archstone.connect.ui.account.Period
import com.archstone.connect.ui.account.PickChip
import com.archstone.connect.ui.account.manageService
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import java.time.Instant

// server/routes/sales.ts GET /approvals, POST /approvals/:id/review; server/routes/erase.ts DELETE /erase/approvals/:id
interface ApprovalsApi {
    @GET("approvals") suspend fun list(): ApprovalsData
    @POST("approvals/{id}/review") suspend fun review(@Path("id") id: Long, @Body body: ReviewBody): Ok
    @DELETE("erase/approvals/{id}") suspend fun erase(@Path("id") id: Long): Ok
}

@Serializable data class Ok(val ok: Boolean = false)
@Serializable data class ReviewBody(val approve: Boolean, val note: String? = null)

@Serializable
data class Approval(
    val id: Long = 0,
    @SerialName("lead_id") val leadId: Long = 0,
    @SerialName("lead_name") val leadName: String = "",
    val type: String = "booking",
    val status: String = "pending",
    @SerialName("project_name") val projectName: String? = null,
    val tower: String? = null,
    @SerialName("unit_number") val unitNumber: String? = null,
    @SerialName("amount_lakhs") val amountLakhs: Double? = null,
    @SerialName("discount_percent") val discountPercent: Double? = null,
    @SerialName("requested_by") val requestedBy: Long = 0,
    @SerialName("requested_by_name") val requestedByName: String = "",
    @SerialName("created_at") val createdAt: String? = null,
    val note: String? = null,
)

@Serializable data class ApprovalsData(val approvals: List<Approval> = emptyList())

data class ApprovalFilters(val q: String = "", val status: String = "", val type: String = "", val project: String = "", val period: Period = Period.All)

/** Rules of the web Approvals page. */
object ApprovalRules {
    fun count(list: List<Approval>, status: String) = list.count { it.status == status }

    /** Reviewers decide pending requests, never their own unless they are an admin (server rule too). */
    fun canDecide(a: Approval, review: Boolean, meId: Long, role: String) = review && a.status == "pending" && (a.requestedBy != meId || role == "admin")

    fun filter(list: List<Approval>, f: ApprovalFilters, now: Instant): List<Approval> {
        val words = f.q.trim().lowercase()
        val range = f.period.days(now)
        return list.filter { a ->
            (f.status.isEmpty() || a.status == f.status) && (f.type.isEmpty() || a.type == f.type) && (f.project.isEmpty() || a.projectName == f.project) &&
                (words.isEmpty() || listOf(a.leadName, a.projectName, a.unitNumber, a.requestedByName).any { it.orEmpty().lowercase().contains(words) }) &&
                (range == null || CrmTime.parse(a.createdAt)?.atZone(Fmt.zone())?.toLocalDate()?.let { d -> !d.isBefore(range.first) && !d.isAfter(range.second) } == true)
        }
    }

    fun detail(a: Approval): String = listOfNotNull(
        a.projectName, a.tower?.let { "Tower $it" }, a.unitNumber, Fmt.lakhs(a.amountLakhs),
        a.discountPercent?.takeIf { it > 0 }?.let { "${Fmt.trimNum(it)}% discount" },
    ).joinToString(" · ")

    fun statusTone(s: String) = when (s) { "approved" -> Tone.Ok; "rejected" -> Tone.Danger; else -> Tone.Warn }

    fun options(values: List<String?>) = values.filterNotNull().filter { it.isNotBlank() }.distinct().sorted().map { Choice(it, it.replaceFirstChar { c -> c.uppercase() }) }
}

data class ApprovalsUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val list: List<Approval> = emptyList(),
    val filters: ApprovalFilters = ApprovalFilters(),
    val working: Set<Long> = emptySet(),
    val review: Boolean = false,
    val admin: Boolean = false,
    val meId: Long = 0,
    val role: String = "",
    val discounts: Boolean = true,
)

class ApprovalsViewModel(private val graph: AppGraph, session: Session) : ViewModel() {
    private val api: ApprovalsApi = graph.manageService()
    private val _ui = MutableStateFlow(
        ApprovalsUi(review = session.can("approval.review"), admin = session.user.role == "admin", meId = session.user.id, role = session.user.role, discounts = session.on("discounts")),
    )
    val ui: StateFlow<ApprovalsUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    init {
        load()
        viewModelScope.launch { graph.live.topics.about("approvals").collect { load(quiet = true) } }
    }

    fun setFilters(f: ApprovalFilters) = _ui.update { it.copy(filters = f) }
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            call { api.list() }
                .onSuccess { r -> _ui.update { it.copy(loading = false, refreshing = false, list = r.approvals, error = null) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, error = e.message) }
                }
        }
    }

    private fun work(id: Long, done: String, block: suspend () -> Unit) {
        if (id in _ui.value.working) return
        _ui.update { it.copy(working = it.working + id) }
        viewModelScope.launch {
            call { block() }
                .onSuccess { _messages.tryEmit(done); load(quiet = true) }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(working = it.working - id) }
        }
    }

    fun decide(a: Approval, approve: Boolean) = work(a.id, if (approve) "Approved" else "Rejected") { api.review(a.id, ReviewBody(approve)) }
    fun erase(a: Approval) = work(a.id, "Request deleted") { api.erase(a.id) }
}

@Composable
fun ApprovalsScreen(graph: AppGraph, session: Session, nav: ManageNav) {
    val vm: ApprovalsViewModel = viewModel { ApprovalsViewModel(graph, session) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    ApprovalsContent(ui, nav, vm::setFilters, vm::refresh, { vm.load() }, vm::decide, vm::erase)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApprovalsContent(
    ui: ApprovalsUi,
    nav: ManageNav,
    onFilters: (ApprovalFilters) -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onDecide: (Approval, Boolean) -> Unit,
    onErase: (Approval) -> Unit,
) {
    val f = ui.filters
    val now = nowInstant()
    val rows = ApprovalRules.filter(ui.list, f, now)
    var deleting by remember { mutableStateOf<Approval?>(null) }
    var rejecting by rememberSaveable { mutableStateOf<Long?>(null) }
    val subtitle = if (ui.discounts) (if (ui.review) "Bookings and discounts waiting for your decision" else "Your booking and discount requests")
    else (if (ui.review) "Bookings waiting for your decision" else "Your booking requests")
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_approvals), subtitle = subtitle, onBack = nav.back)
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                when {
                    ui.loading && ui.list.isEmpty() -> SkeletonCards(4)
                    ui.error != null && ui.list.isEmpty() -> ErrorState(ui.error, onRetry)
                    ui.list.isEmpty() -> EmptyState(CrmIcons.ClipboardCheck, "Nothing here yet", "Requests appear when a booking is raised on a lead.", t = Tone.Gold)
                    else -> LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    val waiting = ApprovalRules.count(ui.list, "pending")
                                    StatTile("Waiting", waiting.toString(), Modifier.weight(1f), if (waiting > 0) Tone.Gold else Tone.Slate, CrmIcons.Hourglass,
                                        onClick = { onFilters(f.copy(status = if (f.status == "pending") "" else "pending")) })
                                    StatTile("Approved", ApprovalRules.count(ui.list, "approved").toString(), Modifier.weight(1f), Tone.Ok, CrmIcons.CircleCheck,
                                        onClick = { onFilters(f.copy(status = if (f.status == "approved") "" else "approved")) })
                                    StatTile("Rejected", ApprovalRules.count(ui.list, "rejected").toString(), Modifier.weight(1f), Tone.Danger, CrmIcons.CircleX,
                                        onClick = { onFilters(f.copy(status = if (f.status == "rejected") "" else "rejected")) })
                                }
                                SearchField(f.q, { onFilters(f.copy(q = it)) }, "Search customer, project or unit")
                                ChipRow(contentPadding = PaddingValues(0.dp)) {
                                    PickChip("Status", f.status, ApprovalRules.options(ui.list.map { it.status }), { onFilters(f.copy(status = it)) })
                                    PickChip("Type", f.type, ApprovalRules.options(ui.list.map { it.type }), { onFilters(f.copy(type = it)) })
                                    PickChip("Project", f.project, ApprovalRules.options(ui.list.map { it.projectName }).map { Choice(it.value, it.value) }, { onFilters(f.copy(project = it)) })
                                    PickChip("Requested", f.period.key, Period.entries.filter { it != Period.All }.map { Choice(it.key, it.label) }, { onFilters(f.copy(period = Period.of(it))) }, all = "Any time")
                                }
                                Text("${rows.size} of ${ui.list.size} requests", style = CrmText.hint, color = Crm.colors.muted)
                            }
                        }
                        if (rows.isEmpty()) item { CrmCard { EmptyState(CrmIcons.ClipboardCheck, "No requests match", "Try clearing a filter.") } }
                        items(rows, key = { it.id }) { a ->
                            ApprovalCard(
                                a, now, ApprovalRules.canDecide(a, ui.review, ui.meId, ui.role), ui.admin, a.id in ui.working,
                                onOpen = { nav.lead(a.leadId) }, onApprove = { onDecide(a, true) }, onReject = { rejecting = a.id }, onDelete = { deleting = a },
                            )
                        }
                    }
                }
            }
        }
    }
    rejecting?.let { id ->
        val a = ui.list.firstOrNull { it.id == id }
        if (a == null) rejecting = null else ConfirmDialog(
            "Reject this request?", "The ${a.type} request for ${a.leadName} is rejected and ${a.requestedByName} is told.", "Reject",
            onConfirm = { rejecting = null; onDecide(a, false) }, onDismiss = { rejecting = null }, danger = true,
        )
    }
    deleting?.let { a ->
        ConfirmDialog(
            "Delete approval request",
            "The ${a.type} request for ${a.leadName} (${a.status}) is removed. The customer is kept." +
                if (a.type == "booking" && a.status == "approved") " If a booking was made from this request, the server will refuse: erase the booking first." else "",
            "Delete", onConfirm = { deleting = null; onErase(a) }, onDismiss = { deleting = null }, danger = true,
        )
    }
}

@Composable
private fun ApprovalCard(
    a: Approval, now: Instant, decide: Boolean, admin: Boolean, working: Boolean,
    onOpen: () -> Unit, onApprove: () -> Unit, onReject: () -> Unit, onDelete: () -> Unit,
) {
    val c = Crm.colors
    CrmCard(onClick = onOpen, tone = if (a.status == "pending") Tone.Gold else null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Avatar(a.leadName, size = 40.dp)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text("${a.type.replaceFirstChar { it.uppercase() }} · ${a.leadName}", style = CrmText.rowTitle, color = c.ink)
                    Text(ApprovalRules.detail(a), style = CrmText.hint, color = c.muted)
                    Text("Requested by ${a.requestedByName} · ${Fmt.dateTime(a.createdAt)}", style = CrmText.hint, color = c.muted)
                    a.note?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.body, color = c.body) }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Pill(a.status.replaceFirstChar { it.uppercase() }, ApprovalRules.statusTone(a.status))
                    if (a.status == "pending") Text("Waiting ${Fmt.ago(a.createdAt, now).removeSuffix(" ago")}", style = CrmText.hint, color = c.muted, modifier = Modifier.padding(top = 4.dp))
                }
            }
            if (decide || admin) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (decide) {
                    CrmButton("Approve", onApprove, Modifier.weight(1f), variant = ButtonVariant.Primary, size = ButtonSize.Md, icon = CrmIcons.Check, loading = working, haptic = true)
                    CrmButton("Reject", onReject, Modifier.weight(1f), size = ButtonSize.Md, enabled = !working)
                }
                if (admin) {
                    if (!decide) androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    IconAction(CrmIcons.Trash2, "Delete request", onDelete, t = Tone.Danger, enabled = !working)
                }
            }
        }
    }
}
