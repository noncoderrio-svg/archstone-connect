@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.followups

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.FollowupTask
import com.archstone.connect.data.Session
import com.archstone.connect.ui.calls.CallHost
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CountPill
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.design.cardShadow
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch
import java.time.Instant

/** What the Follow-ups screen can do; every field has a safe default so screenshots can pass only what they need. */
data class FollowActions(
    val setView: (FollowView) -> Unit = {},
    val refresh: () -> Unit = {},
    val retry: () -> Unit = {},
    val search: (String) -> Unit = {},
    val setFilters: (FollowUpRules.Filters) -> Unit = {},
    val clearFilters: () -> Unit = {},
    val open: (FollowupTask) -> Unit = {},
    val call: (FollowupTask) -> Unit = {},
    val whatsApp: (FollowupTask) -> Unit = {},
    val done: (Collection<Long>) -> Unit = {},
    val snooze: (FollowupTask, Domain.Snooze) -> Unit = { _, _ -> },
    val reschedule: (FollowupTask, Instant) -> Unit = { _, _ -> },
    val togglePick: (Long) -> Unit = {},
    val pickAll: () -> Unit = {},
    val clearPicks: () -> Unit = {},
    val moveTomorrow: (Collection<Long>) -> Unit = {},
)

/** Which sheet is up. */
sealed interface FollowSheet {
    data class Filter(val section: FilterSection) : FollowSheet
    data class Snooze(val task: FollowupTask) : FollowSheet
}

/**
 * Follow-ups (web /followups): Overdue / Today / Upcoming / Done with counts, search by customer or phone, filters
 * (Due, Action, Project, and Assigned to for managers) in bottom sheets, Call / WhatsApp / Snooze / Done on each card,
 * "Choose date and time" to reschedule, and long-press to pick several for bulk Done or Tomorrow 10 am.
 *
 * [session] gives the manager-only Assigned to filter when the shell passes it; [onOpenInbox] opens the lead's native
 * WhatsApp chat (web links to /inbox/:id). Without it, WhatsApp opens the WhatsApp app, else the lead.
 */
@Composable
fun FollowUpsScreen(
    vm: FollowUpsViewModel,
    onOpenLead: (Long) -> Unit,
    myName: String? = null,
    session: Session? = null,
    onOpenInbox: ((Long) -> Unit)? = null,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val context = LocalContext.current
    LaunchedEffect(session) { session?.let(vm::useSession) }
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            // Each toast replaces the one showing; Undo lives as long as the undo time.
            launch {
                snackbar.currentSnackbarData?.dismiss()
                when (e) {
                    is FollowEvent.Toast -> snackbar.showSnackbar(e.text)
                    // Undo stays up for exactly as long as Undo works: the send's own toast replaces it.
                    is FollowEvent.Undo -> if (snackbar.showSnackbar(e.text, actionLabel = "Undo", duration = SnackbarDuration.Indefinite) == SnackbarResult.ActionPerformed) vm.undo(e.batch)
                }
            }
        }
    }
    // Leaving the screen sends anything still waiting out its Undo time.
    DisposableEffect(vm) { onDispose { vm.flushDone() } }
    val whatsApp: (FollowupTask) -> Unit = { t ->
        val id = t.leadId
        if (onOpenInbox != null && id != null) onOpenInbox(id)
        else {
            val opened = t.phone?.takeIf { Domain.dialable(it, t.masked) }?.let { p ->
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Domain.whatsappUri(p))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            } ?: false
            if (!opened) id?.let(onOpenLead)
        }
    }
    FollowUpsContent(
        ui = ui,
        myName = myName,
        actions = FollowActions(
            setView = vm::setView, refresh = vm::refresh, retry = { vm.load() }, search = vm::setSearch,
            setFilters = vm::setFilters, clearFilters = vm::clearFilters,
            open = { t -> t.leadId?.let(onOpenLead) }, call = vm::callLead, whatsApp = whatsApp,
            done = vm::markDone, snooze = vm::snooze, reschedule = vm::reschedule,
            togglePick = vm::togglePick, pickAll = vm::pickAll, clearPicks = vm::clearPicks, moveTomorrow = vm::moveTomorrow,
        ),
    )
    CallHost(vm.calls)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FollowUpsContent(ui: FollowUi, myName: String?, actions: FollowActions, initialSheet: FollowSheet? = null) {
    val c = Crm.colors
    val now = nowInstant()
    var sheet by remember { mutableStateOf(initialSheet) }
    val f = ui.filters

    PageBackground { Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text("Follow-ups", style = CrmText.pageTitle, color = c.ink, modifier = Modifier.padding(start = 20.dp, top = 12.dp, end = 20.dp))
        Text(
            when {
                ui.counts.overdue > 0 -> "${ui.counts.overdue} overdue · ${ui.counts.today} today"
                ui.counts.today > 0 -> "${ui.counts.today} due today"
                ui.manager -> "Every reminder across your team, in one list"
                else -> "You're on top of things."
            },
            style = CrmText.hint, color = if (ui.counts.overdue > 0) c.dangerInk else c.muted,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Segmented(
            options = FollowView.entries.map { v ->
                val n = when (v) { FollowView.Overdue -> ui.counts.overdue; FollowView.Today -> ui.counts.today; FollowView.Upcoming -> ui.counts.upcoming; else -> 0 }
                SegmentOption(v, v.label, n.takeIf { it > 0 })
            },
            value = ui.view,
            onChange = actions.setView,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        )
        SearchField(ui.search, actions.search, "Search customer or phone", Modifier.padding(horizontal = 16.dp))
        FilterChips(ui, onOpen = { sheet = FollowSheet.Filter(it) }, onClear = { s -> actions.setFilters(FilterSheets.cleared(f, s)) }, onClearAll = actions.clearFilters)
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (ui.loading && ui.tasks.isEmpty()) " " else FollowUpRules.shownText(ui.visible.size), style = CrmText.label, color = c.muted, modifier = Modifier.weight(1f))
            if (ui.open && ui.visible.isNotEmpty()) {
                if (ui.selecting) GhostButton("Select all", actions.pickAll, color = c.brandInk)
                else Text("Long-press to select", style = CrmText.label, color = c.muted, modifier = Modifier.padding(end = 12.dp, top = 12.dp, bottom = 12.dp))
            }
        }
        Box(Modifier.weight(1f)) {
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = actions.refresh, modifier = Modifier.fillMaxSize()) {
                val tasks = ui.visible
                when {
                    ui.loading && tasks.isEmpty() -> SkeletonCards(5)
                    ui.error != null && tasks.isEmpty() -> ErrorState(ui.error, actions.retry)
                    tasks.isEmpty() && f.any -> EmptyState(CrmIcons.Filter, "No follow-ups here", "Try another tab or clear a filter.") {
                        CrmButton("Clear filters", actions.clearFilters, variant = ButtonVariant.Soft)
                    }
                    tasks.isEmpty() -> when (ui.view) {
                        FollowView.Overdue -> EmptyState(Icons.Outlined.TaskAlt, "Nothing overdue", "You are up to date. Every follow-up is on time.")
                        FollowView.Today -> EmptyState(Icons.Outlined.EventAvailable, "Nothing due today", "Follow-ups you set will show up here on the day.")
                        FollowView.Upcoming -> EmptyState(Icons.Outlined.AlarmOn, "Nothing coming up", "Set a follow-up on a lead so it isn't forgotten.")
                        FollowView.Done -> EmptyState(Icons.Outlined.CheckCircle, "No finished follow-ups yet", "Completed follow-ups will be listed here.")
                    }
                    else -> LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = if (ui.selecting) 140.dp else 32.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        val card: @Composable (FollowupTask) -> Unit = { t ->
                            TaskCard(
                                t, done = !ui.open, working = t.id in ui.working, myName = myName, manager = ui.manager,
                                selecting = ui.selecting, picked = t.id in ui.chosen, now = now,
                                onOpen = { if (ui.selecting) actions.togglePick(t.id) else actions.open(t) },
                                onLongPress = { if (ui.open) actions.togglePick(t.id) },
                                onDone = { actions.done(listOf(t.id)) }, onSnooze = { sheet = FollowSheet.Snooze(t) },
                                onCall = { actions.call(t) }, onWhatsApp = { actions.whatsApp(t) },
                            )
                        }
                        if (ui.view == FollowView.Today) {
                            FollowUpRules.byDayPart(tasks) { it.dueAt }.forEach { (part, rows) ->
                                item(key = "part-${part.name}") { DayPartHeader(part, rows.size) }
                                items(rows, key = { it.id }) { card(it) }
                            }
                        } else items(tasks, key = { it.id }) { card(it) }
                    }
                }
            }
            BulkBarHost(ui.selecting, Modifier.align(Alignment.BottomCenter)) {
                BulkBar(ui.chosen.size, ui.bulkBusy, onDone = { actions.done(ui.chosen) }, onTomorrow = { actions.moveTomorrow(ui.chosen) }, onClear = actions.clearPicks)
            }
        }
    } }

    when (val s = sheet) {
        is FollowSheet.Filter -> FilterSheet(s.section, ui, onApply = { actions.setFilters(it); sheet = null }, onDismiss = { sheet = null })
        is FollowSheet.Snooze -> SnoozeSheet(s.task, now, onSnooze = { choice -> actions.snooze(s.task, choice); sheet = null },
            onReschedule = { at -> actions.reschedule(s.task, at); sheet = null }, onDismiss = { sheet = null })
        null -> Unit
    }
}

/** The filter chips under the search: each opens its own sheet; a chip in use shows its value and an ×. */
@Composable
private fun FilterChips(ui: FollowUi, onOpen: (FilterSection) -> Unit, onClear: (FilterSection) -> Unit, onClearAll: () -> Unit) {
    val f = ui.filters
    ChipRow(Modifier.padding(top = 10.dp, bottom = 2.dp)) {
        FilterSheets.sections(ui.manager).forEach { s ->
            val value = FilterSheets.valueText(s, ui)
            CrmChip(
                if (value != null) "${s.label}: $value" else s.label,
                selected = value != null,
                onClick = { onOpen(s) },
                icon = s.icon,
                onRemove = if (value != null) ({ onClear(s) }) else null,
            )
            Spacer(Modifier.width(8.dp))
        }
        if (f.any) CrmChip("Clear", false, onClick = onClearAll, icon = CrmIcons.X)
    }
}

@Composable
private fun DayPartHeader(part: FollowUpRules.DayPart, n: Int) {
    val c = Crm.colors
    val icon = when (part) { FollowUpRules.DayPart.Morning -> CrmIcons.Sunrise; FollowUpRules.DayPart.Afternoon -> CrmIcons.Sun; FollowUpRules.DayPart.Evening -> CrmIcons.Sunset }
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(16.dp), tint = c.muted)
        Spacer(Modifier.width(6.dp))
        Text(part.label.uppercase(), style = CrmText.overline, color = c.muted)
        Spacer(Modifier.width(6.dp))
        Text(part.hint, style = CrmText.label, color = c.muted, modifier = Modifier.weight(1f))
        CountPill(n)
    }
}

@Composable
private fun BulkBarHost(visible: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(visible, modifier, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) { content() }
}

/** The sticky bar for picked follow-ups: count, clear, and the two bulk actions in thumb reach. */
@Composable
private fun BulkBar(count: Int, busy: Boolean, onDone: () -> Unit, onTomorrow: () -> Unit, onClear: () -> Unit) {
    val c = Crm.colors
    Column(
        Modifier.padding(12.dp).fillMaxWidth().cardShadow(CrmShape.card, raised = true).background(c.surface, CrmShape.card).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$count selected", style = CrmText.cardTitle, color = c.ink, modifier = Modifier.weight(1f).semantics { contentDescription = "$count follow-ups selected" })
            IconAction(CrmIcons.X, "Clear selection", onClear)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CrmButton("Done", onDone, Modifier.weight(1f), ButtonVariant.Primary, ButtonSize.Md, icon = CrmIcons.Check, haptic = true)
            CrmButton("Tomorrow 10 am", onTomorrow, Modifier.weight(1.3f), ButtonVariant.Secondary, ButtonSize.Md, icon = CrmIcons.AlarmClock, loading = busy)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun TaskCard(
    t: FollowupTask, done: Boolean, working: Boolean, myName: String?, manager: Boolean,
    selecting: Boolean, picked: Boolean, now: Instant,
    onOpen: () -> Unit, onLongPress: () -> Unit, onDone: () -> Unit, onSnooze: () -> Unit, onCall: () -> Unit, onWhatsApp: () -> Unit,
) {
    val c = Crm.colors
    val haptics = LocalHapticFeedback.current
    val due = CrmTime.parse(t.dueAt)
    val overdue = !done && due != null && due.isBefore(now)
    val canCall = !done && Domain.dialable(t.phone, t.masked)
    CrmCard(padding = PaddingValues(0.dp), tone = if (picked) Domain.Tone.Brand else null) {
        Column(
            Modifier.fillMaxWidth()
                .background(if (picked) c.brandSoft.copy(alpha = 0.45f) else androidx.compose.ui.graphics.Color.Transparent)
                .semantics { if (selecting) stateDescription = if (picked) "Selected" else "Not selected" }
                .combinedClickable(
                    onClickLabel = if (selecting) "Select" else "Open lead",
                    onLongClickLabel = if (done) null else "Select",
                    onLongClick = if (done) null else ({ haptics.performHapticFeedback(HapticFeedbackType.LongPress); onLongPress() }),
                    onClick = onOpen,
                )
                .padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                // What kind of follow-up it is (a badge, not a button); a tick while picking several.
                val kind = taskKind(t.type)
                when {
                    selecting -> IconChip(if (picked) CrmIcons.CheckCircle2 else CrmIcons.Circle, t = if (picked) Domain.Tone.Brand else Domain.Tone.Slate, size = ChipSize.Sm, solid = picked, modifier = Modifier.padding(top = 2.dp))
                    done -> IconChip(CrmIcons.Check, t = Domain.Tone.Ok, size = ChipSize.Sm, modifier = Modifier.padding(top = 2.dp))
                    else -> IconChip(kind.icon, t = if (overdue) Domain.Tone.Danger else kind.tone, size = ChipSize.Sm, modifier = Modifier.padding(top = 2.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.leadName ?: "Lead", style = CrmText.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(t.type, style = CrmText.hint, color = c.body)
                    Text(
                        if (done) "Done " + Domain.ago(CrmTime.parse(t.completedAt), now) + " · " + CrmTime.friendly(t.completedAt)
                        else Domain.dueLabel(due, now) + " · " + CrmTime.friendly(t.dueAt),
                        style = CrmText.label, color = if (overdue) c.dangerInk else c.muted,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        if (done) Pill("Completed", Domain.Tone.Ok)
                        if (!t.temperature.isNullOrEmpty()) TemperatureChip(t.temperature)
                        t.projectName?.let { Pill(it, Domain.Tone.Slate) }
                        // Managers see whose follow-up it is; "my follow-ups" needn't say my own name on every card.
                        t.ownerName?.takeIf { manager && !it.equals(myName, ignoreCase = true) }
                            ?.let { Pill(it, Domain.Tone.Slate, icon = CrmIcons.UserRound) }
                    }
                    t.notes?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
                }
                // The web card's two actions, the one this task asks for first. Hidden while picking several.
                if (!selecting) {
                    val wa = taskKind(t.type) == TaskKind.WhatsApp
                    if (!done && wa) IconAction(Icons.AutoMirrored.Outlined.Chat, "WhatsApp ${t.leadName ?: "lead"}", onWhatsApp, t = Domain.Tone.Wa, enabled = !working)
                    if (canCall) IconAction(Icons.Outlined.Call, "Call ${t.leadName ?: "lead"}", onCall, t = Domain.Tone.Brand, enabled = !working)
                    if (!done && !wa) IconAction(Icons.AutoMirrored.Outlined.Chat, "WhatsApp ${t.leadName ?: "lead"}", onWhatsApp, t = Domain.Tone.Wa, enabled = !working)
                }
            }
            if (!done && !selecting) Row(Modifier.padding(start = 44.dp, top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                GhostButton("Done", onDone, enabled = !working, color = c.okInk, icon = Icons.Outlined.CheckCircle)
                GhostButton("Snooze", onSnooze, enabled = !working, color = c.body, icon = Icons.Outlined.Snooze)
            }
            if (selecting) Spacer(Modifier.height(4.dp))
        }
    }
}

/** The kind of follow-up, shown as an icon (never two letters that read like someone's initials). */
internal enum class TaskKind(val icon: androidx.compose.ui.graphics.vector.ImageVector, val tone: Domain.Tone) {
    CallBack(Icons.Outlined.Call, Domain.Tone.Brand),
    WhatsApp(Icons.AutoMirrored.Outlined.Chat, Domain.Tone.Wa),
    Meeting(Icons.Outlined.Groups, Domain.Tone.Violet),
    CostSheet(Icons.Outlined.Description, Domain.Tone.Gold),
    Email(Icons.Outlined.Mail, Domain.Tone.Accent),
    Other(Icons.Outlined.AlarmOn, Domain.Tone.Slate),
}

internal fun taskKind(type: String): TaskKind {
    val t = type.lowercase()
    return when {
        "whatsapp" in t -> TaskKind.WhatsApp
        "call" in t -> TaskKind.CallBack
        "meet" in t || "visit" in t -> TaskKind.Meeting
        "cost" in t || "sheet" in t || "quote" in t -> TaskKind.CostSheet
        "mail" in t -> TaskKind.Email
        else -> TaskKind.Other
    }
}
