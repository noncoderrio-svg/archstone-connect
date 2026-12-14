@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.workplace.OpsApi
import com.archstone.connect.ui.admin.workplace.a
import com.archstone.connect.ui.admin.workplace.b
import com.archstone.connect.ui.admin.workplace.d
import com.archstone.connect.ui.admin.workplace.get
import com.archstone.connect.ui.admin.workplace.i
import com.archstone.connect.ui.admin.workplace.l
import com.archstone.connect.ui.admin.workplace.rememberLoad
import com.archstone.connect.ui.admin.workplace.s
import com.archstone.connect.ui.bookings.EraseBookingSheet
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.BarChart
import com.archstone.connect.ui.design.ChartPoint
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.DonutChart
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.LineChart
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.Skeleton
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.shell.AppRoutes
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The web Dashboard's manager/admin cards, as plain rules (pure, tested). */
object ManagerDash {
    private val IST: ZoneId = ZoneId.of("Asia/Kolkata")
    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    data class Stage(val stage: String, val count: Int, val conversion: Int?)

    /** web Funnel `conversion`: each stage with the share that reached the next one. */
    fun funnel(rows: List<JsonElement>): List<Stage> = rows.mapIndexed { i, r ->
        val n = r.i("count")
        val next = rows.getOrNull(i + 1)?.i("count")
        Stage(r.s("stage").orEmpty(), n, if (next != null && n > 0) Math.round(next * 100f / n) else null)
    }

    /** The 14 India days the server counts by, oldest first ("1 Dec" … "14 Dec"). */
    fun days(now: Instant): List<String> {
        val today = now.atZone(IST).toLocalDate()
        return (13 downTo 0).map { DAY.format(today.minusDays(it.toLong())) }
    }

    fun series(values: List<JsonElement>, now: Instant): List<ChartPoint> {
        val labels = days(now)
        return values.mapIndexed { i, v -> ChartPoint(labels.getOrElse(i) { "" }, (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.toFloatOrNull() ?: 0f) }
    }

    /** web "Money": active bookings, collected % and how many have overdue payments. */
    data class Money(val active: Int, val collectedPct: Int, val collected: Double, val amount: Double, val withOverdue: Int)
    fun money(bookings: List<JsonElement>): Money {
        val active = bookings.filter { it.s("status") == "active" }
        val amount = Math.round(active.sumOf { it.d("amount_lakhs") ?: 0.0 } * 100) / 100.0
        val collected = Math.round(active.sumOf { it.d("collected_lakhs") ?: 0.0 } * 100) / 100.0
        val pct = if (amount > 0) Math.round(collected * 100 / amount).toInt() else 0
        return Money(active.size, pct, collected, amount, active.count { it.i("overdue") > 0 })
    }

    /** web LeadSources: "Sheets" opens the "Sheet Upload" source; the grouped tiles open one of their members. */
    val CHANNEL_GROUPS = mapOf(
        "Portals" to listOf("99acres", "MagicBricks", "Housing.com"),
        "Manual and referrals" to listOf("Manual", "Walk-in", "Referral", "Channel Partner"),
    )
    fun channelSource(label: String) = if (label == "Sheets") "Sheet Upload" else label

    /** A call outcome opens the leads list only when it is one of the CRM's dispositions. */
    fun outcomeQuery(label: String): String? = if (label in Domain.DISPOSITIONS) "disposition=${enc(label)}" else null

    fun enc(v: String): String = java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20")
}

/** What the manager cards read (web Dashboard): GET /dashboard, /performance and /bookings, each with the web's gate. */
class ManagerData(
    val dash: com.archstone.connect.ui.admin.workplace.Loaded,
    val perf: com.archstone.connect.ui.admin.workplace.Loaded,
    val bookings: com.archstone.connect.ui.admin.workplace.Loaded,
    val showPerf: Boolean,
    val bookingsOk: Boolean,
    val canPerf: Boolean,
    val canOpen: (String) -> Boolean,
)

@Composable
fun rememberManagerData(graph: AppGraph, session: Session): ManagerData {
    val canOpen: (String) -> Boolean = remember(session) { { p -> AppRoutes.forPath(p, session) != null } }
    val dash = rememberLoad(graph, "/dashboard", "leads", "visits", "approvals", "bookings")
    val showPerf = session.on("performance")
    val perf = rememberLoad(graph, if (showPerf) "/performance" else null, "leads")
    val bookingsOk = canOpen("/bookings")
    val bookings = rememberLoad(graph, if (bookingsOk) "/bookings" else null, "bookings")
    return ManagerData(dash, perf, bookings, showPerf, bookingsOk, canOpen("/performance"), canOpen)
}

/**
 * Manager and admin Home cards from the web Dashboard (Dashboard.tsx): Sales funnel (tap a stage), Last 14 days,
 * Money, Where leads come from (Channels / Sources, tap to open leads), Call outcomes, Calls and recordings, Team
 * follow-ups, Team leaderboard, Top telecallers and Latest bookings. One list item per card, so each scrolls into
 * view on its own; each opens the same filtered native list as the web.
 */
fun androidx.compose.foundation.lazy.LazyListScope.managerCards(md: ManagerData, graph: AppGraph, session: Session, nav: HomeNav, now: Instant) {
    val dash = md.dash
    val perf = md.perf
    val bookings = md.bookings
    val showPerf = md.showPerf
    val bookingsOk = md.bookingsOk
    val canPerf = md.canPerf
    val canOpen = md.canOpen
    val d = dash.data
    val open: (String) -> Unit = { path -> nav.web(path, "") }
    val leadsWith: (String) -> Unit = { q -> nav.leadsQuery(q) }
    val pad = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
    if (d == null) {
        if (dash.loading) item("mc-loading") { Column(pad, verticalArrangement = Arrangement.spacedBy(8.dp)) { Skeleton(height = 120.dp); Skeleton(height = 120.dp, delayMs = 120) } }
        return
    }
    // ---------- Sales funnel ----------
    item("mc-sales-funnel") {
        val stages = ManagerDash.funnel(d["funnel"].a)
        if (stages.isNotEmpty()) SectionCard("Sales funnel", pad, icon = CrmIcons.BarChart3, iconTone = Tone.Teal, tone = Tone.Teal, hint = "Leads currently in each stage. Tap a stage to open it.") {
            val max = stages.maxOf { it.count }.coerceAtLeast(1)
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                stages.forEachIndexed { i, st ->
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { leadsWith("stage=${ManagerDash.enc(st.stage)}") }.padding(vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(st.stage, style = CrmText.hint, color = Crm.colors.body, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(st.count.toString(), style = CrmText.label, color = Crm.colors.ink)
                        }
                        ProgressBar(st.count.toFloat() / max, t = Domain.stageTone(st.stage), height = 8.dp)
                        if (st.conversion != null && i < stages.size - 1) Text("${st.conversion}% reach ${stages[i + 1].stage}", style = CrmText.caption, color = Crm.colors.muted)
                    }
                }
            }
        }
    }
    // ---------- Last 14 days ----------
    item("mc-last-14-days") {
        val trend = d["trend"]
        if (trend != null) SectionCard("Last 14 days", pad, icon = CrmIcons.BarChart3, iconTone = Tone.Teal, tone = Tone.Teal, hint = "New leads and calls, day by day",
            action = if (canOpen("/reports")) "Reports" else null, onAction = { open("/reports") }) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Legend("New leads", Crm.colors.chart[0])
                LineChart(ManagerDash.series(trend["leads"].a, now), height = 110.dp, color = Crm.colors.chart[0])
                Legend("Calls", Crm.colors.muted)
                LineChart(ManagerDash.series(trend["calls"].a, now), height = 90.dp, color = Crm.colors.muted)
            }
        }
    }
    // ---------- Money ----------
    item("mc-money") {
        val bk = bookings.data["bookings"].a
        if (bookingsOk && bk.isNotEmpty()) {
            val m = ManagerDash.money(bk)
            SectionCard("Money", pad, icon = CrmIcons.IndianRupee, iconTone = Tone.Ok, tone = Tone.Ok, hint = "From active bookings", action = "All bookings", onAction = { open("/bookings") }) {
                Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 10.dp)) {
                    MoneyRow("Active bookings", m.active.toString(), null) { open("/bookings?status=active") }
                    if (session.on("payments")) {
                        Column(Modifier.fillMaxWidth().clip(CrmShape.button).clickable(role = Role.Button) { open("/bookings?status=active&sort=balance") }.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row { Text("Collected so far", style = CrmText.hint, color = Crm.colors.body, modifier = Modifier.weight(1f)); Text("${m.collectedPct}%", style = CrmText.label, color = Crm.colors.ink) }
                            ProgressBar(m.collectedPct / 100f, t = Tone.Ok)
                            Text("${SalesFormat.lakhs(m.collected)} of ${SalesFormat.lakhs(m.amount)}", style = CrmText.caption, color = Crm.colors.muted)
                        }
                        MoneyRow("With overdue payments", m.withOverdue.toString(), if (m.withOverdue > 0) Tone.Danger else Tone.Ok) { open("/bookings?payment=overdue") }
                    }
                }
            }
        }
    }
    // ---------- Where leads come from ----------
    item("mc-where-leads-come-from") {
        val channels = d["channels"].a
        val sources = d["bySource"].a
        if (channels.isNotEmpty() || sources.isNotEmpty()) LeadSourcesCard(channels, sources, pad, leadsWith)
    }
    // ---------- Call outcomes ----------
    item("mc-call-outcomes") {
        val outcomes = d["callOutcomes"].a
        if (outcomes.isNotEmpty()) SectionCard("Call outcomes", pad, icon = CrmIcons.PhoneCall, iconTone = Tone.Warn, tone = Tone.Warn, hint = "Leads by the result of their last call") {
            BarChart(outcomes.map { ChartPoint(it.s("label").orEmpty(), it.i("value").toFloat(), tone(Tone.Warn).dot) }, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                onTap = { p -> ManagerDash.outcomeQuery(p.label)?.let(leadsWith) })
        }
    }
    // ---------- Calls and recordings ----------
    item("mc-calls-and-recordings") {
        if (canOpen("/calls")) CrmCard(pad, onClick = { open("/calls") }, tone = Tone.Teal) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(CrmIcons.PhoneCall, t = Tone.Teal, solid = true)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Calls and recordings", style = CrmText.cardTitle, color = Crm.colors.ink)
                    Text("See every call, listen to recordings and clear the review list.", style = CrmText.hint, color = Crm.colors.muted)
                }
            }
        }
    }
    // ---------- Team follow-ups ----------
    item("mc-team-follow-ups") {
        if (showPerf && !(perf.data == null && perf.error != null)) {
            val p = perf.data
            SectionCard("Team follow-ups", pad, icon = CrmIcons.Users, iconTone = Tone.Teal, tone = Tone.Teal,
                hint = "Last 30 days${p?.let { " · ${it["totals"].i("due")} due" }.orEmpty()}", action = if (canPerf) "Full performance" else null, onAction = { open("/performance") }) {
                if (p == null) Skeleton(Modifier.padding(16.dp), height = 120.dp)
                else {
                    val t = p["totals"]
                    val rate = t.l("on_time_rate")
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                        DonutChart(
                            listOf(
                                ChartPoint("On time", t.i("on_time").toFloat(), tone(Tone.Ok).dot),
                                ChartPoint("Done late", t.i("late").toFloat(), tone(Tone.Warn).dot),
                                ChartPoint("Missed", t.i("missed").toFloat(), tone(Tone.Danger).dot),
                            ),
                            size = 120.dp, centerLabel = "on time ${rate?.let { "$it%" } ?: "—"}",
                        )
                    }
                    val missed = p["agents"].a.filter { it.i("missed") > 0 }.sortedByDescending { it.i("missed") }.take(3)
                    if (missed.isNotEmpty()) {
                        Hairline()
                        missed.forEach { a ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { open("/followups?owner=${a.l("id") ?: 0}") }.padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Avatar(a.s("name").orEmpty(), size = 32.dp)
                                Spacer(Modifier.width(10.dp))
                                Text(a.s("name").orEmpty(), style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                                Pill("${a.i("missed")} missed", Tone.Danger)
                            }
                        }
                    }
                }
            }
        }
    }
    // ---------- Team leaderboard ----------
    item("mc-team-leaderboard") {
        val board = d["leaderboard"].a
        if (board.isNotEmpty()) SectionCard("Team leaderboard", pad, icon = CrmIcons.Trophy, iconTone = Tone.Gold, tone = Tone.Gold, hint = "This month's results. Tap a number to open the list.") {
            Column(Modifier.padding(bottom = 8.dp)) {
                board.forEachIndexed { i, u ->
                    if (i > 0) Hairline(inset = 16.dp)
                    val id = u.l("id") ?: 0
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.clickable(enabled = canPerf, role = Role.Button) { open("/performance?owner=$id") }, verticalAlignment = Alignment.CenterVertically) {
                            Avatar(u.s("name").orEmpty(), size = 32.dp)
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(u.s("name").orEmpty(), style = CrmText.rowTitle, color = Crm.colors.ink)
                                Text(com.archstone.connect.ui.admin.workplace.OpsDomain.roleLabel(u.s("role").orEmpty()), style = CrmText.caption, color = Crm.colors.muted)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BoardCell("Leads", u.i("leads"), Modifier.weight(1f), { leadsWith("owner=$id") })
                            BoardCell("Calls today", u.i("calls_today"), Modifier.weight(1f), if (canPerf) ({ open("/performance?owner=$id&date=today") }) else null)
                            BoardCell("Visits", u.i("visits_month"), Modifier.weight(1f), if (canPerf) ({ open("/performance?owner=$id&date=this_month") }) else null)
                            BoardCell("Booked", u.i("booked_month"), Modifier.weight(1f), bold = true, onClick = if (canPerf) ({ open("/performance?owner=$id&date=this_month") }) else ({ leadsWith("owner=$id&stage=Booked") }))
                        }
                    }
                }
            }
        }
    }
    // ---------- Top telecallers (admins and site heads) ----------
    item("mc-top-telecallers-admins-and-site-heads") {
        d["top_telecallers"]?.let { tt ->
            val rows = tt.a
            SectionCard("Top telecallers", pad, icon = CrmIcons.Trophy, iconTone = Tone.Gold, tone = Tone.Gold, hint = "This month, by bookings, then site visits, qualified leads and calls") {
                if (rows.isEmpty()) EmptyState(CrmIcons.Users, "No telecaller results yet this month", "Results show here as your telecallers call and book.", t = Tone.Gold)
                else Column(Modifier.padding(bottom = 8.dp)) {
                    rows.forEachIndexed { i, t ->
                        if (i > 0) Hairline(inset = 16.dp)
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = canPerf, role = Role.Button) { open("/performance?owner=${t.l("id") ?: 0}") }.padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Pill("${i + 1}", if (i < 3) listOf(Tone.Gold, Tone.Slate, Tone.Accent)[i] else Tone.Brand)
                            Spacer(Modifier.width(10.dp))
                            Text(t.s("name").orEmpty(), style = CrmText.rowTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${t.i("bookings")} booked · ${t.i("visits")} visits · ${t.i("qualified")} qualified · ${t.i("calls")} calls", style = CrmText.caption, color = Crm.colors.muted,
                                modifier = Modifier.width(150.dp))
                        }
                    }
                }
            }
        }
    }
    // ---------- Latest bookings (admin) ----------
    item("mc-latest-bookings-admin") {
        d["latest_bookings"]?.let { lb -> LatestBookingsCard(graph, lb.a, bookingsOk, pad, nav, now) { dash.reload(); bookings.reload() } }
    }
}

@Composable
private fun Legend(label: String, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.layout.Box(Modifier.size(width = 14.dp, height = 3.dp).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, style = CrmText.caption, color = Crm.colors.muted)
    }
}

@Composable
private fun MoneyRow(label: String, value: String, dot: Tone?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (dot != null) { Pill("", dot, dot = true); Spacer(Modifier.width(6.dp)) }
        Text(label, style = CrmText.hint, color = Crm.colors.body, modifier = Modifier.weight(1f))
        Text(value, style = CrmText.statValue.copy(fontSize = CrmText.barTitle.fontSize), color = if (dot == Tone.Danger) Crm.colors.danger else Crm.colors.ink)
    }
}

@Composable
private fun BoardCell(label: String, value: Int, modifier: Modifier, onClick: (() -> Unit)?, bold: Boolean = false) {
    Column(
        modifier.heightIn(min = 48.dp).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value.toString(), style = if (bold) CrmText.cardTitle else CrmText.label, color = Crm.colors.ink)
        Text(label, style = CrmText.caption, color = Crm.colors.muted, maxLines = 1)
    }
}

@Composable
private fun LeadSourcesCard(channels: List<JsonElement>, sources: List<JsonElement>, modifier: Modifier, leadsWith: (String) -> Unit) {
    val tabs = buildList { if (channels.isNotEmpty()) add("Channels"); if (sources.isNotEmpty()) add("Sources") }
    var picked by remember { mutableStateOf(0) }
    val tab = tabs.getOrElse(picked) { tabs.first() }
    SectionCard("Where leads come from", modifier, icon = CrmIcons.Users, iconTone = Tone.Violet, tone = Tone.Violet, hint = "Tap a source to see its leads") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (tabs.size > 1) CrmTabs(tabs.map { TabItem(it) }, picked, { picked = it })
            if (tab == "Channels") FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
                channels.forEachIndexed { ci, c ->
                    val label = c.s("label").orEmpty()
                    val members = ManagerDash.CHANNEL_GROUPS[label]
                    var menu by remember { mutableStateOf(false) }
                    val t = listOf(Tone.Brand, Tone.Violet, Tone.Teal, Tone.Gold, Tone.Ok, Tone.Accent)[ci % 6]
                    CrmCard(Modifier.weight(1f), onClick = { if (members != null) menu = true else leadsWith("source=${ManagerDash.enc(ManagerDash.channelSource(label))}") }, padding = PaddingValues(12.dp), tone = t) {
                        Column {
                            Text(label, style = CrmText.hint, color = Crm.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(c.i("value").toString(), style = CrmText.statValue.copy(fontSize = CrmText.barTitle.fontSize), color = Crm.colors.ink)
                            Text("${c.i("today")} today", style = CrmText.caption, color = Crm.colors.muted,
                                modifier = Modifier.heightIn(min = 32.dp).clickable(enabled = members == null, role = Role.Button) {
                                    leadsWith("source=${ManagerDash.enc(ManagerDash.channelSource(label))}&date=today")
                                }.padding(top = 6.dp))
                        }
                        androidx.compose.material3.DropdownMenu(menu, { menu = false }) {
                            members?.forEach { m -> androidx.compose.material3.DropdownMenuItem({ Text(m) }, { menu = false; leadsWith("source=${ManagerDash.enc(m)}") }) }
                        }
                    }
                }
            }
            else BarChart(sources.map { ChartPoint(it.s("label").orEmpty(), it.i("value").toFloat()) }, onTap = { p -> leadsWith("source=${ManagerDash.enc(p.label)}") })
        }
    }
}

@Composable
private fun LatestBookingsCard(graph: AppGraph, rows: List<JsonElement>, canBook: Boolean, modifier: Modifier, nav: HomeNav, now: Instant, onChange: () -> Unit) {
    var erasing by remember { mutableStateOf<Long?>(null) }
    val api = remember(graph) { OpsApi(graph) }
    SectionCard("Latest bookings", modifier, icon = CrmIcons.IndianRupee, iconTone = Tone.Ok, tone = Tone.Ok, action = if (canBook) "All bookings" else null, onAction = { nav.web("/bookings", "") }) {
        if (rows.isEmpty()) EmptyState(CrmIcons.IndianRupee, "No bookings yet", "Bookings show here once flats are booked.", t = Tone.Ok)
        else Column(Modifier.padding(bottom = 8.dp)) {
            rows.forEachIndexed { i, b ->
                if (i > 0) Hairline(inset = 16.dp)
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(role = Role.Button) { b.l("lead_id")?.let(nav.lead) }.padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(b.s("lead_name").orEmpty(), style = CrmText.rowTitle, color = Crm.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${b.s("project_name").orEmpty()} · ${b.s("tower").orEmpty()}-${b.s("unit_number").orEmpty()} · ${com.archstone.connect.data.CrmTime.friendly(b.s("created_at"))}",
                            style = CrmText.caption, color = Crm.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(SalesFormat.lakhs(b.d("amount_lakhs")), style = CrmText.label, color = Crm.colors.ink,
                        modifier = Modifier.clickable(enabled = canBook, role = Role.Button) { nav.web("/bookings?open=${b.l("id") ?: 0}", "") }.padding(8.dp))
                    if (b.s("status") != "active") Pill("Cancelled", Tone.Danger)
                    IconAction(CrmIcons.Trash2, "Erase booking of ${b.s("lead_name").orEmpty()}", { erasing = b.l("id") })
                }
            }
        }
    }
    erasing?.let { id -> EraseBookingSheet(api, id, { erasing = null }) { erasing = null; graph.live.emit("bookings"); onChange() } }
}
