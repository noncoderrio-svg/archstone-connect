@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.admin.ai

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.ai.AiLogic.AuditTab
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ChartPoint
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ColumnChart
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InfoRow
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.MoreLink
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * AI Audit (web /ai-audit, AiAudit.tsx), native: a read-only record of what the AI assistant was asked, looked up,
 * changed, what failed and what it cost. Tables become card lists; every list has the web's filters, "Load more" and a
 * CSV export that is shared or saved through the phone. Admins only; the server checks every request.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiAuditScreen(graph: AppGraph, onBack: () -> Unit, session: Session, onOpenCenter: (() -> Unit)? = null) {
    val m: AiAuditModel = viewModel { AiAuditModel(graph) }
    var tabKey by rememberSaveable { mutableStateOf(AuditTab.Chats.key) }
    val tab = AuditTab.entries.first { it.key == tabKey }
    var openChat by rememberSaveable { mutableStateOf<Long?>(null) }
    val isAdmin = session.user.role == "admin"

    openChat?.let { id ->
        BackHandler { openChat = null }
        ChatTranscript(m, id) { openChat = null }
        return
    }

    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("AI Audit", subtitle = "Phone numbers, emails and ID numbers are hidden", onBack = onBack)
            when {
                !session.on("ai") -> EmptyState(CrmIcons.ScrollText, "AI is switched off", "Switch on the AI part in Settings → Features to see AI records.")
                !isAdmin -> Box(Modifier.padding(16.dp)) { Notice(AiAdminApi.ONLY_ADMINS) }
                else -> {
                    LaunchedEffect(tab) { m.ensure(tab) }
                    CrmTabs(
                        AuditTab.entries.map { t -> TabItem(t.label, count = m.lists[t]?.takeIf { it.loaded && t == tab }?.total) },
                        AuditTab.entries.indexOf(tab), { tabKey = AuditTab.entries[it].key },
                    )
                    Box(Modifier.weight(1f)) {
                        when (tab) {
                            AuditTab.Cost -> CostView(m)
                            AuditTab.Keep -> KeepView(m, onOpenCenter)
                            else -> ListView(m, tab) { id -> openChat = id }
                        }
                    }
                }
            }
        }
    }
}

// ---------- Lists ----------

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ListView(m: AiAuditModel, tab: AuditTab, onOpenChat: (Long) -> Unit) {
    val spec = AiLogic.SPECS.getValue(tab)
    val l = m.list(tab)
    val f = l.filters
    var search by remember(tab) { mutableStateOf(f.q) }
    var picking by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(search) {
        if (search != f.q) { delay(450); m.setFilters(tab, m.list(tab).filters.copy(q = search)) }
    }
    val forbidden = l.error?.status == 403
    PullToRefreshBox(isRefreshing = l.loading && l.rows.isNotEmpty(), onRefresh = { m.refresh(tab) }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchField(search, { search = it }, "Search", Modifier.padding(horizontal = 16.dp), onSearch = { m.setFilters(tab, f.copy(q = search)) })
                    ChipRow {
                        FilterChip("Date", AiLogic.DATE_PRESETS.firstOrNull { it.first == f.date }?.second ?: "All time", f.date.isNotEmpty(), CrmIcons.CalendarDays) { picking = "date" }
                        FilterChip("Person", m.people.firstOrNull { it.first == f.user }?.second, f.user.isNotEmpty(), CrmIcons.UserRound) { picking = "user" }
                        when (tab) {
                            AuditTab.Chats -> FilterChip("Spoken or typed", AiLogic.CHANNELS.label(f.channel), f.channel.isNotEmpty(), CrmIcons.Mic) { picking = "channel" }
                            AuditTab.Tools -> {
                                FilterChip("Tool", m.toolOptions.label(f.tool), f.tool.isNotEmpty(), CrmIcons.Wrench) { picking = "tool" }
                                FilterChip("Status", AiLogic.TOOL_STATUSES.label(f.status), f.status.isNotEmpty(), CrmIcons.CircleDot) { picking = "status" }
                            }
                            AuditTab.Failures -> FilterChip("Kind", AiLogic.FAILURE_KINDS.label(f.kind), f.kind.isNotEmpty(), CrmIcons.CircleAlert) { picking = "kind" }
                            AuditTab.Approvals -> FilterChip("Status", AiLogic.APPROVAL_STATUSES.label(f.status), f.status.isNotEmpty(), CrmIcons.CircleDot) { picking = "status" }
                            else -> {}
                        }
                        if (f.activeCount(spec.extra) > 0) CrmChip("Clear", false, { search = ""; m.setFilters(tab, AiLogic.Filters()) }, icon = CrmIcons.X)
                    }
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (l.loaded && !forbidden) "Showing ${AiLogic.count(l.rows.size.toDouble())} of ${AiLogic.count(l.total.toDouble())} ${spec.noun}" else " ",
                            style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f),
                        )
                        ExportButton(m, spec.view, m.query(tab))
                    }
                }
            }
            when {
                forbidden -> item { Box(Modifier.padding(horizontal = 16.dp)) { Notice(AiAdminApi.ONLY_ADMINS) } }
                l.error != null && l.rows.isEmpty() -> item { Box(Modifier.padding(horizontal = 16.dp)) { ErrorNote(l.error.message, onRetry = { m.refresh(tab) }) } }
                l.rows.isEmpty() && (l.loading || !l.loaded) -> item { SkeletonCards(4) }
                l.rows.isEmpty() -> item {
                    EmptyState(CrmIcons.Search, "Nothing here", if (f.activeCount(spec.extra) > 0) "Nothing matches these filters." else "Nothing has been recorded yet.")
                }
                else -> {
                    rows(tab, l.rows, onOpenChat)
                    if (l.rows.size < l.total) item(key = "more") {
                        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                            CrmButton("Load more (${AiLogic.count((l.total - l.rows.size).toDouble())} left)", { m.more(tab) }, loading = l.loading, icon = CrmIcons.ArrowDown)
                        }
                    }
                }
            }
        }
    }
    when (picking) {
        "date" -> PickSheet("Date", AiLogic.DATE_PRESETS, f.date, { m.setFilters(tab, f.copy(date = it)) }, { picking = null }, clearLabel = "All time", icon = CrmIcons.CalendarDays)
        "user" -> PickSheet("Person", m.people, f.user, { m.setFilters(tab, f.copy(user = it)) }, { picking = null }, icon = CrmIcons.UserRound)
        "channel" -> PickSheet("Spoken or typed", AiLogic.CHANNELS, f.channel, { m.setFilters(tab, f.copy(channel = it)) }, { picking = null })
        "tool" -> PickSheet("Tool", m.toolOptions, f.tool, { m.setFilters(tab, f.copy(tool = it)) }, { picking = null }, icon = CrmIcons.Wrench)
        "status" -> PickSheet("Status", if (tab == AuditTab.Tools) AiLogic.TOOL_STATUSES else AiLogic.APPROVAL_STATUSES, f.status, { m.setFilters(tab, f.copy(status = it)) }, { picking = null })
        "kind" -> PickSheet("Kind", AiLogic.FAILURE_KINDS, f.kind, { m.setFilters(tab, f.copy(kind = it)) }, { picking = null })
    }
}

private fun List<Pair<String, String>>.label(v: String): String? = if (v.isEmpty()) null else firstOrNull { it.first == v }?.second ?: v

@Composable
private fun FilterChip(label: String, value: String?, active: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    CrmChip(if (active && value != null) "$label: $value" else label, active, onClick, icon = icon)
}

private fun LazyListScope.rows(tab: AuditTab, rows: List<JsonObject>, onOpenChat: (Long) -> Unit) {
    items(rows, key = { r -> if (tab == AuditTab.Failures) "${r.str("kind")}-${r.str("id")}" else r.str("id").ifEmpty { r.hashCode().toString() } }) { r ->
        Box(Modifier.padding(horizontal = 16.dp)) {
            when (tab) {
                AuditTab.Chats -> ChatRow(r) { r.long("id")?.let(onOpenChat) }
                AuditTab.Tools -> ToolRow(r, onOpenChat)
                AuditTab.Failures -> FailureRow(r)
                AuditTab.Approvals -> ApprovalRow(r)
                AuditTab.Changes -> ChangeRow(r)
                else -> {}
            }
        }
    }
}

/** A label and its value, side by side, inside a record card. */
@Composable
private fun Field(label: String, value: String?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = CrmText.caption, color = Crm.colors.muted, modifier = Modifier.width(112.dp))
        Text(value?.takeIf { it.isNotBlank() } ?: "—", style = CrmText.label, color = Crm.colors.body, modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatRow(r: JsonObject, onOpen: () -> Unit) {
    val c = Crm.colors
    CrmCard(onClick = onOpen) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.str("title").ifBlank { "Untitled chat" }, style = CrmText.rowTitle, color = c.ink, maxLines = 2)
                    Text("${r.str("user_name").ifBlank { "—" }} · started ${friendly(r.s("created_at"))}", style = CrmText.caption, color = c.muted)
                }
                Text(AiLogic.usd(r.d("cost_usd")), style = CrmText.label.copy(fontWeight = FontWeight.Bold), color = c.ink)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill("${AiLogic.count(r.d("questions"))} questions", Tone.Brand)
                if (r.num("voice_questions") > 0) Pill("${AiLogic.count(r.d("voice_questions"))} spoken", Tone.Violet, icon = CrmIcons.Mic)
                Pill("${AiLogic.count(r.d("tool_calls"))} look-ups", Tone.Accent)
                r.s("providers")?.takeIf { it.isNotBlank() }?.let { Pill(it, Tone.Slate, icon = CrmIcons.Bot) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Last activity ${friendly(r.s("updated_at"))}", style = CrmText.caption, color = c.muted, modifier = Modifier.weight(1f))
                Text("Open chat", style = CrmText.label, color = c.brandInk)
                Icon(CrmIcons.ChevronRight, null, tint = c.brandInk, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolRow(r: JsonObject, onOpenChat: (Long) -> Unit) {
    val c = Crm.colors
    val chatId = r.long("conversation_id")
    CrmCard(onClick = chatId?.let { { onOpenChat(it) } }) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.str("tool"), style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
                if (r.str("kind") == "change") Pill("change", Tone.Warn) else Pill("look-up", Tone.Slate)
                Spacer(Modifier.width(6.dp))
                StatusPill(r.s("status"))
            }
            Text("${friendly(r.s("created_at"))} · ${r.str("user_name").ifBlank { "—" }}", style = CrmText.caption, color = c.muted)
            val args = r["args"]?.let { if (it is kotlinx.serialization.json.JsonPrimitive) it.content else it.toString() } ?: "{}"
            FieldTitle("Details asked for")
            CodeText(args)
            Field("Rows", r.long("result_rows")?.toString())
            Field("Time", r.d("duration_ms")?.let { "${AiLogic.count(it)} ms" })
            r.s("error")?.takeIf { it.isNotBlank() }?.let { Field("Problem", it) }
            Field("Chat", chatId?.let { "#$it — tap to open" })
        }
    }
}

@Composable
private fun FailureRow(r: JsonObject) {
    val c = Crm.colors
    CrmCard(tone = Tone.Danger) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(AiLogic.FAILURE_KINDS.label(r.str("kind")) ?: r.str("kind"), Tone.Danger)
                Spacer(Modifier.width(8.dp))
                Text(friendly(r.s("created_at")), style = CrmText.caption, color = c.muted, modifier = Modifier.weight(1f))
            }
            Text(r.str("what").ifBlank { "—" }, style = CrmText.rowTitle, color = c.ink)
            Field("Person", r.s("user_name"))
            Field("Problem", r.s("error"))
        }
    }
}

@Composable
private fun ApprovalRow(r: JsonObject) {
    val c = Crm.colors
    CrmCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.str("tool"), style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
                if (r.str("risk") == "high") Pill("high risk", Tone.Danger) else Pill(r.s("risk") ?: "normal", Tone.Slate)
                Spacer(Modifier.width(6.dp))
                StatusPill(r.s("status"))
            }
            r.s("summary")?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body) }
            Field("Asked", friendly(r.s("created_at")))
            Field("Asked by", r.s("requester_name"))
            Field("Records", r.long("record_count")?.toString())
            Field("Decided by", listOfNotNull(r.s("decided_by_name"), r.s("decided_via")?.takeIf { it.isNotBlank() }?.let { "($it)" }).joinToString(" "))
            Field("Approved by", r.s("approved_by_name"))
            Field("Reason", r.s("reason"))
            Field("Outcome", r.s("outcome"))
            Field("Expires", friendly(r.s("expires_at")))
        }
    }
}

@Composable
private fun ChangeRow(r: JsonObject) {
    val c = Crm.colors
    CrmCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${r.s("actor_name") ?: "The system"} ${AiLogic.actionSentence(r.str("action"))}", style = CrmText.rowTitle, color = c.ink)
            Text(friendly(r.s("created_at")), style = CrmText.caption, color = c.muted)
            r.s("detail")?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body) }
            Field("From", r.s("ip"))
            Field("Action", r.s("action"))
        }
    }
}

// ---------- One chat, opened ----------

@Composable
private fun ChatTranscript(m: AiAuditModel, id: Long, onClose: () -> Unit) {
    LaunchedEffect(id) { m.openChat(id) }
    val data = m.chat
    val conv = data?.o("conversation") ?: JsonObject(emptyMap())
    val c = Crm.colors
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Chat #$id" + (conv.s("user_name")?.let { ", $it" } ?: ""), subtitle = "Opening a chat is recorded", onBack = onClose)
            when {
                m.chatError != null -> Box(Modifier.padding(16.dp)) {
                    if (m.chatError?.status == 403) Notice(AiAdminApi.ONLY_ADMINS) else ErrorNote(m.chatError?.message ?: "", onRetry = { m.openChat(id) })
                }
                data == null -> SkeletonCards(4)
                else -> {
                    val messages = data.a("messages")
                    val tools = data.a("tool_calls")
                    val usage = data.a("usage")
                    val actions = data.a("actions")
                    val cost = usage.sumOf { it.num("cost_usd") }
                    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            TileGrid(listOf(
                                "Started" to friendly(conv.s("created_at")), "Last activity" to friendly(conv.s("updated_at")),
                                "Cost" to AiLogic.usd(cost), "Questions" to AiLogic.count(messages.count { it.str("role") == "user" }.toDouble()),
                            ))
                        }
                        item { FieldTitle("Words") }
                        if (messages.isEmpty()) item { Muted("No words kept for this chat.") }
                        items(messages.size) { i -> Bubble(messages[i]) }
                        if (tools.isNotEmpty()) item {
                            SectionCard("Look-ups and changes", icon = CrmIcons.Wrench, count = tools.size) {
                                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                                    tools.forEachIndexed { i, t ->
                                        if (i > 0) Hairline()
                                        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(t.str("tool"), style = CrmText.label.copy(fontWeight = FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
                                                StatusPill(t.s("status"))
                                            }
                                            Muted(friendly(t.s("created_at")))
                                            CodeText(t["args"]?.let { if (it is kotlinx.serialization.json.JsonPrimitive) it.content else it.toString() } ?: "{}")
                                            t.s("error")?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.caption, color = c.dangerInk) }
                                        }
                                    }
                                }
                            }
                        }
                        if (actions.isNotEmpty()) item {
                            SectionCard("Change cards", icon = CrmIcons.ShieldCheck, iconTone = Tone.Warn, count = actions.size) {
                                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                                    actions.forEachIndexed { i, a ->
                                        if (i > 0) Hairline()
                                        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("Card #${a.str("id")} · ${a.str("tool")}", style = CrmText.label.copy(fontWeight = FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
                                                StatusPill(a.s("status"))
                                            }
                                            a.s("decided_via")?.takeIf { it.isNotBlank() }?.let { Muted("by $it") }
                                            a.s("outcome")?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body) }
                                        }
                                    }
                                }
                            }
                        }
                        if (usage.isNotEmpty()) item {
                            SectionCard("AI calls", icon = CrmIcons.Bot, count = usage.size, hint = "Total ${AiLogic.usd(cost)}") {
                                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                                    usage.forEachIndexed { i, u ->
                                        if (i > 0) Hairline()
                                        val what = (u.s("model") ?: u.s("provider") ?: "AI") + (if (u.str("purpose") == "voice_stt") " · speech to text" else "") +
                                            (if (u.has("ok") && !u.bool("ok")) " · failed" else "")
                                        SplitRow(what, AiLogic.usd(u.d("cost_usd")), sub = friendly(u.s("created_at")))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Bubble(msg: JsonObject) {
    val c = Crm.colors
    val user = msg.str("role") == "user"
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier.fillMaxWidth(0.88f)
                .then(if (user) Modifier.background(c.brandSoft, CrmShape.card) else Modifier.background(c.surface, CrmShape.card).border(1.dp, c.line, CrmShape.card))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${if (user) "Person" else "Assistant"} · ${friendly(msg.s("created_at"))}", style = CrmText.caption, color = c.muted, modifier = Modifier.weight(1f, fill = false))
                if (msg.str("via") == "voice") { Spacer(Modifier.width(6.dp)); Pill("voice" + (msg.s("lang")?.let { " $it" } ?: ""), Tone.Violet, icon = CrmIcons.Mic) }
            }
            Text(msg.str("text"), style = CrmText.body, color = c.ink)
        }
    }
}

// ---------- Cost ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CostView(m: AiAuditModel) {
    val data = m.cost
    val err = m.costError
    PullToRefreshBox(isRefreshing = false, onRefresh = { m.loadCost() }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FieldTitle("Period")
                    Segmented(AiLogic.COST_PERIODS.map { SegmentOption(it.first, it.second) }, m.costDays, { m.setDays(it) })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Muted("Estimates in US dollars, from the prices in AI Command Center.", Modifier.weight(1f))
                        ExportButton(m, "cost", listOf("days" to m.costDays))
                    }
                }
            }
            when {
                err?.status == 403 -> item { Notice(AiAdminApi.ONLY_ADMINS) }
                err != null && data == null -> item { ErrorNote(err.message, onRetry = { m.loadCost() }) }
                data == null -> item { SkeletonCards(3) }
                else -> {
                    val split = data.o("split")
                    item {
                        SectionCard("Where the money goes", icon = CrmIcons.CircleDollarSign, iconTone = Tone.Ok) {
                            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("llm" to "AI answers", "stt" to "Speech to text", "tts" to "Read aloud").forEach { (k, label) ->
                                    val s = split.o(k)
                                    val line = if (k == "tts") s.s("note") ?: "Read aloud on the device, free"
                                    else "${AiLogic.count(s.d("calls"))} calls · ${AiLogic.count(s.num("input_tokens") + s.num("output_tokens"))} tokens"
                                    MiniTile(label, AiLogic.usd(s.d("cost_usd")), Modifier.fillMaxWidth(), line)
                                }
                            }
                        }
                    }
                    val byMonth = data.a("by_month")
                    item {
                        CostTable("By month", byMonth, chart = true) { r -> Triple(r.str("month"), null, r) }
                    }
                    item { CostTable("Per person per month", data.a("by_user_month")) { r -> Triple(r.str("user_name").ifBlank { "—" }, r.str("month"), r) } }
                    item { CostTable("Per person per day", data.a("by_user_day")) { r -> Triple(r.str("user_name").ifBlank { "—" }, r.str("day"), r) } }
                }
            }
        }
    }
}

/** A cost table as cards: title, calls, AI answers, speech to text and the total in bold. */
@Composable
private fun CostTable(title: String, rows: List<JsonObject>, chart: Boolean = false, head: (JsonObject) -> Triple<String, String?, JsonObject>) {
    val c = Crm.colors
    SectionCard(title, count = rows.size.takeIf { it > 0 }) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            if (rows.isEmpty()) { Muted("No AI use in this period."); return@Column }
            if (chart && rows.size > 1) {
                ColumnChart(rows.map { ChartPoint(it.str("month").takeLast(5), it.num("cost_usd").toFloat()) }, valueText = { AiLogic.usd(it.toDouble()) })
                Spacer(Modifier.size(8.dp))
            }
            rows.forEachIndexed { i, r ->
                if (i > 0) Hairline()
                val (name, sub, row) = head(r)
                Column(Modifier.padding(vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name, style = CrmText.label.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
                            if (sub != null) Text(sub, style = CrmText.caption, color = c.muted)
                        }
                        Text(AiLogic.usd(row.d("cost_usd")), style = CrmText.cardTitle, color = c.ink)
                    }
                    Text(
                        "${AiLogic.count(row.d("calls"))} calls · AI answers ${AiLogic.usd(row.d("llm_cost_usd"))} · Speech to text ${AiLogic.usd(row.d("stt_cost_usd"))}",
                        style = CrmText.caption, color = c.muted,
                    )
                }
            }
        }
    }
}

// ---------- Keep data ----------

@Composable
private fun KeepView(m: AiAuditModel, onOpenCenter: (() -> Unit)?) {
    val data = m.keep
    val err = m.keepError
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            err?.status == 403 -> item { Notice(AiAdminApi.ONLY_ADMINS) }
            err != null -> item { ErrorNote(err.message, onRetry = { m.loadKeep() }) }
            data == null -> item { SkeletonCards(2) }
            else -> {
                val s = data.o("settings")
                item {
                    SectionCard("How long AI records are kept", icon = CrmIcons.History, hint = "Old records are removed once an hour. The CRM audit log is never removed.") {
                        // Same 16dp inset as the card's other rows and the link below, so nothing touches the border.
                        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                            InfoRow("Chats and their words", "${AiLogic.count(s.d("retention_days"))} days")
                            InfoRow("Tool calls and cost logs", AiLogic.keepAuditText(s.int("audit_retention_days")))
                            if (onOpenCenter != null) MoreLink("Change in AI Command Center", onOpenCenter)
                        }
                    }
                }
                item {
                    val tables = data.a("tables")
                    SectionCard("What is stored now", icon = CrmIcons.Inventory, count = tables.size) {
                        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                            tables.forEachIndexed { i, t ->
                                if (i > 0) Hairline()
                                SplitRow(AiLogic.TABLE_NAMES[t.str("name")] ?: t.str("name"), AiLogic.count(t.d("rows")), sub = "Oldest: ${friendly(t.s("oldest"))}")
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------- CSV export ----------

/**
 * Downloads the CSV with the current filters, then offers Share (as a CSV message, for files up to 400 KB) or Save
 * (the system "save as" picker). The server records every download.
 */
@Composable
private fun ExportButton(m: AiAuditModel, view: String, q: List<Pair<String, String>>) {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var file by remember { mutableStateOf<Pair<String, String>?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val f = file ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            val ok = runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(f.first.toByteArray()) } }.isSuccess
            scope.launch { snackbar.showSnackbar(if (ok) "Saved ${f.second}" else "Could not save the file.") }
            file = null
        }
    }
    CrmButton("CSV", {
        busy = true
        scope.launch {
            m.export(view, q).onSuccess { (text, name) -> file = text to (name ?: "archstone-ai-$view.csv") }
                .onFailure { snackbar.showSnackbar(it.message ?: "The download failed. Please try again.") }
            busy = false
        }
    }, size = ButtonSize.Sm, icon = CrmIcons.Download, loading = busy)
    file?.let { (text, name) ->
        val lines = maxOf(0, text.count { it == '\n' } - 1)
        CrmBottomSheet(onDismiss = { file = null }, title = "File ready", subtitle = "$name · about ${AiLogic.count(lines.toDouble())} rows", icon = CrmIcons.FileText) {
            Muted("Share sends it to another app (email, WhatsApp, Drive). Save keeps it on this phone.")
            if (text.length > AiLogic.SHARE_LIMIT) Notice("This file is large: save it to the phone instead of sharing.")
            SheetActions(
                "Save to phone", { saver.launch(name) },
                secondary = if (text.length <= AiLogic.SHARE_LIMIT) "Share" else null,
                onSecondary = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_SUBJECT, name).putExtra(Intent.EXTRA_TEXT, text)
                    runCatching { context.startActivity(Intent.createChooser(send, "Share $name")) }
                    file = null
                },
            )
        }
    }
}
