@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.admin.routing

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Directory
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.marketing.FilterPill
import com.archstone.connect.ui.admin.marketing.FilterRow
import com.archstone.connect.ui.admin.marketing.Fmt
import com.archstone.connect.ui.admin.marketing.Growth
import com.archstone.connect.ui.admin.marketing.GrowthPage
import com.archstone.connect.ui.admin.marketing.MiniFigure
import com.archstone.connect.ui.admin.marketing.OptionField
import com.archstone.connect.ui.admin.marketing.Remote
import com.archstone.connect.ui.admin.marketing.band
import com.archstone.connect.ui.admin.marketing.field
import com.archstone.connect.ui.admin.marketing.flag
import com.archstone.connect.ui.admin.marketing.int
import com.archstone.connect.ui.admin.marketing.jsonOf
import com.archstone.connect.ui.admin.marketing.list
import com.archstone.connect.ui.admin.marketing.long
import com.archstone.connect.ui.admin.marketing.num
import com.archstone.connect.ui.admin.marketing.rememberGrowthApi
import com.archstone.connect.ui.admin.marketing.rememberLaunch
import com.archstone.connect.ui.admin.marketing.rememberRemote
import com.archstone.connect.ui.admin.marketing.rememberRunner
import com.archstone.connect.ui.admin.marketing.str
import com.archstone.connect.ui.admin.marketing.strOrNull
import com.archstone.connect.ui.admin.marketing.strings
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.lead.SharedLeads
import com.archstone.connect.ui.lead.SharedRules
import com.archstone.connect.data.call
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
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PasswordField
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.design.TabItem
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val TABS = listOf("campaigns" to "Campaigns", "rules" to "Mappings", "meta" to "Meta pages", "feedback" to "Meta feedback")

/**
 * Lead routing (web /routing, LeadRouting.tsx): recent campaigns (map one in a tap), mappings (on/off, edit, delete,
 * apply now), connected Facebook pages (pull now, disconnect, connect) and Meta conversions feedback.
 * [onOpenLeads] opens the leads list with a query such as `campaign=X` or `owner=none&campaign=X`.
 */
@Composable
fun LeadRoutingScreen(graph: AppGraph, session: Session, onBack: () -> Unit, onOpenLeads: (String) -> Unit = {}, initialTab: String = "campaigns") {
    var tab by rememberSaveable { mutableStateOf(TABS.firstOrNull { it.first == initialTab }?.first ?: "campaigns") }
    var editing by remember { mutableStateOf<Growth.RuleDraft?>(null) }
    var cf by remember { mutableStateOf(Growth.CampaignFilter()) }
    val remote = rememberRemote(graph, "routing", setOf("leads"))
    val launch = rememberLaunch()
    val data = remote.data
    GrowthPage("Lead Routing", onBack, bottom = { CrmButton("New mapping", { editing = Growth.RuleDraft() }, Modifier.fillMaxWidth(), ButtonVariant.Primary, ButtonSize.Lg, icon = CrmIcons.Plus, haptic = true) }) {
        band("Lead Routing", "Which campaign goes to which people, automatically", CrmIcons.Shuffle)
        item("tabs") {
            CrmTabs(TABS.map { (k, l) ->
                TabItem(l, count = when (k) { "campaigns" -> data.list("campaigns").size; "rules" -> data.list("rules").size; "meta" -> data.list("pages").size; else -> null }?.takeIf { data != null })
            }, TABS.indexOfFirst { it.first == tab }, { tab = TABS[it].first })
        }
        if (tab == "feedback") item("feedback") { Feedback(graph) }
        else if (data == null) item("state") { if (remote.error != null) ErrorState(remote.error!!, { launch { remote.reload() } }) else SkeletonCards(3) }
        else item("body-$tab") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (tab) {
                    "campaigns" -> Campaigns(data, cf, { cf = it }, onOpenLeads) { name -> editing = Growth.RuleDraft(name = name, campaign = name) }
                    "rules" -> Rules(graph, data, remote, { editing = Growth.ruleDraft(it) })
                    "meta" -> MetaPages(graph, data, remote)
                }
            }
        }
    }
    editing?.let { d -> RuleForm(graph, session, d) { editing = null; launch { remote.reload() } } }
}

@Composable
private fun Campaigns(data: JsonElement, f: Growth.CampaignFilter, setF: (Growth.CampaignFilter) -> Unit, onOpenLeads: (String) -> Unit, onMap: (String) -> Unit) {
    val all = data.list("campaigns")
    val rows = Growth.filterCampaigns(all, f)
    val missing = all.count { it.strOrNull("rule").isNullOrBlank() }
    if (missing > 0) Notice("$missing recent ${if (missing == 1) "campaign has" else "campaigns have"} no mapping, so those leads use the default routing.")
    SearchField(f.q, { setF(f.copy(q = it)) }, "Search campaigns")
    FilterRow(f.active, { setF(Growth.CampaignFilter()) }) {
        FilterPill("Mapping", f.mapped, listOf("yes" to "Mapped", "no" to "Not mapped"), { setF(f.copy(mapped = it)) })
        FilterPill("Source", f.source, Growth.options(all, "source").map { it to it }, { setF(f.copy(source = it)) })
    }
    Text("${rows.size} of ${all.size} campaigns", style = CrmText.caption, color = Crm.colors.muted)
    if (rows.isEmpty()) CrmCard { EmptyState(CrmIcons.BarChart3, "No campaigns in the last 30 days", "They appear here as soon as leads arrive.") }
    rows.forEach { c ->
        val name = c.str("campaign")
        val enc = android.net.Uri.encode(name)
        val leads = c.long("leads"); val booked = c.long("booked"); val waiting = c.long("unassigned")
        CrmCard(onClick = { onOpenLeads("campaign=$enc") }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, style = CrmText.rowTitle, color = Crm.colors.ink)
                Text("${c.str("source")} · last lead ${Fmt.ago(c.strOrNull("last_at"))}", style = CrmText.hint, color = Crm.colors.muted)
                val people = c.list("people")
                if (people.isNotEmpty()) Text(people.joinToString(" · ") { "${it.str("name")} ${it.long("leads")}" }, style = CrmText.hint, color = Crm.colors.muted)
                Row {
                    MiniFigure("Leads", leads.toString(), Modifier.weight(1f))
                    MiniFigure("Waiting", waiting.toString(), Modifier.weight(1f), onClick = if (waiting > 0) ({ onOpenLeads("owner=none&campaign=$enc") }) else null)
                    MiniFigure("Visits", c.long("visits").toString(), Modifier.weight(1f))
                    MiniFigure("Booked", booked.toString(), Modifier.weight(1f))
                }
                if (leads > 0) {
                    Row { Text("Turned into bookings", style = CrmText.caption, color = Crm.colors.muted, modifier = Modifier.weight(1f)); Text("${Growth.bookingShare(booked, leads)}%", style = CrmText.caption, color = Crm.colors.muted) }
                    ProgressBar(booked.toFloat() / leads, t = Tone.Ok, height = 6.dp)
                }
                val rule = c.strOrNull("rule")
                if (!rule.isNullOrBlank()) Pill(rule, Tone.Ok, icon = CrmIcons.Shuffle)
                else CrmButton("Map campaign", { onMap(name) }, Modifier.fillMaxWidth(), ButtonVariant.Primary, ButtonSize.Sm, icon = CrmIcons.Shuffle)
            }
        }
    }
}

@Composable
private fun Rules(graph: AppGraph, data: JsonElement, remote: Remote, onEdit: (JsonElement) -> Unit) {
    val api = rememberGrowthApi(graph)
    val runner = rememberRunner()
    val launch = rememberLaunch()
    val snack = LocalSnackbar.current
    var deleting by remember { mutableStateOf<JsonElement?>(null) }
    val unassigned = data.long("unassigned")
    if (unassigned > 0) CrmCard(tone = Tone.Warn) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("$unassigned ${if (unassigned == 1L) "lead is" else "leads are"} waiting without anyone assigned.", style = CrmText.body, color = Crm.colors.ink)
            CrmButton("Apply mappings now", {
                launch {
                    runner.run { api.post("routing/apply") }?.let { r ->
                        snack.showSnackbar("${r.long("assigned")} leads assigned" + if (r.long("waiting") > 0) ", ${r.long("waiting")} have no matching rule" else "")
                    }
                    remote.reload()
                }
            }, Modifier.fillMaxWidth(), icon = CrmIcons.Shuffle, loading = runner.busy)
        }
    }
    val rules = data.list("rules")
    SectionCard("Mappings", icon = CrmIcons.Shuffle, count = rules.size.takeIf { it > 0 }, hint = "Lower order numbers are checked first") {
        if (rules.isEmpty()) EmptyState(CrmIcons.Users, "No mappings yet", "Map a campaign to the people who should work its leads.", Modifier.padding(16.dp))
        rules.forEachIndexed { i, r ->
            if (i > 0) Hairline()
            val on = r.flag("enabled")
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(r.str("name"), style = CrmText.rowTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                    Pill(if (on) "On" else "Off", if (on) Tone.Ok else Tone.Slate)
                }
                Text(Growth.ruleMatchLine(r), style = CrmText.hint, color = Crm.colors.muted)
                Text(Growth.rulePeopleLine(r), style = CrmText.hint, color = Crm.colors.muted)
                Text("Order ${r.long("priority")}", style = CrmText.caption, color = Crm.colors.muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CrmButton(if (on) "Turn off" else "Turn on", {
                        launch { runner.run(if (on) "${r.str("name")} turned off" else "${r.str("name")} turned on") { api.put("routing/rules/${r.long("id")}", Growth.ruleBody(Growth.ruleDraft(r), enabled = !on)) }; remote.reload() }
                    }, Modifier.weight(1f), size = ButtonSize.Sm, icon = CrmIcons.Power, enabled = !runner.busy)
                    CrmButton("Edit", { onEdit(r) }, Modifier.weight(1f), size = ButtonSize.Sm, icon = CrmIcons.Pencil)
                    IconAction(CrmIcons.Trash2, "Delete mapping", { deleting = r }, t = Tone.Danger)
                }
            }
        }
    }
    deleting?.let { r ->
        ConfirmDialog("Delete this mapping?", "“${r.str("name")}” stops routing leads. Leads already assigned keep their owner.", "Delete", danger = true,
            onConfirm = { deleting = null; launch { runner.run("Mapping deleted") { api.delete("routing/rules/${r.long("id")}") }; remote.reload() } },
            onDismiss = { deleting = null })
    }
}

@Composable
private fun MetaPages(graph: AppGraph, data: JsonElement, remote: Remote) {
    val api = rememberGrowthApi(graph)
    val runner = rememberRunner()
    val launch = rememberLaunch()
    val snack = LocalSnackbar.current
    val context = LocalContext.current
    var pageId by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<JsonElement?>(null) }
    if (!data.flag("webhook_ready")) Notice("Instant delivery is off until the verify token and Meta app secret are added under Settings, Integrations, WhatsApp replies webhook. The 15-minute pull still works once a page is connected.")
    val pages = data.list("pages")
    SectionCard("Connected Facebook pages", icon = CrmIcons.Link2, count = pages.size.takeIf { it > 0 }, hint = "Leads arrive instantly. A pull every 15 minutes catches anything missed.") {
        if (pages.isEmpty()) EmptyState(CrmIcons.Smartphone, "No pages connected", "Connect a Facebook page below and new leads arrive here by themselves.", Modifier.padding(16.dp))
        pages.forEachIndexed { i, p ->
            if (i > 0) Hairline()
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(p.str("name").ifBlank { p.str("page_id") }, style = CrmText.rowTitle, color = Crm.colors.ink)
                Text("${p.strOrNull("last_sync_at")?.let { "Last pull ${Fmt.dateTime(it)}" } ?: "Not pulled yet"} · ${p.long("leads_pulled")} recovered", style = CrmText.hint, color = Crm.colors.muted)
                if (p.str("last_error").isNotBlank()) Text(p.str("last_error"), style = CrmText.hint, color = Crm.colors.dangerInk)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CrmButton("Pull now", { launch { runner.run("Pulled") { api.post("meta-pages/${p.long("id")}/sync") }; remote.reload() } }, Modifier.weight(1f), size = ButtonSize.Sm, icon = CrmIcons.RefreshCw, loading = runner.busy)
                    IconAction(CrmIcons.Trash2, "Disconnect page", { removing = p }, t = Tone.Danger)
                }
            }
        }
    }
    CrmCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Connect a page", style = CrmText.cardTitle, color = Crm.colors.ink)
            Text("Your access token is stored encrypted and is never shown again.", style = CrmText.hint, color = Crm.colors.muted)
            CrmTextField(pageId, { pageId = it.filter(Char::isDigit) }, label = "Facebook Page ID", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            PasswordField(token, { token = it }, "Page access token")
            CrmButton("Connect page", {
                launch { if (runner.run("Page connected") { api.post("meta-pages", jsonOf("page_id" to pageId, "token" to token)) } != null) { pageId = ""; token = ""; remote.reload() } }
            }, Modifier.fillMaxWidth(), ButtonVariant.Primary, icon = CrmIcons.Link2, enabled = pageId.isNotBlank() && token.length >= 20, loading = runner.busy)
            val hook = data.str("webhook_url")
            if (hook.isNotBlank()) {
                Hairline()
                Text("Webhook address for Meta", style = CrmText.label, color = Crm.colors.muted)
                Text(hook, style = CrmText.body, color = Crm.colors.ink)
                CrmButton("Copy", {
                    val ok = runCatching { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Webhook", hook)) }.isSuccess
                    launch { snack.showSnackbar(if (ok) "Webhook address copied" else "Could not copy. Select the address and copy it.") }
                }, size = ButtonSize.Sm, icon = CrmIcons.Copy)
            }
        }
    }
    removing?.let { p ->
        ConfirmDialog("Disconnect ${p.str("name")}?", "New leads from this page stop arriving in the CRM. Leads already here stay.", "Disconnect", danger = true,
            onConfirm = { removing = null; launch { runner.run("Page disconnected") { api.delete("meta-pages/${p.long("id")}") }; remote.reload() } },
            onDismiss = { removing = null })
    }
}

@Composable
private fun Feedback(graph: AppGraph) {
    val api = rememberGrowthApi(graph)
    val remote = rememberRemote(graph, "routing/feedback", setOf("leads"))
    val runner = rememberRunner()
    val launch = rememberLaunch()
    val snack = LocalSnackbar.current
    var edit by remember { mutableStateOf<FeedbackForm?>(null) }
    var token by remember { mutableStateOf("") }
    val data = remote.data
    if (data == null) { if (remote.error != null) ErrorState(remote.error!!, { launch { remote.reload() } }) else SkeletonCards(2); return }
    val saved = data.field("settings")
    val s = edit ?: FeedbackForm.from(saved)
    val stats = data.field("stats")
    val funnel = data.strings("funnel")
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Notice("Sends what happened to each Meta lead back to Meta, so it can find more real buyers. Nothing is sent until this is turned on.")
        SectionCard("Health", icon = CrmIcons.Activity, hint = stats.strOrNull("last_sent_at")?.let { "Last sent ${Fmt.dateTime(it)}" } ?: "Nothing sent yet") {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Pill(if (saved.flag("enabled")) "On" else "Off", if (saved.flag("enabled")) Tone.Ok else Tone.Slate)
                Growth.feedbackHealth(stats, s.target).forEach { h ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(h.label, style = CrmText.rowTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                            if (h.ok != null) Pill(if (h.ok) "Good" else "Below", if (h.ok) Tone.Ok else Tone.Warn)
                        }
                        Text(h.value, style = CrmText.hint, color = Crm.colors.muted)
                        ProgressBar((h.now / h.goal).toFloat().coerceIn(0f, 1f), t = if (h.ok == null) Tone.Slate else if (h.ok) Tone.Ok else Tone.Warn, height = 6.dp)
                    }
                }
                Text("${stats.long("sent")} sent · ${stats.long("pending")} waiting · ${stats.long("failed")} failed · ${stats.long("expired")} too old", style = CrmText.caption, color = Crm.colors.muted)
                if (stats.str("last_error").isNotBlank()) ErrorNote(stats.str("last_error"))
                if (saved.flag("enabled")) CrmButton("Send now", {
                    launch {
                        runner.run { api.post("routing/feedback/send") }?.let { r -> snack.showSnackbar("${r.long("sent")} sent" + if (r.long("failed") > 0) ", ${r.long("failed")} failed" else "") }
                        remote.reload()
                    }
                }, Modifier.fillMaxWidth(), icon = CrmIcons.RefreshCw, loading = runner.busy)
            }
        }
        SectionCard("Connection", icon = CrmIcons.Link2) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CrmTextField(s.datasetId, { edit = s.copy(datasetId = it.filter(Char::isDigit).take(30)) }, label = "Meta Dataset ID", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                PasswordField(token, { token = it }, "Conversions API access token")
                Text(if (saved.flag("has_token")) "Saved. Leave blank to keep it." else "Stored encrypted.", style = CrmText.hint, color = Crm.colors.muted)
                CrmTextField(s.testCode, { edit = s.copy(testCode = it.take(40)) }, label = "Test event code (optional)", supporting = "From Meta's Test Events tab. Clear it when you go live.")
                OptionField("Main quality stage", s.target, funnel.filter { it != "Unqualified" && it != "Lost" }.map { it to it }, { edit = s.copy(target = it) }, hint = "Choose one reached within 28 days.")
                Text("What Meta is told", style = CrmText.cardTitle, color = Crm.colors.ink)
                funnel.forEach { stage ->
                    val v = s.mapping[stage] ?: ""
                    CrmTextField(v, { edit = s.copy(mapping = s.mapping + (stage to it.take(40))) }, label = stage, supporting = if (v.isBlank()) "Blank means this stage is not sent." else null)
                }
                CheckRow("Our privacy notice says we share lead outcomes with Meta. Phone numbers and emails are sent only as unreadable hashes.", s.privacy, { edit = s.copy(privacy = it) })
                SwitchRow("Send lead outcomes to Meta automatically", s.enabled, { edit = s.copy(enabled = it) })
                CrmButton("Save", {
                    launch {
                        if (runner.run("Meta feedback saved") { api.put("routing/feedback", s.body(token)) } != null) { token = ""; edit = null; remote.reload() }
                    }
                }, Modifier.fillMaxWidth(), ButtonVariant.Primary, ButtonSize.Lg, loading = runner.busy, haptic = true)
            }
        }
    }
}

/** The editable Meta feedback settings (web Feedback `s`). */
data class FeedbackForm(
    val enabled: Boolean, val datasetId: String, val testCode: String, val target: String, val mapping: Map<String, String>, val privacy: Boolean,
) {
    fun body(token: String): JsonObject = jsonOf(
        "enabled" to enabled, "dataset_id" to datasetId, "token" to token.trim().ifBlank { null }, "test_event_code" to testCode,
        "target" to target, "mapping" to mapping, "privacy_confirmed" to privacy,
    ).let { o -> JsonObject(o.filterValues { it !is kotlinx.serialization.json.JsonNull }) }

    companion object {
        fun from(s: JsonElement?): FeedbackForm = FeedbackForm(
            s.flag("enabled"), s.str("dataset_id"), s.str("test_event_code"), s.str("target"),
            (s.field("mapping") as? JsonObject)?.mapValues { (_, v) -> (v as? JsonPrimitive)?.content ?: "" } ?: emptyMap(),
            s.flag("privacy_confirmed"),
        )
    }
}

/** New / edit mapping (web RuleForm). */
@Composable
private fun RuleForm(graph: AppGraph, session: Session, start: Growth.RuleDraft, onClose: () -> Unit) {
    val api = rememberGrowthApi(graph)
    val runner = rememberRunner()
    val launch = rememberLaunch()
    val projects = rememberRemote(graph, "projects")
    val directory by produceState<Directory?>(null) { value = graph.directory() }
    var d by remember { mutableStateOf(start) }
    // Only an admin's app asks about sharing. No answer (or an older server) leaves the two old choices.
    val sharing by produceState(false) {
        if (SharedRules.isAdmin(session)) call { SharedLeads.api(graph.client).settings() }.onSuccess { value = it.settings.enabled }
    }
    val several = d.mode == "selected"
    val roles = if (several) setOf("telecaller", "closing_manager") else Session.LEAD_ROLES
    val staff = directory?.users?.filter { it.role in roles || it.id in d.userIds } ?: emptyList()
    val projectList = projects.data.list("projects").map { it.long("id").toString() to it.str("name") }
    CrmBottomSheet(onDismiss = onClose, title = if (d.id != null) "Edit mapping" else "New campaign mapping", icon = CrmIcons.Shuffle) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmTextField(d.name, { d = d.copy(name = it) }, label = "Mapping name", placeholder = "e.g. 44 West campaigns")
            Text("A lead matches if its name contains the words below. Fill in only what you need, and capital letters don't matter.", style = CrmText.hint, color = Crm.colors.muted)
            CrmTextField(d.campaign, { d = d.copy(campaign = it) }, label = "Campaign contains", placeholder = "e.g. 44 West")
            CrmTextField(d.adset, { d = d.copy(adset = it) }, label = "Ad set contains")
            CrmTextField(d.ad, { d = d.copy(ad = it) }, label = "Ad contains")
            CrmTextField(d.form, { d = d.copy(form = it) }, label = "Form contains")
            OptionField("Source", d.source, listOf("" to "Any source") + Growth.SOURCES.map { it to it }, { d = d.copy(source = it) })
            OptionField("Set project to", d.projectId, listOf("" to "Leave as it is") + projectList, { d = d.copy(projectId = it) })
            OptionField("How to share", d.mode, Growth.modes(d.mode, sharing), { d = d.copy(mode = it) },
                hint = if (several || d.mode == "on_duty") "Callers will not see each other. While shared leads are switched off, each lead goes to one person." else null)
            if (d.mode != "on_duty") {
                Text("Assign to", style = CrmText.label, color = Crm.colors.ink)
                if (staff.isEmpty()) Text("Loading people…", style = CrmText.hint, color = Crm.colors.muted)
            }
            if (d.mode != "on_duty") staff.forEach { u ->
                val chosen = u.id in d.userIds
                CheckRow(u.name, chosen, { on -> d = d.copy(userIds = if (on) d.userIds + u.id else d.userIds - u.id) }, line = u.role.replace('_', ' '))
                if (several && chosen) Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OptionField("Project for ${u.name}", d.people[u.id]?.projectId?.toString().orEmpty(), listOf("" to "Automatic") + projectList, { d = d.withProject(u.id, it.toLongOrNull()) })
                    CheckRow("Always the main person", d.people[u.id]?.main == true, { on -> d = d.withMain(u.id, on) }, line = "They answer the WhatsApp chat. With nobody marked, people take turns.")
                }
            }
            CrmTextField(d.priority, { d = d.copy(priority = it.filter(Char::isDigit)) }, label = "Order", supporting = "Lower numbers are checked first.", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            if (!d.canSave) Text("Give it a name of 3 letters or more and choose at least one person.", style = CrmText.hint, color = Crm.colors.muted)
            SheetActions("Save mapping", {
                launch {
                    val body = Growth.ruleBody(d)
                    if (runner.run("Rule saved") { if (d.id != null) api.put("routing/rules/${d.id}", body) else api.post("routing/rules", body) } != null) onClose()
                }
            }, secondary = "Cancel", onSecondary = onClose, enabled = d.canSave, loading = runner.busy)
        }
    }
}
