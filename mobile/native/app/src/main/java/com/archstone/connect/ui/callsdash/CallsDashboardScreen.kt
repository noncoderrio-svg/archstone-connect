@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.callsdash

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.call
import com.archstone.connect.ui.account.ActionItem
import com.archstone.connect.ui.account.ActionSheet
import com.archstone.connect.ui.account.Choice
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.account.ManageNav
import com.archstone.connect.ui.account.Period
import com.archstone.connect.ui.account.PickChip
import com.archstone.connect.ui.account.manageService
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ChartPoint
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ColumnChart
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.CrmUnderlineTabs
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

data class CallsUi(
    val tab: CallTab = CallTab.Overview,
    val tabs: List<CallTab> = emptyList(),
    val period: Period = Period.Today,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val overview: Overview? = null,
    val recordings: Recordings? = null,
    val devices: Devices? = null,
    val q: String = "",
    val flagged: Boolean = false,
    val page: Int = 1,
    val manage: Boolean = false,
    val busy: Boolean = false,
    /** Overview: the Employees table (GET /call-monitor/employees); [idle] shows only people with no calls. */
    val employees: List<kotlinx.serialization.json.JsonObject>? = null,
    val idle: Boolean = false,
    /** Calls tab (web CallList.tsx): GET /phone-calls with these filters, a page and a sort of this page. */
    val callFilters: Map<String, String> = emptyMap(),
    val calls: kotlinx.serialization.json.JsonObject? = null,
    val callSort: Pair<CallRules.Sort, Int>? = null,
    val picked: Set<Long> = emptySet(),
    /** Phones tab narrowed by the Overview tiles (waiting / failed / offline). */
    val phonesHealth: String = "",
    val canDelete: Boolean = false,
    val canListen: Boolean = false,
)

class CallsDashboardViewModel(private val graph: AppGraph, session: Session) : ViewModel() {
    private val api: CallsApi = graph.manageService()
    private val _ui = MutableStateFlow(run {
        val tabs = CallRules.tabs(session.can("calls.monitor"), session.can("recording.manage"))
        val first = tabs.firstOrNull() ?: CallTab.Overview
        CallsUi(tabs = tabs, tab = first, period = if (first == CallTab.Recordings) Period.All else Period.Today, manage = session.can("recording.manage"), loading = tabs.isNotEmpty(),
            canDelete = session.can("calls.delete"), canListen = session.can("recording.listen"))
    })
    /** For the sheets that load on their own (call details, the AI panel): same signed-in client. */
    val appGraph: AppGraph get() = graph
    val appSession: Session = session
    val ui: StateFlow<CallsUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()
    private var job: Job? = null

    init { if (_ui.value.tabs.isNotEmpty()) load() }

    fun absolute(path: String) = graph.client.absolute(path) ?: path
    fun cookie(url: String) = graph.cookieHeader(url)

    private var periodPicked = false

    /** The Overview starts on today, Recordings on all time (the web tabs' own starting points) until a period is picked. */
    fun setTab(t: CallTab) {
        _ui.update { it.copy(tab = t, error = null, page = 1, period = if (periodPicked) it.period else if (t == CallTab.Recordings) Period.All else Period.Today) }
        load()
    }

    /** An Overview tile or employee row opens the Calls tab already filtered (web p.go('calls', ...)). */
    fun openCalls(filters: Map<String, String>) {
        _ui.update { it.copy(tab = CallTab.Calls, callFilters = filters.filterValues { v -> v.isNotBlank() }, page = 1, picked = emptySet(), error = null) }
        load()
    }
    fun setCallFilter(key: String, value: String) { _ui.update { it.copy(callFilters = (it.callFilters + (key to value)).filterValues { v -> v.isNotBlank() }, page = 1, picked = emptySet()) }; load() }
    fun clearCallFilters() { _ui.update { it.copy(callFilters = emptyMap(), q = "", page = 1, picked = emptySet()) }; load() }
    fun sortCalls(k: CallRules.Sort) = _ui.update { it.copy(callSort = CallRules.nextSort(it.callSort, k)) }
    fun pick(id: Long, on: Boolean) = _ui.update { it.copy(picked = if (on) it.picked + id else it.picked - id) }
    fun pickAll(ids: List<Long>, on: Boolean) = _ui.update { it.copy(picked = if (on) it.picked + ids else it.picked - ids.toSet()) }
    fun setIdle(on: Boolean) = _ui.update { it.copy(idle = on) }
    fun openPhones(health: String) { _ui.update { it.copy(tab = CallTab.Phones, phonesHealth = health, error = null) }; load() }
    fun clearPhonesHealth() = _ui.update { it.copy(phonesHealth = "") }
    fun changed() { _ui.update { it.copy(picked = emptySet()) }; load(quiet = true) }
    fun setPeriod(p: Period) { periodPicked = true; _ui.update { it.copy(period = p, page = 1) }; load() }
    fun setSearch(q: String) { _ui.update { it.copy(q = q, page = 1) }; load(delayMs = 350) }
    fun setFlagged(on: Boolean) { _ui.update { it.copy(flagged = on, page = 1) }; load() }
    fun setPage(p: Int) { _ui.update { it.copy(page = p) }; load() }
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false, delayMs: Long = 0) {
        job?.cancel()
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            val s = _ui.value
            val days = s.period.days(Instant.now())
            val r: Result<(CallsUi) -> CallsUi> = when (s.tab) {
                CallTab.Overview -> {
                    val q: Map<String, String> = buildMap { days?.let { put("from", it.first.toString()); put("to", it.second.toString()) } ?: put("from", "2000-01-01") }
                    val people = call { api.employees(q) }.getOrNull()
                    call { api.overview(q) }.map { o ->
                        { u: CallsUi -> u.copy(overview = o, employees = (people as? kotlinx.serialization.json.JsonObject)?.get("rows")?.let { r -> (r as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it as? kotlinx.serialization.json.JsonObject } } ?: u.employees) }
                    }
                }
                CallTab.Calls -> call { api.calls(CallRules.callsQuery(days?.first?.toString(), days?.second?.toString(), s.callFilters, s.q, s.page)) }
                    .map { o -> { u: CallsUi -> u.copy(calls = o as? kotlinx.serialization.json.JsonObject) } }
                CallTab.Recordings -> call { api.recordings(CallRules.recordingsQuery(days?.first?.toString(), days?.second?.toString(), s.q, s.flagged, s.page)) }
                    .map { o -> { u: CallsUi -> u.copy(recordings = o) } }
                CallTab.Phones -> call { api.devices() }.map { o -> { u: CallsUi -> u.copy(devices = o) } }
            }
            r.onSuccess { f -> _ui.update { f(it).copy(loading = false, refreshing = false, error = null) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, error = e.message) }
                }
        }
    }

    private fun act(done: String, block: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { block() }
                .onSuccess { _messages.tryEmit(done); load(quiet = true) }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }

    fun flag(r: RecordingRow, reason: String) = act("Recording flagged. The manager is told.") { api.flag(r.id, FlagBody(reason)) }
    fun unflag(r: RecordingRow) = act("Flag removed.") { api.unflag(r.id) }
    fun disable(d: Device) = act("Phone switched off") { api.disable(d.id) }
    fun enable(d: Device) = act("Phone can sign in again") { api.enable(d.id) }
    fun unlink(d: Device) = act("Phone unlinked") { api.unlink(d.id) }
}

/** Calls dashboard (web /calls): overview, recordings with the player (recording.listen), and company phones. */
@Composable
fun CallsDashboardScreen(graph: AppGraph, session: Session, nav: ManageNav) {
    val vm: CallsDashboardViewModel = viewModel { CallsDashboardViewModel(graph, session) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    CallsDashboardContent(ui, nav, CallActions(
        tab = vm::setTab, period = vm::setPeriod, search = vm::setSearch, flagged = vm::setFlagged, page = vm::setPage, refresh = vm::refresh, retry = { vm.load() },
        flag = vm::flag, unflag = vm::unflag, disable = vm::disable, enable = vm::enable, unlink = vm::unlink, absolute = vm::absolute, cookie = vm::cookie,
        openCalls = vm::openCalls, callFilter = vm::setCallFilter, clearCallFilters = vm::clearCallFilters, sortCalls = vm::sortCalls,
        pick = vm::pick, pickAll = vm::pickAll, idle = vm::setIdle, openPhones = vm::openPhones, clearPhonesHealth = vm::clearPhonesHealth,
        changed = vm::changed, graph = vm.appGraph, session = vm.appSession,
    ))
}

data class CallActions(
    val tab: (CallTab) -> Unit = {},
    val period: (Period) -> Unit = {},
    val search: (String) -> Unit = {},
    val flagged: (Boolean) -> Unit = {},
    val page: (Int) -> Unit = {},
    val refresh: () -> Unit = {},
    val retry: () -> Unit = {},
    val flag: (RecordingRow, String) -> Unit = { _, _ -> },
    val unflag: (RecordingRow) -> Unit = {},
    val disable: (Device) -> Unit = {},
    val enable: (Device) -> Unit = {},
    val unlink: (Device) -> Unit = {},
    val absolute: (String) -> String = { it },
    val cookie: (String) -> String? = { null },
    val openCalls: (Map<String, String>) -> Unit = {},
    val callFilter: (String, String) -> Unit = { _, _ -> },
    val clearCallFilters: () -> Unit = {},
    val sortCalls: (CallRules.Sort) -> Unit = {},
    val pick: (Long, Boolean) -> Unit = { _, _ -> },
    val pickAll: (List<Long>, Boolean) -> Unit = { _, _ -> },
    val idle: (Boolean) -> Unit = {},
    val openPhones: (String) -> Unit = {},
    val clearPhonesHealth: () -> Unit = {},
    val changed: () -> Unit = {},
    /** The signed-in app and person, for the sheets that load on their own (call details, AI panel). Null in previews. */
    val graph: AppGraph? = null,
    val session: Session? = null,
)

@Composable
fun CallsDashboardContent(ui: CallsUi, nav: ManageNav, act: CallActions) {
    var playing by remember { mutableStateOf<RecordingRow?>(null) }
    var phoneMenu by remember { mutableStateOf<Device?>(null) }
    var unlinking by remember { mutableStateOf<Device?>(null) }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_calls), subtitle = androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_calls_sub), onBack = nav.back)
            if (ui.tabs.isEmpty()) {
                EmptyState(CrmIcons.PhoneCall, "You do not have access to this section", "Ask an admin to switch it on for your role.")
                return@Column
            }
            if (ui.tabs.size > 1) CrmUnderlineTabs(ui.tabs.map { TabItem(it.label) }, ui.tabs.indexOf(ui.tab).coerceAtLeast(0), { act.tab(ui.tabs[it]) })
            if (ui.tab != CallTab.Phones) ChipRow(Modifier.padding(vertical = 8.dp)) {
                PickChip("Period", ui.period.key, Period.entries.map { Choice(it.key, it.label) }, { act.period(Period.of(it)) }, clearable = false, icon = CrmIcons.CalendarDays)
                if (ui.tab == CallTab.Recordings) CrmChip("Flagged only", ui.flagged, { act.flagged(!ui.flagged) }, icon = CrmIcons.Flag)
            }
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = act.refresh, modifier = Modifier.fillMaxSize()) {
                val has = when (ui.tab) { CallTab.Overview -> ui.overview != null; CallTab.Calls -> ui.calls != null; CallTab.Recordings -> ui.recordings != null; CallTab.Phones -> ui.devices != null }
                when {
                    ui.loading && !has -> SkeletonCards(4)
                    ui.error != null && !has -> ErrorState(ui.error, act.retry)
                    ui.tab == CallTab.Overview && ui.overview != null -> OverviewTab(ui, ui.overview, act)
                    ui.tab == CallTab.Calls && ui.calls != null -> CallsListTab(ui, act, onPlay = { playing = it }, onLead = nav.lead)
                    ui.tab == CallTab.Recordings && ui.recordings != null -> RecordingsTab(ui, ui.recordings, act, onPlay = { playing = it }, onLead = nav.lead)
                    ui.tab == CallTab.Phones && ui.devices != null -> PhonesTab(ui.devices, ui.manage, ui.phonesHealth, act.clearPhonesHealth, onMenu = { phoneMenu = it })
                }
            }
        }
    }
    playing?.let { r ->
        val url = act.absolute(r.playUrl)
        RecordingPlayerSheet(
            r, url, act.cookie(url), ui.manage, ui.busy, onDismiss = { playing = null },
            onLead = { id -> playing = null; nav.lead(id) }, onFlag = { reason -> act.flag(r, reason) }, onUnflag = { act.unflag(r) },
            whenText = Fmt.dateTime(r.recordedAt ?: r.createdAt), graph = act.graph, session = act.session, onChanged = act.changed,
        )
    }
    phoneMenu?.let { d ->
        ActionSheet(d.name ?: d.model ?: "Phone", buildList {
            if (d.status == "disabled") add(ActionItem("Allow signing in again", CrmIcons.Power) { act.enable(d) })
            else add(ActionItem("Switch off this phone", CrmIcons.Power, danger = true) { act.disable(d) })
            if (d.status != "unlinked") add(ActionItem("Unlink from ${d.userName}", CrmIcons.Unlink, danger = true) { unlinking = d })
        }, onDismiss = { phoneMenu = null })
    }
    unlinking?.let { d ->
        ConfirmDialog("Unlink this phone?", "${d.userName}'s phone stops sending calls and recordings until someone signs in on it again.", "Unlink",
            onConfirm = { unlinking = null; act.unlink(d) }, onDismiss = { unlinking = null }, danger = true)
    }
}

/* OverviewTab lives in CallsOverview.kt. */

@Composable
private fun RecordingsTab(ui: CallsUi, r: Recordings, act: CallActions, onPlay: (RecordingRow) -> Unit, onLead: (Long) -> Unit) {
    val now = nowInstant()
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { SearchField(ui.q, act.search, "Number, lead, employee or file name") }
        if (!r.can.listen) item { Notice("You can see the list of recordings, but not listen to them. An admin can allow listening for your role in the Access tab.") }
        item { Text("${r.total} ${if (r.total == 1) "recording" else "recordings"}", style = CrmText.hint, color = Crm.colors.muted) }
        if (r.rows.isEmpty()) item {
            CrmCard {
                EmptyState(CrmIcons.AudioLines, if (ui.q.isNotBlank() || ui.flagged || ui.period != Period.All) "No recordings match these filters" else "No recordings yet",
                    "A recording appears here when a company phone's own call recorder saves a call and the app uploads it. The app never records by itself.", t = Tone.Accent)
            }
        }
        items(r.rows, key = { it.ref }) { row ->
            val playable = CallRules.canPlay(row, r.can)
            CrmCard(onClick = if (playable) ({ onPlay(row) }) else row.lead?.let { l -> { onLead(l.id) } }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(CallRules.title(row), style = CrmText.rowTitle, color = Crm.colors.ink, maxLines = 1)
                        if (row.lead != null && row.number.isNotBlank()) Text(row.number, style = CrmText.hint, color = Crm.colors.muted)
                        Text(CallRules.subtitle(row, Fmt.ago(row.recordedAt ?: row.createdAt, now)), style = CrmText.hint, color = Crm.colors.muted, maxLines = 1)
                        Text(listOfNotNull(row.durationSeconds?.let { CallRules.clock(it) } ?: "Length not known", Fmt.size(row.size)).joinToString(" · "), style = CrmText.hint, color = Crm.colors.muted)
                        if (row.flagged) Text("Flagged" + (row.flaggedByName?.takeIf { it.isNotBlank() }?.let { " by $it" } ?: "") + (row.flagReason?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""),
                            style = CrmText.hint, color = Crm.colors.dangerInk)
                        row.ai?.summary?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = Crm.colors.body, maxLines = 2) }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (row.parked) Pill("Not linked yet", Tone.Warn)
                            if (row.flagged) Pill("Flagged", Tone.Danger, icon = CrmIcons.Flag)
                            if (row.simulated) Pill("Sample file", Tone.Slate)
                        }
                    }
                    if (playable) IconAction(CrmIcons.Play, "Play the recording", { onPlay(row) }, t = Tone.Brand)
                }
            }
        }
        if (r.total > r.pageSize) item {
            val last = maxOf(1, (r.total + r.pageSize - 1) / r.pageSize)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Page ${ui.page} of $last", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f))
                CrmButton("Previous", { act.page(ui.page - 1) }, size = ButtonSize.Sm, enabled = ui.page > 1)
                Spacer(Modifier.padding(4.dp))
                CrmButton("Next", { act.page(ui.page + 1) }, size = ButtonSize.Sm, enabled = ui.page < last)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhonesTab(d: Devices, manage: Boolean, health: String, onClearHealth: () -> Unit, onMenu: (Device) -> Unit) {
    val now = nowInstant()
    val shown = CallRules.phonesWithHealth(d.devices, health)
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Phones", d.devices.size.toString(), Modifier.weight(1f), Tone.Brand, CrmIcons.Smartphone, hint = "${d.devices.count { it.online }} online")
                StatTile("Recordings stored", d.recordings.toString(), Modifier.weight(1f), Tone.Accent, CrmIcons.AudioLines, hint = Fmt.size(d.storageBytes))
            }
        }
        if (health.isNotEmpty()) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(when (health) { "waiting" -> "Phones with uploads waiting"; "failed" -> "Phones with failed uploads"; else -> "Phones offline" } + " (${shown.size})",
                    style = CrmText.label, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                CrmButton("Show all phones", onClearHealth, size = ButtonSize.Sm)
            }
        }
        if (d.devices.isEmpty()) item {
            CrmCard { EmptyState(CrmIcons.Smartphone, "No company phones yet", "A phone appears here after an employee turns on call sync in the Archstone Connect app.") }
        } else if (shown.isEmpty()) item {
            CrmCard { EmptyState(CrmIcons.Smartphone, "No phones match", "Every phone is fine on this point.") }
        }
        items(shown, key = { it.id }) { p ->
            CrmCard(tone = CallRules.healthTone(p.healthStatus)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.userName, style = CrmText.rowTitle, color = Crm.colors.ink)
                            Text(listOfNotNull(p.name ?: p.model, p.manufacturer, p.androidVersion?.let { "Android $it" }, p.appVersion?.let { "app $it" }).joinToString(" · "),
                                style = CrmText.hint, color = Crm.colors.muted)
                        }
                        if (manage) IconAction(CrmIcons.Ellipsis, "More for this phone", { onMenu(p) })
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Pill(if (p.online) "Online" else "Offline", if (p.online) Tone.Ok else Tone.Slate, dot = true)
                        if (p.healthStatus.isNotBlank()) Pill(CallRules.healthLabel(p.healthStatus), CallRules.healthTone(p.healthStatus))
                        if (p.status != "active") Pill(p.status.replace('_', ' ').replaceFirstChar { it.uppercase() }, Tone.Warn)
                        p.batteryPercent?.let { Pill("Battery $it%" + if (p.charging) " · charging" else "", Tone.Slate) }
                    }
                    Text(
                        listOf(
                            "Last seen " + (p.lastSeenAt?.let { Fmt.ago(it, now) } ?: "never"),
                            "${p.callsToday} calls today",
                            "${p.uploads} recordings",
                            if (p.queuePending + p.queueFailed > 0) "${p.queuePending} waiting · ${p.queueFailed} failed" else "",
                        ).filter { it.isNotBlank() }.joinToString(" · "),
                        style = CrmText.hint, color = Crm.colors.body,
                    )
                    p.recordingFolder?.takeIf { it.isNotBlank() }?.let { Text("Recordings folder: $it", style = CrmText.hint, color = Crm.colors.muted) }
                    p.lastError?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = Crm.colors.dangerInk) }
                    p.troubleshooting.take(3).forEach { Text("• $it", style = CrmText.hint, color = Crm.colors.body) }
                }
            }
        }
    }
}
