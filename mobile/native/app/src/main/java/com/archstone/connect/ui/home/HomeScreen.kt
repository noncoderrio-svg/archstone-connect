package com.archstone.connect.ui.home

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import com.archstone.connect.ui.design.nowInstant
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.SectionHeader
import com.archstone.connect.ui.design.Skeleton
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.leads.LeadCard
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.R
import com.archstone.connect.ui.design.CountUpText
import com.archstone.connect.ui.design.capScale
import com.archstone.connect.ui.design.enterMotion
import com.archstone.connect.ui.design.focusRing
import com.archstone.connect.ui.design.pressScale
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.sp
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.shell.FlowApi
import com.archstone.connect.ui.shell.HomeKind
import com.archstone.connect.ui.shell.LeaderRow
import com.archstone.connect.ui.shell.RoleFlows
import com.archstone.connect.ui.shell.TargetProgress
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.EventAvailable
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

    val approvals = summary?.approvals ?: stats?.pendingApprovals ?: 0
    val tasks = ui.dashboard?.myTasks.orEmpty().filter { it.id !in ui.doneTasks }
    val queue = ui.dashboard?.queue.orEmpty()
    val visits = ui.dashboard?.visitsToday.orEmpty()
    val next = when {
        kind == HomeKind.Payments -> NextUpRules.pick(kind, emptyList(), emptyList(), emptyList(), emptyList(), 0, now)
        ui.dashboard == null -> null
        // "Nothing waiting" is only said once the hot leads have answered too.
        else -> NextUpRules.pick(kind, tasks, queue, visits, ui.hot, approvals, now).takeIf { it.kind != NextUp.Kind.Clear || !ui.loading }
    }

    PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) { PageBackground {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 112.dp)) {
            item(key = "greeting") { Greeting(session, summary?.unread ?: stats?.unread ?: 0, nav.notifications, nav.search, Modifier.enterMotion(0)) }
            // 1. The next best action, or why it can't be shown.
            item(key = "next") {
                Column(Modifier.enterMotion(1)) {
                    if (failed && kind != HomeKind.Payments) ErrorNote(ui.error ?: "Couldn't load your day.", Modifier.padding(horizontal = 16.dp)) { vm.load() }
                    else NextUpCard(next, session, nav) { id -> tasks.firstOrNull { it.id == id }?.let(vm::completeTask) }
                }
            }
            // The shortcuts sit right under it, clear of the floating + button on every phone size.
            item(key = "shortcuts") { Shortcuts(session, kind, nav, Modifier.enterMotion(2)) }
            if (kind == HomeKind.Manager) item(key = "alerts") { TeamAlerts(approvals, ui.severalCallers, ui.duplicateGroups, nav) }
            // 2. Progress.
            ui.progress?.takeIf { kind != HomeKind.Payments }?.let { p ->
                item(key = "target") { Column(Modifier.enterMotion(2)) { TargetCard(p) } }
            }
            // 3. The numbers.
            item(key = "numbers") {
                val figures = if (kind == HomeKind.Payments) listOf(
                    Figure("Booked this month", stats?.bookedThisMonth) { nav.web("/bookings", "Bookings") },
                    Figure("Pending approvals", stats?.pendingApprovals) { nav.web("/payments", "Payment Follow-up") },
                ) else buildList {
                    val overdue = summary?.overdue ?: stats?.overdueTasks
                    add(Figure("Overdue", overdue, Icons.Outlined.AlarmOn.takeIf { (overdue ?: 0) > 0 }, Tone.Danger, alert = (overdue ?: 0) > 0, go = nav.followUps))
                    add(Figure("New today", stats?.newToday) { nav.leads(QuickFilter.NewToday) })
                    add(Figure("Hot leads", stats?.hot, Icons.Outlined.LocalFireDepartment, Tone.Danger) { nav.leads(QuickFilter.Hot) })
                    add(Figure("Calls today", stats?.callsToday, go = nav.calls))
                    // Web "Needs you now" + hero: customers waiting on WhatsApp, and today's site visits.
                    add(Figure("Unread WhatsApp", summary?.unread ?: stats?.unread, Icons.Outlined.ChatBubbleOutline, Tone.Wa) { nav.web("/inbox", "WhatsApp Inbox") })
                    if (session.on("visits")) add(Figure("Site visits today", summary?.visitsToday ?: ui.dashboard?.visitsToday?.size) { nav.web("/visits", "Site visits") })
                }
                Numbers(figures, failed, Modifier.enterMotion(3))
            }

            // 4. The day's lists.
            if (kind == HomeKind.Manager && ui.team.isNotEmpty()) {
                item(key = "h-team") { SectionHeader(stringResource(R.string.flow_home_team), count = ui.team.size, action = stringResource(R.string.flow_see_all), onAction = nav.team) }
                item(key = "team") { TeamStrip(ui.team) }
            }
            // Site and closing roles: today's visits come first.
            if (kind == HomeKind.Site && visits.isNotEmpty()) visitItems(visits, now, nav)
            if (kind != HomeKind.Payments && !failed) {
                if (queue.isNotEmpty()) {
                    item(key = "h-queue") { SectionHeader(stringResource(R.string.flow_home_calls_to_make), count = queue.size, action = stringResource(R.string.flow_home_start_calling), onAction = nav.calls) }
                    val shown = queue.take(5)
                    itemsIndexed(shown, key = { _, q -> "q${q.id}" }) { i, q -> QueueLine(q, i == 0, i == shown.lastIndex) { nav.lead(q.id) } }
                }
                item(key = "h-tasks") { SectionHeader("My follow-ups due", count = tasks.size, action = "See all", onAction = nav.followUps) }
                if (ui.loading && ui.dashboard == null) item(key = "tasks-loading") { LoadingRows() }
                else if (tasks.isEmpty()) item(key = "tasks-none") { QuietLine("No follow-ups due. You're all caught up.") }
                else {
                    val shown = tasks.take(6)
                    itemsIndexed(shown, key = { _, t -> "t${t.id}" }) { i, t ->
                        TaskLine(t, now, i == 0, i == shown.lastIndex, { t.leadId?.let(nav.lead) }) { vm.completeTask(t) }
                    }
                }
            }
            ui.brief?.items?.takeIf { it.isNotEmpty() }?.let { items ->
                item(key = "h-plan") { SectionHeader("Today's plan") }
                item(key = "plan") { BriefCard(items) }
            }
            if (ui.hot.isNotEmpty() && kind != HomeKind.Payments) {
                item(key = "h-hot") { SectionHeader("Hot leads", action = "See all", onAction = { nav.leads(QuickFilter.Hot) }) }
                item(key = "hot") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(ui.hot, key = { it.id }) { l -> LeadCard(l, onClick = { nav.lead(l.id) }, modifier = Modifier.width(300.dp)) }
                    }
                }
            }
            if (kind != HomeKind.Site && visits.isNotEmpty()) visitItems(visits, now, nav)
            if (ui.fresh.isNotEmpty() && kind != HomeKind.Payments) {
                item(key = "h-fresh") { SectionHeader("New leads today", action = "See all", onAction = { nav.leads(QuickFilter.NewToday) }) }
                items(ui.fresh, key = { "n${it.id}" }) { l -> LeadCard(l, onClick = { nav.lead(l.id) }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp)) }
            }
            if (kind == HomeKind.MyDay && ui.board.any { it.callsToday > 0 }) {
                item(key = "h-board") { SectionHeader("Today's calls") }
                item(key = "board") { TodayBoardCard(ui.board.take(5), session.user.id) }
            }
            // The web Dashboard's manager/admin cards (funnel, 14 days, money, sources, outcomes, team, bookings), after the day's lists.
            if (kind == HomeKind.Manager && managerData != null) managerCards(managerData, vm.graph, session, nav, now)
            // A failed refresh over data already shown: one plain line (the full error is at the top when nothing loaded).
            if (!failed || kind == HomeKind.Payments) ui.error?.let { e -> item(key = "error") { QuietLine(e) } }
        }
    } }
}

/**
 * One row of a list drawn as a single card: the first and last rows carry the round corners, a hairline sits between.
 * Each row stays its own lazy item, so long lists scroll smoothly.
 */
@Composable
private fun GroupRow(first: Boolean, last: Boolean, onClick: () -> Unit, endPadding: androidx.compose.ui.unit.Dp = 16.dp, content: @Composable RowScope.() -> Unit) {
    val flat = CornerSize(0.dp)
    val full = CrmShape.card
    val shape = full.copy(
        topStart = if (first) full.topStart else flat, topEnd = if (first) full.topEnd else flat,
        bottomEnd = if (last) full.bottomEnd else flat, bottomStart = if (last) full.bottomStart else flat,
    )
    Column(Modifier.padding(horizontal = 16.dp).clip(shape).background(Crm.colors.surface)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(role = Role.Button, onClick = onClick).padding(start = 16.dp, end = endPadding, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, content = content,
        )
        if (!last) Hairline(inset = 16.dp)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.visitItems(visits: List<com.archstone.connect.data.DashboardVisit>, now: Instant, nav: HomeNav) {
    item(key = "h-visits") { SectionHeader("Site visits today", count = visits.size) }
    itemsIndexed(visits, key = { _, v -> "v${v.id}" }) { i, v ->
        GroupRow(i == 0, i == visits.lastIndex, { v.leadId?.let(nav.lead) }) {
            Icon(Icons.Outlined.Place, null, Modifier.size(20.dp), tint = Crm.colors.muted)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(v.leadName ?: "Visit", style = CrmText.rowTitle, color = Crm.colors.ink)
                Text(listOfNotNull(v.projectName, CrmTime.parse(v.scheduledAt)?.let { Domain.dueLabel(it, now) }, v.status).joinToString(" · "),
                    style = CrmText.hint, color = Crm.colors.muted)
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
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // The first target (calls) is the big one; the rest share the line under it.
            Goal(rows.first(), CrmText.statValue, 10.dp, Modifier.fillMaxWidth())
            if (rows.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                rows.drop(1).forEach { r -> Goal(r, CrmText.barTitle.copy(fontFeatureSettings = "tnum"), 6.dp, Modifier.weight(1f)) }
            }
            if (p.streak > 1) Text(stringResource(R.string.flow_home_streak, p.streak), style = CrmText.hint, color = Crm.colors.muted)
        }
    }
}

/** One target: small label, "412 / 600" with the done part large, and the bar filling up to it. */
@Composable
private fun Goal(row: Triple<String, Int, Int>, figure: TextStyle, bar: androidx.compose.ui.unit.Dp, modifier: Modifier) {
    val (label, done, target) = row
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = CrmText.hint, color = Crm.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        CountText(done, figure, Crm.colors.ink, suffix = if (target > 0) " / $target" else "")
        if (target > 0) {
            val f = done.toFloat() / target
            ProgressBar(f.coerceIn(0f, 1f), Modifier.fillMaxWidth(), t = if (f >= 1f) Tone.Ok else Tone.Brand, height = bar)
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
        chips.forEach { (text, t, go) -> com.archstone.connect.ui.design.Pill(text, t, Modifier.heightIn(min = 48.dp), dot = true, onClick = go) }
    }
}

/** Managers: who is calling today, one small card each; nobody called yet = amber. */
@Composable
private fun TeamStrip(team: List<LeaderRow>) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(team, key = { it.id }) { m ->
            val quiet = m.callsToday == 0
            CrmCard(Modifier.width(156.dp), padding = PaddingValues(14.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    com.archstone.connect.ui.design.Avatar(m.name, if (quiet) Tone.Warn else Tone.Slate, 36.dp)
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
private fun QueueLine(q: com.archstone.connect.data.QueueLead, first: Boolean, last: Boolean, onOpen: () -> Unit) {
    GroupRow(first, last, onOpen) {
        Column(Modifier.weight(1f)) {
            Text(q.name.ifBlank { "Lead #${q.id}" }, style = CrmText.rowTitle, color = Crm.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(q.source, q.projectName, q.stage.ifBlank { null }).joinToString(" · "), style = CrmText.hint, color = Crm.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!q.temperature.isNullOrBlank()) { Spacer(Modifier.width(8.dp)); com.archstone.connect.ui.design.TemperatureChip(q.temperature) }
        else { Spacer(Modifier.width(8.dp)); Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Crm.colors.muted) }
    }
}

/** The date, the greeting, search and the bell: one short line pair, so the work starts near the top. */
@Composable
private fun Greeting(session: Session, unread: Int, onBell: () -> Unit, onSearch: () -> Unit, modifier: Modifier) {
    val clock = com.archstone.connect.ui.design.LocalClock.current.withZone(Domain.IST)
    val hour = LocalTime.now(clock).hour
    val date = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH).format(LocalDate.now(clock))
    val c = Crm.colors
    Row(modifier.statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(date, style = CrmText.hint, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${Domain.greeting(hour)}, ${session.user.name.substringBefore(' ').ifEmpty { "there" }}",
                style = CrmText.barTitle, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() },
            )
        }
        IconAction(Icons.Outlined.Search, stringResource(R.string.flow_search), onSearch, tint = c.ink)
        IconAction(Icons.Outlined.Notifications, "Notifications", onBell, tint = c.ink, badge = unread)
    }
}

/** One number on Home and the list it opens. [icon] only where it carries meaning (late, hot, WhatsApp). */
private class Figure(
    val label: String, val value: Int?, val icon: ImageVector? = null, val t: Tone = Tone.Slate, val alert: Boolean = false, val go: () -> Unit,
)

/** All of the day's numbers on one quiet card, three to a row. [failed]: an unknown value shows "–", not an endless skeleton. */
@Composable
private fun Numbers(figures: List<Figure>, failed: Boolean, modifier: Modifier) {
    CrmCard(modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), padding = PaddingValues(6.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val perRow = if (figures.size < 3) 2 else 3
            figures.chunked(perRow).forEach { row ->
                Row {
                    row.forEach { f -> FigureCell(f, failed, Modifier.weight(1f)) }
                    repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun FigureCell(f: Figure, failed: Boolean, modifier: Modifier) {
    val c = Crm.colors
    // A step under a full stat tile, so three digits and an icon fit a third of a 360dp phone at 1.3x text.
    val figure = CrmText.statValue.copy(fontSize = 26.sp, lineHeight = 32.sp)
    Column(
        modifier.heightIn(min = 68.dp).clip(CrmShape.button).clickable(role = Role.Button, onClick = f.go).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(Modifier.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                f.value != null -> CountUpText(f.value.toString(), figure, if (f.alert) c.danger else c.ink)
                failed -> Text("–", style = figure, color = c.ink)
                else -> Skeleton(Modifier.width(40.dp), 24.dp)
            }
            if (f.icon != null && f.value != null) {
                Spacer(Modifier.width(4.dp))
                Icon(f.icon, null, Modifier.size(16.dp), tint = if (f.icon == Icons.Outlined.LocalFireDepartment) c.brand2 else tone(f.t).fg)
            }
        }
        Text(f.label, style = CrmText.caption, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private data class Q(val label: String, val icon: ImageVector, val go: () -> Unit)

/** The day's main places, quiet and always in the same order: the big button above them is the loud one. */
@Composable
private fun Shortcuts(session: Session, kind: HomeKind, nav: HomeNav, modifier: Modifier) {
    val actions = if (kind == HomeKind.Payments) buildList {
        if (session.on("payments")) add(Q("Payments", Icons.Outlined.AccountBalanceWallet) { nav.web("/payments", "Payment Follow-up") })
        if (session.on("bookings")) add(Q("Bookings", Icons.Outlined.EventAvailable) { nav.web("/bookings", "Bookings") })
        add(Q("Leads", Icons.Outlined.Groups) { nav.leads(null) })
    } else buildList {
        if (!session.viewOnly && session.on("dialer")) add(Q("Start calling", Icons.Outlined.PhoneInTalk, nav.calls))
        add(Q("My leads", Icons.Outlined.Groups) { nav.leads(if (session.user.role in Session.LEAD_ROLES) QuickFilter.Mine else null) })
        add(Q("Follow-ups", Icons.Outlined.AlarmOn, nav.followUps))
        val ask = nav.askAi
        if (ask != null && HomeRules.askAiShown(session.aiEnabled, session.can("ai.use"))) add(Q("Ask AI", Icons.Outlined.AutoAwesome, ask))
    }
    val c = Crm.colors
    // One label size for the row: "Follow-ups" is the longest word and must stay whole on a small phone with large text.
    val scale = LocalDensity.current.fontScale
    val slot = (LocalConfiguration.current.screenWidthDp - 32f - 8f * (actions.size - 1)) / actions.size.coerceAtLeast(1) - 4f
    val labelSize = (minOf(12f * scale.coerceAtMost(1.15f), slot / 5.9f) / scale).sp
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { q ->
            val press = remember { MutableInteractionSource() }
            Column(
                Modifier.weight(1f).fillMaxHeight().heightIn(min = 72.dp).pressScale(press).clip(CrmShape.card).background(c.surface)
                    .focusRing(press, CrmShape.card).clickable(press, LocalIndication.current, role = Role.Button, onClick = q.go).padding(horizontal = 2.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Icon(q.icon, null, Modifier.size(22.dp), tint = c.brandInk)
                Spacer(Modifier.height(4.dp))
                Text(q.label, style = CrmText.badge.copy(fontSize = labelSize, lineHeight = labelSize * 1.3f), color = c.body, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
private fun TaskLine(t: DashboardTask, now: Instant, first: Boolean, last: Boolean, onOpen: () -> Unit, onDone: () -> Unit) {
    val c = Crm.colors
    val due = CrmTime.parse(t.dueAt)
    val overdue = due != null && due.isBefore(now)
    GroupRow(first, last, onOpen, endPadding = 4.dp) {
        Column(Modifier.weight(1f)) {
            Text(t.leadName ?: "Lead", style = CrmText.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${t.type} · ${Domain.dueLabel(due, now)}", style = CrmText.hint, color = if (overdue) c.dangerInk else c.muted)
        }
        IconAction(Icons.Outlined.CheckCircle, "Mark done", onDone, tint = c.muted)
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
                    Text("${r.callsToday}", style = CrmText.barTitle.copy(fontFeatureSettings = "tnum"), color = if (me) Crm.colors.brandInk else Crm.colors.ink)
                }
            }
        }
    }
}
