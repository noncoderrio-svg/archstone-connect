package com.archstone.connect.ui.campaign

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.R
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.ui.calls.CallHost
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.BigButton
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
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SecondaryButton
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StageChip
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.queue.CallButton
import com.archstone.connect.ui.queue.CardGap
import com.archstone.connect.ui.queue.MoreLoader
import com.archstone.connect.ui.queue.WorkPage
import com.archstone.connect.ui.queue.dotted
import com.archstone.connect.ui.theme.Crm
import java.time.Instant

data class CampaignActions(
    val back: (() -> Unit)?,
    val openLead: (Long) -> Unit,
    /** Opens the calling session (web: the dialer, where lists are called and uploaded). Null hides the button. */
    val startCalling: (() -> Unit)? = null,
    val setQuery: (String) -> Unit = {},
    val setStage: (String?) -> Unit = {},
    val setResult: (String?) -> Unit = {},
    val setList: (Long?) -> Unit = {},
    val clear: () -> Unit = {},
    val refresh: () -> Unit = {},
    val loadMore: () -> Unit = {},
    val call: (LeadSummary) -> Unit = {},
)

@Composable
fun CampaignLeadsScreen(vm: CampaignLeadsViewModel, back: (() -> Unit)?, openLead: (Long) -> Unit, startCalling: (() -> Unit)?) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val call by vm.calls.state.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.calls.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(ui.error, ui.leads.isNotEmpty()) { if (ui.error != null && ui.leads.isNotEmpty()) snackbar.showSnackbar(ui.error!!) }
    CampaignLeadsContent(
        ui,
        CampaignActions(
            back, openLead, startCalling, vm::setQuery, vm::setStage, vm::setResult, vm::setList, vm::clear, vm::refresh, vm::loadMore, vm::call,
        ),
        callingId = call.checkingLeadId,
    )
    CallHost(vm.calls)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CampaignLeadsContent(ui: CampaignUi, act: CampaignActions, callingId: Long? = null, now: Instant = nowInstant()) {
    val list = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 5 } }
    LaunchedEffect(nearEnd, ui.leads.size) { if (nearEnd) act.loadMore() }

    WorkPage(
        stringResource(R.string.campaign_title), onBack = act.back,
        bottom = act.startCalling?.let { go -> { BigButton(stringResource(R.string.campaign_start_calling), go, Modifier.fillMaxWidth(), icon = CrmIcons.PhoneCall) } },
    ) {
        PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = act.refresh, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp), verticalArrangement = CardGap) {
                item(key = "band") {
                    PageBand(
                        stringResource(R.string.campaign_title),
                        subtitle = if (ui.loading && ui.leads.isEmpty()) null else CampaignRules.subtitle(ui.total),
                        icon = CrmIcons.List,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
                if (ui.lists.isNotEmpty()) item(key = "lists") { ListsRow(ui.lists, ui.list, act.setList) }
                item(key = "search") {
                    SearchField(ui.query, act.setQuery, stringResource(R.string.campaign_search), Modifier.padding(horizontal = 16.dp))
                }
                item(key = "stages") {
                    val tabs = CampaignRules.stageTabs(ui.stageCounts, ui.stage, ui.stages)
                    CrmTabs(
                        tabs.map { (s, n) -> TabItem(s ?: "All", n) },
                        selected = tabs.indexOfFirst { it.first == ui.stage }.coerceAtLeast(0),
                        onSelect = { act.setStage(tabs[it].first) },
                    )
                }
                val results = CampaignRules.resultChips(ui.resultCounts, ui.result)
                if (results.isNotEmpty()) item(key = "results") {
                    ChipRow {
                        results.forEach { (r, n) -> CrmChip(r, ui.result == r, onClick = { act.setResult(r) }, count = n.takeIf { it > 0 }) }
                    }
                }
                when {
                    ui.loading && ui.leads.isEmpty() -> item(key = "loading") { SkeletonCards(5) }
                    ui.error != null && ui.leads.isEmpty() -> item(key = "error") { ErrorState(ui.error, act.refresh) }
                    ui.leads.isEmpty() -> item(key = "empty") {
                        EmptyState(
                            if (ui.filtered) CrmIcons.Search else CrmIcons.List,
                            stringResource(if (ui.filtered) R.string.campaign_empty_filtered_title else R.string.campaign_empty_title),
                            stringResource(if (ui.filtered) R.string.campaign_empty_filtered_line else R.string.campaign_empty_line),
                        ) {
                            if (ui.filtered) SecondaryButton(onClick = act.clear) { Text(stringResource(R.string.campaign_clear)) }
                        }
                    }
                    else -> {
                        items(ui.leads, key = { it.id }) { l ->
                            Box(Modifier.padding(horizontal = 16.dp)) {
                                CampaignCard(l, ui.extras[l.id], now, onOpen = { act.openLead(l.id) }, onCall = { act.call(l) }, busy = callingId == l.id)
                            }
                        }
                        if (ui.loadingMore) item(key = "more") { MoreLoader() }
                        else if (ui.leads.size >= ui.total && ui.total > 20) item(key = "end") {
                            Text(
                                stringResource(R.string.campaign_all_shown, ui.total), style = CrmText.hint, color = Crm.colors.muted,
                                modifier = Modifier.fillMaxWidth().padding(16.dp), textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The calling lists as small cards: how many are still untouched and how many turned interested. Tap = filter. */
@Composable
private fun ListsRow(lists: List<CallListInfo>, chosen: Long?, onPick: (Long?) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(lists, key = { it.id }) { l ->
            val on = l.id == chosen
            CrmCard(Modifier.width(264.dp), onClick = { onPick(l.id) }, tone = if (on) Tone.Brand else null, padding = PaddingValues(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            CampaignRules.listLabel(l), style = CrmText.rowTitle, color = if (on) Crm.colors.brandInk else Crm.colors.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        if (l.paused) Pill(stringResource(R.string.campaign_paused), Tone.Warn)
                    }
                    l.projectName?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.caption, color = Crm.colors.muted, maxLines = 1) }
                    val done = if (l.total > 0) 1f - (l.untouched ?: 0).toFloat() / l.total else 0f
                    ProgressBar(done, Modifier.fillMaxWidth().padding(vertical = 2.dp), t = Tone.Brand, height = 6.dp)
                    Text(
                        stringResource(R.string.campaign_list_counts, l.total, l.untouched ?: 0, l.interested ?: 0),
                        style = CrmText.caption, color = Crm.colors.body, maxLines = 2,
                    )
                }
            }
        }
    }
}

/** One number from a calling list: who, stage and last call result, which list it came from, and a Call button. */
@Composable
private fun CampaignCard(l: LeadSummary, extra: CampaignExtra?, now: Instant, onOpen: () -> Unit, onCall: () -> Unit, busy: Boolean) {
    val c = Crm.colors
    CrmCard(onClick = onOpen, padding = PaddingValues(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(l.name, if (l.temperature != null) Domain.temperatureTone(l.temperature) else Tone.Brand)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(l.name.ifBlank { "No name" }, style = CrmText.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                l.phone?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.muted, maxLines = 1) }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    StageChip(l.stage)
                    if (!l.temperature.isNullOrEmpty()) TemperatureChip(l.temperature)
                    l.lastDisposition?.let { Pill(it, Domain.dispositionTone(it)) }
                }
                // Web phone card: "<result> · <project or No project> · <ago>", the ad campaign, then the calling list.
                Text(
                    dotted(l.projectName ?: "No project", Domain.ago(CrmTime.parse(l.lastActivityAt), now).takeIf { it.isNotEmpty() }),
                    style = CrmText.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                extra?.utmCampaign?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                extra?.callListName?.takeIf { it.isNotBlank() }?.let {
                    Text(stringResource(R.string.campaign_from_list, it), style = CrmText.caption, color = c.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            CallButton(l.name, busy, enabled = !l.doNotContact, onClick = onCall)
        }
    }
}
