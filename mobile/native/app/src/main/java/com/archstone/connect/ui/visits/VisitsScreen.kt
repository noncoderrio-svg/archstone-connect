package com.archstone.connect.ui.visits

import android.content.Intent
import android.provider.CalendarContract
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.ViewWeek
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.AppGraph
import com.archstone.connect.R
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CountPill
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmFab
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.projects.Choice
import com.archstone.connect.ui.projects.CountChips
import com.archstone.connect.ui.projects.DatePresets
import com.archstone.connect.ui.projects.FilterBar
import com.archstone.connect.ui.projects.FilterGroup
import com.archstone.connect.ui.projects.FilterSheet
import com.archstone.connect.ui.projects.Messages
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.SalesPage
import com.archstone.connect.ui.projects.StatStrip
import com.archstone.connect.ui.projects.StripStat
import com.archstone.connect.ui.projects.Visit
import com.archstone.connect.ui.projects.optionsFrom
import com.archstone.connect.ui.projects.salesNow
import com.archstone.connect.ui.theme.Crm
import java.time.Instant

/** What sheet is open over the visits list. */
private sealed interface VisitSheet {
    data class CheckIn(val v: Visit) : VisitSheet
    data class Reschedule(val v: Visit) : VisitSheet
    data class Close(val v: Visit) : VisitSheet
    data class Delete(val v: Visit) : VisitSheet
    data object Schedule : VisitSheet
}

/**
 * Site visits (web /visits): the summary tiles, stage tabs with counts, search and filters, then the pipeline
 * (Scheduled → Confirmed → At site → Completed → No show) or a list of upcoming and past visits. Each visit's actions
 * follow the web's rules; tapping a visit opens its lead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VisitsScreen(vm: VisitsViewModel, graph: AppGraph, onBack: (() -> Unit)?, onOpenLead: (Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    Messages(vm.messages)
    val now = salesNow()
    val context = LocalContext.current
    var sheet by remember { mutableStateOf<VisitSheet?>(null) }
    var filtersOpen by remember { mutableStateOf(false) }
    val f = ui.filters
    val filtered = remember(ui.visits, f.copy(stage = ""), now) { VisitRules.filter(ui.visits, f.copy(stage = ""), now) }
    val rows = if (f.stage.isEmpty()) filtered else filtered.filter { it.status == f.stage }
    val summary = remember(ui.visits, now) { VisitRules.summary(ui.visits, now) }

    val addToCalendar: (Visit) -> Unit = { v ->
        val start = CrmTime.parse(v.scheduledAt)
        if (start != null) runCatching {
            context.startActivity(
                Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, "Site visit: ${v.leadName}")
                    .putExtra(CalendarContract.Events.EVENT_LOCATION, v.projectName.orEmpty())
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.toEpochMilli())
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start.toEpochMilli() + 3_600_000)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
    val actions = VisitActions(
        works = vm.works, checkInRight = vm.checkInRight, isAdmin = vm.isAdmin,
        open = { onOpenLead(it.leadId) }, confirm = vm::confirm,
        checkIn = { sheet = VisitSheet.CheckIn(it) }, reschedule = { sheet = VisitSheet.Reschedule(it) },
        close = { sheet = VisitSheet.Close(it) }, calendar = addToCalendar, delete = { sheet = VisitSheet.Delete(it) },
    )

    SalesPage(stringResource(R.string.sales_visits_title), onBack, subtitle = stringResource(R.string.sales_visits_subtitle)) {
        Box(Modifier.weight(1f)) {
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) {
                when {
                    ui.loading && ui.visits.isEmpty() -> SkeletonCards(5)
                    ui.error != null && ui.visits.isEmpty() -> ErrorState(ui.error!!, { vm.load() })
                    else -> LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                        item("summary") {
                            StatStrip(Modifier.padding(top = 12.dp)) {
                                StripStat("Today", summary.today.toString(), Tone.Brand, "visits")
                                StripStat("Next 7 days", summary.week.toString(), Tone.Accent, "still open")
                                StripStat("To confirm", summary.toConfirm.toString(), Tone.Gold, "within 48 hours", picked = f.attention == "confirm") {
                                    vm.setFilter("attention", if (f.attention == "confirm") "" else "confirm")
                                }
                                StripStat("Running late", summary.late.toString(), if (summary.late > 0) Tone.Danger else Tone.Slate, "customer not arrived",
                                    picked = f.attention == "late", alert = summary.late > 0) {
                                    vm.setFilter("attention", if (f.attention == "late") "" else "late")
                                }
                                StripStat("Done this month", summary.doneMonth.toString(), Tone.Ok, "checked in or completed")
                                StripStat("No-show rate", summary.noShowRate, Tone.Warn, "this month")
                                StripStat("Visit to booking", summary.bookingRate, Tone.Violet, "${summary.booked} of ${summary.completed} completed")
                            }
                        }
                        item("view") {
                            Segmented(
                                options = listOf(
                                    SegmentOption(VisitView.Pipeline, stringResource(R.string.sales_visits_view_pipeline), icon = Icons.Outlined.ViewWeek),
                                    SegmentOption(VisitView.List, stringResource(R.string.sales_visits_view_list), icon = Icons.AutoMirrored.Outlined.List),
                                ),
                                value = ui.view, onChange = vm::setView, modifier = Modifier.padding(horizontal = Space.page),
                            )
                        }
                        item("stages") {
                            CountChips(
                                listOf(Choice("", "All") to filtered.size) + VisitRules.STAGES.map { s -> Choice(s, s) to filtered.count { it.status == s } },
                                f.stage, { vm.setFilter("stage", it) },
                            )
                        }
                        item("filters") {
                            FilterBar(f.q, vm::setQuery, stringResource(R.string.sales_visits_search), f.active, { filtersOpen = true },
                                rows.size, ui.visits.size, "visits", vm::clearFilters)
                        }
                        if (ui.visits.isNotEmpty() && rows.isEmpty()) item("none") {
                            EmptyState(Icons.Outlined.EventAvailable, stringResource(R.string.sales_visits_none_match), stringResource(R.string.sales_clear_filter))
                        } else if (ui.view == VisitView.Pipeline) {
                            VisitRules.COLUMNS.forEach { col ->
                                val items = VisitRules.column(rows, col)
                                if (f.stage.isNotEmpty() && items.isEmpty()) return@forEach
                                item("col-${col.title}") { ColumnHeader(col, items.size) }
                                if (items.isEmpty()) item("col-empty-${col.title}") {
                                    Text("Nothing here", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp))
                                }
                                items(items.take(60), key = { "v-${col.title}-${it.id}" }) { v -> VisitCard(v, now, actions, Modifier.padding(horizontal = Space.page)) }
                                if (items.size > 60) item("col-more-${col.title}") {
                                    Text("${items.size - 60} more. Narrow the filters or use the list.", style = CrmText.hint, color = Crm.colors.muted,
                                        modifier = Modifier.padding(horizontal = 28.dp))
                                }
                            }
                        } else {
                            val open = VisitRules.byTime(rows.filter { it.status in VisitRules.OPEN })
                            val past = rows.filter { it.status !in VisitRules.OPEN }
                            item("open-h") { ListHeader(stringResource(R.string.sales_visits_upcoming), open.size) }
                            if (open.isEmpty()) item("open-empty") {
                                EmptyState(Icons.Outlined.CalendarMonth, stringResource(R.string.sales_visits_empty_title), stringResource(R.string.sales_visits_empty_line))
                            }
                            items(open, key = { "o-${it.id}" }) { v -> VisitCard(v, now, actions, Modifier.padding(horizontal = Space.page), detailed = true) }
                            if (past.isNotEmpty()) {
                                item("past-h") { ListHeader(stringResource(R.string.sales_visits_past), past.size) }
                                items(past, key = { "p-${it.id}" }) { v -> VisitCard(v, now, actions, Modifier.padding(horizontal = Space.page), detailed = true) }
                            }
                        }
                    }
                }
            }
            if (vm.works) {
                Box(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp)) {
                    CrmFab(Icons.Outlined.Add, stringResource(R.string.sales_visits_schedule), { vm.loadProjects(); sheet = VisitSheet.Schedule })
                }
            }
        }
    }

    if (filtersOpen) {
        FilterSheet(
            groups = listOf(
                FilterGroup("date", "Visit date", DatePresets.FUTURE + DatePresets.PAST),
                FilterGroup("attention", "Needs attention", listOf(Choice("confirm", "To confirm in next 48 h"), Choice("late", "Late: customer not arrived"), Choice("no_next", "Completed, no next step"))),
                FilterGroup("project", "Project", optionsFrom(ui.visits) { it.projectName }),
                FilterGroup("host", "Host", optionsFrom(ui.visits) { it.hostName }),
                FilterGroup("booked_by", "Booked by", optionsFrom(ui.visits) { it.bookedBy }),
                FilterGroup("kind", "Type", listOf(Choice("first", "First visit"), Choice("revisit", "Revisit"), Choice("pickup", "Pickup needed"), Choice("rescheduled", "Rescheduled"))),
                FilterGroup("rating", "Interest", (5 downTo 1).map { Choice("$it", "$it of 5") } + Choice("none", "Not rated")),
                FilterGroup("next", "Next step", listOf(Choice("follow_up", "Follow-up"), Choice("revisit", "Revisit"), Choice("negotiation", "Negotiation"), Choice("none", "Not decided"))),
                FilterGroup("lead_stage", "Lead stage", optionsFrom(ui.visits) { it.leadStage }),
                FilterGroup("source", "Source", optionsFrom(ui.visits) { it.leadSource }),
            ),
            values = f.values(), onChange = vm::setFilter, onClear = vm::clearFilters, shown = rows.size, noun = "visits",
            onDismiss = { filtersOpen = false },
        )
    }

    when (val s = sheet) {
        is VisitSheet.CheckIn -> CheckInSheet(s.v, vm, busy) { sheet = null }
        is VisitSheet.Reschedule -> RescheduleSheet(s.v, vm, busy) { sheet = null }
        is VisitSheet.Close -> CloseVisitSheet(s.v, vm, busy) { sheet = null }
        is VisitSheet.Schedule -> ScheduleVisitSheet(graph, vm, ui.projects, busy) { sheet = null }
        is VisitSheet.Delete -> ConfirmDialog(
            title = "Delete site visit",
            text = "The ${s.v.status.lowercase()} visit for ${s.v.leadName} on ${SalesFormat.dateTime(s.v.scheduledAt)} is removed. The customer is kept. This cannot be undone. It is written to the audit log.",
            confirm = "Erase for good", danger = true,
            onConfirm = { vm.erase(s.v) { ok -> if (ok) sheet = null } },
            onDismiss = { sheet = null },
        )
        null -> Unit
    }
}

/** What can be done to a visit from its card. */
class VisitActions(
    val works: Boolean,
    val checkInRight: Boolean,
    val isAdmin: Boolean,
    val open: (Visit) -> Unit,
    val confirm: (Visit) -> Unit,
    val checkIn: (Visit) -> Unit,
    val reschedule: (Visit) -> Unit,
    val close: (Visit) -> Unit,
    val calendar: (Visit) -> Unit,
    val delete: (Visit) -> Unit,
)

@Composable
private fun ColumnHeader(col: VisitRules.Column, count: Int) {
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(tone(col.tone).dot))
            Spacer(Modifier.width(8.dp))
            Text(col.title, style = CrmText.cardTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
            CountPill(count, selected = count > 0)
        }
        Text(col.hint, style = CrmText.caption, color = Crm.colors.muted)
    }
}

@Composable
private fun ListHeader(title: String, count: Int) {
    Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = CrmText.cardTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
        CountPill(count)
    }
}

/** The small flags on a visit (web `flags`). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VisitFlags(v: Visit, now: Instant) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (VisitRules.isLate(v, now)) Pill("Late", Tone.Danger)
        if (VisitRules.needsConfirming(v, now)) Pill("To confirm", Tone.Warn)
        if (v.previousVisits > 0) Pill("Revisit", Tone.Slate)
        if (v.pickup) Pill("Pickup", Tone.Slate)
        if (v.reschedules > 0) Pill("Moved ${v.reschedules}×", Tone.Slate)
        v.rating?.let { Pill("$it/5", Tone.Ok, icon = Icons.Outlined.Star) }
        if (v.status == "Completed" && !v.nextStep.isNullOrEmpty()) Pill(VisitRules.NEXT_STEPS[v.nextStep] ?: v.nextStep, Tone.Brand)
        if (VisitRules.noNextStep(v)) Pill("No next step", Tone.Warn)
    }
}

/** One visit: who, when, where, its flags and its actions. Tapping it opens the lead. */
@Composable
fun VisitCard(v: Visit, now: Instant, a: VisitActions, modifier: Modifier = Modifier, detailed: Boolean = false) {
    val c = Crm.colors
    val accent = when {
        VisitRules.isLate(v, now) -> Tone.Danger
        v.status == "Completed" -> Tone.Ok
        v.status == "Checked In" -> Tone.Warn
        v.status in setOf("No Show", "Cancelled") -> Tone.Slate
        else -> Tone.Brand
    }
    var menu by remember { mutableStateOf(false) }
    CrmCard(modifier, onClick = { a.open(v) }, tone = accent, padding = PaddingValues(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 8.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(v.leadName, style = CrmText.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconLine(Icons.Outlined.Schedule, SalesFormat.dateTime(v.scheduledAt))
                    IconLine(Icons.Outlined.LocationOn, listOfNotNull(v.projectName, v.hostName).joinToString(" · ") +
                        (if (detailed && !v.bookedBy.isNullOrBlank()) " · booked by ${v.bookedBy}" else "") +
                        (if (detailed && v.latitude != null) " · Location saved" else ""))
                }
                if (detailed) Pill(v.status, VisitRules.statusTone(v.status), Modifier.padding(top = 2.dp, end = 4.dp))
                Box {
                    IconAction(Icons.Outlined.MoreVert, "More for ${v.leadName}", { menu = true }, tint = c.muted)
                    DropdownMenu(menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Open lead") }, onClick = { menu = false; a.open(v) })
                        if (VisitRules.canAddToCalendar(v)) DropdownMenuItem(text = { Text(stringResource(R.string.sales_visits_add_calendar)) }, onClick = { menu = false; a.calendar(v) })
                        if (a.isAdmin) DropdownMenuItem(text = { Text("Delete", color = c.dangerInk) }, onClick = { menu = false; a.delete(v) })
                    }
                }
            }
            VisitFlags(v, now)
            v.feedback?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            VisitButtons(v, a)
        }
    }
}

@Composable
private fun IconLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    if (text.isBlank()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Crm.colors.muted, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, style = CrmText.hint, color = Crm.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisitButtons(v: Visit, a: VisitActions) {
    val any = VisitRules.canConfirm(v, a.works) || VisitRules.canCheckIn(v, a.works, a.checkInRight) || VisitRules.canReschedule(v, a.works) || VisitRules.canClose(v, a.works)
    if (!any) return
    FlowRow(Modifier.padding(top = 4.dp, end = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (VisitRules.canCheckIn(v, a.works, a.checkInRight)) CrmButton(stringResource(R.string.sales_visits_check_in), { a.checkIn(v) }, variant = ButtonVariant.Primary, size = ButtonSize.Sm, haptic = true)
        if (VisitRules.canConfirm(v, a.works)) CrmButton(stringResource(R.string.sales_visits_confirm), { a.confirm(v) }, size = ButtonSize.Sm)
        if (VisitRules.canReschedule(v, a.works)) CrmButton(stringResource(R.string.sales_visits_reschedule), { a.reschedule(v) }, size = ButtonSize.Sm)
        if (VisitRules.canClose(v, a.works)) CrmButton(stringResource(R.string.sales_visits_close), { a.close(v) }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
    }
}
