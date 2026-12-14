@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.admin.ai

import android.speech.tts.TextToSpeech
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.LineChart
import com.archstone.connect.ui.design.ChartPoint
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.MoreLink
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.design.cardShadow
import com.archstone.connect.ui.more.roleLabel
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/** The sections of the page, in order, with the jump chip for each. */
private enum class Sec(val label: String) {
    Connections("Connections"), Brain("The brain"), Budgets("Budgets"), Instructions("Instructions"), Limits("Limits"),
    Changes("Changes by the AI"), LookUps("Look-ups"), WriteTools("Changes allowed"), Commands("Commands"), Approvals("Approvals"),
    Voice("Voice"), Prices("Prices"), Usage("Usage"),
}

/**
 * AI Command Center (web /ai-center, AiCenter.tsx), native. Every card of the web page in one scrolling list with jump
 * chips at the top and a sticky Save bar at the bottom that appears as soon as something changes. Needs feature "ai";
 * the server lets only people with settings.manage read or change it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiCenterScreen(graph: AppGraph, onBack: () -> Unit, session: Session, onOpenAudit: (() -> Unit)? = null, onOpenIntegrations: (() -> Unit)? = null) {
    val m: AiCenterModel = viewModel { AiCenterModel(graph) }
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<Pair<Long?, AiLogic.EditDef>?>(null) }
    var leaving by remember { mutableStateOf(false) }
    val toast: (Pair<String, Boolean>) -> Unit = { (msg, _) -> scope.launch { snackbar.showSnackbar(msg) } }

    editing?.let { (id, def) ->
        CommandEditorScreen(
            m, id, def, session,
            onClose = { editing = null },
            onSaved = { row, thenTest -> editing = null; toast("Saved. This is a new version: test it before it goes live." to false); if (thenTest) m.pendingTest = row },
        )
        return
    }

    BackHandler(enabled = m.dirty) { leaving = true }
    if (leaving) {
        ConfirmDialog(
            "Leave without saving?", "Your changes on this page are not saved yet.", "Leave",
            onConfirm = { leaving = false; m.discard(); onBack() }, onDismiss = { leaving = false }, dismiss = "Stay", danger = true,
        )
    }
    val back = { if (m.dirty) leaving = true else onBack() }

    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("AI Command Center", subtitle = "How the assistant thinks, looks up, changes and spends", onBack = back)
            when {
                !session.on("ai") -> EmptyState(CrmIcons.BrainCircuit, "AI is switched off", "Switch on the AI part in Settings → Features to use the assistant.")
                m.loadError != null && m.state == null -> ErrorState(
                    if (m.loadError?.status == 403) "Only people who can manage settings can open the AI Command Center." else m.loadError?.message ?: "Could not load.",
                    onRetry = { m.load() },
                )
                m.state == null -> SkeletonCards(5)
                else -> Box(Modifier.weight(1f)) { CenterBody(m, session, toast, onOpenAudit, onOpenIntegrations) { id, def -> editing = id to def } }
            }
            if (m.state != null) SaveBar(m) { scope.launch { toast(m.save()) } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CenterBody(
    m: AiCenterModel,
    session: Session,
    toast: (Pair<String, Boolean>) -> Unit,
    onOpenAudit: (() -> Unit)?,
    onOpenIntegrations: (() -> Unit)?,
    onEdit: (Long?, AiLogic.EditDef) -> Unit,
) {
    val st = m.state ?: return
    val s = m.settings
    val isAdmin = session.user.role == "admin"
    val canManage = session.can("settings.manage")
    val tools = st.a("tools")
    val roles = st.strings("roles")
    val sections = Sec.entries.filter {
        when (it) {
            Sec.Commands -> canManage
            Sec.Approvals -> isAdmin
            Sec.LookUps -> tools.any { t -> t.str("kind") != "write" }
            Sec.WriteTools -> tools.any { t -> t.str("kind") == "write" }
            else -> true
        }
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    PullToRefreshBox(isRefreshing = m.refreshing, onRefresh = { m.load(withSpinner = true) }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "band") {
                PageBand(
                    "AI Command Center", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    subtitle = "How the AI assistant thinks, what it may look up or change, and what it may spend.",
                    icon = CrmIcons.BrainCircuit, iconTone = Tone.Violet,
                    meta = { st.long("running")?.let { Pill("${it} running", if (it > 0) Tone.Accent else Tone.Slate) } },
                )
            }
            item(key = "jump") {
                ChipRow {
                    sections.forEachIndexed { i, sec ->
                        CrmChip(sec.label, false, onClick = { scope.launch { list.animateScrollToItem(i + 2) } })
                    }
                }
            }
            items(sections, key = { it.name }) { sec ->
                Box(Modifier.padding(horizontal = 16.dp)) {
                    when (sec) {
                        Sec.Connections -> ConnectionsCard(m, st, onOpenIntegrations)
                        Sec.Brain -> BrainCard(m, s, st)
                        Sec.Budgets -> BudgetsCard(m, s, st)
                        Sec.Instructions -> InstructionsCard(m, s)
                        Sec.Limits -> LimitsCard(m, s, st)
                        Sec.Changes -> ChangesCard(m, s)
                        Sec.LookUps -> ToolsCard(
                            m, "What the AI may look up", CrmIcons.Wrench,
                            "These tools only read. Each one also follows the person's own CRM permissions and lead visibility; switching a role on here never gives more access than the CRM does.",
                            tools.filter { it.str("kind") != "write" }, roles, write = false,
                        )
                        Sec.WriteTools -> ToolsCard(
                            m, "What the AI may change (each needs the employee's Yes)", CrmIcons.PencilLine,
                            "Off until switched on here, and only while changes by the AI are on above. The AI only prepares a card; nothing changes until the employee presses Yes, and the CRM checks their permissions, team and lead visibility again at that moment.",
                            tools.filter { it.str("kind") == "write" }, roles, write = true,
                        )
                        Sec.Commands -> CommandsCard(
                            m, tools.filter { !it.bool("connector_only") }, roles,
                            maxSteps = st.o("settings").int("max_workflow_steps", 10).coerceIn(1, 40), toast = toast, onEdit = onEdit,
                        )
                        Sec.Approvals -> ApprovalsCard(m, toast)
                        Sec.Voice -> VoiceSection(m)
                        Sec.Prices -> PricesCard(m, s)
                        Sec.Usage -> UsageCard(m, onOpenAudit)
                    }
                }
            }
        }
    }
}

/** The sticky Save bar: quiet "All changes saved" until something changes, then Discard + Save. */
@Composable
private fun SaveBar(m: AiCenterModel, onSave: () -> Unit) {
    val c = Crm.colors
    Row(
        Modifier.fillMaxWidth().cardShadow(raised = true).background(c.surface).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (m.dirty) "Unsaved changes" else "All changes saved", style = CrmText.label.copy(fontWeight = FontWeight.SemiBold), color = if (m.dirty) c.warnInk else c.muted)
            Text("Applies to everyone after Save", style = CrmText.caption, color = c.muted)
        }
        if (m.dirty) { CrmButton("Discard", { m.discard() }, variant = ButtonVariant.Ghost, size = ButtonSize.Md); Spacer(Modifier.width(8.dp)) }
        CrmButton("Save changes", onSave, variant = ButtonVariant.Primary, size = ButtonSize.Md, enabled = m.dirty, loading = m.saving, haptic = true, icon = CrmIcons.Check)
    }
}

// ---------- Connections ----------

@Composable
private fun ConnectionsCard(m: AiCenterModel, st: JsonObject, onOpenIntegrations: (() -> Unit)?) {
    val keys = st.o("keys")
    val models = st.o("models")
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    SectionCard("AI connections", icon = CrmIcons.KeyRound, hint = "Keys are stored encrypted on the server and never shown to anyone, including admins.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("claude" to "Claude", "gemini" to "Gemini").forEach { (k, name) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(name, style = CrmText.rowTitle, color = Crm.colors.ink)
                        Muted("Model ${models.str(k, "—")}")
                    }
                    if (keys.bool(k)) Pill("connected", Tone.Ok, icon = CrmIcons.CircleCheck) else Pill("no key", Tone.Slate)
                }
            }
            val order = st.strings("order")
            Muted("Order for questions now: " + (if (order.isEmpty()) "none" else order.joinToString(", then ") { if (it == "claude") "Claude" else "Gemini" }) + ".")
            if (!keys.bool("claude") && !keys.bool("gemini")) Notice("No AI key yet, so the assistant is off.")
            m.testResult?.let { r -> if (r.startsWith("Working")) InfoNote(r, CrmIcons.CircleCheck) else ErrorNote(r) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Test", { confirm = true }, Modifier.weight(1f), icon = CrmIcons.FlaskConical, loading = m.testing)
                CrmButton("Check again", { m.load(withSpinner = true) }, Modifier.weight(1f), icon = CrmIcons.RefreshCw)
            }
            if (onOpenIntegrations != null) MoreLink("Add or change keys in Settings → Integrations", onOpenIntegrations)
            else Muted("Add or change keys in Settings → Integrations.")
        }
    }
    if (confirm) ConfirmDialog(
        "Test the AI now?", "Sends one tiny question (\"Reply with just the word OK\") to the AI, as you. It counts as one small AI call in Usage.",
        "Send test", onConfirm = { confirm = false; scope.launch { m.testConnection() } }, onDismiss = { confirm = false },
    )
}

// ---------- The brain ----------

@Composable
private fun BrainCard(m: AiCenterModel, s: JsonObject, st: JsonObject) {
    val models = st.o("models")
    SectionCard("The brain", icon = CrmIcons.BrainCircuit, iconTone = Tone.Violet) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ChoiceField("Main AI", listOf("auto" to "Same as Settings", "claude" to "Claude", "gemini" to "Gemini"), s.str("provider", "auto"), { m.set("provider", JsonPrimitive(it)) })
            SwitchRow("If the main AI is down, try the other one", s.bool("fallback"), { m.set("fallback", JsonPrimitive(it)) })
            CrmTextField(s.str("claude_model"), { m.set("claude_model", JsonPrimitive(it.trim())) }, label = "Claude model", placeholder = models.str("claude"), supporting = "Empty: ${models.str("claude")}")
            CrmTextField(
                s.str("fast_model"), { m.set("fast_model", JsonPrimitive(it.trim())) }, label = "Fast model", placeholder = "off",
                supporting = "Recommended: claude-sonnet-5-5 for speed. It answers every question except 'why / plan / compare' ones, which use the main model. Empty: always the main model.",
            )
            ChoiceField("Thinking effort (Claude)", listOf("low" to "Low", "medium" to "Medium", "high" to "High"), s.str("effort", "low"), { m.set("effort", JsonPrimitive(it)) },
                hint = "Higher is slower and costs more. Recommended: Low.")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumberField("Look-ups per question", s.num("max_tool_calls"), { m.set("max_tool_calls", jnum(it)) }, Modifier.weight(1f), min = 1.0)
                NumberField("Longest answer (tokens)", s.num("max_output_tokens"), { m.set("max_output_tokens", jnum(it)) }, Modifier.weight(1f), min = 512.0)
            }
            Hairline()
            val cmdOn = s.bool("commands_enabled", true)
            SwitchRow("Custom commands on", cmdOn, { m.set("commands_enabled", JsonPrimitive(it)) }, line = "Custom commands are ${if (cmdOn) "on" else "off for everyone"}")
            NumberField("Command runs per person per day", s.num("jobs_per_user_day", 30.0), { m.set("jobs_per_user_day", jnum(it)) }, hint = "0 means no limit; up to 500", min = 0.0, max = 500.0)
        }
    }
}

// ---------- Budgets ----------

@Composable
private fun BudgetsCard(m: AiCenterModel, s: JsonObject, st: JsonObject) {
    val b = st.o("budget")
    SectionCard("Budgets", icon = CrmIcons.CircleDollarSign, iconTone = Tone.Ok,
        hint = "In US dollars. 0 means no limit. When a limit is reached the assistant stops answering until the next day or month (India time).") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TileGrid(
                listOf("Spent today" to AiLogic.usd(b.d("today")), "This month" to AiLogic.usd(b.d("month")), "You today" to AiLogic.usd(b.d("user_today"))) +
                    (b.d("user_month")?.let { listOf("You this month" to AiLogic.usd(it)) } ?: emptyList()),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumberField("Per day, company", s.num("daily_budget_usd"), { m.set("daily_budget_usd", jnum(it)) }, Modifier.weight(1f), min = 0.0, decimals = true)
                NumberField("Per month, company", s.num("monthly_budget_usd"), { m.set("monthly_budget_usd", jnum(it)) }, Modifier.weight(1f), min = 0.0, decimals = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumberField("Per person per day", s.num("user_daily_budget_usd"), { m.set("user_daily_budget_usd", jnum(it)) }, Modifier.weight(1f), min = 0.0, decimals = true)
                NumberField("Per person per month", s.num("user_monthly_budget_usd"), { m.set("user_monthly_budget_usd", jnum(it)) }, Modifier.weight(1f), hint = "0 means no limit", min = 0.0, max = 10000.0, decimals = true)
            }
        }
    }
}

// ---------- Company instructions ----------

@Composable
private fun InstructionsCard(m: AiCenterModel, s: JsonObject) {
    SectionCard("Company instructions", icon = CrmIcons.ScrollText,
        hint = "Added to every conversation. Example: 'Always suggest a site visit for Hot leads. Our office closes at 7 pm.'") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val text = s.str("instructions")
            CrmTextField(text, { m.set("instructions", JsonPrimitive(it.take(4000))) }, label = "Company instructions", singleLine = false, minLines = 5, supporting = "${text.length} / 4000")
            NumberField("Keep chats for (days)", s.num("retention_days"), { m.set("retention_days", jnum(it)) }, min = 1.0)
        }
    }
}

// ---------- Limits ----------

@Composable
private fun LimitsCard(m: AiCenterModel, s: JsonObject, st: JsonObject) {
    SectionCard("Limits", icon = CrmIcons.ShieldCheck, hint = "These keep AI use and cost under control. The server checks them on every request.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField("Chat time limit (minutes)", s.num("max_conversation_minutes"), { m.set("max_conversation_minutes", jnum(it)) },
                hint = "From a chat's first question, idle time included. 0 means no limit.", min = 0.0, max = 1440.0)
            NumberField("Most steps in a command", s.num("max_workflow_steps", 10.0), { m.set("max_workflow_steps", jnum(it)) },
                hint = "1 to 40. Longer commands stop until an admin shortens them.", min = 1.0, max = 40.0)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumberField("At once, per person", s.num("max_concurrent_per_user", 2.0), { m.set("max_concurrent_per_user", jnum(it)) }, Modifier.weight(1f),
                    hint = "1 to 10. Questions and voice clips.", min = 1.0, max = 10.0)
                NumberField("At once, company", s.num("max_concurrent_total"), { m.set("max_concurrent_total", jnum(it)) }, Modifier.weight(1f),
                    hint = "0 means no limit; up to 200.", min = 0.0, max = 200.0)
            }
            NumberField("Keep tool and cost logs for (days)", s.num("audit_retention_days"), { m.set("audit_retention_days", jnum(it)) },
                hint = "0 means keep for ever. Never less than 62 days.", min = 0.0, max = 3650.0)
            st.long("running")?.let { Muted("Running now: $it AI ${if (it == 1L) "request" else "requests"}.") }
        }
    }
}

// ---------- Changes by the AI ----------

@Composable
private fun ChangesCard(m: AiCenterModel, s: JsonObject) {
    val on = s.bool("writes_enabled")
    SectionCard("Changes by the AI", icon = CrmIcons.ShieldCheck, iconTone = Tone.Warn,
        hint = "The AI can prepare a change (a follow-up, a stage, reassigning leads, a message to staff). It shows the employee a card, and only their Yes on the card makes the change.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SwitchRow("Let the AI prepare changes", on, { m.set("writes_enabled", JsonPrimitive(it)) },
                line = "Changes by the AI are ${if (on) "on" else "off: the AI can only look things up"}")
            ExplainBox("The AI never gets more than the employee: every change is checked again against their permissions, team and lead visibility when they press Yes. It cannot delete anything, take payments, change permissions or touch HR. Large changes need the number typed on the card, and an admin's approval when the employee is not an admin.")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumberField("Card expires after (min)", s.num("action_expiry_minutes"), { m.set("action_expiry_minutes", jnum(it)) }, Modifier.weight(1f), hint = "2 to 60", min = 2.0, max = 60.0)
                NumberField("Approval waits (hours)", s.num("approval_expiry_hours"), { m.set("approval_expiry_hours", jnum(it)) }, Modifier.weight(1f), hint = "1 to 72", min = 1.0, max = 72.0)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumberField("Changes per person per day", s.num("max_writes_per_user_day"), { m.set("max_writes_per_user_day", jnum(it)) }, Modifier.weight(1f), hint = "0 = no limit; up to 500", min = 0.0, max = 500.0)
                NumberField("Large change from (records)", s.num("high_risk_records"), { m.set("high_risk_records", jnum(it)) }, Modifier.weight(1f), hint = "More needs the typed number; 1 to 500", min = 1.0, max = 500.0)
            }
            SwitchRow("Allow a spoken yes", s.bool("voice_confirm"), { m.set("voice_confirm", JsonPrimitive(it)) },
                line = "For small changes. Large changes and changes that need a reason are always confirmed on screen.")
        }
    }
}

// ---------- Tool switches ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolsCard(m: AiCenterModel, title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, hint: String, tools: List<JsonObject>, roles: List<String>, write: Boolean) {
    val s = m.settings
    val switches = s.o("tools")
    fun sw(t: JsonObject): JsonObject = switches[t.str("name")]?.obj()?.takeIf { it.isNotEmpty() }
        ?: jsonOf("enabled" to JsonPrimitive(t.str("kind") != "write"), "roles" to jsonStrings(emptyList()))
    fun setTool(name: String, next: JsonObject) = m.set("tools", switches.with(name, next))
    val onCount = tools.count { sw(it).bool("enabled") }
    SectionCard(title, icon = icon, iconTone = if (write) Tone.Warn else Tone.Accent, hint = hint, count = tools.size) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            Muted("$onCount of ${tools.size} on")
            tools.forEachIndexed { i, t ->
                if (i > 0) Hairline()
                val cur = sw(t)
                val enabled = cur.bool("enabled")
                val chosen = cur.strings("roles")
                Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SwitchRow(t.str("label", t.str("name")), enabled, { setTool(t.str("name"), cur.with("enabled", it)) }, line = t.str("description").ifBlank { null })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (write) Pill("changes data · needs Yes", Tone.Warn) else Pill("read only", Tone.Slate)
                        if (t.bool("connector_only")) Pill("Claude connector", Tone.Violet)
                    }
                    val needs = buildString {
                        t.s("permission")?.takeIf { it.isNotBlank() }?.let { append("Needs the “$it” permission. ") }
                        t.s("feature")?.takeIf { it.isNotBlank() }?.let { append("Part: $it. ") }
                        t.strings("fixed_roles").takeIf { it.isNotEmpty() }?.let { append("Only ${it.joinToString(", ") { r -> roleLabel(r) }}.") }
                    }.trim()
                    if (needs.isNotEmpty()) Text(needs, style = CrmText.caption, color = Crm.colors.muted)
                    if (enabled) {
                        Text("Roles", style = CrmText.caption, color = Crm.colors.muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CrmChip("Everyone allowed by the CRM", chosen.isEmpty(), { setTool(t.str("name"), cur.with("roles", jsonStrings(emptyList()))) })
                            roles.forEach { r ->
                                CrmChip(roleLabel(r), r in chosen, {
                                    setTool(t.str("name"), cur.with("roles", jsonStrings(if (r in chosen) chosen - r else chosen + r)))
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------- Approvals ----------

@Composable
private fun ApprovalsCard(m: AiCenterModel, toast: (Pair<String, Boolean>) -> Unit) {
    val scope = rememberCoroutineScope()
    var approving by remember { mutableStateOf<JsonObject?>(null) }
    var rejecting by remember { mutableStateOf<JsonObject?>(null) }
    var note by remember { mutableStateOf("") }
    val list = m.approvals
    SectionCard("Approvals", icon = CrmIcons.ShieldCheck, iconTone = Tone.Warn, count = list?.size?.takeIf { it > 0 },
        hint = "Large changes that people asked the AI for. Nothing has changed yet. Approving runs the change as the person who asked, with their permissions.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                m.approvalsError != null && list == null -> ErrorNote(m.approvalsError ?: "", onRetry = { m.loadApprovals() })
                list == null -> SkeletonCards(1)
                list.isEmpty() -> Muted("Nothing is waiting for approval.")
                else -> list.forEach { a -> ApprovalItem(a, m.busyRow, onApprove = { approving = a }, onReject = { note = ""; rejecting = a }) }
            }
        }
    }
    approving?.let { a ->
        ConfirmDialog(
            "Approve this change?",
            "${a.str("summary")}\n\nIt runs now, as ${whoAsked(a)}, after the CRM checks their permissions again. ${a.int("count")} ${if (a.int("count") == 1) "record" else "records"}.",
            "Approve and run", onConfirm = { approving = null; scope.launch { toast(m.approve(a)) } }, onDismiss = { approving = null },
        )
    }
    rejecting?.let { a ->
        com.archstone.connect.ui.design.CrmBottomSheet(onDismiss = { rejecting = null }, title = "Do not approve this change?", subtitle = a.str("summary"), icon = CrmIcons.CircleX, iconTone = Tone.Danger) {
            CrmTextField(note, { note = it.take(300) }, label = "Note for the person who asked (optional)", singleLine = false, minLines = 3, supporting = "${note.length} / 300")
            com.archstone.connect.ui.design.SheetActions("Do not approve", { rejecting = null; scope.launch { toast(m.reject(a, note)) } }, secondary = "Cancel", onSecondary = { rejecting = null })
        }
    }
}

internal fun whoAsked(a: JsonObject) = a.s("requester_name")?.takeIf { it.isNotBlank() } ?: a.o("requester").s("name")?.takeIf { it.isNotBlank() }
    ?: a.s("user_name")?.takeIf { it.isNotBlank() } ?: "Someone"

@Composable
private fun ApprovalItem(a: JsonObject, busy: String?, onApprove: () -> Unit, onReject: () -> Unit) {
    val c = Crm.colors
    val records = a.a("records")
    val shown = records.take(10)
    val count = a.int("count")
    Column(Modifier.fillMaxWidth().border(1.dp, c.line, CrmShape.card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text("${a.str("label").ifBlank { a.str("tool") }} · asked by ${whoAsked(a)} · expires ${friendly(a.s("expires_at"))}", style = CrmText.caption, color = c.muted)
                Text(a.str("summary"), style = CrmText.rowTitle, color = c.ink)
                a.s("question")?.takeIf { it.isNotBlank() }?.let { Text("They asked: “$it”", style = CrmText.hint, color = c.muted) }
            }
            Spacer(Modifier.width(8.dp))
            Pill("$count ${if (count == 1) "record" else "records"}", Tone.Warn)
        }
        if (shown.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().border(1.dp, c.line, CrmShape.field).padding(horizontal = 10.dp)) {
                shown.forEachIndexed { i, r ->
                    if (i > 0) Hairline()
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(r.str("name") + (r.long("lead_id")?.let { " #$it" } ?: ""), style = CrmText.label, color = c.ink)
                        if (r.has("from") || r.has("to")) Text("${r.s("from") ?: "—"} → ${r.s("to") ?: "—"}", style = CrmText.caption, color = c.body)
                        r.s("note")?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.caption, color = c.muted) }
                    }
                }
            }
        }
        if (records.size > shown.size) Muted("and ${records.size - shown.size} more")
        a.strings("warnings").forEach { Text("• $it", style = CrmText.caption, color = c.warnInk) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CrmButton("Approve", onApprove, Modifier.weight(1f), ButtonVariant.Primary, loading = busy == "a${a.str("id")}", enabled = busy == null, icon = CrmIcons.Check)
            CrmButton("Reject", onReject, Modifier.weight(1f), loading = busy == "r${a.str("id")}", enabled = busy == null, icon = CrmIcons.X)
        }
    }
}

internal fun friendly(s: String?): String = if (s.isNullOrBlank()) "—" else com.archstone.connect.data.CrmTime.friendly(s)

// ---------- Voice ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceSection(m: AiCenterModel) {
    val v = m.voice
    when {
        m.voiceError != null && v == null -> ErrorNote(m.voiceError ?: "", onRetry = { m.load() })
        v == null -> SkeletonCards(1)
        else -> VoiceCard(v, { m.voice = it }, m.voiceState?.bool("gemini_ready") == true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceCard(v: JsonObject, set: (JsonObject) -> Unit, geminiReady: Boolean) {
    fun put(k: String, value: kotlinx.serialization.json.JsonElement) = set(v.with(k, value))
    val langs = v.strings("languages")
    val problem = AiLogic.voiceProblem(v)
    SectionCard("Voice", icon = CrmIcons.Mic, iconTone = Tone.Brand, hint = "People can speak a question and hear the answer. Saved with Save at the bottom.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val on = v.bool("enabled")
            SwitchRow("Voice on", on, { put("enabled", JsonPrimitive(it)) }, line = "Voice is ${if (on) "on" else "off"} for everyone who can use the assistant")
            ExplainBox("Voice needs a microphone. In this app the microphone is used only while the mic button is held or tapped, or while someone has switched on “Hey CRM” with the app open on screen. Calls never use it.")
            CrmTextField(v.str("assistant_name"), { put("assistant_name", JsonPrimitive(it.take(40))) }, label = "Assistant name", supporting = "Shown at the top of the assistant.")
            CrmTextField(v.str("welcome_message"), { put("welcome_message", JsonPrimitive(it.take(200))) }, label = "Welcome message",
                supporting = "Optional. Shown and spoken once when someone starts voice in an empty chat.")
            CrmTextField(v.str("personality"), { put("personality", JsonPrimitive(it.take(500))) }, label = "Speaking style", singleLine = false, minLines = 2,
                supporting = "Optional. Added to spoken questions, e.g. 'Warm and brief. Call people sir or madam.'")
            val engine = v.str("stt_engine", "auto")
            ChoiceField("Speech to text", listOf("auto" to "Auto", "gemini" to "Gemini", "browser" to "On device"), engine, { put("stt_engine", JsonPrimitive(it)) }, hint = AiLogic.sttHint(engine))
            if (engine != "browser" && !geminiReady) Notice("No Gemini key yet. Until one is added, devices that have their own speech recognition use it instead; others get no voice.")
            FieldTitle("Languages")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AiLogic.VOICE_LANGS.forEach { l -> CrmChip(AiLogic.LANG_NAMES[l] ?: l, l in langs, { set(AiLogic.toggleLang(v, l)) }) }
            }
            if (langs.size > 1) ChoiceField("Default language", langs.map { it to (AiLogic.LANG_NAMES[it] ?: it) }, v.str("default_language", langs.first()),
                { put("default_language", JsonPrimitive(it)) }, hint = "Each person can switch on their device.")
            ChoiceField("Default mode", listOf("push" to "Push to talk", "continuous" to "Continuous"), v.str("mode", "push"), { put("mode", JsonPrimitive(it)) },
                hint = "Push to talk: one question per tap. Continuous: listens again after each answer, until Stop or a quiet spell.")
            SwitchRow("Read answers aloud", v.bool("speak_replies"), { put("speak_replies", JsonPrimitive(it)) }, line = "Each person can mute on their device")
            SwitchRow("Say customer names aloud", v.bool("speak_names"), { put("speak_names", JsonPrimitive(it)) }, line = "Off: \"lead 123\" is said instead")
            SwitchRow("Allow “Hey CRM” wake word", v.bool("wake_word", true), { put("wake_word", JsonPrimitive(it)) }, line = "Each person still switches it on for their own device")
            val rate = v.num("rate", 1.0)
            FieldTitle("Speaking speed: ${String.format(Locale.US, "%.2f", rate)}×", "1 is normal.")
            Slider(
                value = rate.toFloat(), onValueChange = { put("rate", jnum(Math.round(it * 20) / 20.0)) }, valueRange = 0.7f..1.3f, steps = 11,
                colors = SliderDefaults.colors(thumbColor = Crm.colors.brand, activeTrackColor = Crm.colors.brand),
            )
            CrmTextField(v.str("voice_hint"), { put("voice_hint", JsonPrimitive(it.take(60))) }, label = "Preferred voice name",
                supporting = "Optional. Part of a device voice name, e.g. 'Google' or 'Female'. Devices without it use their first voice for the language.")
            FieldTitle("Test on this phone")
            langs.forEach { l -> TestVoice(l, rate, v.str("voice_hint")) }
            NumberField("End-of-speech silence (seconds)", v.num("silence_seconds", 2.5), { put("silence_seconds", jnum(it)) }, hint = "Recommended 2.5. Devices never use less than 2.0.", min = 0.8, max = 5.0, decimals = true)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumberField("Longest clip (s)", v.num("max_clip_seconds", 30.0), { put("max_clip_seconds", jnum(it)) }, Modifier.weight(1f), hint = "5 to 60", min = 5.0, max = 60.0)
                NumberField("Continuous ends after (s)", v.num("continuous_idle_seconds", 60.0), { put("continuous_idle_seconds", jnum(it)) }, Modifier.weight(1f), hint = "Quiet, 10 to 300", min = 10.0, max = 300.0)
            }
            if (problem.isNotEmpty()) ErrorNote(problem)
        }
    }
}

private val SAMPLES = mapOf(
    "en" to "Hello. This is how the assistant will sound on this device.",
    "hi" to "नमस्ते। इस डिवाइस पर असिस्टेंट की आवाज़ ऐसी होगी।",
    "mr" to "नमस्कार. या डिव्हाइसवर असिस्टंटचा आवाज असा असेल.",
)

/** Speaks a sample with the chosen speed and voice name on this phone, and says which phone voice was used. */
@Composable
private fun TestVoice(lang: String, rate: Double, hint: String) {
    val context = LocalContext.current
    var result by remember { mutableStateOf("") }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(Unit) { onDispose { tts?.shutdown() } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        CrmButton("Test ${AiLogic.LANG_NAMES[lang] ?: lang}", {
            val speak: (TextToSpeech) -> Unit = { t ->
                val locale = runCatching { Locale.Builder().setLanguage(lang).setRegion("IN").build() }.getOrDefault(Locale.forLanguageTag("en-IN"))
                t.language = locale
                t.setSpeechRate(rate.toFloat())
                val h = hint.trim().lowercase()
                val voices = runCatching { t.voices?.filter { it.locale.language == lang } }.getOrNull().orEmpty()
                val hinted = if (h.isNotEmpty()) voices.firstOrNull { it.name.lowercase().contains(h) } else null
                hinted?.let { t.voice = it }
                val used = hinted ?: runCatching { t.voice }.getOrNull()
                result = if (used != null) "Voice used: ${used.name}" + (if (h.isNotEmpty() && hinted == null) ". No voice on this phone matches “${hint.trim()}”." else "")
                else "This phone's default voice is used."
                t.speak(SAMPLES[lang] ?: "", TextToSpeech.QUEUE_FLUSH, null, "ai-center-test")
            }
            val cur = tts
            if (cur != null) speak(cur) else {
                var made: TextToSpeech? = null
                made = TextToSpeech(context) { status ->
                    if (status == TextToSpeech.SUCCESS) made?.let(speak) else result = "This phone has no text-to-speech voice. Add one in Settings → Text-to-speech."
                }
                tts = made
            }
        }, size = ButtonSize.Sm, icon = CrmIcons.Volume2)
        Spacer(Modifier.width(8.dp))
        if (result.isNotEmpty()) Text(result, style = CrmText.caption, color = Crm.colors.muted, modifier = Modifier.weight(1f))
    }
}

// ---------- Prices ----------

@Composable
private fun PricesCard(m: AiCenterModel, s: JsonObject) {
    val prices = s.o("prices")
    var name by remember { mutableStateOf("") }
    SectionCard("Prices", icon = CrmIcons.ListChecks, count = prices.size,
        hint = "US dollars per million tokens, used for the cost estimates and budgets. Check your provider's price page and correct them here. An empty Audio in uses the default audio price for known models, else the Input price.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            prices.forEach { (model, el) ->
                val p = el.obj()
                fun setP(next: JsonObject) = m.set("prices", prices.with(model, next))
                Column(Modifier.fillMaxWidth().border(1.dp, Crm.colors.line, CrmShape.card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(model, style = CrmText.rowTitle, color = Crm.colors.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberField("Input", p.num("input"), { setP(p.with("input", jnum(it))) }, Modifier.weight(1f), min = 0.0, decimals = true)
                        NumberField("Output", p.num("output"), { setP(p.with("output", jnum(it))) }, Modifier.weight(1f), min = 0.0, decimals = true)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberField("Cache read", p.num("cache_read"), { setP(p.with("cache_read", jnum(it))) }, Modifier.weight(1f), min = 0.0, decimals = true)
                        NumberField("Cache write", p.num("cache_write"), { setP(p.with("cache_write", jnum(it))) }, Modifier.weight(1f), min = 0.0, decimals = true)
                    }
                    AudioPrice(p.d("audio_input")) { a -> setP(if (a == null) p.without("audio_input") else p.with("audio_input", jnum(a))) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                CrmTextField(name, { name = it.trim() }, Modifier.weight(1f), label = "Add a model", placeholder = "e.g. claude-sonnet-5-5",
                    supporting = "Starts at the dearest prices in the list, so it is never free by mistake.", isError = name.isNotEmpty() && !AiLogic.validModelName(name))
                Spacer(Modifier.width(8.dp))
                CrmButton("Add", { m.set("prices", prices.with(name, AiLogic.dearest(prices))); name = "" }, enabled = AiLogic.validModelName(name) && name !in prices, icon = CrmIcons.Plus)
            }
        }
    }
}

/** The optional audio price: empty means "default". */
@Composable
private fun AudioPrice(value: Double?, onChange: (Double?) -> Unit) {
    var text by remember(value == null) { mutableStateOf(value?.let { AiLogic.plain(it) } ?: "") }
    CrmTextField(
        text, { t -> text = t.filter { it.isDigit() || it == '.' }.take(12); if (text.isEmpty()) onChange(null) else text.toDoubleOrNull()?.let { onChange(it) } },
        label = "Audio in", placeholder = "default", supporting = "Price for spoken audio. Empty: the default.",
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
    )
}

// ---------- Usage ----------

@Composable
private fun UsageCard(m: AiCenterModel, onOpenAudit: (() -> Unit)?) {
    val u = m.usage
    SectionCard("Usage, last 30 days", icon = CrmIcons.CircleDollarSign, iconTone = Tone.Ok, hint = "Costs are estimates from the prices above, in US dollars.",
        action = if (onOpenAudit != null) "Open AI Audit" else null, onAction = onOpenAudit) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                m.usageError != null && u == null -> ErrorNote(m.usageError ?: "", onRetry = { m.loadUsage() })
                u == null -> SkeletonCards(1)
                else -> UsageBody(u)
            }
        }
    }
}

@Composable
private fun UsageBody(u: JsonObject) {
    val t = u.o("totals")
    TileGrid(listOf(
        "AI calls" to AiLogic.count(t.d("calls")), "Chats" to AiLogic.count(t.d("conversations")),
        "Estimated cost" to AiLogic.usd(t.d("cost_usd")), "Tokens read from cache" to AiLogic.count(t.d("cache_read_tokens")),
    ))
    val days = u.a("by_day")
    if (days.size > 1) {
        FieldTitle("Cost per day")
        LineChart(days.map { ChartPoint(it.str("day").takeLast(5), it.num("cost_usd").toFloat()) }, valueText = { AiLogic.usd(it.toDouble()) })
    }
    val acts = u.o("actions")
    if (AiLogic.ACTION_COUNTS.any { acts.num(it.first) > 0 }) {
        FieldTitle("Changes by the AI")
        TileGrid(AiLogic.ACTION_COUNTS.map { (k, l) -> l to AiLogic.count(acts.d(k)) })
    }
    SplitList("By use", u.a("by_purpose").map { Triple(AiLogic.purposeLabel(it.s("purpose")), "${AiLogic.count(it.d("calls"))} calls · ${AiLogic.usd(it.d("cost_usd"))}", null) })
    SplitList("By person", u.a("by_user").map { Triple(it.s("name") ?: "Unknown", "${AiLogic.count(it.d("calls"))} calls · ${AiLogic.usd(it.d("cost_usd"))}", roleLabel(it.str("role"))) })
    SplitList("By model", u.a("by_model").map { Triple(it.str("model"), "${AiLogic.count(it.d("calls"))} calls · ${AiLogic.usd(it.d("cost_usd"))}", it.s("provider")) })
    SplitList("Tools used", u.a("tools").map { x ->
        val parts = buildList {
            if (x.num("proposed") > 0) add("${x.int("proposed")} proposed")
            if (x.num("done") > 0) add("${x.int("done")} done")
            if (x.num("denied") > 0) add("${x.int("denied")} refused")
            if (x.num("failed") > 0) add("${x.int("failed")} failed")
            add("${x.int("avg_ms")} ms")
        }
        Triple(x.str("tool"), AiLogic.count(x.d("calls")), parts.joinToString(" · "))
    })
    val recent = u.a("recent_tool_calls")
    if (recent.isNotEmpty()) Expander("Latest tool calls (${recent.size})") {
        recent.forEach { c ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.str("tool"), style = CrmText.label.copy(fontWeight = FontWeight.SemiBold), color = Crm.colors.ink, modifier = Modifier.weight(1f))
                    Pill(c.str("status"), AiLogic.toolCallTone(c.str("status")))
                }
                Muted("${friendly(c.s("created_at"))} · ${c.str("user_name", "Someone")}")
                if (c.str("args").isNotBlank()) CodeText(c.str("args"))
                c.s("error")?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.caption, color = Crm.colors.dangerInk) }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
    if (t.num("calls") == 0.0) Muted("No AI questions yet.")
}
