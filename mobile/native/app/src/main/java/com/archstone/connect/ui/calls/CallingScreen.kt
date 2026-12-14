package com.archstone.connect.ui.calls

import com.archstone.connect.ui.design.SecondaryButton
import com.archstone.connect.ui.design.nowInstant
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.DialerList
import com.archstone.connect.data.DialerNext
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StageChip
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

data class SessionUi(
    val loading: Boolean = true,
    val next: DialerNext? = null,
    val lists: List<DialerList> = emptyList(),
    val listId: Long? = null,
    val error: String? = null,
)

/** The web Dialer's session: next lead → call → save result → next. */
class CallingViewModel(private val graph: AppGraph, val session: Session) : ViewModel() {
    private val _ui = MutableStateFlow(SessionUi())
    val ui: StateFlow<SessionUi> = _ui.asStateFlow()

    val calls = CallController(graph, viewModelScope, onSaved = { loadNext() }, idleMode = "leave")

    init {
        loadNext()
        viewModelScope.launch { call { graph.client.api.dialerLists() }.onSuccess { r -> _ui.update { it.copy(lists = r.lists.filter { l -> !l.paused }) } } }
        viewModelScope.launch {
            graph.live.topics.about("leads").collect {
                // Only refresh when nothing is in progress: a lead must not change under someone's thumb.
                if (calls.state.value.result == null && calls.state.value.checkingLeadId == null && _ui.value.next?.lead == null) loadNext()
            }
        }
    }

    fun pickList(id: Long?) { _ui.update { it.copy(listId = id) }; loadNext() }

    fun loadNext(skip: Long? = null) {
        _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val q = buildMap {
                _ui.value.listId?.let { put("list", it.toString()) }
                skip?.let { put("skip", it.toString()) }
            }
            call { graph.client.api.dialerNext(q) }
                .onSuccess { n ->
                    _ui.update { it.copy(loading = false, next = n, error = null) }
                    // The last call's result was never saved: open straight in the result step.
                    val l = n.lead
                    if (n.pending && l != null) calls.openResult(l.id, l.name, dialer = true)
                }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, error = e.message) }
                }
        }
    }

    fun callNow() {
        val l = _ui.value.next?.lead ?: return
        calls.call(CallTarget(l.id, l.name, l.phone, l.phoneMasked, l.doNotContact), dialer = true)
    }

    fun skip() { _ui.value.next?.lead?.let { loadNext(skip = it.id) } }
}

@Composable
fun CallingScreen(vm: CallingViewModel, onOpenLead: (Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val callUi by vm.calls.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().background(Crm.colors.bg).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Calling", style = CrmText.pageTitle, color = Crm.colors.ink)
                val n = ui.next
                Text(
                    if (n == null) "Next lead, call, save the result, next." else "${n.callsToday} calls today · ${n.remaining} waiting",
                    style = CrmText.hint, color = Crm.colors.muted,
                )
            }
        }
        if (ui.lists.isNotEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                CrmChip("My queue", ui.listId == null, onClick = { vm.pickList(null) })
            }
            items(ui.lists, key = { it.id }) { l ->
                CrmChip(l.name, ui.listId == l.id, onClick = { vm.pickList(l.id) }, count = l.waiting.takeIf { it > 0 })
            }
        }
        PullToRefreshBox(isRefreshing = ui.loading && ui.next?.lead != null, onRefresh = { vm.loadNext() }, modifier = Modifier.fillMaxSize()) {
            val next = ui.next
            when {
                ui.loading && next?.lead == null -> SkeletonCards(2)
                ui.error != null && next == null -> ErrorState(ui.error!!, { vm.loadNext() })
                next?.lead == null -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    EmptyState(Icons.Outlined.Celebration, "Queue clear",
                        if ((next?.callsToday ?: 0) > 0) "You made ${next?.callsToday} calls today. New leads and due follow-ups will show up here." else "No one to call right now. New leads and due follow-ups will show up here.") {
                        SecondaryButton(onClick = { vm.loadNext() }) { Text("Check again") }
                    }
                }
                else -> AnimatedContent(next, transitionSpec = { (slideInHorizontally { it / 3 } + fadeIn()) togetherWith fadeOut() }, label = "next") { n ->
                    LeadUp(n, busy = callUi.checkingLeadId != null, viewOnly = vm.session.viewOnly, onCall = vm::callNow, onSkip = vm::skip, onOpen = { n.lead?.id?.let(onOpenLead) })
                }
            }
        }
    }
    CallHost(vm.calls)
}

@Composable
private fun LeadUp(n: DialerNext, busy: Boolean, viewOnly: Boolean, onCall: () -> Unit, onSkip: () -> Unit, onOpen: () -> Unit) {
    val l = n.lead ?: return
    val c = Crm.colors
    var script by rememberSaveable(l.id) { mutableStateOf(false) }
    val canDial = Domain.dialable(l.phone, l.phoneMasked) && !l.doNotContact
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CrmCard(padding = PaddingValues(20.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                n.why?.let { Pill(it, if (it.contains("Hot")) Domain.Tone.Danger else Domain.Tone.Brand) }
                Avatar(l.name, if (l.temperature != null) Domain.temperatureTone(l.temperature) else Domain.Tone.Brand, 72.dp)
                Text(l.name.ifBlank { "No name" }, style = CrmText.pageTitle, color = c.ink)
                l.phone?.let { Text(it, style = CrmText.cardTitle, color = c.body) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StageChip(l.stage)
                    if (!l.temperature.isNullOrEmpty()) TemperatureChip(l.temperature)
                }
                val facts = listOfNotNull(n.project?.name, l.configuration, Domain.lakhs(l.budgetLakhs), l.source).joinToString(" · ")
                if (facts.isNotEmpty()) Text(facts, style = CrmText.hint, color = c.muted)
            }
        }
        n.last?.let { last ->
            CrmCard {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Outlined.History, null, tint = c.muted)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("Last: ${last.title}", style = CrmText.rowTitle, color = c.ink)
                        last.body?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body, maxLines = 4) }
                        Text(Domain.ago(CrmTime.parse(last.createdAt), nowInstant()), style = CrmText.caption, color = c.muted)
                    }
                }
            }
        }
        if (!viewOnly) {
            BigButton(if (busy) "Checking…" else "Call ${l.name.substringBefore(' ')}", onCall, enabled = canDial && !busy, loading = busy, icon = Icons.Outlined.Call)
            if (!canDial) Text(if (l.doNotContact) "Marked do not contact." else "The number is hidden for your role.",
                style = CrmText.hint, color = c.muted, modifier = Modifier.fillMaxWidth())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton(onClick = onSkip, modifier = Modifier.weight(1f).heightIn(min = 52.dp), shape = CrmShape.bigButton) {
                Icon(Icons.Outlined.SkipNext, null); Spacer(Modifier.width(6.dp)); Text("Skip")
            }
            SecondaryButton(onClick = onOpen, modifier = Modifier.weight(1f).heightIn(min = 52.dp), shape = CrmShape.bigButton) {
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, null); Spacer(Modifier.width(6.dp)); Text("Open lead")
            }
        }
        val p = n.project
        if (p != null && (!p.callScript.isNullOrBlank() || !p.objections.isNullOrBlank())) {
            CrmCard(onClick = { script = !script }) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Call script · ${p.name}", style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
                        Icon(if (script) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = c.muted)
                    }
                    if (script) {
                        p.callScript?.takeIf { it.isNotBlank() }?.let { Spacer(Modifier.height(8.dp)); Text(it, style = CrmText.body, color = c.body) }
                        p.objections?.takeIf { it.isNotBlank() }?.let {
                            Spacer(Modifier.height(10.dp))
                            Text("Objections", style = CrmText.button, color = c.ink)
                            Text(it, style = CrmText.body, color = c.body)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
