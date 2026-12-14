package com.archstone.connect.ui.hot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.calls.CallHost
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.queue.CallButton
import com.archstone.connect.ui.queue.CardGap
import com.archstone.connect.ui.queue.Choice
import com.archstone.connect.ui.queue.ChoiceSheet
import com.archstone.connect.ui.queue.WorkPage
import com.archstone.connect.ui.queue.dotted
import com.archstone.connect.ui.theme.Crm
import java.time.Instant

data class HotLeadsActions(
    val back: (() -> Unit)?,
    val openLead: (Long) -> Unit,
    val setColumn: (String) -> Unit = {},
    val setOwner: (String) -> Unit = {},
    val setProject: (String) -> Unit = {},
    val refresh: () -> Unit = {},
    val call: (HotLead) -> Unit = {},
)

@Composable
fun HotLeadsScreen(vm: HotLeadsViewModel, back: (() -> Unit)?, openLead: (Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val call by vm.calls.state.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.calls.messages.collect { snackbar.showSnackbar(it) } }
    HotLeadsContent(
        ui, vm.canPickOwner,
        HotLeadsActions(back, openLead, vm::setColumn, vm::setOwner, vm::setProject, vm::refresh, vm::call),
        callingId = call.checkingLeadId,
    )
    CallHost(vm.calls)
}

/** The colour of each column's top line (web TONE border-t-*). */
fun columnTone(key: String): Tone = when (key) {
    "New" -> Tone.Brand
    "Not called", "At risk" -> Tone.Danger
    "Awaiting follow-up" -> Tone.Accent
    "Visits" -> Tone.Violet
    "Negotiation" -> Tone.Gold
    "Converted" -> Tone.Ok
    else -> Tone.Slate
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HotLeadsContent(ui: HotLeadsUi, canPickOwner: Boolean, act: HotLeadsActions, callingId: Long? = null, now: Instant = nowInstant()) {
    var picking by remember { mutableStateOf<String?>(null) }
    val everyone = stringResource(R.string.hot_everyone)
    val allProjects = stringResource(R.string.hot_all_projects)

    WorkPage(stringResource(R.string.hot_title), onBack = act.back) {
        PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = act.refresh, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp), verticalArrangement = CardGap) {
                item(key = "band") {
                    PageBand(
                        stringResource(R.string.hot_title),
                        subtitle = stringResource(R.string.hot_subtitle),
                        icon = CrmIcons.Flame, iconTone = Tone.Danger,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
                item(key = "filters") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ChipRow {
                            if (canPickOwner) CrmChip(
                                ui.owners.firstOrNull { it.value == ui.owner }?.label ?: everyone, ui.owner.isNotEmpty(),
                                onClick = { picking = "owner" }, icon = CrmIcons.Users,
                                onRemove = if (ui.owner.isNotEmpty()) ({ act.setOwner("") }) else null,
                            )
                            CrmChip(
                                ui.projects.firstOrNull { it.value == ui.project }?.label ?: allProjects, ui.project.isNotEmpty(),
                                onClick = { picking = "project" }, icon = CrmIcons.Domain,
                                onRemove = if (ui.project.isNotEmpty()) ({ act.setProject("") }) else null,
                            )
                        }
                        ui.board?.let { Text(HotRules.countLine(it), style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 20.dp)) }
                    }
                }
                val board = ui.board
                when {
                    board == null && ui.error != null -> item(key = "error") { ErrorState(ui.error, act.refresh) }
                    board == null -> item(key = "loading") { SkeletonCards(4) }
                    board.total == 0 -> item(key = "empty") {
                        EmptyState(CrmIcons.Flame, stringResource(R.string.hot_empty_title), stringResource(R.string.hot_empty_line), t = Tone.Danger)
                    }
                    else -> {
                        item(key = "tabs") {
                            val cols = board.columns
                            CrmTabs(
                                cols.map { TabItem(it.key, it.leads.size, alert = HotRules.urgent(it.key) && it.leads.isNotEmpty()) },
                                selected = cols.indexOfFirst { it.key == ui.selected?.key }.coerceAtLeast(0),
                                onSelect = { act.setColumn(cols[it].key) },
                            )
                        }
                        val col = ui.selected
                        if (col == null || col.leads.isEmpty()) item(key = "none") {
                            Text(
                                stringResource(R.string.hot_column_none), style = CrmText.hint, color = Crm.colors.muted,
                                modifier = Modifier.fillMaxWidth().padding(24.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        } else items(col.leads, key = { it.id }) { l ->
                            Box(Modifier.padding(horizontal = 16.dp)) {
                                HotCard(l, col.key, now, onOpen = { act.openLead(l.id) }, onCall = { act.call(l) }, busy = callingId == l.id)
                            }
                        }
                    }
                }
            }
        }
    }

    when (picking) {
        "owner" -> ChoiceSheet(stringResource(R.string.hot_owner), listOf(Choice("", everyone)) + ui.owners, ui.owner, act.setOwner) { picking = null }
        "project" -> ChoiceSheet(stringResource(R.string.hot_project), listOf(Choice("", allProjects)) + ui.projects, ui.project, act.setProject) { picking = null }
    }
}

/** One hot lead: name and score, why it is in this column, owner and project, and when it was last touched. */
@Composable
private fun HotCard(l: HotLead, column: String, now: Instant, onOpen: () -> Unit, onCall: () -> Unit, busy: Boolean) {
    val c = Crm.colors
    val urgent = HotRules.urgent(column)
    CrmCard(onClick = onOpen, tone = columnTone(column), padding = PaddingValues(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(l.name.ifBlank { "No name" }, style = CrmText.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    l.score?.let {
                        Spacer(Modifier.width(8.dp))
                        Text(it.toString(), style = CrmText.count.copy(fontWeight = FontWeight.SemiBold), color = c.brandInk)
                    }
                }
                Text(
                    l.why, style = CrmText.hint.copy(fontWeight = if (urgent) FontWeight.Medium else FontWeight.Normal),
                    color = if (urgent) c.dangerInk else c.muted,
                )
                Text(dotted(l.ownerName ?: "No owner", l.projectName), style = CrmText.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(HotRules.whenLine(l, now), style = CrmText.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (l.setByPerson || l.keptFromEarlier) Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (l.setByPerson) Pill(stringResource(R.string.hot_set_by_person), Tone.Warn)
                    if (l.keptFromEarlier) Pill(stringResource(R.string.hot_kept_earlier), Tone.Slate)
                }
            }
            CallButton(l.name, busy, enabled = !l.doNotContact, onClick = onCall)
        }
    }
}
