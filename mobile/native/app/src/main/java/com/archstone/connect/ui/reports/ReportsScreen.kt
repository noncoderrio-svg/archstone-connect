@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.reports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.account.CRM_SOURCES
import com.archstone.connect.ui.account.Choice
import com.archstone.connect.ui.account.CommonApi
import com.archstone.connect.ui.account.Figures
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.account.ManageNav
import com.archstone.connect.ui.account.Period
import com.archstone.connect.ui.account.PersonRef
import com.archstone.connect.ui.account.PickChip
import com.archstone.connect.ui.account.ProjectRef
import com.archstone.connect.ui.account.Roles
import com.archstone.connect.ui.account.manageService
import com.archstone.connect.ui.design.BarChart
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChartPoint
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ColumnChart
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.CrmUnderlineTabs
import com.archstone.connect.ui.design.DonutChart
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.QueryMap
import java.time.Instant

// server/routes/insights.ts GET /reports, /reports/management, POST /ai/ask; admin.ts POST /ad-spend
interface ReportsApi {
    @GET("reports") suspend fun report(@QueryMap q: Map<String, String>): Report
    @GET("reports/management") suspend fun management(@QueryMap q: Map<String, String>): Management
    @POST("ai/ask") suspend fun ask(@Body body: AskBody): AskAnswer
    @POST("ad-spend") suspend fun spend(@Body body: SpendBody): Ok
}

@Serializable data class Ok(val ok: Boolean = false)
@Serializable data class AskBody(val question: String, val days: Int)
@Serializable data class AskAnswer(val answer: String = "")
@Serializable
data class SpendBody(val source: String, val campaign: String = "", @SerialName("spend_date") val spendDate: String, @SerialName("amount_inr") val amountInr: Double)

@Serializable data class StageCount(val stage: String = "", val count: Int = 0)
@Serializable data class LabelValue(val label: String = "", val value: Int = 0)

@Serializable
data class SourceRow(
    val source: String = "", val leads: Int = 0, val qualified: Int = 0, val visits: Int = 0, val booked: Int = 0,
    val spend: Double? = null, val cpl: Double? = null,
)

@Serializable
data class ProjectRow(val project: String = "", val leads: Int = 0, val hot: Int = 0, val booked: Int = 0, @SerialName("revenue_lakhs") val revenueLakhs: Double = 0.0)

@Serializable
data class TeamRow(
    val id: Long = 0, val name: String = "", val role: String = "", val leads: Int = 0, val calls: Int = 0, val connected: Int = 0,
    val visits: Int = 0, val booked: Int = 0, @SerialName("avg_response_minutes") val avgResponseMinutes: Double? = null,
)

@Serializable data class Collections(val scheduled: Double = 0.0, val collected: Double = 0.0, val overdue: Double = 0.0)

@Serializable
data class Report(
    val days: Int = 30,
    val funnel: List<StageCount> = emptyList(),
    val sources: List<SourceRow> = emptyList(),
    val projects: List<ProjectRow> = emptyList(),
    val team: List<TeamRow> = emptyList(),
    val lost: List<LabelValue> = emptyList(),
    val canSeeSpend: Boolean = false,
    val collections: Collections = Collections(),
    val newLeads: Int = 0,
)

/** One campaign or source line of the management view (services/management.ts present()). */
@Serializable
data class GroupRow(
    val key: String = "", val source: String = "", val campaign: String = "", val leads: Int = 0, val contacted: Int = 0,
    val visited: Int? = null, val booked: Int? = null, val hot: Int = 0, @SerialName("sla_percent") val slaPercent: Int? = null,
)

@Serializable
data class MgmtTotals(
    @SerialName("new_leads") val newLeads: Int = 0, @SerialName("fresh_leads") val freshLeads: Int = 0,
    @SerialName("unique_contacts") val uniqueContacts: Int = 0, @SerialName("unique_connected") val uniqueConnected: Int = 0,
    val attempts: Int = 0, @SerialName("talk_minutes") val talkMinutes: Int = 0, @SerialName("sla_percent") val slaPercent: Int? = null,
    val visits: Int? = null, val bookings: Int? = null, @SerialName("booking_lakhs") val bookingLakhs: Double? = null,
)

@Serializable
data class MgmtPeriod(
    val totals: MgmtTotals = MgmtTotals(),
    @SerialName("by_source") val bySource: List<GroupRow> = emptyList(),
    @SerialName("by_campaign") val byCampaign: List<GroupRow> = emptyList(),
)

@Serializable data class PeriodInfo(val first: String = "", val last: String = "", val days: Int = 0)

@Serializable
data class Management(
    val period: PeriodInfo = PeriodInfo(),
    val current: MgmtPeriod = MgmtPeriod(),
    val previous: MgmtPeriod? = null,
)

data class ReportFilters(val period: Period = Period.Last30, val project: String = "", val owner: String = "", val source: String = "")

/** Rules of the web Reports page. */
object ReportRules {
    val QUESTIONS = listOf("Which source gave the most bookings?", "Where do most leads drop off?", "Which project has the most hot leads?")

    /** The web's spanDays: whole days in the period (at least 1); 365 for All time. */
    fun spanDays(p: Period, now: Instant): Int {
        val b = p.bounds(now) ?: return 365
        val from = Instant.parse(b.first)
        val to = Instant.parse(b.second)
        return maxOf(1, Math.ceil((to.toEpochMilli() - from.toEpochMilli()) / 86_400_000.0).toInt())
    }

    fun query(f: ReportFilters, now: Instant): Map<String, String> = buildMap {
        put("days", spanDays(f.period, now).toString())
        f.period.bounds(now)?.let { (a, b) -> put("created_from", a); put("created_to", b) }
        if (f.project.isNotEmpty()) put("project", f.project)
        if (f.owner.isNotEmpty()) put("owner", f.owner)
        if (f.source.isNotEmpty()) put("source", f.source)
    }

    /** Management view: plain India days (All time = the view's own default, the last 30 days). */
    fun managementQuery(f: ReportFilters, now: Instant): Map<String, String> = buildMap {
        f.period.days(now)?.let { (a, b) -> put("from", a.toString()); put("to", b.toString()) }
        if (f.project.isNotEmpty()) put("project", f.project)
    }

    fun totals(r: Report) = Triple(r.sources.sumOf { it.leads }, r.sources.sumOf { it.booked }, r.sources.sumOf { it.spend ?: 0.0 })

    /** "12.5%" with one decimal, like the web's Math.round(x * 1000) / 10; "—" with no leads. */
    fun conversion(leads: Int, booked: Int): String = if (leads == 0) "—" else "${Fmt.trimNum(Math.round(booked * 1000.0 / leads) / 10.0)}%"

    fun connectRate(t: TeamRow) = if (t.calls == 0) "—" else "${Math.round(t.connected * 100.0 / t.calls)}%"

    fun campaignName(g: GroupRow) = g.campaign.ifBlank { "No campaign" }
}

enum class ReportTab(val label: String) { Overview("Overview"), Campaigns("Campaigns") }

data class ReportsUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val tab: ReportTab = ReportTab.Overview,
    val report: Report? = null,
    val management: Management? = null,
    val filters: ReportFilters = ReportFilters(),
    val projects: List<ProjectRef> = emptyList(),
    val people: List<PersonRef> = emptyList(),
    val canAsk: Boolean = false,
    val canSpend: Boolean = false,
    val asking: Boolean = false,
    val answer: String? = null,
    val busy: Boolean = false,
)

@OptIn(FlowPreview::class)
class ReportsViewModel(private val graph: AppGraph, session: Session) : ViewModel() {
    private val api: ReportsApi = graph.manageService()
    private val common: CommonApi = graph.manageService()
    private val _ui = MutableStateFlow(ReportsUi(canAsk = session.aiEnabled && session.can("ai.use"), canSpend = session.can("campaign.create")))
    val ui: StateFlow<ReportsUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()
    private var job: Job? = null

    init {
        load()
        viewModelScope.launch {
            call { common.projects() }.onSuccess { r -> _ui.update { it.copy(projects = r.projects) } }
            call { common.directory() }.onSuccess { r -> _ui.update { it.copy(people = r.users.filter { u -> Roles.isLeadRole(u.role) }) } }
        }
        viewModelScope.launch { graph.live.topics.about("leads").debounce(1500).collect { load(quiet = true) } }
    }

    fun setTab(t: ReportTab) { _ui.update { it.copy(tab = t) }; load() }
    fun setFilters(f: ReportFilters) { _ui.update { it.copy(filters = f, answer = null) }; load() }
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        job?.cancel()
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            val s = _ui.value
            val now = Instant.now()
            val result = if (s.tab == ReportTab.Overview) call { api.report(ReportRules.query(s.filters, now)) }.map { r -> { u: ReportsUi -> u.copy(report = r) } }
            else call { api.management(ReportRules.managementQuery(s.filters, now)) }.map { m -> { u: ReportsUi -> u.copy(management = m) } }
            result.onSuccess { apply -> _ui.update { apply(it).copy(loading = false, refreshing = false, error = null) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, error = e.message) }
                }
        }
    }

    fun ask(question: String) {
        if (_ui.value.asking || question.trim().length < 5) return
        _ui.update { it.copy(asking = true) }
        viewModelScope.launch {
            call { api.ask(AskBody(question.trim().take(300), ReportRules.spanDays(_ui.value.filters.period, Instant.now()))) }
                .onSuccess { r -> _ui.update { it.copy(answer = r.answer) } }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(asking = false) }
        }
    }

    fun recordSpend(body: SpendBody, onDone: () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { api.spend(body) }
                .onSuccess { _messages.tryEmit("Spend recorded"); onDone(); load(quiet = true) }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }
}

@Composable
fun ReportsScreen(graph: AppGraph, session: Session, nav: ManageNav) {
    val vm: ReportsViewModel = viewModel { ReportsViewModel(graph, session) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    ReportsContent(ui, nav, vm::setTab, vm::setFilters, vm::refresh, { vm.load() }, vm::ask, vm::recordSpend)
}

@Composable
fun ReportsContent(
    ui: ReportsUi,
    nav: ManageNav,
    onTab: (ReportTab) -> Unit,
    onFilters: (ReportFilters) -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onAsk: (String) -> Unit,
    onSpend: (SpendBody, () -> Unit) -> Unit,
) {
    val f = ui.filters
    var spending by remember { mutableStateOf(false) }
    val showSpend = ui.canSpend && ui.report?.canSeeSpend == true
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_reports), subtitle = androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_reports_sub), onBack = nav.back) {
                if (showSpend && ui.tab == ReportTab.Overview) IconAction(CrmIcons.IndianRupee, "Record ad spend", { spending = true }, t = Tone.Gold)
            }
            CrmUnderlineTabs(ReportTab.entries.map { TabItem(it.label) }, ui.tab.ordinal, { onTab(ReportTab.entries[it]) })
            ChipRow(Modifier.padding(vertical = 8.dp)) {
                PickChip("Period", f.period.key, Period.entries.map { Choice(it.key, it.label) }, { onFilters(f.copy(period = Period.of(it))) }, clearable = false, icon = CrmIcons.CalendarDays)
                PickChip("Project", f.project, ui.projects.map { Choice(it.id.toString(), it.name) }, { onFilters(f.copy(project = it)) })
                if (ui.tab == ReportTab.Overview) {
                    PickChip("Assigned to", f.owner, ui.people.map { Choice(it.id.toString(), it.name) }, { onFilters(f.copy(owner = it)) })
                    PickChip("Source", f.source, CRM_SOURCES.map { Choice(it, it) }, { onFilters(f.copy(source = it)) })
                }
            }
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                val has = if (ui.tab == ReportTab.Overview) ui.report != null else ui.management != null
                when {
                    ui.loading && !has -> SkeletonCards(4)
                    ui.error != null && !has -> ErrorState(ui.error, onRetry)
                    ui.tab == ReportTab.Overview && ui.report != null -> Overview(ui, ui.report, nav, onAsk)
                    ui.tab == ReportTab.Campaigns && ui.management != null -> Campaigns(ui.management)
                }
            }
        }
    }
    if (spending) SpendSheet(ui.busy, onDismiss = { spending = false }) { body -> onSpend(body) { spending = false } }
}

@Composable
private fun Overview(ui: ReportsUi, r: Report, nav: ManageNav, onAsk: (String) -> Unit) {
    val (leads, booked, spend) = ReportRules.totals(r)
    var question by remember { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatTile("Leads", leads.toString(), Modifier.weight(1f), Tone.Accent, CrmIcons.Users, hint = "Created in this period")
                    StatTile("Booked", booked.toString(), Modifier.weight(1f), Tone.Ok, CrmIcons.CalendarCheck)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatTile("Conversion", ReportRules.conversion(leads, booked), Modifier.weight(1f), Tone.Violet, CrmIcons.Percent, hint = "Booked out of leads")
                    if (r.canSeeSpend) StatTile("Ad spend", if (spend > 0) Fmt.inr(spend) else "—", Modifier.weight(1f), Tone.Gold, CrmIcons.IndianRupee)
                    else androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                }
            }
        }
        if (ui.canAsk) item {
            CrmCard(tone = Tone.Violet) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CrmTextField(question, { question = it.take(300) }, Modifier.weight(1f), placeholder = "Ask a question about these reports", leadingIcon = CrmIcons.Sparkles)
                        CrmButton("Ask", { onAsk(question) }, variant = ButtonVariant.Primary, enabled = question.trim().length >= 5, loading = ui.asking)
                    }
                    if (ui.answer == null) ChipRow(contentPadding = PaddingValues(0.dp)) {
                        ReportRules.QUESTIONS.forEach { q -> CrmChip(q, false, { question = q }, icon = CrmIcons.Sparkles) }
                    } else Text(ui.answer, style = CrmText.body, color = Crm.colors.body)
                }
            }
        }
        if (r.collections.scheduled > 0) item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatTile("Scheduled payments", Fmt.lakhs(r.collections.scheduled), Modifier.weight(1f), Tone.Accent)
                    StatTile("Collected", Fmt.lakhs(r.collections.collected), Modifier.weight(1f), Tone.Ok)
                }
                StatTile("Overdue", Fmt.lakhs(r.collections.overdue), t = Tone.Slate, alert = r.collections.overdue > 0)
            }
        }
        item {
            SectionCard("Sales funnel", icon = CrmIcons.Filter, hint = "Leads now in each stage", tone = Tone.Brand) {
                BarChart(r.funnel.map { ChartPoint(it.stage, it.count.toFloat()) }, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
            }
        }
        item {
            SectionCard("Why leads were lost", icon = CrmIcons.CircleX, iconTone = Tone.Danger, tone = Tone.Danger) {
                if (r.lost.isEmpty()) Text("No lost leads recorded.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
                else BarChart(r.lost.map { ChartPoint(it.label, it.value.toFloat(), Crm.colors.danger) }, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
            }
        }
        item {
            SectionCard("Performance by source", icon = CrmIcons.ChartColumn, hint = "Leads created in this period") {
                if (r.sources.isEmpty()) EmptyState(CrmIcons.BarChart3, "No leads in this period", "Try a longer period or clear the filters.")
                else {
                    DonutChart(r.sources.take(8).map { ChartPoint(it.source, it.leads.toFloat()) }, Modifier.padding(horizontal = 16.dp), centerLabel = "Leads")
                    r.sources.forEach { s ->
                        Hairline()
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(s.source, style = CrmText.rowTitle, color = Crm.colors.ink)
                            Figures(buildList {
                                add("Leads" to s.leads.toString()); add("Qualified" to s.qualified.toString()); add("Visited" to s.visits.toString()); add("Booked" to s.booked.toString())
                            })
                            if (r.canSeeSpend) Figures(listOf("Spend" to (s.spend?.takeIf { it > 0 }?.let { Fmt.inr(it) } ?: "—"), "Cost per lead" to Fmt.inr(s.cpl)))
                        }
                    }
                }
            }
        }
        if (r.projects.isNotEmpty()) item {
            SectionCard("Project comparison", icon = CrmIcons.Building2, iconTone = Tone.Accent, hint = "Leads created in this period") {
                ColumnChart(r.projects.take(6).map { ChartPoint(it.project, it.leads.toFloat()) }, Modifier.padding(horizontal = 16.dp))
                r.projects.forEach { p ->
                    Hairline()
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(p.project, style = CrmText.rowTitle, color = Crm.colors.ink)
                        Figures(listOf("Leads" to p.leads.toString(), "Hot" to p.hot.toString(), "Booked" to p.booked.toString(), "Revenue" to Fmt.lakhs(p.revenueLakhs)))
                    }
                }
            }
        }
        if (r.team.isNotEmpty()) item {
            SectionCard("Team performance", icon = CrmIcons.Users, iconTone = Tone.Ok, hint = "Calls, response time and results") {
                r.team.forEachIndexed { i, t ->
                    if (i > 0) Hairline()
                    ListRow(
                        t.name,
                        subtitle = "${Roles.label(t.role)} · ${t.leads} leads · ${t.calls} calls · ${ReportRules.connectRate(t)} connected · " +
                            (t.avgResponseMinutes?.let { "${Fmt.trimNum(it)} min first response" } ?: "— first response") + " · ${t.visits} visits",
                        trailing = { Column(horizontalAlignment = Alignment.End) { Text(t.booked.toString(), style = CrmText.statValue, color = Crm.colors.ink); Text("booked", style = CrmText.hint, color = Crm.colors.muted) } },
                        chevron = true,
                        onClick = { nav.performance(t.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun Campaigns(m: Management) {
    val t = m.current.totals
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("${Fmt.day(m.period.first)} to ${Fmt.day(m.period.last)} · ${m.period.days} days", style = CrmText.hint, color = Crm.colors.muted)
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatTile("New leads", t.newLeads.toString(), Modifier.weight(1f), Tone.Brand, CrmIcons.UserPlus, hint = "${t.freshLeads} fresh")
                    StatTile("Reached", t.uniqueContacts.toString(), Modifier.weight(1f), Tone.Accent, CrmIcons.PhoneCall, hint = "${t.uniqueConnected} connected")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatTile("Response on time", Fmt.orNone(t.slaPercent, "%"), Modifier.weight(1f), Tone.Ok, CrmIcons.Clock, hint = "${t.attempts} call attempts")
                    StatTile("Bookings", t.bookings?.toString() ?: "—", Modifier.weight(1f), Tone.Gold, CrmIcons.Handshake, hint = t.bookingLakhs?.let { Fmt.lakhs(it) })
                }
            }
        }
        item {
            SectionCard("Campaign results", icon = CrmIcons.Megaphone, hint = "Leads by campaign in this period", tone = Tone.Brand) {
                val rows = m.current.byCampaign
                if (rows.isEmpty()) EmptyState(CrmIcons.Megaphone, "No campaign leads in this period", "Leads from ads show here with their campaign.")
                else {
                    BarChart(rows.take(8).map { ChartPoint(ReportRules.campaignName(it), it.leads.toFloat()) }, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                    rows.forEach { g ->
                        Hairline()
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(ReportRules.campaignName(g), style = CrmText.rowTitle, color = Crm.colors.ink)
                            Text(g.source, style = CrmText.hint, color = Crm.colors.muted)
                            Figures(buildList {
                                add("Leads" to g.leads.toString()); add("Contacted" to g.contacted.toString()); add("Hot" to g.hot.toString())
                                g.visited?.let { add("Visited" to it.toString()) }; g.booked?.let { add("Booked" to it.toString()) }
                            })
                        }
                    }
                }
            }
        }
        item {
            SectionCard("By source", icon = CrmIcons.ChartColumn, iconTone = Tone.Accent) {
                val rows = m.current.bySource
                if (rows.isEmpty()) Text("No leads in this period.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
                rows.forEachIndexed { i, g ->
                    if (i > 0) Hairline()
                    ListRow(g.source.ifBlank { "Unknown" }, subtitle = "${g.leads} leads · ${g.contacted} contacted" + (g.booked?.let { " · $it booked" } ?: "") + (g.slaPercent?.let { " · $it% on time" } ?: ""))
                }
            }
        }
    }
}

@Composable
private fun SpendSheet(busy: Boolean, onDismiss: () -> Unit, onSave: (SpendBody) -> Unit) {
    var source by remember { mutableStateOf("Meta Ads") }
    var campaign by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    val today = Fmt.istToday(Instant.now()).toString()
    var date by remember { mutableStateOf(today) }
    CrmBottomSheet(onDismiss = onDismiss, title = "Record ad spend", icon = CrmIcons.IndianRupee, iconTone = Tone.Gold) {
        ChipRow(contentPadding = PaddingValues(0.dp)) { PickChip("Source", source, CRM_SOURCES.map { Choice(it, it) }, { source = it }, clearable = false) }
        CrmTextField(campaign, { campaign = it.take(100) }, label = "Campaign (optional)")
        CrmTextField(date, { date = it.take(10) }, label = "Date (YYYY-MM-DD)", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        CrmTextField(amount, { amount = it.filter { c -> c.isDigit() || c == '.' } }, label = "Amount (₹)", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        val value = amount.toDoubleOrNull()
        val validDate = Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(date)
        SheetActions("Save", { onSave(SpendBody(source, campaign.trim(), date, value ?: 0.0)) }, secondary = "Cancel", onSecondary = onDismiss,
            enabled = value != null && value > 0 && validDate, loading = busy)
    }
}
