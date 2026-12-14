package com.archstone.connect.ui.performance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.archstone.connect.ui.account.Choice
import com.archstone.connect.ui.account.CommonApi
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.account.Goal
import com.archstone.connect.ui.account.GoalsCard
import com.archstone.connect.ui.account.ManageNav
import com.archstone.connect.ui.account.Period
import com.archstone.connect.ui.account.PickChip
import com.archstone.connect.ui.account.ProjectRef
import com.archstone.connect.ui.account.Roles
import com.archstone.connect.ui.account.manageService
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.Ring
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.QueryMap

// ---------- API (server/routes/insights.ts GET /performance, services/performance.ts agentPerformance) ----------

interface PerformanceApi {
    @GET("performance") suspend fun performance(@QueryMap q: Map<String, String>): PerformanceData
    @GET("targets") suspend fun targets(): TargetsData
}

@Serializable
data class Agent(
    val id: Long = 0,
    val name: String = "",
    val role: String = "",
    val team: String? = null,
    val set: Int = 0,
    val due: Int = 0,
    @SerialName("on_time") val onTime: Int = 0,
    val late: Int = 0,
    val missed: Int = 0,
    val pending: Int = 0,
    val moved: Int = 0,
    @SerialName("on_time_rate") val onTimeRate: Int? = null,
    @SerialName("avg_delay_minutes") val avgDelayMinutes: Int? = null,
    val calls: Int = 0,
    val connected: Int = 0,
    @SerialName("connect_rate") val connectRate: Int? = null,
    val visits: Int = 0,
    val messages: Int = 0,
    @SerialName("new_leads") val newLeads: Int = 0,
    val booked: Int = 0,
    @SerialName("response_minutes") val responseMinutes: Int? = null,
    val score: Int? = null,
    @SerialName("target_score") val targetScore: Int? = null,
)

@Serializable
data class PerfTotals(
    val due: Int = 0,
    @SerialName("on_time") val onTime: Int = 0,
    val late: Int = 0,
    val missed: Int = 0,
    val pending: Int = 0,
    @SerialName("on_time_rate") val onTimeRate: Int? = null,
)

@Serializable
data class PerformanceData(
    val agents: List<Agent> = emptyList(),
    val totals: PerfTotals = PerfTotals(),
    @SerialName("team_view") val teamView: Boolean = false,
    @SerialName("grace_minutes") val graceMinutes: Int = 0,
    val teams: List<String> = emptyList(),
)

/** GET /api/targets: everyone the viewer may see, with this month's goals. */
@Serializable
data class TargetPerson(
    val id: Long = 0,
    val name: String = "",
    val role: String = "",
    val month: String = "",
    val goals: List<Goal> = emptyList(),
    val score: Int? = null,
)

@Serializable
data class TargetsData(
    @SerialName("can_edit") val canEdit: Boolean = false,
    val month: String = "",
    val people: List<TargetPerson> = emptyList(),
)

// ---------- Rules (web Performance.tsx) ----------

object PerfRules {
    val SORTS = listOf(
        Choice("score", "Activity score"), Choice("on_time", "On-time rate"), Choice("missed", "Most missed"),
        Choice("calls", "Most calls"), Choice("visits", "Most site visits"), Choice("booked", "Most bookings"),
    )

    /** Score colour: 75+ ok, 50+ warn, else danger; none = muted. */
    fun scoreTone(s: Int?): Tone = when {
        s == null -> Tone.Slate
        s >= 75 -> Tone.Ok
        s >= 50 -> Tone.Warn
        else -> Tone.Danger
    }

    /** Highest first; a missing value sorts last (web desc(): `(b[key] ?? -1) - (a[key] ?? -1)`). */
    fun sort(agents: List<Agent>, key: String): List<Agent> {
        val pick: (Agent) -> Int = when (key) {
            "on_time" -> { a -> a.onTimeRate ?: -1 }
            "missed" -> { a -> a.missed }
            "calls" -> { a -> a.calls }
            "visits" -> { a -> a.visits }
            "booked" -> { a -> a.booked }
            else -> { a -> a.score ?: -1 }
        }
        return agents.sortedByDescending(pick)
    }

    /** The eight figures on a person's card, in the web's order: label, value, hint, tone, alert. */
    data class Figure(val label: String, val value: String, val hint: String?, val tone: Tone, val alert: Boolean = false)

    fun figures(a: Agent): List<Figure> = listOf(
        Figure("On-time follow-ups", Fmt.orNone(a.onTimeRate, "%"), "${a.onTime} of ${a.onTime + a.late + a.missed} finished or missed", Tone.Ok),
        Figure("Missed", a.missed.toString(), if (a.pending > 0) "${a.pending} still to come" else null, Tone.Slate, alert = a.missed > 0),
        Figure("Done late", a.late.toString(), a.avgDelayMinutes?.let { "On average $it minutes late" }, Tone.Warn),
        Figure("Moved by snooze", a.moved.toString(), null, Tone.Violet),
        Figure("Calls", a.calls.toString(), a.connectRate?.let { "$it% connected" }, Tone.Accent),
        Figure("First response", Fmt.orNone(a.responseMinutes, " min"), null, Tone.Brand),
        Figure("Site visits", a.visits.toString(), null, Tone.Violet),
        Figure("Bookings", a.booked.toString(), "${a.newLeads} new leads", Tone.Gold),
    )

    fun rowLine(a: Agent) = buildString {
        append("${Fmt.orNone(a.onTimeRate, "%")} on time · ${a.missed} missed · ${a.calls} calls")
        if (a.targetScore != null) append(" · target ${a.targetScore}%")
    }

    /** Query for GET /performance: period bounds plus the chosen filters. */
    fun query(f: PerfFilters, now: java.time.Instant): Map<String, String> = buildMap {
        f.period.bounds(now)?.let { (from, to) -> put("created_from", from); put("created_to", to) }
        if (f.owner.isNotEmpty()) put("owner", f.owner)
        if (f.project.isNotEmpty()) put("project", f.project)
        if (f.role.isNotEmpty()) put("role", f.role)
        if (f.team.isNotEmpty()) put("team", f.team)
    }
}

data class PerfFilters(
    val period: Period = Period.Last30,
    val owner: String = "",
    val project: String = "",
    val role: String = "",
    val team: String = "",
    val sort: String = "score",
)

data class PerfUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val data: PerformanceData? = null,
    val filters: PerfFilters = PerfFilters(),
    val projects: List<ProjectRef> = emptyList(),
    val people: List<Choice> = emptyList(),
    val myGoals: com.archstone.connect.ui.account.TargetProgress? = null,
    val targets: TargetsData? = null,
    val meId: Long = 0,
)

@OptIn(FlowPreview::class)
class PerformanceViewModel(private val graph: AppGraph, session: Session, owner: Long?) : ViewModel() {
    private val api: PerformanceApi = graph.manageService()
    private val common: CommonApi = graph.manageService()
    private val canTargets = session.can("reports.view") && !session.viewOnly
    private val _ui = MutableStateFlow(PerfUi(filters = PerfFilters(owner = owner?.toString() ?: ""), meId = session.user.id))
    val ui: StateFlow<PerfUi> = _ui.asStateFlow()
    private var job: Job? = null

    init {
        load()
        viewModelScope.launch {
            call { common.projects() }.onSuccess { r -> _ui.update { it.copy(projects = r.projects) } }
            call { common.directory() }.onSuccess { r ->
                _ui.update { it.copy(people = r.users.filter { u -> Roles.isLeadRole(u.role) }.map { u -> Choice(u.id.toString(), u.name) }) }
            }
            call { common.brief() }.onSuccess { r -> _ui.update { it.copy(myGoals = r.progress) } }
            if (canTargets) call { api.targets() }.onSuccess { r -> _ui.update { it.copy(targets = r) } }
        }
        viewModelScope.launch { graph.live.topics.about("leads").debounce(800).collect { load(quiet = true) } }
    }

    fun setFilters(f: PerfFilters) { _ui.update { it.copy(filters = f) }; load() }
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        job?.cancel()
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            call { api.performance(PerfRules.query(_ui.value.filters, java.time.Instant.now())) }
                .onSuccess { d -> _ui.update { it.copy(loading = false, refreshing = false, data = d, error = null) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, error = e.message) }
                }
        }
    }
}

/** Performance + targets (web /performance). [owner] opens it on one person, like `/performance?owner=N`. */
@Composable
fun PerformanceScreen(graph: AppGraph, session: Session, nav: ManageNav, owner: Long? = null) {
    val vm: PerformanceViewModel = viewModel(key = "performance-$owner") { PerformanceViewModel(graph, session, owner) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    PerformanceContent(ui, nav, onFilters = vm::setFilters, onRefresh = vm::refresh, onRetry = { vm.load() })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PerformanceContent(ui: PerfUi, nav: ManageNav, onFilters: (PerfFilters) -> Unit, onRefresh: () -> Unit, onRetry: () -> Unit) {
    val d = ui.data
    val team = d?.teamView == true
    val f = ui.filters
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(if (team) androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_performance_team) else androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_performance_mine), subtitle = androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_performance_sub), onBack = nav.back)
            ChipRow(Modifier.padding(vertical = 8.dp)) {
                PickChip("Period", f.period.key, Period.entries.map { Choice(it.key, it.label) }, { onFilters(f.copy(period = Period.of(it))) }, clearable = false, icon = CrmIcons.CalendarDays)
                if (team) PickChip("Agent", f.owner, ui.people, { onFilters(f.copy(owner = it)) }, all = "Everyone")
                PickChip("Project", f.project, ui.projects.map { Choice(it.id.toString(), it.name) }, { onFilters(f.copy(project = it)) })
                if (team) PickChip("Role", f.role, Roles.ALL.filter { Roles.isLeadRole(it) }.map { Choice(it, Roles.label(it)) }, { onFilters(f.copy(role = it)) })
                if (team && !d?.teams.isNullOrEmpty()) PickChip("Team", f.team, d?.teams.orEmpty().map { Choice(it, it) }, { onFilters(f.copy(team = it)) })
                if (team && f.owner.isEmpty()) PickChip("Sort", f.sort, PerfRules.SORTS, { onFilters(f.copy(sort = it)) }, clearable = false)
            }
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                when {
                    ui.loading && d == null -> SkeletonCards(4)
                    ui.error != null && d == null -> ErrorState(ui.error, onRetry)
                    d != null -> PerformanceBody(ui, d, nav, onFilters)
                }
            }
        }
    }
}

@Composable
private fun PerformanceBody(ui: PerfUi, d: PerformanceData, nav: ManageNav, onFilters: (PerfFilters) -> Unit) {
    val f = ui.filters
    val agents = PerfRules.sort(d.agents, f.sort)
    val single = !d.teamView || f.owner.isNotEmpty()
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
        if (agents.isEmpty()) item {
            CrmCard { EmptyState(CrmIcons.Users, "Nobody matches these filters", "Change the period or clear the filters.") }
        }
        if (single && agents.isNotEmpty()) {
            val a = agents.first()
            item { PersonCard(a) { nav.followUps(a.id) } }
            eachItem(PerfRules.figures(a).chunked(2)) { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { s -> StatTile(s.label, s.value, Modifier.weight(1f), t = s.tone, hint = s.hint, alert = s.alert) }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            // This month's targets: mine from /brief, someone else's from /targets (managers who may see reports).
            val goals = if (a.id == ui.meId) ui.myGoals?.let { it.goals to it.score }
            else ui.targets?.people?.firstOrNull { it.id == a.id }?.let { it.goals to it.score }
            if (goals != null && goals.first.isNotEmpty()) item {
                GoalsCard("Target this month", goals.first, goals.second, hint = if (a.id == ui.meId) ui.myGoals?.streak?.takeIf { it > 0 }?.let { "$it-day calling streak" } else null)
            }
        }
        if (!single && agents.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatTile("Follow-ups due", d.totals.due.toString(), Modifier.weight(1f), Tone.Accent, CrmIcons.CalendarCheck, hint = d.totals.pending.takeIf { it > 0 }?.let { "$it still to come" })
                        StatTile("Done on time", Fmt.orNone(d.totals.onTimeRate, "%"), Modifier.weight(1f), Tone.Ok, CrmIcons.CircleCheck, hint = "${d.totals.onTime} follow-ups")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatTile("Done late", d.totals.late.toString(), Modifier.weight(1f), Tone.Warn, CrmIcons.Clock)
                        StatTile("Missed", d.totals.missed.toString(), Modifier.weight(1f), Tone.Slate, CrmIcons.TriangleAlert, alert = d.totals.missed > 0)
                    }
                }
            }
            item {
                SectionCard("Every agent", icon = CrmIcons.Gauge, hint = "Choose a name to see their own card", count = agents.size, tone = Tone.Brand) {
                    agents.forEachIndexed { i, a ->
                        if (i > 0) Hairline(inset = 72.dp)
                        ListRow(
                            a.name,
                            subtitle = PerfRules.rowLine(a),
                            leading = { Avatar(a.name, size = 40.dp) },
                            trailing = { Pill(Fmt.orNone(a.score), PerfRules.scoreTone(a.score)) },
                            onClick = { onFilters(f.copy(owner = a.id.toString())) },
                        )
                    }
                }
            }
        }
        item {
            Text(
                "On time means done within ${d.graceMinutes} minutes of the due time. The score is 50% on-time follow-ups, 25% call connect rate and 25% first response speed. Bookings are shown separately, because they also depend on the leads someone was given.",
                style = CrmText.hint, color = Crm.colors.muted,
            )
        }
    }
}

private fun <T> androidx.compose.foundation.lazy.LazyListScope.eachItem(list: List<T>, content: @Composable (T) -> Unit) {
    list.forEach { x -> item { content(x) } }
}

@Composable
private fun PersonCard(a: Agent, onFollowUps: () -> Unit) {
    val tone = PerfRules.scoreTone(a.score)
    CrmCard(tone = tone) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Ring((a.score ?: 0) / 100f, size = 64.dp, t = tone) { Text(Fmt.orNone(a.score), style = CrmText.cardTitle, color = Crm.colors.ink) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = CrmText.barTitle, color = Crm.colors.ink)
                    Text(Roles.label(a.role) + (a.team?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""), style = CrmText.hint, color = Crm.colors.muted)
                }
                Pill("Score ${Fmt.orNone(a.score)}", tone)
            }
            CrmButton("Open follow-ups", onFollowUps, Modifier.fillMaxWidth(), size = ButtonSize.Md, icon = CrmIcons.ArrowRight)
        }
    }
}
