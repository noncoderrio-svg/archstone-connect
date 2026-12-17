package com.archstone.connect.ui.home

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.nowInstant
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Brief
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Dashboard
import com.archstone.connect.data.DashboardTask
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.QuickFilter
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.FollowupsSummary
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.ActionTile
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.HeroBanner
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Radius
import com.archstone.connect.ui.design.heroInk
import com.archstone.connect.ui.design.SectionHeader
import com.archstone.connect.ui.design.Skeleton
import com.archstone.connect.ui.design.brandGradient
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.leads.LeadCard
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.R
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.shell.FlowApi
import com.archstone.connect.ui.shell.HomeKind
import com.archstone.connect.ui.shell.LeaderRow
import com.archstone.connect.ui.shell.RoleFlows
import com.archstone.connect.ui.shell.TargetProgress
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class HomeUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val dashboard: Dashboard? = null,
    val brief: Brief? = null,
    val hot: List<LeadSummary> = emptyList(),
    val fresh: List<LeadSummary> = emptyList(),
    val error: String? = null,
    val doneTasks: Set<Long> = emptySet(),
    /** Managers: the team strip (GET /dashboard leaderboard). */
    val team: List<LeaderRow> = emptyList(),
    /** This month against target (GET /brief progress). */
    val progress: TargetProgress? = null,
    /** Managers: leads with several callers / possible duplicate groups (from the leads list counts). */
    val severalCallers: Int? = null,
    val duplicateGroups: Int? = null,
    /** Telecaller / sales: today's call leaderboard (GET /leaderboard/today); empty hides the card. */
    val board: List<com.archstone.connect.ui.shell.TodayRow> = emptyList(),
)

@OptIn(FlowPreview::class)
class HomeViewModel(
    internal val graph: AppGraph,
    private val session: Session,
    private val flow: FlowApi = FlowApi.create(graph.client),
) : ViewModel() {
    val kind: HomeKind = RoleFlows.homeFor(session)
    private val _ui = MutableStateFlow(HomeUi())
    val ui: StateFlow<HomeUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    init {
        load()
        viewModelScope.launch { graph.live.topics.about("leads", "visits", "inbox", "approvals", "tasks").debounce(800).collect { load(quiet = true) } }
    }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        if (!quiet) _ui.update { it.copy(loading = it.dashboard == null, error = null) }
        viewModelScope.launch {
            val now = Instant.now()
            val brief = async { call { graph.client.api.brief() }.getOrNull() }
            val hot = async { call { graph.client.api.leads(mapOf("kind" to "enquiries", "temperature" to "Hot", "sort" to "score", "page" to "1")) }.getOrNull() }
            val fresh = async {
                call { graph.client.api.leads(mapOf("kind" to "enquiries", "sort" to "newest", "created_from" to Domain.todayStartUtc(now), "page" to "1")) }.getOrNull()
            }
            val team = async { if (kind == HomeKind.Manager) call { flow.dashboardTeam() }.getOrNull()?.leaderboard else null }
            val progress = async { if (kind != HomeKind.Payments) call { flow.briefProgress() }.getOrNull()?.progress else null }
            val board = async { if (kind == HomeKind.MyDay) call { flow.leaderboardToday() }.getOrNull()?.rows else null }
            call { graph.client.api.dashboard() }
                .onSuccess { d -> _ui.update { it.copy(dashboard = d, error = null) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(error = e.message) }
                }
            val hotPage = hot.await()
            _ui.update {
                it.copy(
                    loading = false, refreshing = false, brief = brief.await() ?: it.brief,
                    hot = hotPage?.leads?.take(5) ?: it.hot, fresh = fresh.await()?.leads?.take(5) ?: it.fresh,
                    team = team.await() ?: it.team, progress = progress.await() ?: it.progress,
                    board = board.await() ?: it.board,
                    severalCallers = hotPage?.severalCallers ?: it.severalCallers, duplicateGroups = hotPage?.duplicateGroups ?: it.duplicateGroups,
                )
            }
        }
    }

    fun completeTask(t: DashboardTask) {
        if (t.id in _ui.value.doneTasks) return
        _ui.update { it.copy(doneTasks = it.doneTasks + t.id) }
        viewModelScope.launch {
            call { graph.client.api.completeTask(t.id) }
                .onSuccess { _messages.tryEmit("Done: ${t.type}"); graph.live.emit("tasks") }
                .onFailure { e -> _ui.update { it.copy(doneTasks = it.doneTasks - t.id) }; _messages.tryEmit(e.message ?: "Couldn't mark it done.") }
        }
    }
}

/** What Home can open. */
data class HomeNav(
    val lead: (Long) -> Unit,
    val leads: (QuickFilter?) -> Unit,
    val followUps: () -> Unit,
    val calls: () -> Unit,
    val notifications: () -> Unit,
    val web: (String, String) -> Unit,
    val search: () -> Unit = {},
    val team: () -> Unit = { web("/team", "Team") },
    /**
     * Opens the native AI assistant (shell: `nav.navigate(assistantRoute())`). Never a web path: until the shell
     * passes it, the Ask AI tile is left out rather than opening a page.
     */
    val askAi: (() -> Unit)? = null,
    /** Opens the Leads tab with a web filter query ("stage=Booked", "source=Meta%20Ads"), as the web Dashboard links do. */
    val leadsQuery: (String) -> Unit = { leads(null) },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: HomeViewModel, session: Session, summary: FollowupsSummary?, nav: HomeNav) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    val stats = ui.dashboard?.stats
    val now = nowInstant()
    val kind = vm.kind
    // Nothing loaded and the last load failed (offline): no endless skeletons, no "all caught up".
    val failed = ui.error != null && ui.dashboard == null && !ui.loading
    // Managers and admins: the web Dashboard's extra cards read their own endpoints.
    val managerData = if (kind == HomeKind.Manager) rememberManagerData(vm.graph, session) else null

    PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) { PageBackground {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 112.dp)) {
            item { Hero(session, kind, summary?.unread ?: stats?.unread ?: 0, nav.notifications, nav.search) }
            item {
                Column(Modifier.padding(horizontal = 16.dp).padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (kind == HomeKind.Payments) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            StatTile("Booked this month", stats?.bookedThisMonth, Icons.Outlined.EventAvailable, Tone.Ok, Modifier.weight(1f), failed) { nav.web("/bookings", "Bookings") }
                            StatTile("Pending approvals", stats?.pendingApprovals, Icons.Outlined.FactCheck, Tone.Warn, Modifier.weight(1f), failed) { nav.web("/payments", "Payment Follow-up") }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            StatTile("New today", stats?.newToday, Icons.Outlined.PersonAddAlt, Tone.Brand, Modifier.weight(1f), failed) { nav.leads(QuickFilter.NewToday) }
                            StatTile("Hot leads", stats?.hot, Icons.Outlined.LocalFireDepartment, Tone.Danger, Modifier.weight(1f), failed) { nav.leads(QuickFilter.Hot) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            StatTile("Calls today", stats?.callsToday, Icons.Outlined.PhoneInTalk, Tone.Accent, Modifier.weight(1f), failed) { nav.calls() }
                            val overdue = summary?.overdue ?: stats?.overdueTasks
                            val overdueTone = when { overdue == null -> Tone.Slate; overdue > 0 -> Tone.Danger; else -> Tone.Ok }
                            StatTile("Overdue", overdue, Icons.Outlined.AlarmOn, overdueTone, Modifier.weight(1f), failed) { nav.followUps() }
                        }
                        // Web "Needs you now" + hero: customers waiting on WhatsApp, and today's site visits.
                        val showVisits = session.on("visits")
                        // Compact, so the day's lists stay in view.
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            NeedTile("Unread WhatsApp", summary?.unread ?: stats?.unread, Icons.Outlined.ChatBubbleOutline, Tone.Wa, Modifier.weight(1f), failed) {
                                nav.web("/inbox", "WhatsApp Inbox")
                            }
                            if (showVisits) NeedTile("Site visits today", summary?.visitsToday ?: ui.dashboard?.visitsToday?.size, Icons.Outlined.Place, Tone.Violet, Modifier.weight(1f), failed) {
                                nav.web("/visits", "Site visits")
                            }
                        }
                    }
                }
            }
            item { QuickActions(session, kind, nav) }
            ui.progress?.takeIf { kind != HomeKind.Payments }?.let { p -> item { TargetCard(p) } }
            if (kind == HomeKind.Manager) {
                item { TeamAlerts(summary?.approvals ?: stats?.pendingApprovals ?: 0, ui.severalCallers, ui.duplicateGroups, nav) }
                if (ui.team.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.flow_home_team), count = ui.team.size, action = stringResource(R.string.flow_see_all), onAction = nav.team) }
                    item { TeamStrip(ui.team) }
                }
            }
            if (kind == HomeKind.MyDay && ui.board.any { it.callsToday > 0 }) {
                item { SectionHeader("Today's calls") }
                item { TodayBoardCard(ui.board.take(5), session.user.id) }
            }
            ui.brief?.items?.takeIf { it.isNotEmpty() }?.let { items ->
                item { SectionHeader("Today's plan") }
                item { BriefCard(items) }
            }
            val visits = ui.dashboard?.visitsToday.orEmpty()
            // Site and closing roles: today's visits come first.
            if (kind == HomeKind.Site && visits.isNotEmpty()) visitItems(visits, now, nav)
            if (kind != HomeKind.Payments) {
                val queue = ui.dashboard?.queue.orEmpty()
                if (queue.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.flow_home_calls_to_make), count = queue.size, action = stringResource(R.string.flow_home_start_calling), onAction = nav.calls) }
                    items(queue.take(5), key = { "q${it.id}" }) { q -> QueueLine(q) { nav.lead(q.id) } }
                }
                val tasks = ui.dashboard?.myTasks.orEmpty().filter { it.id !in ui.doneTasks }
                item { SectionHeader("My follow-ups due", count = tasks.size, action = "See all", onAction = nav.followUps) }
                if (failed) item {
                    ErrorState(ui.error ?: "Couldn't load your day.", { vm.load() }, Modifier.padding(horizontal = 16.dp))
                }
                else if (ui.loading && ui.dashboard == null) item { LoadingRows() }
                else if (tasks.isEmpty()) item { QuietLine("No follow-ups due. You're all caught up.") }
                else items(tasks.take(6), key = { "t${it.id}" }) { t -> TaskLine(t, now, { t.leadId?.let(nav.lead) }) { vm.completeTask(t) } }
            }

            if (ui.hot.isNotEmpty() && kind != HomeKind.Payments) {
                item { SectionHeader("Hot leads", action = "See all", onAction = { nav.leads(QuickFilter.Hot) }) }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(ui.hot, key = { it.id }) { l -> LeadCard(l, onClick = { nav.lead(l.id) }, modifier = Modifier.width(300.dp)) }
                    }
                }
            }
            if (kind != HomeKind.Site && visits.isNotEmpty()) visitItems(visits, now, nav)
            val fresh = ui.fresh.ifEmpty { emptyList() }
            if (fresh.isNotEmpty() && kind != HomeKind.Payments) {
                item { SectionHeader("New leads today", action = "See all", onAction = { nav.leads(QuickFilter.NewToday) }) }
                items(fresh, key = { "n${it.id}" }) { l -> LeadCard(l, onClick = { nav.lead(l.id) }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp)) }
            }
            // The web Dashboard's manager/admin cards (funnel, 14 days, money, sources, outcomes, team, bookings), after the day's lists.
            if (kind == HomeKind.Manager && managerData != null) managerCards(managerData, vm.graph, session, nav, now)
            // A failed refresh over data already shown: one plain line (the full error card is above when nothing loaded).
            if (!failed || kind == HomeKind.Payments) ui.error?.let { e -> item { QuietLine(e) } }
        }
    } }
}

private fun androidx.compose.foundation.lazy.LazyListScope.visitItems(visits: List<com.archstone.connect.data.DashboardVisit>, now: Instant, nav: HomeNav) {
    item { SectionHeader("Site visits today", count = visits.size) }
    items(visits, key = { "v${it.id}" }) { v ->
        CrmCard(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), onClick = { v.leadId?.let(nav.lead) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(Icons.Outlined.Place, t = Tone.Ok)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(v.leadName ?: "Visit", style = CrmText.rowTitle, color = Crm.colors.ink)
                    Text(listOfNotNull(v.projectName, CrmTime.parse(v.scheduledAt)?.let { Domain.dueLabel(it, now) }, v.status).joinToString(" · "),
                        style = CrmText.hint, color = Crm.colors.muted)
                }
            }
        }
    }
}

/** This month against target (web Home "Your month" / Performance): calls, visits, bookings, with the streak. */
@Composable
private fun TargetCard(p: TargetProgress) {
    val rows = listOfNotNull(
        Triple(stringResource(R.string.flow_home_target_calls), p.calls, p.target.calls).takeIf { it.third > 0 || it.second > 0 },
        Triple(stringResource(R.string.flow_home_target_visits), p.visits, p.target.visits).takeIf { it.third > 0 || it.second > 0 },
        Triple(stringResource(R.string.flow_home_target_bookings), p.bookings, p.target.bookings).takeIf { it.third > 0 || it.second > 0 },
    )
    if (rows.isEmpty()) return
    SectionHeader(stringResource(R.string.flow_home_target_title))
    CrmCard(Modifier.padding(horizontal = 16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            rows.forEach { (label, done, target) ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = CrmText.label, color = Crm.colors.body, modifier = Modifier.weight(1f))
                        Text(if (target > 0) "$done / $target" else "$done", style = CrmText.cardTitle, color = Crm.colors.ink)
                    }
                    val f = if (target > 0) done.toFloat() / target else 0f
                    ProgressBar(f.coerceIn(0f, 1f), Modifier.fillMaxWidth(), t = if (f >= 1f) Tone.Ok else Tone.Brand)
                }
            }
            if (p.streak > 1) Text(stringResource(R.string.flow_home_streak, p.streak), style = CrmText.hint, color = Crm.colors.muted)
        }
    }
}

/** Managers: what needs them now. Each opens the list that explains it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TeamAlerts(approvals: Int, callers: Int?, duplicates: Int?, nav: HomeNav) {
    val chips = buildList {
        if (approvals > 0) add(Triple(stringResource(R.string.flow_home_approvals, approvals), Tone.Warn) { nav.web("/approvals", "Approvals") })
        if ((callers ?: 0) > 0) add(Triple(stringResource(R.string.flow_home_several_callers, callers ?: 0), Tone.Danger) { nav.leads(QuickFilter.Callers) })
        if ((duplicates ?: 0) > 0) add(Triple(stringResource(R.string.flow_home_duplicates, duplicates ?: 0), Tone.Accent) { nav.web("/leads/duplicates", "Duplicates") })
    }
    if (chips.isEmpty()) return
    // Wraps onto a second line instead of running off the edge; clear of the card above.
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        chips.forEach { (text, t, go) -> com.archstone.connect.ui.design.Pill(text, t, Modifier.heightIn(min = 36.dp), dot = true, onClick = go) }
    }
}

/** Managers: who is calling today, one small card each; nobody called yet = amber. */
@Composable
private fun TeamStrip(team: List<LeaderRow>) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(team, key = { it.id }) { m ->
            val quiet = m.callsToday == 0
            CrmCard(Modifier.width(156.dp), tone = if (quiet) Tone.Warn else null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    com.archstone.connect.ui.design.Avatar(m.name, if (quiet) Tone.Warn else Tone.Brand, 36.dp)
                    Text(m.name, style = CrmText.rowTitle, color = Crm.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (quiet) stringResource(R.string.flow_home_no_calls) else stringResource(R.string.flow_home_calls_today, m.callsToday),
                        style = CrmText.hint, color = if (quiet) Crm.colors.warnInk else Crm.colors.muted,
                    )
                    Text(stringResource(R.string.flow_home_month_line, m.visitsMonth, m.bookedMonth), style = CrmText.hint, color = Crm.colors.muted)
                }
            }
        }
    }
}

/** One lead from "Calls to make" (the server's queue: new and waiting leads for this person). */
@Composable
private fun QueueLine(q: com.archstone.connect.data.QueueLead, onOpen: () -> Unit) {
    CrmCard(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), onClick = onOpen, padding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconChip(Icons.Outlined.PhoneInTalk, t = Tone.Accent, size = com.archstone.connect.ui.design.ChipSize.Sm)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(q.name.ifBlank { "Lead #${q.id}" }, style = CrmText.rowTitle, color = Crm.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(q.source, q.projectName, q.stage.ifBlank { null }).joinToString(" · "), style = CrmText.hint, color = Crm.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!q.temperature.isNullOrBlank()) com.archstone.connect.ui.design.TemperatureChip(q.temperature)
        }
    }
}

@Composable
private fun Hero(session: Session, kind: HomeKind, unread: Int, onBell: () -> Unit, onSearch: () -> Unit) {
    val clock = com.archstone.connect.ui.design.LocalClock.current.withZone(Domain.IST)
    val hour = LocalTime.now(clock).hour
    val date = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH).format(LocalDate.now(clock))
    val ink = heroInk
    // The web's greeting banner, full bleed at the top: banner gradient, blueprint grid, the lit skyline.
    HeroBanner(
        shape = com.archstone.connect.ui.design.CrmShape.heroBottom,
        padding = PaddingValues(0.dp),
    ) {
        Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 26.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(date, style = CrmText.label, color = ink.copy(alpha = 0.8f), modifier = Modifier.weight(1f))
                IconAction(Icons.Outlined.Search, stringResource(R.string.flow_search), onSearch, tint = ink)
                IconAction(Icons.Outlined.Notifications, "Notifications", onBell, tint = ink, badge = unread)
            }
            Text(Domain.greeting(hour) + ",", style = CrmText.cardTitle, color = ink.copy(alpha = 0.9f))
            Text(session.user.name.substringBefore(' ').ifEmpty { "there" }, style = CrmText.hero, color = ink)
            if (kind == HomeKind.MyDay || kind == HomeKind.Site) Text(stringResource(R.string.flow_home_my_day), style = CrmText.label, color = ink.copy(alpha = 0.85f))
        }
    }
}

/** [failed]: nothing could be loaded, so an unknown value shows "–" instead of a skeleton that never ends. */
@Composable
private fun StatTile(label: String, value: Int?, icon: ImageVector, t: Tone, modifier: Modifier, failed: Boolean = false, hint: String? = null, onClick: () -> Unit) =
    com.archstone.connect.ui.design.StatTile(
        label = label, value = value?.toString() ?: if (failed) "–" else "", modifier = modifier, t = t, icon = icon, hint = hint,
        alert = t == Tone.Danger && (value ?: 0) > 0, loading = value == null && !failed, onClick = onClick,
    )

/** A small "needs you now" tile: icon, count, label (web dashboard "Customers waiting for a reply"). */
@Composable
private fun NeedTile(label: String, value: Int?, icon: ImageVector, t: Tone, modifier: Modifier, failed: Boolean, onClick: () -> Unit) {
    val c = Crm.colors
    CrmCard(modifier, onClick = onClick, padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            IconChip(icon, t = t, size = com.archstone.connect.ui.design.ChipSize.Sm)
            Spacer(Modifier.width(10.dp))
            Text(value?.toString() ?: if (failed) "–" else "…", style = CrmText.cardTitle, color = c.ink)
            Spacer(Modifier.width(6.dp))
            Text(label, style = CrmText.hint, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }
}

private data class Q(val label: String, val icon: ImageVector, val t: Tone, val go: () -> Unit)

@Composable
private fun QuickActions(session: Session, kind: HomeKind, nav: HomeNav) {
    val actions = if (kind == HomeKind.Payments) buildList {
        if (session.on("payments")) add(Q("Payments", Icons.Outlined.AccountBalanceWallet, Tone.Brand) { nav.web("/payments", "Payment Follow-up") })
        if (session.on("bookings")) add(Q("Bookings", Icons.Outlined.EventAvailable, Tone.Ok) { nav.web("/bookings", "Bookings") })
        add(Q("Leads", Icons.Outlined.Groups, Tone.Accent) { nav.leads(null) })
    } else buildList {
        if (!session.viewOnly && session.on("dialer")) add(Q("Start calling", Icons.Outlined.PhoneInTalk, Tone.Brand, nav.calls))
        add(Q("My leads", Icons.Outlined.Groups, Tone.Accent) { nav.leads(if (session.user.role in Session.LEAD_ROLES) QuickFilter.Mine else null) })
        add(Q("Follow-ups", Icons.Outlined.AlarmOn, Tone.Warn, nav.followUps))
        val ask = nav.askAi
        if (ask != null && HomeRules.askAiShown(session.aiEnabled, session.can("ai.use"))) add(Q("Ask AI", Icons.Outlined.AutoAwesome, Tone.Violet, ask))
    }
    // All of the day's main tasks in view at once: equal tiles, two rows of two when there are four.
    Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        actions.chunked(if (actions.size == 4) 2 else 3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { q -> ActionTile(q.label, q.icon, q.t, onClick = q.go) }
            }
        }
    }
}

@Composable
private fun BriefCard(items: List<String>) {
    CrmCard(Modifier.padding(horizontal = 16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.take(6).forEach { line ->
                Row(verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = 8.dp).size(6.dp).clip(CircleShape).background(Crm.colors.brand))
                    Spacer(Modifier.width(10.dp))
                    Text(line, style = CrmText.body, color = Crm.colors.body)
                }
            }
        }
    }
}

@Composable
private fun TaskLine(t: DashboardTask, now: Instant, onOpen: () -> Unit, onDone: () -> Unit) {
    val c = Crm.colors
    val due = CrmTime.parse(t.dueAt)
    val overdue = due != null && due.isBefore(now)
    CrmCard(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), onClick = onOpen, padding = PaddingValues(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (overdue) c.danger else c.accent))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.leadName ?: "Lead", style = CrmText.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${t.type} · ${Domain.dueLabel(due, now)}", style = CrmText.hint, color = if (overdue) c.dangerInk else c.muted)
            }
            IconAction(Icons.Outlined.CheckCircle, "Mark done", onDone, tint = c.ok)
        }
    }
}

@Composable
private fun LoadingRows() {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(3) { Skeleton(Modifier.fillMaxWidth(), 56.dp) }
    }
}

@Composable
private fun QuietLine(text: String) {
    Text(text, style = CrmText.body, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
    Spacer(Modifier.height(4.dp))
}

/** Home's own rules, pure for the JVM tests. */
object HomeRules {
    /** Ask AI shows only when the company's AI is on and this person may use it (web nav: feature ai + ai.use). */
    fun askAiShown(aiEnabled: Boolean, canUseAi: Boolean) = aiEnabled && canUseAi
}

/** Today's calls: the top five callers, you highlighted, a small trophy for first place. Hidden by the caller when empty. */
@Composable
private fun TodayBoardCard(rows: List<com.archstone.connect.ui.shell.TodayRow>, meId: Long) {
    CrmCard(Modifier.padding(horizontal = 16.dp), padding = PaddingValues(vertical = 6.dp, horizontal = 8.dp)) {
        Column {
            rows.forEachIndexed { i, r ->
                val me = r.id == meId
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .clip(com.archstone.connect.ui.design.CrmShape.field)
                        .background(if (me) Crm.colors.brandSoft else androidx.compose.ui.graphics.Color.Transparent)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
                        if (i == 0) Icon(com.archstone.connect.ui.design.CrmIcons.Trophy, "First place", tint = Crm.colors.gold, modifier = Modifier.size(22.dp))
                        else Text("${i + 1}", style = CrmText.label, color = Crm.colors.muted)
                    }
                    Spacer(Modifier.width(8.dp))
                    com.archstone.connect.ui.design.Avatar(r.name, if (me) Tone.Brand else Tone.Slate, 32.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (me) "${r.name} (you)" else r.name, style = CrmText.rowTitle, color = if (me) Crm.colors.brandInk else Crm.colors.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Text("${r.callsToday}", style = CrmText.statValue, color = if (me) Crm.colors.brandInk else Crm.colors.ink)
                }
            }
        }
    }
}
