package com.archstone.connect.ui.calls

import com.archstone.connect.ui.design.FitText
import com.archstone.connect.ui.design.SecondaryButton
import com.archstone.connect.ui.design.nowInstant
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.DialerList
import com.archstone.connect.data.DialerNext
import com.archstone.connect.data.Domain
import com.archstone.connect.data.LeadFull
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.CountUpText
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.Motion
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StageChip
import com.archstone.connect.ui.design.TagRow
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.design.capScale
import com.archstone.connect.ui.design.reducedMotion
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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

/**
 * One lead at a time. The counts and lists are at the top, who to call and why fill the middle, and the call button is
 * pinned at the bottom in thumb reach. [showTitle] is false where the page already has its own "Calling" bar.
 */
@Composable
fun CallingScreen(vm: CallingViewModel, onOpenLead: (Long) -> Unit, showTitle: Boolean = true) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val callUi by vm.calls.state.collectAsStateWithLifecycle()
    val c = Crm.colors
    val still = reducedMotion()
    // The bar keeps clear of the phone's own buttons: over the tab bar there is nothing to add, on a full page there is.
    val view = LocalView.current
    var below by remember { mutableIntStateOf(Int.MAX_VALUE) }
    val density = LocalDensity.current
    val inset = with(density) { (WindowInsets.navigationBars.getBottom(this) - below).coerceAtLeast(0).toDp() }
    Column(
        Modifier.fillMaxSize().background(c.bg)
            .onGloballyPositioned { below = (view.rootView.height - it.boundsInWindow().bottom).toInt().coerceAtLeast(0) }
            .then(if (showTitle) Modifier.statusBarsPadding() else Modifier),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            val n = ui.next
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                if (showTitle) Text("Calling", style = CrmText.pageTitle, color = c.ink)
                Text("Next lead, call, save the result, next.", style = CrmText.hint, color = c.muted)
            }
            if (n != null) {
                Count(n.callsToday, "calls today")
                Spacer(Modifier.width(18.dp))
                Count(n.remaining, "waiting")
            }
        }
        if (ui.lists.isNotEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                CrmChip("My queue", ui.listId == null, onClick = { vm.pickList(null) })
            }
            items(ui.lists, key = { it.id }) { l ->
                CrmChip(l.name, ui.listId == l.id, onClick = { vm.pickList(l.id) }, count = l.waiting.takeIf { it > 0 })
            }
        }
        PullToRefreshBox(isRefreshing = ui.loading && ui.next?.lead != null, onRefresh = { vm.loadNext() }, modifier = Modifier.weight(1f).fillMaxWidth()) {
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
                else -> AnimatedContent(
                    next,
                    transitionSpec = {
                        if (still) EnterTransition.None togetherWith ExitTransition.None
                        else (slideInHorizontally(tween(Motion.slow, easing = Motion.out)) { it / 6 } + fadeIn(tween(Motion.slow, easing = Motion.out))) togetherWith
                            fadeOut(tween(Motion.fast, easing = Motion.out))
                    },
                    // Only a different lead slides in; a refresh of the same one just updates.
                    contentKey = { it.lead?.id },
                    label = "next",
                ) { n -> LeadUp(n) }
            }
        }
        ui.next?.lead?.let { l ->
            CallBar(l, busy = callUi.checkingLeadId != null, viewOnly = vm.session.viewOnly, bottom = inset, onCall = vm::callNow, onSkip = vm::skip, onOpen = { onOpenLead(l.id) })
        }
    }
    CallHost(vm.calls)
}

/** A large figure over its quiet label. */
@Composable
private fun Count(value: Int, label: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.End) {
        CountUpText(value.toString(), capScale(CrmText.statValue.copy(fontSize = 24.sp, lineHeight = 28.sp), 1.15f), Crm.colors.ink)
        Text(label, style = capScale(CrmText.caption, 1.15f), color = Crm.colors.muted, maxLines = 1)
    }
}

/** Skip and Open lead, quiet, over the one big button. When the call can't be made, a line says why. */
@Composable
private fun CallBar(l: LeadFull, busy: Boolean, viewOnly: Boolean, bottom: Dp, onCall: () -> Unit, onSkip: () -> Unit, onOpen: () -> Unit) {
    val c = Crm.colors
    val canDial = Domain.dialable(l.phone, l.phoneMasked) && !l.doNotContact
    Column(Modifier.fillMaxWidth().background(c.surface)) {
        Hairline()
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp + bottom), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton(onClick = onSkip, modifier = Modifier.weight(1f), shape = CrmShape.bigButton) {
                    Icon(Icons.Outlined.SkipNext, null); Spacer(Modifier.width(6.dp)); FitText("Skip")
                }
                SecondaryButton(onClick = onOpen, modifier = Modifier.weight(1f), shape = CrmShape.bigButton) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null); Spacer(Modifier.width(6.dp)); FitText("Open lead")
                }
            }
            if (!viewOnly) {
                if (!canDial) Text(if (l.doNotContact) "Marked do not contact." else "The number is hidden for your role.",
                    style = CrmText.hint, color = c.muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                BigButton(if (busy) "Checking…" else "Call ${l.name.substringBefore(' ')}", onCall, Modifier.heightIn(min = 60.dp), enabled = canDial && !busy, loading = busy, icon = Icons.Outlined.Call)
            }
        }
    }
}

@Composable
private fun LeadUp(n: DialerNext) {
    val l = n.lead ?: return
    val c = Crm.colors
    var script by rememberSaveable(l.id) { mutableStateOf(true) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Who, and why now.
        CrmCard(padding = PaddingValues(horizontal = 20.dp, vertical = 22.dp), shape = CrmShape.band) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                n.why?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.label, color = c.brandInk, textAlign = TextAlign.Center) }
                Avatar(l.name, Domain.Tone.Slate, 72.dp)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(l.name.ifBlank { "No name" }, style = CrmText.hero, color = c.ink, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    l.phone?.takeIf { it.isNotBlank() }?.let { Text(Domain.prettyPhone(it), style = CrmText.barTitle.copy(fontFeatureSettings = "tnum"), color = c.body, textAlign = TextAlign.Center) }
                }
                Chips(l)
            }
        }
        // What they want.
        val facts = listOfNotNull(
            Domain.lakhs(l.budgetLakhs)?.let { "Budget" to it },
            l.configuration?.takeIf { it.isNotBlank() }?.let { "Home type" to it },
            n.project?.name?.takeIf { it.isNotBlank() }?.let { "Project" to it },
            l.preferredLocation?.takeIf { it.isNotBlank() }?.let { "Location" to it },
            l.timeline?.takeIf { it.isNotBlank() }?.let { "Timeline" to it },
            l.lastDisposition?.takeIf { it.isNotBlank() }?.let { "Last result" to it },
            l.source?.takeIf { it.isNotBlank() }?.let { "Source" to it },
            l.ownerName?.takeIf { it.isNotBlank() }?.let { "Owner" to it },
        )
        if (facts.isNotEmpty() || l.labels.isNotEmpty()) CrmCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                facts.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        pair.forEach { (label, value) -> Fact(label, value, Modifier.weight(1f)) }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                if (l.labels.isNotEmpty()) TagRow(l.labels, null)
            }
        }
        // What was said last.
        val last = n.last
        val notes = l.notes?.takeIf { it.isNotBlank() }
        if (last != null || notes != null) CrmCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (last != null) Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Last: ${last.title}", style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Text(Domain.ago(CrmTime.parse(last.createdAt), nowInstant()), style = CrmText.caption, color = c.muted)
                    }
                    last.body?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.body, color = c.body, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                }
                if (last != null && notes != null) Hairline()
                if (notes != null) Fact("Notes", notes, lines = 4)
            }
        }
        val p = n.project
        if (p != null && (!p.callScript.isNullOrBlank() || !p.objections.isNullOrBlank())) {
            CrmCard(onClick = { script = !script }) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Call script · ${p.name}", style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
                        Icon(if (script) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (script) "Hide the script" else "Show the script", tint = c.muted)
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
        Spacer(Modifier.height(8.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(l: LeadFull) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        StageChip(l.stage)
        if (!l.temperature.isNullOrEmpty()) TemperatureChip(l.temperature, score = l.score)
    }
}

/** A quiet label over what the person needs to read. */
@Composable
private fun Fact(label: String, value: String, modifier: Modifier = Modifier, lines: Int = 2) {
    Column(modifier) {
        Text(label, style = CrmText.caption, color = Crm.colors.muted)
        Text(value, style = CrmText.body.copy(fontWeight = FontWeight.Medium), color = Crm.colors.ink, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}
