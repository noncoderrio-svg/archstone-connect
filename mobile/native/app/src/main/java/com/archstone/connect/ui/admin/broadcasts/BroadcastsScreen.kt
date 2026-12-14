package com.archstone.connect.ui.admin.broadcasts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.marketing.FilterPill
import com.archstone.connect.ui.admin.marketing.FilterRow
import com.archstone.connect.ui.admin.marketing.Fmt
import com.archstone.connect.ui.admin.marketing.GrowthPage
import com.archstone.connect.ui.admin.marketing.Growth
import com.archstone.connect.ui.admin.marketing.MiniFigure
import com.archstone.connect.ui.admin.marketing.SimulatedPill
import com.archstone.connect.ui.admin.marketing.band
import com.archstone.connect.ui.admin.marketing.flag
import com.archstone.connect.ui.admin.marketing.jsonOf
import com.archstone.connect.ui.admin.marketing.list
import com.archstone.connect.ui.admin.marketing.long
import com.archstone.connect.ui.admin.marketing.rememberGrowthApi
import com.archstone.connect.ui.admin.marketing.rememberLaunch
import com.archstone.connect.ui.admin.marketing.rememberRemote
import com.archstone.connect.ui.admin.marketing.rememberRunner
import com.archstone.connect.ui.admin.marketing.str
import com.archstone.connect.ui.admin.marketing.strOrNull
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.tone
import kotlinx.serialization.json.JsonElement

/**
 * Broadcasts and templates (web /campaigns, Campaigns.tsx): KPIs, filters, the list with results and approve / reject,
 * the New broadcast audience builder with send later, and the WhatsApp templates tab with its editor.
 */
@Composable
fun BroadcastsScreen(graph: AppGraph, session: Session, onBack: () -> Unit, initialTab: String = "campaigns") {
    var tab by rememberSaveable { mutableStateOf(if (initialTab == "templates") "templates" else "campaigns") }
    var building by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TemplateEdit?>(null) }
    var tick by remember { mutableStateOf(0) }
    var f by rememberSaveable(stateSaver = BroadcastFilterSaver) { mutableStateOf(Growth.BroadcastFilter()) }
    var tf by rememberSaveable(stateSaver = TemplateFilterSaver) { mutableStateOf(Growth.TemplateFilter()) }
    val remote = rememberRemote(graph, "campaigns", setOf("campaigns", "inbox"), tick)
    val templates = rememberRemote(graph, "templates", setOf("templates"), tick)
    val api = rememberGrowthApi(graph)
    val runner = rememberRunner()
    val launch = rememberLaunch()
    val snack = com.archstone.connect.ui.design.LocalSnackbar.current
    val canApprove = session.can("campaign.approve")
    val manage = session.can("template.manage")
    GrowthPage("Broadcasts", onBack = onBack, bottom = when {
        tab == "campaigns" -> ({ CrmButton("New broadcast", { building = true }, Modifier.fillMaxWidth(), ButtonVariant.Primary, ButtonSize.Lg, icon = CrmIcons.Send, haptic = true) })
        manage -> ({ CrmButton("New template", { editing = TemplateEdit(null) }, Modifier.fillMaxWidth(), ButtonVariant.Primary, ButtonSize.Lg, icon = CrmIcons.Plus, haptic = true) })
        else -> null
    }) {
        band("Broadcasts", "Bulk WhatsApp messages, sent only to people who agreed to hear from you", CrmIcons.Megaphone)
        item("tabs") {
            CrmTabs(listOf(TabItem("Broadcasts", remote.data.list("campaigns").size.takeIf { it > 0 }), TabItem("Templates", templates.data.list("templates").size.takeIf { it > 0 })),
                if (tab == "templates") 1 else 0, { tab = if (it == 1) "templates" else "campaigns" })
        }
        if (tab == "templates") {
            templatesSection(templates, tf, { tf = it }, session, manage, onEdit = { editing = TemplateEdit(it) },
                onSubmit = { t -> launch { runner.run(if (session.me.whatsappLive) "Sent to Meta for approval" else "Approved (simulated in demo mode)") { api.post("templates/${t.long("id")}/submit") }; templates.reload() } },
                onSync = { launch { runner.run { api.post("templates/sync") }?.let { r -> snack.showSnackbar(Growth.syncMessage(r.flag("simulated"), r.long("changed"))) }; templates.reload() } }, syncing = runner.busy)
        } else {
            val data = remote.data
            if (data == null) item("state") { if (remote.error != null) ErrorState(remote.error!!, { launch { remote.reload() } }) else SkeletonCards(3) }
            else {
                val all = data.list("campaigns")
                val rows = Growth.filterBroadcasts(all, f)
                val totalPeople = Growth.sum(all, "total")
                val pending = all.count { it.str("status") == "pending_approval" }
                if (remote.error != null) item("err") { ErrorNote(remote.error!!) }
                if (all.isEmpty()) item("empty") {
                    CrmCard { EmptyState(CrmIcons.MessageCircle, "No broadcasts yet", "Create one to reach a chosen group of leads.") { CrmButton("New broadcast", { building = true }, variant = ButtonVariant.Primary, icon = CrmIcons.Send) } }
                }
                if (totalPeople > 0) item("kpis") {
                    val sent = Growth.sum(all, "sent"); val read = Growth.sum(all, "read"); val replied = Growth.sum(all, "replied")
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            StatTile("Sent", sent.toString(), Modifier.weight(1f), Tone.Brand, CrmIcons.Send, hint = "${all.size} broadcast${if (all.size == 1) "" else "s"}")
                            StatTile("Read", Fmt.pct(read, totalPeople), Modifier.weight(1f), Tone.Accent, CrmIcons.CheckCheck, hint = "$read people")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            StatTile("Replied", Fmt.pct(replied, totalPeople), Modifier.weight(1f), Tone.Violet, CrmIcons.MessageSquareReply, hint = "$replied people")
                            StatTile("Bookings", Growth.sum(all, "bookings").toString(), Modifier.weight(1f), Tone.Ok, CrmIcons.CheckCircle2, hint = "from broadcasts")
                        }
                    }
                }
                if (pending > 0 && canApprove) item("pending") {
                    val p = tone(Tone.Warn)
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(CrmShape.card).background(p.bg).clickable { f = f.copy(status = "pending_approval") }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(CrmIcons.Clock3, null, tint = p.fg); Spacer(Modifier.width(12.dp))
                        Text("$pending broadcast${if (pending == 1) " is" else "s are"} waiting for your approval. Tap to see ${if (pending == 1) "it" else "them"}.", style = CrmText.body, color = p.fg)
                    }
                }
                if (all.isNotEmpty()) item("filters") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SearchField(f.q, { f = f.copy(q = it) }, "Search broadcasts")
                        FilterRow(f.active, { f = Growth.BroadcastFilter(sort = f.sort) }) {
                            FilterPill("Date", f.date, Growth.DATES.drop(1), { f = f.copy(date = it) })
                            FilterPill("Status", f.status, Growth.options(all, "status").map { it to Growth.broadcastStatus(it).label }, { f = f.copy(status = it) })
                            FilterPill("Project", f.project, Growth.options(all, "project_name").map { it to it }, { f = f.copy(project = it) })
                            FilterPill("Created by", f.creator, Growth.options(all, "created_by_name").map { it to it }, { f = f.copy(creator = it) })
                            FilterPill("Sort", f.sort, Growth.SORTS, { f = f.copy(sort = it) }, anyLabel = null)
                        }
                        Text("${rows.size} of ${all.size} broadcasts", style = CrmText.caption, color = Crm.colors.muted)
                    }
                }
                if (all.isNotEmpty() && rows.isEmpty()) item("nomatch") { CrmCard { EmptyState(CrmIcons.Search, "No broadcasts match", "Try clearing a filter.") } }
                rows.forEach { c ->
                    item("b-${c.long("id")}") {
                        BroadcastCard(c, canApprove, runner.busy) { approve ->
                            launch { runner.run(if (approve) "Campaign approved" else "Campaign rejected") { api.post("campaigns/${c.long("id")}/approve", jsonOf("approve" to approve)) }; remote.reload() }
                        }
                    }
                }
            }
        }
    }
    if (building) BroadcastBuilder(graph, session, onClose = { building = false; launch { remote.reload() } })
    editing?.let { e -> TemplateEditor(graph, session, e.template, templates.data.let { it?.list("variables")?.mapNotNull { v -> (v as? kotlinx.serialization.json.JsonPrimitive)?.content } } ?: emptyList()) { editing = null; launch { templates.reload() } } }
}

data class TemplateEdit(val template: JsonElement?)

@Composable
private fun BroadcastCard(c: JsonElement, canApprove: Boolean, busy: Boolean, decide: (Boolean) -> Unit) {
    val s = Growth.broadcastStatus(c.str("status"))
    val total = c.long("total")
    CrmCard(tone = s.tone) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(c.str("name"), style = CrmText.rowTitle, color = Crm.colors.ink)
                    Text("${c.str("template_name")} · ${c.strOrNull("project_name") ?: "All projects"} · by ${c.str("created_by_name")}${c.strOrNull("number")?.let { " from $it" } ?: ""} · ${Fmt.dateTime(c.strOrNull("scheduled_at") ?: c.strOrNull("created_at"))}",
                        style = CrmText.hint, color = Crm.colors.muted)
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Pill(s.label, s.tone)
                    if (c.flag("simulated")) SimulatedPill()
                }
            }
            if (total > 0) {
                val replied = c.long("replied"); val read = c.long("read"); val delivered = c.long("delivered"); val failed = c.long("failed")
                StackBar(listOf(replied to tone(Tone.Brand).dot, (read - replied).coerceAtLeast(0) to tone(Tone.Ok).dot,
                    (delivered - read).coerceAtLeast(0) to Crm.colors.muted, failed to tone(Tone.Danger).dot))
                Text("Replied · Read · Delivered · Failed", style = CrmText.caption, color = Crm.colors.muted)
                val figs = listOf(
                    Triple("Sent", c.long("sent"), ""), Triple("Delivered", delivered, Fmt.pct(delivered, total)), Triple("Read", read, Fmt.pct(read, total)),
                    Triple("Replied", replied, Fmt.pct(replied, total)), Triple("Visits", c.long("visits"), ""), Triple("Bookings", c.long("bookings"), ""), Triple("Failed", failed, ""),
                )
                figs.chunked(4).forEach { row ->
                    Row {
                        row.forEach { (k, v, share) -> MiniFigure(k, v.toString(), Modifier.weight(1f), share = share.ifBlank { null }, alert = k == "Failed" && v > 0) }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            if (c.str("status") == "pending_approval" && canApprove) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Approve", { decide(true) }, Modifier.weight(1f), ButtonVariant.Primary, icon = CrmIcons.Check, enabled = !busy, haptic = true)
                CrmButton("Reject", { decide(false) }, Modifier.weight(1f), icon = CrmIcons.X, enabled = !busy)
            }
        }
    }
}

/** A thin stacked bar of parts (web StackBar). */
@Composable
fun StackBar(parts: List<Pair<Long, Color>>) {
    val total = parts.sumOf { it.first }.coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().height(10.dp).clip(CrmShape.chip).background(Crm.colors.surface2)) {
        parts.filter { it.first > 0 }.forEach { (v, col) -> Box(Modifier.weight(v.toFloat() / total).height(10.dp).background(col)) }
        val rest = 1f - parts.sumOf { it.first }.toFloat() / total
        if (rest > 0.001f) Spacer(Modifier.weight(rest))
    }
}

val BroadcastFilterSaver = androidx.compose.runtime.saveable.listSaver<Growth.BroadcastFilter, String>(
    save = { listOf(it.q, it.status, it.project, it.creator, it.date, it.sort) },
    restore = { Growth.BroadcastFilter(it[0], it[1], it[2], it[3], it[4], it[5]) },
)
val TemplateFilterSaver = androidx.compose.runtime.saveable.listSaver<Growth.TemplateFilter, String>(
    save = { listOf(it.q, it.status, it.category, it.language) },
    restore = { Growth.TemplateFilter(it[0], it[1], it[2], it[3]) },
)
