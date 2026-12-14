@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.admin.marketing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.TabItem
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement

/**
 * Marketing AI (web /marketing, Marketing.tsx): Team, Campaign briefs, Approvals (count badge), Results, Reports and
 * Knowledge. Every change is confirmed by the server before a toast says it is done.
 */
@Composable
fun MarketingScreen(graph: AppGraph, session: Session, onBack: () -> Unit, initialTab: String = "team") {
    var tab by rememberSaveable { mutableStateOf(Growth.TABS.firstOrNull { it.first == initialTab }?.first ?: "team") }
    var openBrief by rememberSaveable { mutableStateOf(0L) }
    val team = rememberRemote(graph, "marketing/team", setOf("marketing"))
    val pending = team.data.int("pending")
    val launch = rememberLaunch()
    GrowthPage("Marketing AI", onBack = { if (openBrief != 0L) openBrief = 0L else onBack() }) {
        band("Marketing AI", "Eight agents plan, write, analyse and report. You approve anything that reaches Meta or spends money.", CrmIcons.Sparkles)
        item("tabs") {
            CrmTabs(
                Growth.TABS.map { (k, l) -> TabItem(l, count = if (k == "approvals" && pending > 0) pending else null, alert = k == "approvals" && pending > 0) },
                selected = Growth.TABS.indexOfFirst { it.first == tab }.coerceAtLeast(0),
                onSelect = { tab = Growth.TABS[it].first; openBrief = 0L },
                modifier = Modifier.padding(horizontal = 0.dp),
            )
        }
        item("body-$tab-$openBrief") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (tab) {
                    "team" -> TeamTab(graph, team) { launch { team.reload() } }
                    "briefs" -> if (openBrief != 0L) BriefView(graph, openBrief) { openBrief = 0L } else BriefsTab(graph) { openBrief = it }
                    "approvals" -> ApprovalsTab(graph) { launch { team.reload() } }
                    "results" -> ResultsTab(graph)
                    "reports" -> ReportsTab(graph)
                    "knowledge" -> KnowledgeTab(graph)
                }
            }
        }
    }
}

@Composable
private fun Loading(remote: Remote, content: @Composable (JsonElement) -> Unit) {
    val launch = rememberLaunch()
    val d = remote.data
    when {
        d != null -> content(d)
        remote.error != null -> ErrorState(remote.error!!, { launch { remote.reload() } })
        else -> SkeletonCards(3)
    }
}

// ---------- Team ----------
@Composable
private fun TeamTab(graph: AppGraph, team: Remote, reload: () -> Unit) {
    val api = rememberGrowthApi(graph)
    val runner = rememberRunner()
    val checker = rememberRunner()
    val launch = rememberLaunch()
    var question by rememberSaveable { mutableStateOf("") }
    var answer by remember { mutableStateOf<JsonElement?>(null) }
    var check by remember { mutableStateOf<JsonElement?>(null) }
    Loading(team) { data ->
        val c = data.field("connections")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!c.flag("claude") && !c.flag("gemini")) Notice("No AI key is connected, so the team shows sample answers marked “Simulated”. Add a Claude or Gemini key in Settings, Integrations to get real work.")
            CrmCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CrmTextField(question, { question = it }, label = "Ask the Marketing Director", placeholder = "e.g. Which campaign is wasting money?", singleLine = false, minLines = 2)
                    CrmButton("Ask", { launch { runner.run { api.post("marketing/ask", jsonOf("question" to question.trim())) }?.let { answer = it } } },
                        Modifier.fillMaxWidth(), ButtonVariant.Primary, icon = CrmIcons.Sparkles, enabled = question.trim().length >= 5, loading = runner.busy)
                    answer?.let { a ->
                        Hairline()
                        Text(a.str("answer"), style = CrmText.body, color = Crm.colors.ink)
                        val missing = a.strings("missing")
                        if (missing.isNotEmpty()) Text("Missing: " + missing.joinToString("; "), style = CrmText.hint, color = Crm.colors.muted)
                    }
                }
            }
            data.list("agents").forEachIndexed { i, a ->
                val uses = a.str("uses")
                val t = Growth.agentTone(uses, i)
                val last = a.field("last")
                CrmCard(tone = t) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconChip(CrmIcons.Bot, t = t, size = ChipSize.Sm)
                            Spacer(Modifier.width(10.dp))
                            Text("${i + 1}. ${a.str("name")}", style = CrmText.cardTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                        }
                        Text(a.str("job"), style = CrmText.hint, color = Crm.colors.body)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Pill(Growth.BRAIN[uses] ?: uses, if (uses == "none") Tone.Danger else if (uses == "simulated") Tone.Warn else Tone.Brand)
                            if (last.str("status") == "failed") Pill("Last run failed", Tone.Danger)
                        }
                        Text(Growth.agentRuns(a.int("runs"), last?.let { Fmt.ago(it.strOrNull("created_at")) }), style = CrmText.caption, color = Crm.colors.muted)
                        last.strOrNull("error")?.takeIf { last.str("status") == "failed" && it.isNotBlank() }?.let { Text(it, style = CrmText.caption, color = Crm.colors.dangerInk) }
                    }
                }
            }
            SectionCard("What is connected", icon = CrmIcons.ShieldCheck, iconTone = Tone.Accent, hint = "Set these up in Settings, Integrations") {
                val lines = listOf(
                    Triple(c.flag("claude"), "Claude", "Optional. Plans and writes."),
                    Triple(c.flag("gemini"), "Gemini", "Researches and analyses."),
                    Triple(c.flag("meta_ads"), "Meta Ads Manager", if (c.flag("demo")) "Not connected. Campaigns and results are simulated." else "Not connected."),
                    Triple(c.flag("meta_leads"), "Meta lead forms", "Add your page in Lead Routing."),
                    Triple(c.flag("n8n"), "n8n automation", "Optional. The CRM already runs its own schedule."),
                )
                lines.forEachIndexed { i, (ok, name, off) ->
                    if (i > 0) Hairline(inset = 16.dp)
                    ListRow(name, subtitle = if (ok) "Connected" else off, icon = if (ok) CrmIcons.CircleCheck else CrmIcons.CircleAlert, iconTone = if (ok) Tone.Ok else Tone.Warn)
                }
                if (c.flag("meta_ads")) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CrmButton("Test Meta safely", { launch { checker.run { api.post("marketing/check-meta") }?.let { check = it }; reload() } },
                            Modifier.fillMaxWidth(), icon = CrmIcons.ShieldCheck, loading = checker.busy)
                        check?.let { k ->
                            Text("${k.str("account")} · ${if (k.flag("active")) "Active" else "Not active"} · ${k.str("currency")} · ${k.str("timezone")}", style = CrmText.body, color = Crm.colors.ink)
                            val missing = k.strings("missing")
                            if (missing.isNotEmpty()) Text("Missing permissions: " + missing.joinToString(", "), style = CrmText.hint, color = Crm.colors.dangerInk)
                            else Text(if (k.list("permissions").isNotEmpty()) "The token has the permissions it needs." else "Meta did not list this token’s permissions.", style = CrmText.hint, color = Crm.colors.muted)
                            if (!k.flag("page_set")) Text("Add your Facebook Page ID before creating campaigns.", style = CrmText.hint, color = Crm.colors.warnInk)
                        }
                    }
                } else Spacer(Modifier.size(8.dp))
            }
        }
    }
}

// ---------- Briefs ----------
@Composable
private fun BriefsTab(graph: AppGraph, open: (Long) -> Unit) {
    val api = rememberGrowthApi(graph)
    val remote = rememberRemote(graph, "marketing/briefs", setOf("marketing"))
    val runner = rememberRunner()
    val launch = rememberLaunch()
    var adding by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<JsonElement?>(null) }
    Loading(remote) { data ->
        val briefs = data.list("briefs")
        SectionCard("Campaign briefs", icon = CrmIcons.FileText, hint = "Give the team a project, a goal and a budget", count = briefs.size.takeIf { it > 0 }) {
            if (briefs.isEmpty()) EmptyState(CrmIcons.FileText, "No briefs yet", "Write one, and the team returns a strategy, audience, campaign structure and ads for your review.",
                Modifier.padding(16.dp)) { CrmButton("New brief", { adding = true }, variant = ButtonVariant.Primary, icon = CrmIcons.Plus) }
            briefs.forEachIndexed { i, b ->
                if (i > 0) Hairline(inset = 16.dp)
                val status = b.str("status")
                ListRow(
                    b.str("title"),
                    subtitle = "${b.str("project")} · ${Fmt.inr(b.num("budget_inr"))} over ${b.int("days")} days · ${Fmt.ago(b.strOrNull("created_at"))}",
                    trailing = {
                        Pill(if (status == "planning") b.str("stage").ifBlank { "Working" } else Fmt.label(status), Growth.statusTone(status))
                        IconAction(CrmIcons.Trash2, "Delete ${b.str("title")}", { deleting = b })
                    },
                    onClick = { open(b.long("id")) },
                )
            }
            if (briefs.isNotEmpty()) Column(Modifier.padding(16.dp)) { CrmButton("New brief", { adding = true }, Modifier.fillMaxWidth(), ButtonVariant.Primary, icon = CrmIcons.Plus) }
        }
        if (adding) NewBriefSheet(api, data.list("projects"), onDone = { id -> adding = false; if (id != null) { launch { remote.reload() }; open(id) } })
    }
    deleting?.let { b ->
        ConfirmDialog("Delete this brief?", "The brief “${b.str("title")}” and the team's work on it will be removed.", "Delete", danger = true,
            onConfirm = { deleting = null; launch { runner.run("Brief deleted") { api.delete("marketing/briefs/${b.long("id")}") }; remote.reload() } },
            onDismiss = { deleting = null })
    }
}

@Composable
private fun NewBriefSheet(api: GrowthApi, projects: List<JsonElement>, onDone: (Long?) -> Unit) {
    val runner = rememberRunner()
    val launch = rememberLaunch()
    var d by remember { mutableStateOf(Growth.BriefDraft(projects.firstOrNull()?.long("id")?.toString() ?: "", "", "", "", "14", "")) }
    val chosen = projects.firstOrNull { it.long("id").toString() == d.projectId }
    val problem = Growth.briefProblem(d)
    CrmBottomSheet(onDismiss = { onDone(null) }, title = "New campaign brief", icon = CrmIcons.Sparkles) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OptionField("Project", d.projectId, projects.map { it.long("id").toString() to "${it.str("name")}, ${it.str("location")}" }, { d = d.copy(projectId = it) })
            if (chosen != null && !chosen.flag("has_rera")) Notice("This project has no MahaRERA number yet, so the team can draft but the campaign will be blocked. Add the number under Projects.")
            CrmTextField(d.title, { d = d.copy(title = it.take(80)) }, label = "Campaign name", placeholder = "December site visits")
            CrmTextField(d.goal, { d = d.copy(goal = it.take(300)) }, label = "Goal", placeholder = "Qualified leads who book a site visit")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CrmTextField(d.budget, { d = d.copy(budget = it.filter(Char::isDigit)) }, Modifier.weight(1.4f), label = "Total budget (₹)",
                    supporting = "The team may divide this, never raise it.", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                CrmTextField(d.days, { d = d.copy(days = it.filter(Char::isDigit)) }, Modifier.weight(1f), label = "Days", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            CrmTextField(d.notes, { d = d.copy(notes = it.take(2000)) }, label = "Verified facts and notes", singleLine = false, minLines = 3,
                supporting = "Possession date, amenities, offers. The team uses only what is written here and on the project.")
            if (problem != null && (d.title.isNotBlank() || d.budget.isNotBlank())) Text(problem, style = CrmText.hint, color = Crm.colors.warnInk)
            SheetActions("Start the team", {
                launch {
                    val made = runner.run { api.post("marketing/briefs", Growth.briefBody(d)) } ?: return@launch
                    val id = made.long("id")
                    runner.run("The team has started") { api.post("marketing/briefs/$id/plan") }
                    onDone(id)
                }
            }, secondary = "Cancel", onSecondary = { onDone(null) }, enabled = problem == null, loading = runner.busy)
        }
    }
}

@Composable
private fun BriefView(graph: AppGraph, id: Long, onBack: () -> Unit) {
    val api = rememberGrowthApi(graph)
    val remote = rememberRemote(graph, "marketing/briefs/$id", setOf("marketing"))
    val runner = rememberRunner()
    val launch = rememberLaunch()
    val planning = remote.data.field("brief").str("status") == "planning"
    LaunchedEffect(planning) { while (planning) { delay(4000); remote.reload() } }
    CrmButton("All briefs", onBack, size = ButtonSize.Sm, icon = CrmIcons.ArrowLeft, variant = ButtonVariant.Ghost)
    Loading(remote) { data ->
        val brief = data.field("brief")
        val plan = data.field("plan")
        val p = plan.field("payload")
        val work = data.list("work")
        val status = brief.str("status")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CrmCard(tone = Growth.statusTone(status)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(brief.str("title"), style = CrmText.cardTitle, color = Crm.colors.ink)
                    Text("${brief.str("project")} · ${Fmt.inr(brief.num("budget_inr"))} over ${brief.int("days")} days", style = CrmText.hint, color = Crm.colors.muted)
                    Pill(Fmt.label(status), Growth.statusTone(status))
                    if (Growth.canPlan(status, plan?.str("status"))) CrmButton(if (work.isNotEmpty()) "Plan again" else "Start the team",
                        { launch { runner.run("The team has started") { api.post("marketing/briefs/$id/plan") }; remote.reload() } },
                        Modifier.fillMaxWidth(), icon = CrmIcons.RefreshCw, loading = runner.busy)
                }
            }
            if (planning) CrmCard { InlineLoader((brief.str("stage").ifBlank { "The team is working" }) + "…") }
            if (status == "failed") ErrorNote("The team stopped: ${brief.str("error")}")
            if (plan != null) {
                val ps = plan.str("status")
                SectionCard("Campaign draft: ${plan.str("name")}",
                    hint = "${Fmt.inr(p.num("daily_budget_inr"))} a day for ${p.int("days")} days · objective ${p.str("objective").removePrefix("OUTCOME_")}") {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { if (plan.flag("simulated")) SimulatedPill(); Pill(Fmt.label(ps), Growth.statusTone(ps)) }
                        plan.list("issues").forEach { iss ->
                            val (l, t) = Growth.issueBadge(iss.str("level"))
                            Row(verticalAlignment = Alignment.Top) { Pill(l, t); Spacer(Modifier.width(8.dp)); Text(iss.str("text"), style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f)) }
                        }
                        BlockList("Ad sets", p.list("adsets").map { s ->
                            val tg = s.field("targeting")
                            "${s.str("name")}: ${Fmt.inr(s.num("daily_budget_inr"))} a day · ${tg.str("center")}, ${tg.str("radius_km")} km · everyone aged 18 to 65+ · ${tg.strings("interests").joinToString(", ").ifBlank { "no interests" }}"
                        })
                        p.list("ads").forEach { ad ->
                            CrmCard(padding = PaddingValues(12.dp)) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("${ad.str("name")} · ${ad.str("cta").replace('_', ' ').lowercase()}", style = CrmText.caption, color = Crm.colors.muted)
                                    Text(ad.str("headline"), style = CrmText.rowTitle, color = Crm.colors.ink)
                                    Text(ad.str("primary_text"), style = CrmText.body, color = Crm.colors.ink)
                                    if (ad.str("description").isNotBlank()) Text(ad.str("description"), style = CrmText.hint, color = Crm.colors.muted)
                                }
                            }
                        }
                        if (ps == "draft") Text("Open the Approvals tab to create this in Meta as paused. Nothing is spent until you switch it on.", style = CrmText.hint, color = Crm.colors.muted)
                        if (ps == "in_meta_paused" || ps == "paused") CrmButton("Ask to switch on",
                            { launch { runner.run("Request added to Approvals") { api.post("marketing/plans/${plan.long("id")}/switch", jsonOf("on" to true)) } } },
                            Modifier.fillMaxWidth(), ButtonVariant.Primary, icon = CrmIcons.Play, loading = runner.busy)
                        if (ps == "live") CrmButton("Ask to pause",
                            { launch { runner.run("Request added to Approvals") { api.post("marketing/plans/${plan.long("id")}/switch", jsonOf("on" to false)) } } },
                            Modifier.fillMaxWidth(), loading = runner.busy)
                    }
                }
            }
            work.filter { it.str("agent") != "builder" }.forEach { AgentWork(it) }
        }
    }
}

@Composable
private fun AgentWork(w: JsonElement) {
    val o = w.field("output")
    val agent = w.str("agent")
    val ok = w.str("status") == "ok"
    SectionCard(Growth.AGENT_HEAD[agent] ?: agent, icon = CrmIcons.Bot, hint = if (w.str("status") == "failed") null else Growth.BRAIN[w.str("provider")] ?: w.str("provider"),
        tone = if (w.str("status") == "failed") Tone.Danger else null) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (w.flag("simulated")) SimulatedPill()
            if (w.str("status") == "failed") ErrorNote(w.str("error"))
            if (ok) when (agent) {
                "director" -> {
                    Text(o.str("summary"), style = CrmText.body, color = Crm.colors.ink)
                    BlockText("Positioning", o.str("positioning"))
                    BlockList("Key messages", o.strings("key_messages"))
                    BlockText("Funnel", o.str("funnel"))
                    BlockList("Budget split", o.list("budget_split").map { "${it.str("name")}: ${it.str("percent")}%. ${it.str("why")}" })
                    BlockText("Estimate", "About ${o.str("expected_leads")} leads at around ${Fmt.inr(o.num("target_cpl_inr"))} each. An estimate, not a promise.")
                    BlockList("Risks", o.strings("risks"))
                    BlockList("Questions for you", o.strings("questions_for_owner"))
                }
                "audience" -> {
                    o.list("personas").forEach { p ->
                        Block(p.str("name")) {
                            Text(p.str("description"), style = CrmText.body, color = Crm.colors.ink)
                            Text("Wants: ${p.strings("motivations").joinToString(", ")}. Worries: ${p.strings("objections").joinToString(", ")}.", style = CrmText.hint, color = Crm.colors.muted)
                        }
                    }
                    BlockText("Where", "${o.str("center")}, within ${o.str("radius_km")} km. Nearby: ${o.strings("nearby_areas").joinToString(", ")}")
                    BlockText("Interests", o.strings("interests").joinToString(", "))
                    BlockList("Compliance", o.strings("compliance_notes"))
                }
                "strategist" -> {
                    BlockText("Objective", "${o.str("objective").removePrefix("OUTCOME_")} · ${o.str("lead_method").replace('_', ' ')} · ${o.str("placements").replace('_', ' ')}")
                    BlockList("Ad sets", o.list("adsets").map { "${it.str("name")}: ${it.str("share_percent")}% of budget" })
                    BlockList("Lead form questions", o.strings("form_questions"))
                    BlockText("Why", o.str("rationale"))
                }
                "creative" -> {
                    BlockList("Hooks", o.strings("hooks"))
                    val reel = o.field("reel_script")
                    BlockList("Reel script: ${reel.str("title")} (${reel.str("duration_seconds")}s)", reel.list("scenes").map {
                        "${it.str("seconds")}s · ${it.str("visual")} · “${it.str("voiceover")}” · Text: ${it.str("on_screen_text")}"
                    })
                    BlockText("Video brief (for Adobe or your editor)", o.str("video_brief"))
                    val cb = o.field("canva_brief")
                    Block("Canva brief") {
                        Text("${cb.str("format")}. ${cb.str("layout")}. Colours: ${cb.str("colours")}. Image: ${cb.str("image_direction")}", style = CrmText.body, color = Crm.colors.ink)
                        Bullets(cb.strings("text_blocks"))
                    }
                }
            }
        }
    }
}

// ---------- Approvals ----------
@Composable
private fun ApprovalsTab(graph: AppGraph, changed: () -> Unit) {
    val api = rememberGrowthApi(graph)
    val remote = rememberRemote(graph, "marketing/actions", setOf("marketing"))
    val runner = rememberRunner()
    val launch = rememberLaunch()
    var confirming by remember { mutableStateOf<JsonElement?>(null) }
    fun decide(a: JsonElement, approve: Boolean) = launch {
        runner.run(if (approve) "Done" else "Rejected") { api.post("marketing/actions/${a.long("id")}", jsonOf("approve" to approve)) }
        remote.reload(); changed()
    }
    Loading(remote) { data ->
        val all = data.list("actions")
        val waiting = all.filter { it.str("status") == "pending" }
        val past = all.filter { it.str("status") != "pending" }
        val canApprove = data.flag("can_approve")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("Waiting for you", icon = CrmIcons.UserCheck, iconTone = Tone.Warn, count = waiting.size.takeIf { it > 0 },
                hint = "The team cannot spend money or change a campaign without an approval here") {
                if (waiting.isEmpty()) EmptyState(CrmIcons.CircleCheck, "Nothing is waiting", "New requests from the team appear here.", Modifier.padding(16.dp), t = Tone.Ok)
                waiting.forEachIndexed { i, a ->
                    if (i > 0) Hairline()
                    val kind = a.str("kind")
                    val pl = a.field("payload")
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Pill(Growth.KIND[kind] ?: kind, Growth.kindTone(kind))
                        Text(a.str("campaign"), style = CrmText.rowTitle, color = Crm.colors.ink)
                        Text("from ${if (a.str("source") == "person") "a team member" else "the ${a.str("source")} agent"} · ${Fmt.ago(a.strOrNull("created_at"))}", style = CrmText.caption, color = Crm.colors.muted)
                        WhatChanges("Action", a.str("reason")); WhatChanges("Data", pl.str("data")); WhatChanges("Expected result", pl.str("expected"))
                        WhatChanges("Risk", pl.str("risk")); WhatChanges("Cost", pl.str("cost"))
                        if (canApprove) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CrmButton(if (kind == "advice") "Noted" else "Approve", { if (kind == "activate") confirming = a else decide(a, true) },
                                Modifier.weight(1f), ButtonVariant.Primary, icon = CrmIcons.Check, loading = runner.busy, haptic = true)
                            CrmButton("Reject", { decide(a, false) }, Modifier.weight(1f), icon = CrmIcons.X, enabled = !runner.busy)
                        } else Text("Waiting for someone who can approve.", style = CrmText.hint, color = Crm.colors.muted)
                    }
                }
            }
            if (past.isNotEmpty()) SectionCard("History", icon = CrmIcons.History, count = past.size) {
                past.forEachIndexed { i, a ->
                    if (i > 0) Hairline(inset = 16.dp)
                    val st = a.str("status")
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Pill(Fmt.label(st), Growth.statusTone(st)); Spacer(Modifier.width(8.dp))
                            Text(Growth.KIND[a.str("kind")] ?: a.str("kind"), style = CrmText.rowTitle, color = Crm.colors.ink)
                        }
                        Text(a.str("campaign"), style = CrmText.body, color = Crm.colors.ink)
                        if (a.str("result").isNotBlank()) Text(a.str("result"), style = CrmText.hint, color = Crm.colors.muted)
                        Text("${a.str("reviewer")} · ${Fmt.dateTime(a.strOrNull("reviewed_at"))}", style = CrmText.caption, color = Crm.colors.muted)
                    }
                }
            }
        }
    }
    confirming?.let { a ->
        ConfirmDialog("Switch on “${a.str("campaign")}”?", "Meta starts spending money. ${a.field("payload").str("cost")}", "Switch on", danger = true,
            onConfirm = { confirming = null; decide(a, true) }, onDismiss = { confirming = null })
    }
}

@Composable
private fun WhatChanges(k: String, v: String) {
    if (v.isBlank()) return
    Column { Text(k.uppercase(), style = CrmText.overline.copy(fontSize = CrmText.caption.fontSize), color = Crm.colors.muted); Text(v, style = CrmText.body, color = Crm.colors.ink) }
}

// ---------- Results ----------
private data class Tile(val label: String, val value: String, val icon: ImageVector?, val tone: Tone, val hint: String? = null, val alert: Boolean = false)

@Composable
private fun Tiles(tiles: List<Tile>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        tiles.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { t -> StatTile(t.label, t.value, Modifier.weight(1f), t = t.tone, icon = t.icon, hint = t.hint, alert = t.alert) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ResultsTab(graph: AppGraph) {
    val api = rememberGrowthApi(graph)
    var days by rememberSaveable { mutableStateOf("7") }
    var tick by remember { mutableIntStateOf(0) }
    val remote = rememberRemote(graph, "marketing/performance?days=$days", setOf("marketing", "leads"), tick)
    val sync = rememberRunner()
    val review = rememberRunner()
    val launch = rememberLaunch()
    var found by remember { mutableStateOf<JsonElement?>(null) }
    Segmented(Growth.PERIODS.map { SegmentOption(it.first, it.second) }, days, { days = it })
    Loading(remote) { data ->
        val t = data.field("totals")
        val pl = data.field("pipeline")
        val campaigns = data.list("campaigns")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (data.flag("simulated")) { SimulatedPill(); Spacer(Modifier.width(8.dp)) }
                Text(data.strOrNull("synced_at")?.let { "Updated ${Fmt.ago(it)}" } ?: "Not updated yet", style = CrmText.hint, color = Crm.colors.muted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Update results", { launch { sync.run("Results updated") { api.post("marketing/sync") }; tick++ } }, Modifier.weight(1f), icon = CrmIcons.RefreshCw, loading = sync.busy)
                CrmButton("Ask the team", { launch { review.run { api.post("marketing/review", jsonOf("days" to days.toInt())) }?.let { found = it } } },
                    Modifier.weight(1f), ButtonVariant.Primary, icon = CrmIcons.Bot, enabled = campaigns.isNotEmpty(), loading = review.busy)
            }
            Tiles(listOf(
                Tile("Spend", Fmt.inr(t.num("spend")), CrmIcons.Wallet, Tone.Gold),
                Tile("Leads", t.long("leads").toString(), CrmIcons.Users, Tone.Brand),
                Tile("Cost per lead", Fmt.inr(t.num("cpl")), CrmIcons.IndianRupee, Tone.Accent),
                Tile("Qualified leads", t.long("qualified").toString(), CrmIcons.UserCheck, Tone.Ok, hint = "From your CRM"),
                Tile("Cost per qualified lead", Fmt.inr(t.num("cost_per_qualified")), CrmIcons.Target, Tone.Violet),
            ))
            found?.let { f ->
                val an = f.field("analysis")
                SectionCard("Performance Analyst", icon = CrmIcons.Bot, hint = "${f.int("proposed")} suggestion${if (f.int("proposed") == 1) "" else "s"} added to Approvals") {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (f.flag("simulated")) SimulatedPill()
                        Text(an.str("headline"), style = CrmText.rowTitle, color = Crm.colors.ink)
                        BlockList("Strong", an.list("strong").map { "${it.str("campaign")}: ${it.str("why")}" })
                        BlockList("Weak", an.list("weak").map { "${it.str("campaign")}: ${it.str("why")}" })
                        BlockList("Observations", an.strings("observations"))
                    }
                }
            }
            SectionCard("Campaigns", icon = CrmIcons.BarChart3, hint = "Meta figures beside what your sales team made of the leads", count = campaigns.size.takeIf { it > 0 }) {
                if (campaigns.isEmpty()) EmptyState(CrmIcons.BarChart3, "No results yet", "Choose “Update results” to fetch them from Meta.", Modifier.padding(16.dp))
                campaigns.forEachIndexed { i, c ->
                    if (i > 0) Hairline()
                    val crm = c.field("crm")
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(c.str("campaign"), style = CrmText.rowTitle, color = Crm.colors.ink)
                        FigureGrid(listOf(
                            "Spend" to Fmt.inr(c.num("spend")), "CPM" to Fmt.inr(c.num("cpm")),
                            "CTR" to (c.num("ctr")?.let { "${c.str("ctr")}%" } ?: "—"), "CPC" to (c.num("cpc")?.let { "₹${c.str("cpc")}" } ?: "—"),
                            "Leads" to c.str("leads").ifBlank { "—" }, "CPL" to Fmt.inr(c.num("cpl")),
                            "Qualified" to crm.str("qualified").ifBlank { "—" }, "Visits" to crm.str("visits").ifBlank { "—" },
                            "Booked" to crm.str("booked").ifBlank { "—" }, "Per qualified" to Fmt.inr(c.num("cost_per_qualified")),
                            "Per booking" to Fmt.inr(c.num("cost_per_booking")),
                        ))
                    }
                }
            }
            Text("FUNNEL HEALTH", style = CrmText.overline, color = Crm.colors.muted)
            Tiles(listOf(
                Tile("Hot leads, no follow-up", pl.long("hot_waiting").toString(), CrmIcons.Flame, Tone.Danger, alert = pl.long("hot_waiting") > 0),
                Tile("Overdue follow-ups", pl.long("overdue_followups").toString(), CrmIcons.AlarmClock, Tone.Danger, alert = pl.long("overdue_followups") > 0),
                Tile("Unassigned leads", pl.long("unassigned").toString(), CrmIcons.Users, Tone.Warn),
                Tile("Waiting for first call", pl.long("awaiting_first_response").toString(), CrmIcons.Eye, Tone.Accent),
                Tile("Site visits, next 7 days", pl.long("visits_next_7_days").toString(), CrmIcons.Target, Tone.Ok),
            ))
        }
    }
}

@Composable
fun FigureGrid(figures: List<Pair<String, String>>, columns: Int = 3) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        figures.chunked(columns).forEach { row ->
            Row {
                row.forEach { (k, v) -> MiniFigure(k, v, Modifier.weight(1f)) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

// ---------- Reports ----------
@Composable
private fun ReportsTab(graph: AppGraph) {
    val api = rememberGrowthApi(graph)
    val remote = rememberRemote(graph, "marketing/reports", setOf("marketing"))
    val runner = rememberRunner()
    val launch = rememberLaunch()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("daily", "weekly", "monthly").forEach { p ->
            CrmButton("${Fmt.label(p)}", { launch { runner.run("Report ready") { api.post("marketing/reports", jsonOf("period" to p)) }; remote.reload() } },
                Modifier.weight(1f), icon = CrmIcons.Plus, size = ButtonSize.Sm, enabled = !runner.busy)
        }
    }
    if (runner.busy) InlineLoader("Writing the report")
    Loading(remote) { data ->
        val reports = data.list("reports")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (reports.isEmpty()) CrmCard { EmptyState(CrmIcons.BarChart3, "No reports yet", "With Meta connected, the daily report is written each morning at 9, the weekly one on Monday and the monthly one on the 1st.") }
            reports.forEach { r ->
                val d = r.field("data")
                SectionCard(d.str("title"), icon = CrmIcons.FileText, hint = "${r.str("from_day")} to ${r.str("to_day")} · ${Fmt.dateTime(r.strOrNull("created_at"))}") {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (r.flag("simulated")) SimulatedPill()
                        BlockText("Status", d.str("status"))
                        BlockList("Performance", d.strings("performance"))
                        BlockList("Problems", d.strings("problems"))
                        BlockList("Opportunities", d.strings("opportunities"))
                        BlockList("Urgent", d.strings("urgent"))
                        BlockList("Approval required", d.list("approval_required").map { "${Growth.KIND[it.str("kind")] ?: it.str("kind")}: ${it.str("campaign")}" })
                        BlockList("AI actions completed", d.list("ai_actions").map { "${Growth.KIND[it.str("kind")] ?: it.str("kind")}: ${it.str("campaign")}. ${it.str("result")}" })
                        BlockList("Next priorities", d.strings("next_priorities"), numbered = true)
                    }
                }
            }
        }
    }
}

// ---------- Knowledge ----------
@Composable
private fun KnowledgeTab(graph: AppGraph) {
    val api = rememberGrowthApi(graph)
    val remote = rememberRemote(graph, "marketing/knowledge")
    val runner = rememberRunner()
    val launch = rememberLaunch()
    var notes by rememberSaveable { mutableStateOf<String?>(null) }
    Loading(remote) { data ->
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("Your company notes", icon = CrmIcons.StickyNote, hint = "Verified facts every agent may use: developer record, standing offers, brand voice, things never to say") {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CrmTextField(notes ?: data.str("notes"), { notes = it.take(8000) }, label = "Notes", singleLine = false, minLines = 8,
                        placeholder = "Example:\nWe sell for developers; never call ourselves the builder.\nBank approvals: SBI, HDFC.\nTone: warm, no exclamation marks.")
                    CrmButton("Save", { launch { if (runner.run("Notes saved") { api.put("marketing/knowledge", jsonOf("notes" to (notes ?: ""))) } != null) { notes = null; remote.reload() } } },
                        Modifier.fillMaxWidth(), ButtonVariant.Primary, enabled = notes != null, loading = runner.busy)
                }
            }
            SectionCard("Built-in market knowledge", icon = CrmIcons.BrainCircuit,
                hint = "Mumbai, Navi Mumbai, Thane and the wider region, plus proven lead generation practice. Used for thinking; ads state only your project facts.") {
                Text(data.str("built_in"), style = CrmText.hint, color = Crm.colors.body, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp).heightIn(max = 520.dp).verticalScroll(rememberScrollState()))
            }
        }
    }
}
