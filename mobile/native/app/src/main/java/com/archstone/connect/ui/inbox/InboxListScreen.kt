@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.R
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.brandGradient
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.queue.Choice
import com.archstone.connect.ui.queue.ChoiceSheet
import com.archstone.connect.ui.queue.WorkPage
import com.archstone.connect.ui.theme.Crm
import java.time.Instant

data class InboxListActions(
    val back: (() -> Unit)?,
    val open: (Long) -> Unit,
    val setQuery: (String) -> Unit = {},
    val setFilters: (InboxRules.Filters) -> Unit = {},
    val clearMore: () -> Unit = {},
    val refresh: () -> Unit = {},
    val demoNewContact: () -> Unit = {},
)

@Composable
fun InboxListScreen(vm: InboxListViewModel, back: (() -> Unit)?, open: (Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.opened.collect(open) }
    LaunchedEffect(vm) { vm.messages.collect { if (it.isNotBlank()) snackbar.showSnackbar(it) } }
    InboxListContent(ui, vm.rights, InboxListActions(back, open, vm::setQuery, vm::setFilters, vm::clearMore, vm::refresh, vm::demoNewContact))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxListContent(ui: InboxListUi, rights: InboxRights, act: InboxListActions, now: Instant = nowInstant()) {
    var sheet by remember { mutableStateOf<String?>(null) }
    val f = ui.filters
    val monitor = ui.numbers?.monitor == true

    WorkPage(
        stringResource(R.string.inbox_title), onBack = act.back,
        actions = {
            if (rights.demo) GhostButton(stringResource(R.string.inbox_demo), act.demoNewContact, icon = CrmIcons.FlaskConical)
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Staff see their own number; people who watch WhatsApp pick an inbox.
                if (monitor) {
                    val label = ui.numbers?.numbers?.firstOrNull { it.id.toString() == f.number }?.let { numberLabel(it) }
                    ChipRow {
                        CrmChip(label ?: stringResource(R.string.inbox_all_inboxes), f.number.isNotEmpty(), onClick = { sheet = "number" }, icon = CrmIcons.Smartphone)
                    }
                } else ui.numbers?.numbers?.firstOrNull()?.displayNumber?.let {
                    Text(stringResource(R.string.inbox_your_number, it), style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 20.dp))
                }
                SearchField(f.q, act.setQuery, stringResource(R.string.inbox_search), Modifier.padding(horizontal = 16.dp))
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Segmented(
                        InboxRules.View.entries.map { SegmentOption(it, it.label) }, f.view,
                        { act.setFilters(f.copy(view = it)) }, Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    IconAction(CrmIcons.SlidersHorizontal, stringResource(R.string.inbox_more_filters), { sheet = "more" }, badge = f.moreCount.takeIf { it > 0 })
                }
                if (f.moreCount > 0) ActiveFilters(f, ui.catalog, act)
            }
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = act.refresh, modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
                when {
                    !ui.loaded && ui.error != null -> ErrorState(ui.error, act.refresh)
                    !ui.loaded -> SkeletonCards(6)
                    ui.conversations.isEmpty() -> EmptyState(
                        CrmIcons.MessageCircle, stringResource(R.string.inbox_empty_title), stringResource(R.string.inbox_empty_line), t = Tone.Wa,
                    )
                    else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(ui.conversations, key = { it.id }) { c ->
                            ConversationRow(c, monitor, ui.catalog.labels, now) { act.open(c.id) }
                            Hairline(inset = 72.dp)
                        }
                    }
                }
            }
        }
    }

    val all = stringResource(R.string.inbox_any)
    when (sheet) {
        "number" -> ChoiceSheet(
            stringResource(R.string.inbox_choose_inbox),
            listOf(Choice("", stringResource(R.string.inbox_all_inboxes))) + ui.numbers?.numbers.orEmpty().map { Choice(it.id.toString(), numberLabel(it)) },
            f.number, { act.setFilters(f.copy(number = it)) },
        ) { sheet = null }
        "more" -> MoreFiltersSheet(f, ui.catalog, all, onPick = { sheet = it }, onClear = { act.clearMore(); sheet = null }) { sheet = null }
        "label" -> ChoiceSheet(stringResource(R.string.inbox_f_label), listOf(Choice("", all)) + ui.catalog.labels.keys.map { Choice(it, it) }, f.label, { act.setFilters(f.copy(label = it)) }) { sheet = null }
        "owner" -> ChoiceSheet(
            stringResource(R.string.inbox_f_owner),
            listOf(Choice("", all), Choice("none", stringResource(R.string.inbox_unassigned))) + ui.catalog.owners,
            f.owner, { act.setFilters(f.copy(owner = it)) },
        ) { sheet = null }
        "project" -> ChoiceSheet(stringResource(R.string.inbox_f_project), listOf(Choice("", all)) + ui.catalog.projects, f.project, { act.setFilters(f.copy(project = it)) }) { sheet = null }
        "stage" -> ChoiceSheet(stringResource(R.string.inbox_f_stage), listOf(Choice("", all)) + ui.catalog.stages.map { Choice(it, it) }, f.stage, { act.setFilters(f.copy(stage = it)) }) { sheet = null }
        "score" -> ChoiceSheet(stringResource(R.string.inbox_f_score), listOf(Choice("", all)) + Domain.TEMPERATURES.map { Choice(it, it) }, f.temperature, { act.setFilters(f.copy(temperature = it)) }) { sheet = null }
        "date" -> ChoiceSheet(
            stringResource(R.string.inbox_f_date),
            listOf(Choice("", all)) + InboxRules.DatePreset.entries.map { Choice(it.key, it.label) },
            f.date?.key.orEmpty(), { k -> act.setFilters(f.copy(date = InboxRules.DatePreset.entries.firstOrNull { it.key == k })) },
        ) { sheet = null }
    }
}

private fun numberLabel(n: WaNumber) = "${n.label} (${n.userName ?: "Shared"})"

/** The chosen "more" filters as removable chips. */
@Composable
private fun ActiveFilters(f: InboxRules.Filters, cat: InboxCatalog, act: InboxListActions) {
    ChipRow {
        if (f.label.isNotEmpty()) CrmChip(f.label, true, onClick = {}, icon = CrmIcons.Tag, onRemove = { act.setFilters(f.copy(label = "")) })
        if (f.date != null) CrmChip(f.date.label, true, onClick = {}, icon = CrmIcons.CalendarDays, onRemove = { act.setFilters(f.copy(date = null)) })
        if (f.owner.isNotEmpty()) CrmChip(
            if (f.owner == "none") stringResource(R.string.inbox_unassigned) else cat.owners.firstOrNull { it.value == f.owner }?.label ?: f.owner,
            true, onClick = {}, icon = CrmIcons.UserRound, onRemove = { act.setFilters(f.copy(owner = "")) },
        )
        if (f.project.isNotEmpty()) CrmChip(cat.projects.firstOrNull { it.value == f.project }?.label ?: f.project, true, onClick = {}, icon = CrmIcons.Domain, onRemove = { act.setFilters(f.copy(project = "")) })
        if (f.stage.isNotEmpty()) CrmChip(f.stage, true, onClick = {}, onRemove = { act.setFilters(f.copy(stage = "")) })
        if (f.temperature.isNotEmpty()) CrmChip(f.temperature, true, onClick = {}, icon = CrmIcons.Flame, onRemove = { act.setFilters(f.copy(temperature = "")) })
    }
}

/** Web "More filters": label, last message, assigned to, project, stage, score. Each opens its own pick list. */
@Composable
private fun MoreFiltersSheet(f: InboxRules.Filters, cat: InboxCatalog, all: String, onPick: (String) -> Unit, onClear: () -> Unit, onDismiss: () -> Unit) {
    CrmBottomSheet(onDismiss = onDismiss, title = stringResource(R.string.inbox_more_filters), icon = CrmIcons.SlidersHorizontal) {
        val rows = listOf(
            Triple("label", stringResource(R.string.inbox_f_label), f.label.ifEmpty { all }),
            Triple("date", stringResource(R.string.inbox_f_date), f.date?.label ?: all),
            Triple("owner", stringResource(R.string.inbox_f_owner), when (f.owner) { "" -> all; "none" -> stringResource(R.string.inbox_unassigned); else -> cat.owners.firstOrNull { it.value == f.owner }?.label ?: f.owner }),
            Triple("project", stringResource(R.string.inbox_f_project), cat.projects.firstOrNull { it.value == f.project }?.label ?: all),
            Triple("stage", stringResource(R.string.inbox_f_stage), f.stage.ifEmpty { all }),
            Triple("score", stringResource(R.string.inbox_f_score), f.temperature.ifEmpty { all }),
        )
        rows.forEach { (key, label, value) ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onPick(key) }.padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                Text(value, style = CrmText.hint, color = if (value == all) Crm.colors.muted else Crm.colors.brandInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(6.dp))
                androidx.compose.material3.Icon(CrmIcons.ChevronRight, null, tint = Crm.colors.muted)
            }
            Hairline(inset = 20.dp)
        }
        SheetActions(stringResource(R.string.inbox_done), onDismiss, Modifier.padding(16.dp), secondary = stringResource(R.string.inbox_reset), onSecondary = onClear)
    }
}

/** A chat row (web): initials on the brand gradient, name and time, "You: " preview, green unread count, labels. */
@Composable
private fun ConversationRow(c: Conversation, monitor: Boolean, labelColors: Map<String, String>, now: Instant, onOpen: () -> Unit) {
    val col = Crm.colors
    val unread = c.unreadCount > 0
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(brandGradient()), contentAlignment = Alignment.Center) {
            Text(Domain.initials(c.name), style = CrmText.label.copy(fontWeight = FontWeight.SemiBold), color = col.onBrand)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    c.name.ifBlank { c.phone ?: "No name" }, style = CrmText.rowTitle.copy(fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Medium),
                    color = col.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    Domain.ago(com.archstone.connect.data.CrmTime.parse(c.lastMessageAt), now), style = CrmText.caption,
                    color = if (unread) col.waInk else col.muted,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    InboxRules.preview(c, monitor), style = CrmText.hint, color = if (unread) col.body else col.muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                if (unread) {
                    Spacer(Modifier.width(8.dp))
                    val words = "${c.unreadCount} unread"
                    Box(
                        Modifier.defaultMinSize(minWidth = 22.dp, minHeight = 22.dp).clip(CircleShape).background(col.wa)
                            .semantics { contentDescription = words }.padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(c.unreadCount.toString(), style = CrmText.badge, color = Color.White, textAlign = TextAlign.Center) }
                }
            }
            if (c.labels.isNotEmpty()) Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                c.labels.take(3).forEach { Pill(it, Domain.labelTone(labelColors[it])) }
                if (c.labels.size > 3) Pill("+${c.labels.size - 3}", Tone.Slate)
            }
        }
    }
}
