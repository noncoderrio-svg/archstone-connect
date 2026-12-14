package com.archstone.connect.ui.queue

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.calls.CallHost
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.Skeleton
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.theme.Crm
import java.time.Instant

/** Where the queue screen can go. */
data class WorkQueueNav(
    val back: (() -> Unit)?,
    val openLead: (Long) -> Unit,
    /** Web: "Next best lead" opens the dialer (`/dial?start=1`); native: the Calls tab. Null hides the button. */
    val nextBest: (() -> Unit)?,
)

@Composable
fun WorkQueueScreen(vm: WorkQueueViewModel, nav: WorkQueueNav) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val call by vm.calls.state.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.calls.messages.collect { snackbar.showSnackbar(it) } }
    WorkQueueContent(ui, nav, onTab = vm::setTab, onRefresh = vm::refresh, onCall = vm::call, callingId = call.checkingLeadId)
    CallHost(vm.calls)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkQueueContent(
    ui: WorkQueueUi,
    nav: WorkQueueNav,
    onTab: (String) -> Unit,
    onRefresh: () -> Unit,
    onCall: (WorkRow) -> Unit,
    callingId: Long? = null,
    now: Instant = nowInstant(),
) {
    WorkPage(
        title = stringResource(R.string.work_queue_title),
        onBack = nav.back,
        bottom = nav.nextBest?.let { go -> { BigButton(stringResource(R.string.work_queue_next_best), go, Modifier.fillMaxWidth(), icon = CrmIcons.Zap) } },
    ) {
        PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                verticalArrangement = CardGap,
            ) {
                item(key = "band") {
                    PageBand(
                        stringResource(R.string.work_queue_title),
                        subtitle = stringResource(R.string.work_queue_subtitle),
                        icon = CrmIcons.ListChecks,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
                item(key = "stats") { Box(Modifier.padding(horizontal = 16.dp)) { TodayTiles(ui.today, loading = ui.today == null && ui.loading, onTab = onTab) } }
                if (ui.tabs.isNotEmpty()) item(key = "tabs") {
                    val selected = ui.tabs.indexOfFirst { it.key == ui.tab }.coerceAtLeast(0)
                    CrmTabs(
                        ui.tabs.map { TabItem(it.label, it.count, alert = it.key == "fresh" && it.count > 0) },
                        selected = selected,
                        onSelect = { onTab(ui.tabs[it].key) },
                    )
                }
                item(key = "rows") { Box(Modifier.padding(horizontal = 16.dp)) { RowsCard(ui, now, onTab = ui.tab, nav = nav, onCall = onCall, callingId = callingId, onRetry = onRefresh) } }
            }
        }
    }
}

/** Calls today, fresh leads waiting, follow-ups due and hot leads (web stat cards); a tap opens that tab. */
@Composable
private fun TodayTiles(t: QueueToday?, loading: Boolean, onTab: (String) -> Unit) {
    val dash = "—"
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                stringResource(R.string.work_queue_calls_today),
                t?.let { if (it.target > 0) "${it.calls} / ${it.target}" else it.calls.toString() } ?: dash,
                Modifier.weight(1f), t = Tone.Brand, icon = CrmIcons.PhoneCall, loading = loading,
            )
            StatTile(
                stringResource(R.string.work_queue_fresh_waiting), t?.fresh?.toString() ?: dash,
                Modifier.weight(1f), t = Tone.Danger, icon = CrmIcons.Sparkles, alert = (t?.fresh ?: 0) > 0, loading = loading,
                onClick = { onTab("fresh") },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                stringResource(R.string.work_queue_followups_due), t?.followupsDue?.toString() ?: dash,
                Modifier.weight(1f), t = Tone.Accent, icon = CrmIcons.CalendarClock, alert = (t?.overdue ?: 0) > 0, loading = loading,
                hint = t?.overdue?.takeIf { it > 0 }?.let { stringResource(R.string.work_queue_overdue, it) },
                onClick = { onTab("followups") },
            )
            StatTile(
                stringResource(R.string.work_queue_hot), t?.hot?.toString() ?: dash,
                Modifier.weight(1f), t = Tone.Warn, icon = CrmIcons.Flame, loading = loading,
                onClick = { onTab("hot") },
            )
        }
    }
}

@Composable
private fun RowsCard(ui: WorkQueueUi, now: Instant, onTab: String, nav: WorkQueueNav, onCall: (WorkRow) -> Unit, callingId: Long?, onRetry: () -> Unit) {
    val rows = ui.rows
    CrmCard(padding = PaddingValues(0.dp)) {
        when {
            ui.error != null && rows == null -> ErrorNote(stringResource(R.string.work_queue_error, ui.error), Modifier.padding(16.dp), onRetry = onRetry)
            rows == null -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(4) { i -> Skeleton(Modifier.fillMaxWidth(), height = 40.dp, delayMs = i * 90) }
            }
            rows.isEmpty() -> EmptyState(
                CrmIcons.FolderOpen, stringResource(R.string.work_queue_empty_title),
                stringResource(if (onTab == "fresh") R.string.work_queue_empty_fresh else R.string.work_queue_empty_other),
            )
            else -> Column {
                rows.forEachIndexed { i, row ->
                    if (i > 0) Hairline(inset = 16.dp)
                    QueueRow(row, fresh = onTab == "fresh", now = now, onOpen = { nav.openLead(row.id) }, onCall = { onCall(row) }, busy = callingId == row.id)
                }
            }
        }
    }
}

/** Web: name, "source · project · stage · follow-up <time>", a red "waiting since" badge on Fresh, the temperature. */
@Composable
private fun QueueRow(row: WorkRow, fresh: Boolean, now: Instant, onOpen: () -> Unit, onCall: () -> Unit, busy: Boolean) {
    val c = Crm.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onOpen).padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(row.name.ifBlank { "No name" }, style = CrmText.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val line = dotted(row.source, row.projectName, row.stage) +
                (row.nextTaskAt?.let { " · " + stringResource(R.string.work_queue_followup_at, WorkTime.dateTime(it)) } ?: "")
            Text(line, style = CrmText.hint, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (fresh) WorkTime.ago(row.createdAt, now).takeIf { it.isNotEmpty() }?.let { Pill(it, Tone.Danger, icon = CrmIcons.Clock) }
                if (!row.temperature.isNullOrEmpty()) TemperatureChip(row.temperature)
            }
        }
        Spacer(Modifier.width(4.dp))
        CallButton(row.name, busy, enabled = !row.doNotContact, onClick = onCall)
    }
}
