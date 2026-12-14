@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.monitor

import com.archstone.connect.ui.design.PageBand
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.workplace.FilterPill
import com.archstone.connect.ui.admin.workplace.FormColumn
import com.archstone.connect.ui.admin.workplace.OpsApi
import com.archstone.connect.ui.admin.workplace.OpsDomain
import com.archstone.connect.ui.admin.workplace.OpsTime
import com.archstone.connect.ui.admin.workplace.Runner
import com.archstone.connect.ui.admin.workplace.SelectBox
import com.archstone.connect.ui.admin.workplace.ShownLine
import com.archstone.connect.ui.admin.workplace.a
import com.archstone.connect.ui.admin.workplace.b
import com.archstone.connect.ui.admin.workplace.get
import com.archstone.connect.ui.admin.workplace.i
import com.archstone.connect.ui.admin.workplace.jNum
import com.archstone.connect.ui.admin.workplace.jObj
import com.archstone.connect.ui.admin.workplace.jObjOmit
import com.archstone.connect.ui.admin.workplace.jStr
import com.archstone.connect.ui.admin.workplace.l
import com.archstone.connect.ui.admin.workplace.prettyPhone
import com.archstone.connect.ui.admin.workplace.rememberLoad
import com.archstone.connect.ui.admin.workplace.rememberRunner
import com.archstone.connect.ui.admin.workplace.s
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CardHeader
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PasswordField
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.cardBorder
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** Where Monitor leads to outside itself. */
data class MonitorNav(
    val back: () -> Unit,
    val openLead: (Long) -> Unit,
    /** The person's own inbox thread for a lead (web /inbox/:id), for "Reply". */
    val openInbox: (Long) -> Unit,
    /** Broadcasts waiting for approval (web /campaigns). */
    val openCampaigns: () -> Unit = {},
)

/**
 * WhatsApp Monitor (web /monitor; gate whatsapp.monitor + monitor feature). Sections: All chats, Live, WhatsApp numbers.
 * On a phone an open chat takes the whole screen; Back returns to the list.
 */
@Composable
fun MonitorScreen(graph: AppGraph, session: Session, nav: MonitorNav) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // Shared chat filters, so Live's tiles and Numbers' "View chats" can open a filtered list.
    var number by rememberSaveable { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf("") }
    var staff by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val openPair = open?.split("-")?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 2 }

    if (openPair != null) {
        BackHandler { open = null }
        ChatView(graph, session, openPair[0], openPair[1], nav, onBack = { open = null }, onSwitch = { n -> open = "${openPair[0]}-$n" })
        return
    }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Monitor", onBack = nav.back)
            PageBand("Monitor", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                subtitle = "See every number, inbox and staff action in one place", icon = CrmIcons.Activity, iconTone = Tone.Brand)
            CrmTabs(listOf(TabItem("All chats"), TabItem("Live"), TabItem("WhatsApp numbers")), tab, { tab = it }, Modifier.padding(top = 8.dp))
            when (tab) {
                0 -> Conversations(graph, number, status, staff, { number = it }, { status = it }, { staff = it }, onOpen = { open = it })
                1 -> Live(graph, session, nav, onChats = { st, sf -> status = st; staff = sf; number = ""; tab = 0 })
                else -> Numbers(graph, session, onView = { id -> number = id.toString(); status = ""; staff = ""; tab = 0 })
            }
        }
    }
}

// ---------------- Chats ----------------

@Composable
private fun Conversations(
    graph: AppGraph, number: String, status: String, staff: String,
    setNumber: (String) -> Unit, setStatus: (String) -> Unit, setStaff: (String) -> Unit, onOpen: (String) -> Unit,
) {
    var q by rememberSaveable { mutableStateOf("") }
    var typed by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    var limit by rememberSaveable { mutableIntStateOf(100) }
    LaunchedEffect(typed) { kotlinx.coroutines.delay(350); q = typed }
    val load = rememberLoad(graph, MonitorLogic.conversationsPath(number, status, staff, q, date, limit), "inbox")
    val directory = rememberLoad(graph, "/directory")
    val data = load.data
    if (data == null) { if (load.error != null) ErrorState(load.error, load.reload) else SkeletonCards(6, Modifier.padding(16.dp)); return }
    val numbers = data["numbers"].a
    val chats = data["conversations"].a
    val total = data.i("total")
    val t = data["tabs"]
    val tabs = MonitorLogic.tabs(t.i("all"), t.i("awaiting"), t.i("slow"), t.i("unassigned"), t.i("failed"), data.i("slow_minutes").takeIf { it > 0 } ?: 60)
    val active = listOf(staff, q, date).count { it.isNotEmpty() }

    LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (data.b("simulated")) item { Box(Modifier.padding(horizontal = 16.dp)) { Notice("Some of these are test messages. Real chats appear here once each number is connected to Meta.") } }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumberCard("All numbers", "${numbers.size} number${if (numbers.size == 1) "" else "s"}", numbers.sumOf { it.i("chats") }, numbers.sumOf { it.i("waiting") }, numbers.sumOf { it.i("slow") }, null, number.isEmpty()) { setNumber("") }
                numbers.forEach { n ->
                    NumberCard(
                        n.s("label").orEmpty(), listOfNotNull(n.s("display_number"), n.s("user_name") ?: "Shared inbox").joinToString(" · "),
                        n.i("chats"), n.i("waiting"), n.i("slow"), n.s("longest_wait_since"), number == n.l("id")?.toString(),
                    ) { setNumber(n.l("id")?.toString().orEmpty()) }
                }
            }
        }
        item { Box(Modifier.padding(horizontal = 16.dp)) { SearchField(typed, { typed = it }, "Search words in any chat") } }
        item {
            ChipRow {
                FilterPill("Staff", staff, directory.data["users"].a.map { (it.l("id")?.toString().orEmpty()) to it.s("name").orEmpty() }, setStaff)
                FilterPill("Last message", date, MonitorLogic.DATE_PRESETS, { date = it })
            }
        }
        item { CrmTabs(tabs.map { TabItem(it.label, it.count, alert = it.value != "" && it.count > 0 && it.value != "unassigned") }, tabs.indexOfFirst { it.value == status }.coerceAtLeast(0), { setStatus(tabs[it].value) }) }
        item { ShownLine(chats.size, total, "chats", active) { typed = ""; q = ""; date = ""; setStaff("") } }
        if (chats.isEmpty()) item {
            EmptyState(CrmIcons.MessagesSquare, "No chats here", if (active > 0 || status.isNotEmpty()) "Try removing a filter." else "Chats appear as soon as a connected number sends or receives a message.", t = Tone.Wa)
        }
        item {
            if (chats.isNotEmpty()) CrmCard(Modifier.padding(horizontal = 16.dp), padding = PaddingValues(0.dp)) {
                Column {
                    chats.forEachIndexed { idx, c ->
                        if (idx > 0) Hairline(inset = 72.dp)
                        ChatRow(c) { onOpen("${c.l("lead_id")}-${c.l("num")}") }
                    }
                }
            }
        }
        if (chats.size < total) item {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                CrmButton(if (limit >= 500) "Use filters to see older chats" else "Show more", { limit = MonitorLogic.nextLimit(limit) }, enabled = limit < 500, variant = ButtonVariant.Soft)
            }
        }
    }
}

@Composable
private fun NumberCard(label: String, sub: String, chats: Int, waiting: Int, slow: Int, since: String?, on: Boolean, onClick: () -> Unit) {
    val c = Crm.colors
    Column(
        Modifier.width(200.dp).clip(CrmShape.card).background(if (on) c.brandSoft else c.surface)
            .then(Modifier.background(androidx.compose.ui.graphics.Color.Transparent))
            .clickable(onClick = onClick)
            .then(if (on) Modifier.background(c.brand.copy(alpha = 0.04f)) else Modifier)
            .padding(12.dp),
    ) {
        Text(label, style = CrmText.rowTitle, color = if (on) c.brandInk else c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sub, style = CrmText.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.size(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("$chats chat${if (chats == 1) "" else "s"}", style = CrmText.hint, color = c.body)
            Text("$waiting waiting", style = CrmText.label, color = if (slow > 0) c.danger else if (waiting > 0) c.warnInk else c.muted)
        }
        Text(if (since != null) "Longest wait ${OpsTime.waited(since)}" else " ", style = CrmText.caption, color = c.muted)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatRow(c: JsonElement, onClick: () -> Unit) {
    val col = Crm.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
        Avatar(c.s("name") ?: "?", Tone.Wa)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.s("name") ?: "Unknown", style = CrmText.rowTitle, color = col.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(OpsTime.ago(c.s("last_at")), style = CrmText.caption, color = col.muted)
            }
            Text(c.s("found") ?: ((if (c.s("last_direction") == "out") "Sent: " else "") + c.s("last_body").orEmpty()), style = CrmText.hint, color = col.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                c.s("number_label")?.let { Pill(it, Tone.Slate) }
                c.s("waiting_since")?.let { Pill(OpsTime.waited(it), Tone.Warn, icon = CrmIcons.Clock) }
                if (c.s("last_status") == "failed") Pill("Failed", Tone.Danger, icon = CrmIcons.TriangleAlert)
                c.s("replied_by")?.let { Text("Replied by $it", style = CrmText.caption, color = col.muted) }
            }
        }
    }
}

@Composable
private fun ChatView(graph: AppGraph, session: Session, leadId: Long, num: Long, nav: MonitorNav, onBack: () -> Unit, onSwitch: (Long) -> Unit) {
    val load = rememberLoad(graph, "/conversations/$leadId?number=$num", "inbox")
    val data = load.data
    val canReply = session.can("whatsapp.send") && !session.viewOnly
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(
                data["lead"].s("name") ?: "Chat",
                subtitle = data?.let { "On ${it["number"].s("label").orEmpty()}${it["number"].s("user_name")?.let { u -> " ($u)" } ?: ""}" },
                onBack = onBack,
            )
            if (data == null) { if (load.error != null) ErrorState(load.error, load.reload) else SkeletonCards(4, Modifier.padding(16.dp)); return@Column }
            val lead = data["lead"]
            Column(Modifier.fillMaxWidth().background(Crm.colors.surface).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${prettyPhone(lead.s("phone"))} · ${lead.s("stage").orEmpty()} · Assigned to ${lead.s("owner_name") ?: "nobody"}", style = CrmText.hint, color = Crm.colors.muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrmButton("Open lead", { nav.openLead(leadId) }, Modifier.weight(1f), size = ButtonSize.Sm, icon = CrmIcons.ExternalLink)
                    if (canReply) CrmButton("Reply", { nav.openInbox(leadId) }, Modifier.weight(1f), ButtonVariant.WhatsApp, ButtonSize.Sm, icon = CrmIcons.MessageCircle)
                }
                val others = data["other_numbers"].a
                if (others.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Also talking on", style = CrmText.hint, color = Crm.colors.muted)
                        others.forEach { o -> Pill("${o.s("label").orEmpty()} (${o.i("total")})", Tone.Slate, onClick = { o.l("num")?.let(onSwitch) }) }
                    }
                }
            }
            Hairline()
            val timeline = remember(data) {
                (data["messages"].a.map { it to false } + data["notes"].a.map { it to true }).sortedBy { it.first.s("created_at").orEmpty() }
            }
            val listState = rememberLazyListState()
            LaunchedEffect(timeline.size) { if (timeline.isNotEmpty()) listState.scrollToItem(timeline.size) }
            LazyColumn(Modifier.weight(1f).background(Crm.colors.surface2), state = listState, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    if (data.i("total") > data.i("limit") && data.i("limit") > 0) Text("Showing the latest ${data.i("limit")} of ${data.i("total")} messages", style = CrmText.caption, color = Crm.colors.muted, modifier = Modifier.fillMaxWidth())
                }
                items(timeline) { (m, note) -> if (note) NoteBubble(m) else MessageBubble(m) }
            }
            Text(
                "View only. Staff keep their unread count, and your viewing is recorded in the audit log.",
                style = CrmText.caption, color = Crm.colors.muted,
                modifier = Modifier.fillMaxWidth().background(Crm.colors.surface).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun NoteBubble(m: JsonElement) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(12.dp)).background(Crm.colors.warnSoft).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(CrmIcons.StickyNote, null, Modifier.size(12.dp), tint = Crm.colors.warnInk)
                Spacer(Modifier.width(4.dp))
                Text("Internal note · ${m.s("sender").orEmpty()} · ${OpsTime.dateTime(m.s("created_at"))}", style = CrmText.caption, color = Crm.colors.warnInk)
            }
            Text(m.s("body").orEmpty(), style = CrmText.hint, color = Crm.colors.warnInk)
        }
    }
}

@Composable
private fun MessageBubble(m: JsonElement) {
    val out = m.s("direction") == "out"
    val c = Crm.colors
    Box(Modifier.fillMaxWidth(), contentAlignment = if (out) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(14.dp)).background(if (out) c.brandSoft else c.surface)
                .then(Modifier.padding(0.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            m.s("media_url")?.let {
                Pill(if (m.s("media_type") == "image") "Photo" else if (m.s("media_type") == "video") "Video" else "Attachment", Tone.Slate, icon = CrmIcons.Paperclip)
                Spacer(Modifier.size(4.dp))
            }
            val revoked = m.s("status") == "revoked"
            Text(m.s("body").orEmpty(), style = CrmText.body.copy(textDecoration = if (revoked) TextDecoration.LineThrough else null), color = if (revoked) c.muted else c.ink)
            if (revoked) Text("Deleted on phone", style = CrmText.caption, color = c.danger)
            m.s("error")?.let { Text(it, style = CrmText.caption, color = c.danger) }
            val meta = buildList {
                if (m.b("simulated")) add("simulated")
                if (out) add(MonitorLogic.who(m.s("source"), m.s("sender"), m.l("campaign_id")))
                add(OpsTime.dateTime(m.s("created_at")))
                if (out) MonitorLogic.tick(m.s("status")).takeIf { it.isNotEmpty() }?.let { add(it) }
            }
            Text(meta.joinToString(" · "), style = CrmText.caption, color = if (m.s("status") == "failed") c.danger else c.muted, modifier = Modifier.align(Alignment.End))
        }
    }
}

// ---------------- Live ----------------

@Composable
private fun Live(graph: AppGraph, session: Session, nav: MonitorNav, onChats: (status: String, staff: String) -> Unit) {
    val load = rememberLoad(graph, "/monitor", "leads", "inbox", "campaigns")
    var q by rememberSaveable { mutableStateOf("") }
    var role by rememberSaveable { mutableStateOf("") }
    var online by rememberSaveable { mutableStateOf("") }
    val data = load.data
    if (data == null) { if (load.error != null) ErrorState(load.error, load.reload) else SkeletonCards(6, Modifier.padding(16.dp)); return }
    val totals = data["totals"]
    val all = data["staff"].a
    val needle = q.trim().lowercase()
    val staff = all.filter { u ->
        (needle.isEmpty() || u.s("name").orEmpty().lowercase().contains(needle) || u.s("display_number").orEmpty().lowercase().contains(needle)) &&
            (role.isEmpty() || u.s("role") == role) &&
            (online.isEmpty() || if (online == "in") u.i("sessions") > 0 else u.i("sessions") == 0)
    }
    val feed = data["feed"].a
    val pending = data["pending_broadcasts"].a
    LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatTile("Messages sent today", totals.i("sent").toString(), Modifier.weight(1f), Tone.Ok, CrmIcons.Send)
                    StatTile("Messages received", totals.i("received").toString(), Modifier.weight(1f), Tone.Teal, CrmIcons.MessageSquareText)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val un = totals.i("unanswered"); val failed = totals.i("failed")
                    StatTile("Unanswered chats", un.toString(), Modifier.weight(1f), if (un > 0) Tone.Danger else Tone.Slate, CrmIcons.CircleAlert, hint = if (un > 0) "Tap to see them" else null, alert = un > 0, onClick = { onChats("awaiting", "") })
                    StatTile("Failed today", failed.toString(), Modifier.weight(1f), if (failed > 0) Tone.Danger else Tone.Slate, CrmIcons.TriangleAlert, hint = if (failed > 0) "Tap to see them" else null, alert = failed > 0, onClick = { onChats("failed", "") })
                }
            }
        }
        if (pending.isNotEmpty() && session.on("campaigns")) item {
            Box(Modifier.padding(horizontal = 16.dp)) {
                Notice("${pending.size} broadcast${if (pending.size > 1) "s" else ""} waiting for approval.", actionLabel = "Review", onAction = nav.openCampaigns)
            }
        }
        item { Box(Modifier.padding(horizontal = 16.dp)) { SearchField(q, { q = it }, "Search staff or number") } }
        item {
            ChipRow {
                FilterPill("Role", role, OpsDomain.ROLE_LABELS.toList(), { role = it })
                FilterPill("Status", online, listOf("in" to "Signed in", "out" to "Signed out"), { online = it })
            }
        }
        item { ShownLine(staff.size, all.size, "staff", listOf(q, role, online).count { it.isNotEmpty() }) { q = ""; role = ""; online = "" } }
        item {
            CrmCard(Modifier.padding(horizontal = 16.dp), padding = PaddingValues(0.dp), tone = Tone.Teal) {
                Column {
                    CardHeader("Staff activity today", icon = CrmIcons.MessagesSquare, iconTone = Tone.Teal, count = staff.size)
                    if (staff.isEmpty()) Text("Nobody matches.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
                    staff.forEachIndexed { idx, u ->
                        if (idx > 0) Hairline(inset = 16.dp)
                        StaffRow(u) { onChats("", u.l("id")?.toString().orEmpty()) }
                    }
                }
            }
        }
        item {
            CrmCard(Modifier.padding(horizontal = 16.dp), padding = PaddingValues(0.dp), tone = Tone.Violet) {
                Column {
                    CardHeader("Live activity", icon = CrmIcons.MonitorSmartphone, iconTone = Tone.Violet)
                    if (feed.isEmpty()) EmptyState(CrmIcons.Activity, "Nothing yet", "Actions appear here as they happen.", t = Tone.Violet)
                    feed.forEachIndexed { idx, a ->
                        if (idx > 0) Hairline(inset = 16.dp)
                        Column(Modifier.fillMaxWidth().clickable { a.l("lead_id")?.let(nav.openLead) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(a.s("lead_name").orEmpty(), style = CrmText.rowTitle, color = Crm.colors.ink)
                            Text(a.s("title").orEmpty(), style = CrmText.body, color = Crm.colors.body)
                            Text("${a.s("actor") ?: "Automatic"} · ${OpsTime.ago(a.s("created_at"))}", style = CrmText.caption, color = Crm.colors.muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StaffRow(u: JsonElement, onClick: () -> Unit) {
    val c = Crm.colors
    val signedIn = u.i("sessions") > 0
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "See this person's chats", onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (signedIn) c.ok else c.line))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(u.s("name").orEmpty(), style = CrmText.rowTitle, color = c.ink)
                Text(OpsDomain.roleLabel(u.s("role")) + (u.s("display_number")?.let { " · $it" } ?: "") + if (signedIn) " · Signed in" else " · Signed out", style = CrmText.hint, color = c.muted)
            }
            Icon(CrmIcons.ChevronRight, null, tint = c.muted)
        }
        Row(Modifier.fillMaxWidth()) {
            listOf("Messages" to u.i("messages"), "Calls" to u.i("calls"), "Actions" to u.i("actions"), "Broadcasts" to u.i("broadcasts")).forEach { (k, v) ->
                Column(Modifier.weight(1f)) {
                    Text(v.toString(), style = CrmText.cardTitle.copy(fontFeatureSettings = "tnum"), color = c.ink)
                    Text(k, style = CrmText.caption, color = c.muted)
                }
            }
        }
        Text("Last sign-in ${OpsTime.dateTime(u.s("last_login_at"))}", style = CrmText.caption, color = c.muted)
    }
}

// ---------------- Numbers ----------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Numbers(graph: AppGraph, session: Session, onView: (Long) -> Unit) {
    val load = rememberLoad(graph, "/wa-numbers", "inbox")
    val api = remember(graph) { OpsApi(graph) }
    val runner = rememberRunner()
    val history = rememberRunner()
    val canManage = session.can("settings.manage")
    var editing by remember { mutableStateOf<JsonElement?>(null) }
    val data = load.data
    if (data == null) { if (load.error != null) ErrorState(load.error, load.reload) else SkeletonCards(4, Modifier.padding(16.dp)); return }
    val list = data["numbers"].a
    Box(Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = if (canManage) 96.dp else 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Box(Modifier.padding(horizontal = 16.dp)) {
                    InfoNote("Only numbers connected through Meta's WhatsApp Business Platform appear here. Chats on the normal WhatsApp app cannot be read. A number can stay on the WhatsApp Business app too, if a Meta partner connects it using coexistence.", CrmIcons.Info)
                }
            }
            if (list.isEmpty()) item { EmptyState(CrmIcons.Smartphone, "No numbers yet", "Add one for each staff member who needs their own inbox.", t = Tone.Ok) }
            items(list, key = { it.l("id") ?: 0 }) { n ->
                val sent = n.i("sent_today"); val limit = n.i("daily_limit")
                CrmCard(Modifier.padding(horizontal = 16.dp), tone = Tone.Ok, onClick = { n.l("id")?.let(onView) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(n.s("label").orEmpty(), style = CrmText.rowTitle, color = Crm.colors.ink)
                                Text("${n.s("display_number").orEmpty()} · ${n.s("user_name") ?: "Shared inbox"}${n.s("history_status")?.let { " · Past chats: $it" } ?: ""}", style = CrmText.hint, color = Crm.colors.muted)
                            }
                            if (canManage) IconAction(CrmIcons.Pencil, "Edit ${n.s("label").orEmpty()}", { editing = n })
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (n.s("status") == "paused") Pill("Paused", Tone.Danger)
                            n.s("quality")?.let { Pill(it, Tone.Warn) }
                            if (n.b("phone_app")) Pill("Also on phone", Tone.Slate)
                        }
                        Text("Sent $sent of $limit broadcasts today", style = CrmText.caption, color = Crm.colors.muted)
                        ProgressBar(if (limit > 0) (sent.toFloat() / limit).coerceIn(0f, 1f) else 0f, t = MonitorLogic.limitTone(sent, limit))
                        Row(Modifier.fillMaxWidth()) {
                            listOf("Sent today" to sent, "Received" to n.i("received_today"), "Failed" to n.i("failed_today"), "Chats" to n.i("conversations"), "Limit" to limit).forEach { (k, v) ->
                                Column(Modifier.weight(1f)) {
                                    Text(v.toString(), style = CrmText.rowTitle.copy(fontFeatureSettings = "tnum"), color = Crm.colors.ink)
                                    Text(k, style = CrmText.caption, color = Crm.colors.muted, maxLines = 1)
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CrmButton("View chats", { n.l("id")?.let(onView) }, Modifier.weight(1f), size = ButtonSize.Sm, icon = CrmIcons.MessagesSquare)
                            if (n.b("phone_app") && n.s("history_status") == null && canManage) {
                                CrmButton("Import past chats", {
                                    history.run("Past chats requested", { api.post("/wa-numbers/${n.l("id")}/history-sync") }) { load.reload() }
                                }, Modifier.weight(1f), ButtonVariant.Soft, ButtonSize.Sm, icon = CrmIcons.History, loading = history.busy)
                            }
                        }
                    }
                }
            }
        }
        if (canManage) {
            CrmButton("Add number", { editing = JsonNull }, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp), ButtonVariant.Primary, ButtonSize.Lg, icon = CrmIcons.Plus, haptic = true)
        }
    }
    editing?.let { n ->
        NumberSheet(graph, if (n is JsonNull) null else n, runner, api, onDone = { editing = null; load.reload() }, onDismiss = { editing = null })
    }
}

@Composable
private fun NumberSheet(graph: AppGraph, number: JsonElement?, runner: Runner, api: OpsApi, onDone: () -> Unit, onDismiss: () -> Unit) {
    val directory = rememberLoad(graph, "/directory")
    var label by remember { mutableStateOf(number.s("label").orEmpty()) }
    var display by remember { mutableStateOf(number.s("display_number").orEmpty()) }
    var pnid by remember { mutableStateOf(number.s("phone_number_id").orEmpty()) }
    var token by remember { mutableStateOf("") }
    var user by remember { mutableStateOf(number.l("user_id")?.toString().orEmpty()) }
    var limit by remember { mutableStateOf((number.l("daily_limit") ?: 250L).toString()) }
    var status by remember { mutableStateOf(number.s("status") ?: "active") }
    var phoneApp by remember { mutableStateOf(number.b("phone_app")) }
    CrmBottomSheet(onDismiss, title = if (number != null) "Edit ${number.s("label").orEmpty()}" else "Add a WhatsApp number", icon = CrmIcons.Smartphone, iconTone = Tone.Ok) {
        FormColumn {
            CrmTextField(label, { label = it }, label = "Name", placeholder = "e.g. Rahul sales line")
            CrmTextField(display, { display = it }, label = "WhatsApp number", placeholder = "+919876543210", keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone))
            CrmTextField(pnid, { pnid = it }, label = "Phone number ID", supporting = "From Meta. For testing, start it with demo.")
            PasswordField(token, { token = it }, "Access token (optional)")
            Text("Stored encrypted. Leave blank to use the company token.", style = CrmText.hint, color = Crm.colors.muted)
            SelectBox("Assigned to", user, listOf("" to "Shared company inbox") + directory.data["users"].a.map { (it.l("id")?.toString().orEmpty()) to it.s("name").orEmpty() }, { user = it })
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CrmTextField(limit, { limit = it.filter(Char::isDigit) }, Modifier.weight(1f), label = "Broadcast limit per day", keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                SelectBox("Status", status, listOf("active" to "Active", "paused" to "Paused"), { status = it }, Modifier.weight(1f))
            }
            SwitchRow("Staff also use the WhatsApp Business app on this number", phoneApp, { phoneApp = it }, line = "Automatic replies stay off on this number, so they never talk over a person.")
            SheetActions("Save", {
                // token is `.optional()` on the server (blank = use the company token / keep the saved one): left out.
                val body = jObjOmit(
                    "label" to jStr(label.trim()), "display_number" to jStr(display.trim()), "phone_number_id" to jStr(pnid.trim()),
                    "token" to token.trim().takeIf { it.isNotEmpty() }?.let { jStr(it) },
                    "user_id" to (user.toLongOrNull()?.let { jNum(it) } ?: JsonNull),
                    "daily_limit" to jNum(limit.toIntOrNull() ?: 250), "status" to jStr(status), "phone_app" to JsonPrimitive(phoneApp),
                )
                runner.run("Number saved", { if (number != null) api.put("/wa-numbers/${number.l("id")}", body) else api.post("/wa-numbers", body) }, onDone)
            }, secondary = "Cancel", onSecondary = onDismiss, loading = runner.busy, enabled = label.isNotBlank() && display.isNotBlank() && pnid.isNotBlank())
        }
    }
}

@Suppress("unused")
private val keepBorder = ::cardBorder
