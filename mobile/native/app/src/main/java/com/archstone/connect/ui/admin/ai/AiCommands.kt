@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.admin.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.cardShadow
import com.archstone.connect.ui.more.roleLabel
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

// ---------- The list ----------

/** Admin-made commands: a phrase the employee says or taps runs a fixed set of look-ups and AI steps (web CommandsCard). */
@Composable
internal fun CommandsCard(
    m: AiCenterModel,
    pageTools: List<JsonObject>,
    roles: List<String>,
    maxSteps: Int,
    toast: (Pair<String, Boolean>) -> Unit,
    onEdit: (Long?, AiLogic.EditDef) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    var publishing by remember { mutableStateOf<JsonObject?>(null) }
    var deleting by remember { mutableStateOf<JsonObject?>(null) }
    val testing = m.pendingTest
    val list = m.commands?.a("commands")
    SectionCard(
        "Custom commands", icon = CrmIcons.Zap, iconTone = Tone.Gold, count = list?.size?.takeIf { it > 0 },
        hint = "A phrase like 'good morning CRM' runs a set of look-ups and AI steps for the person who says it. Each step uses only that person's own permissions, and changes still need their Yes on a card. Test a command before it goes live.",
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmButton("New command", { picking = true }, Modifier.fillMaxWidth(), ButtonVariant.Primary, icon = CrmIcons.Plus)
            when {
                m.commandsError != null && list == null -> ErrorNote(m.commandsError ?: "", onRetry = { m.loadCommands() })
                list == null -> SkeletonCards(1)
                list.isEmpty() -> Muted("No commands yet. Press New command to start from an example.")
                else -> list.forEach { c ->
                    CommandItem(
                        c, maxSteps, m.busyRow,
                        onEdit = {
                            val d = AiLogic.parseDef(c["draft"]) ?: AiLogic.parseDef(c["published"])
                            onEdit(c.long("id"), d?.let { AiLogic.toEdit(it) } ?: AiLogic.EditDef(name = c.str("name")))
                        },
                        onTest = { m.clearJob(); m.pendingTest = c },
                        onPublish = { publishing = c },
                        onToggle = { scope.launch { toast(m.toggle(c)) } },
                        onDelete = { deleting = c },
                    )
                }
            }
            RecentRuns(m)
        }
    }
    if (picking) NewCommandSheet(onDismiss = { picking = false }) { def -> picking = false; onEdit(null, def) }
    publishing?.let { c ->
        ConfirmDialog(
            "Make \"${c.str("name")}\" live?", "Everyone it is meant for can use it right away, by saying its phrase or tapping it in the assistant.", "Make it live",
            onConfirm = { publishing = null; scope.launch { toast(m.publish(c)) } }, onDismiss = { publishing = null },
        )
    }
    deleting?.let { c ->
        ConfirmDialog(
            "Delete \"${c.str("name")}\"?", "It was never live, so nobody has used it. This cannot be undone.", "Delete",
            onConfirm = { deleting = null; scope.launch { toast(m.remove(c)) } }, onDismiss = { deleting = null }, danger = true,
        )
    }
    if (testing != null) TestSheet(m, testing) { m.pendingTest = null; m.clearJob() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommandItem(c: JsonObject, maxSteps: Int, busy: String?, onEdit: () -> Unit, onTest: () -> Unit, onPublish: () -> Unit, onToggle: () -> Unit, onDelete: () -> Unit) {
    val col = Crm.colors
    val d = AiLogic.parseDef(c["draft"])
    val pill = AiLogic.commandPill(c)
    val t = c["last_test"]?.obj()?.takeIf { it.isNotEmpty() }
    val id = c.str("id")
    Column(Modifier.fillMaxWidth().border(1.dp, col.line, CrmShape.card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(c.str("name"), style = CrmText.rowTitle, color = col.ink)
                d?.strings("triggers")?.takeIf { it.isNotEmpty() }?.let { Text("Phrases: " + it.joinToString(", ") { p -> "“$p”" }, style = CrmText.caption, color = col.muted) }
                d?.s("description")?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = col.body) }
            }
            Spacer(Modifier.width(8.dp))
            Pill(pill.label, pill.tone)
        }
        val testLine = if (t != null) {
            "Last test: ${AiLogic.jobTone(t.str("status")).label}" + (t.s("error")?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") +
                " · ${friendly(t.s("finished_at")?.takeIf { it.isNotBlank() } ?: t.s("created_at"))}." + (if (!AiLogic.passedTest(c)) " This version has not passed a test yet." else "")
        } else "Not tested yet."
        Text(testLine, style = CrmText.caption, color = col.muted)
        if (c.bool("over_limit")) Text("This command has more steps than the limit of $maxSteps. It will not run until you shorten it.", style = CrmText.caption, color = col.warnInk)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CrmButton("Edit", onEdit, size = ButtonSize.Sm, icon = CrmIcons.PencilLine)
            CrmButton("Test", onTest, size = ButtonSize.Sm, icon = CrmIcons.FlaskConical)
            CrmButton(
                if (AiLogic.isLive(c)) "Live" else "Publish", onPublish, size = ButtonSize.Sm, variant = ButtonVariant.Primary, icon = CrmIcons.Rocket,
                enabled = busy == null && AiLogic.passedTest(c) && !AiLogic.isLive(c), loading = busy == "p$id",
            )
            CrmButton(if (c.str("status") == "disabled") "Switch on" else "Switch off", onToggle, size = ButtonSize.Sm, icon = CrmIcons.Power, enabled = busy == null, loading = busy == "o$id")
            if (AiLogic.neverLive(c)) CrmButton("Delete", onDelete, size = ButtonSize.Sm, variant = ButtonVariant.Danger, icon = CrmIcons.Trash2, enabled = busy == null, loading = busy == "d$id")
        }
        if (!AiLogic.passedTest(c) && !AiLogic.isLive(c)) Text("Test this version first, then publish it.", style = CrmText.caption, color = col.muted)
    }
}

@Composable
private fun NewCommandSheet(onDismiss: () -> Unit, onPick: (AiLogic.EditDef) -> Unit) {
    CrmBottomSheet(onDismiss = onDismiss, title = "New command", subtitle = "Start from an example and change it, or start empty. Nothing is saved until you press Save.", icon = CrmIcons.Zap, iconTone = Tone.Gold) {
        AiLogic.EXAMPLES.forEach { x ->
            Column(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).border(1.dp, Crm.colors.line, CrmShape.card).clickable { onPick(x.make()) }.padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(x.title, style = CrmText.rowTitle, color = Crm.colors.ink)
                Text(x.about, style = CrmText.hint, color = Crm.colors.muted)
            }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).border(1.dp, Crm.colors.line, CrmShape.card).clickable { onPick(AiLogic.EditDef()) }.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { Text("Start empty", style = CrmText.rowTitle, color = Crm.colors.ink) }
    }
}

/** The latest command runs of everyone, newest first. */
@Composable
private fun RecentRuns(m: AiCenterModel) {
    val list = m.runs
    Expander("Recent runs" + (list?.takeIf { it.isNotEmpty() }?.let { " (${it.size})" } ?: "")) {
        when {
            m.runsError != null && list == null -> ErrorNote(m.runsError ?: "", onRetry = { m.loadCommands() })
            list == null -> SkeletonCards(1)
            list.isEmpty() -> Muted("No runs yet.")
            else -> list.forEachIndexed { i, j ->
                if (i > 0) Hairline()
                val stt = AiLogic.jobTone(j.str("status"))
                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(j.str("title").ifBlank { "Command" } + if (j.bool("dry_run")) " · test" else "", style = CrmText.label.copy(fontWeight = FontWeight.SemiBold), color = Crm.colors.ink)
                        Muted("${friendly(j.s("created_at"))} · ${j.str("user_name").ifBlank { "Someone" }}")
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Pill(stt.label, stt.tone)
                        j.d("cost_usd")?.let { Text(AiLogic.usd(it), style = CrmText.caption, color = Crm.colors.muted) }
                    }
                }
            }
        }
    }
}

// ---------- Test ----------

/** A test run of the saved version, as the admin. Nothing is changed: a change it would make is only shown. */
@Composable
private fun TestSheet(m: AiCenterModel, command: JsonObject, onClose: () -> Unit) {
    var message by remember { mutableStateOf("") }
    val job = m.job
    val active = job != null && job.str("status") in AiLogic.JOB_ACTIVE
    DisposableEffect(Unit) { onDispose { m.clearJob() } }
    CrmBottomSheet(onDismiss = onClose, title = "Test \"${command.str("name")}\"", icon = CrmIcons.FlaskConical) {
        Column(Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ExplainBox("The test runs the saved version, as you. It looks things up for real but changes nothing: a change it would ask for is only shown here. When the test finishes without an error, you can publish this version.")
            CrmTextField(message, { message = it.take(500) }, label = "What the employee says (optional)", singleLine = false, minLines = 2, enabled = !active,
                supporting = "Extra words after the phrase, e.g. a project or list name.")
            m.jobError?.let { ErrorNote(it) }
            if (job != null) JobView(job, active)
        }
        if (active) SheetActions("Stop", { m.stopTest() }, secondary = "Close", onSecondary = onClose, loading = m.jobBusy == "stop")
        else SheetActions(if (job != null) "Run the test again" else "Run test", { m.startTest(command.long("id") ?: 0, message) }, secondary = "Close", onSecondary = onClose, loading = m.jobBusy == "run")
    }
}

@Composable
private fun JobView(job: JsonObject, active: Boolean) {
    val c = Crm.colors
    val state = AiLogic.jobTone(job.str("status"))
    val steps = job.a("steps")
    val total = maxOf(job.int("step_total"), steps.size, 1)
    val done = if (job.str("status") == "done") total else job.int("step_index").coerceIn(0, total)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (active) job.str("progress").ifBlank { "Starting…" } else state.label, style = CrmText.body, color = c.body, modifier = Modifier.weight(1f))
        Pill(state.label, state.tone)
    }
    if (active) {
        ProgressBar(done.toFloat() / total)
        Muted("Steps done: $done of $total")
    }
    steps.forEach { st ->
        val tone = AiLogic.stepTone(st.str("status"))
        Column(Modifier.fillMaxWidth().border(1.dp, c.line, CrmShape.field).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${st.int("idx") + 1}. " + st.str("label").ifBlank { if (st.str("kind") == "ai") "AI step" else "Look-up" }, style = CrmText.label.copy(fontWeight = FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
                Pill(tone.label, tone.tone)
            }
            st.s("summary")?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body) }
            st.s("error")?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.dangerInk) }
            st["preview"]?.obj()?.takeIf { it.isNotEmpty() }?.let { p ->
                Column(Modifier.fillMaxWidth().background(c.brandSoft, CrmShape.field).padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Would ask for a Yes: ${p.str("summary")}", style = CrmText.label.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
                    val n = p.int("count")
                    Muted("$n ${if (n == 1) "record" else "records"}" + (if (p.str("risk") == "high") " · large change" else "") + (if (p.bool("needs_reason")) " · needs a reason" else ""))
                    p.a("records").take(10).forEach { r ->
                        Text(
                            "• " + r.str("name") + (r.long("lead_id")?.let { " #$it" } ?: "") + (if (r.has("from") || r.has("to")) " · ${r.s("from") ?: "—"} → ${r.s("to") ?: "—"}" else "") +
                                (r.s("note")?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                            style = CrmText.caption, color = c.body,
                        )
                    }
                    p.strings("warnings").forEach { Text("• $it", style = CrmText.caption, color = c.warnInk) }
                }
            }
        }
    }
    if (job.str("status") == "done" && job.str("final_text").isNotBlank()) {
        Column(Modifier.fillMaxWidth().border(1.dp, c.ok.copy(alpha = 0.4f), CrmShape.field).padding(10.dp)) {
            Text("Final answer", style = CrmText.caption.copy(fontWeight = FontWeight.Bold), color = c.muted)
            Text(job.str("final_text"), style = CrmText.body, color = c.ink)
        }
    }
    if (job.str("status") in setOf("failed", "cancelled")) Text(job.str("error").ifBlank { state.label }, style = CrmText.hint, color = c.dangerInk)
    job.d("cost_usd")?.let { Muted("Estimated cost ${AiLogic.usd(it)}") }
}

// ---------- The editor ----------

/** The editor for one command, as a full page. The server checks everything again on Save and says what is wrong. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CommandEditorScreen(
    m: AiCenterModel,
    id: Long?,
    initial: AiLogic.EditDef,
    session: Session,
    onClose: () -> Unit,
    onSaved: (JsonObject?, Boolean) -> Unit,
) {
    val c = Crm.colors
    val scope = rememberCoroutineScope()
    var d by remember { mutableStateOf(initial) }
    var phrase by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var pickingTool by remember { mutableStateOf<Long?>(null) }
    val st = m.state
    val tools = m.commands?.a("tools")?.takeIf { it.isNotEmpty() } ?: st?.a("tools")?.filter { !it.bool("connector_only") }.orEmpty()
    val roles = st?.strings("roles").orEmpty()
    val maxSteps = (st?.o("settings")?.int("max_workflow_steps", 10) ?: 10).coerceIn(1, 40)
    val readTools = tools.filter { it.str("kind") != "write" }
    val writeNames = tools.filter { it.str("kind") == "write" }.map { it.str("name") }.toSet()
    fun known(name: String) = tools.any { it.str("name") == name }
    fun setStep(key: Long, f: (AiLogic.EditStep) -> AiLogic.EditStep) { d = d.copy(steps = d.steps.map { if (it.key == key) f(it) else it }) }
    fun move(i: Int, by: Int) {
        val j = i + by
        if (j < 0 || j >= d.steps.size) return
        val s = d.steps.toMutableList(); val t = s[i]; s[i] = s[j]; s[j] = t
        d = d.copy(steps = s)
    }
    val changed = d != initial
    BackHandler { if (changed) leaving = true else onClose() }
    val save: (Boolean) -> Unit = { thenTest ->
        val (def, problem) = AiLogic.fromEdit(d, writeNames)
        if (def == null) error = problem ?: "" else {
            busy = if (thenTest) "test" else "save"; error = ""
            scope.launch {
                m.saveCommand(id, def).onSuccess { onSaved(it, thenTest) }.onFailure { error = it.message ?: "Could not save. Please try again." }
                busy = null
            }
        }
    }
    val aiCount = d.steps.count { it.kind == "ai" }

    PageBackground {
        Column(Modifier.fillMaxSize().imePadding()) {
            CrmTopBar(if (id != null) "Edit \"${initial.name.ifBlank { "command" }}\"" else "New command", subtitle = "Custom command", onBack = { if (changed) leaving = true else onClose() })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (id != null) ExplainBox("Saving makes a new version. If this command is live, people keep getting the live version until you test and publish the new one.")
                SectionCard("About it", icon = CrmIcons.Zap, iconTone = Tone.Gold) {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CrmTextField(d.name, { d = d.copy(name = it.take(60)) }, label = "Name", supporting = "2 to 60 letters. Shown on the button in the assistant.")
                        CrmTextField(d.description, { d = d.copy(description = it.take(200)) }, label = "What it does", supporting = "Optional, up to 200 letters. Employees see it on the button.")
                        FieldTitle("Phrases that start it", "1 to 5 phrases. It runs when someone says or types exactly this, or this followed by more words.")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            d.triggers.forEach { p -> CrmChip(p, true, {}, onRemove = { d = d.copy(triggers = d.triggers - p) }) }
                            if (d.triggers.isEmpty()) Muted("No phrase yet.")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CrmTextField(phrase, { phrase = it.take(80) }, Modifier.weight(1f), label = "New phrase", placeholder = "e.g. good morning crm")
                            Spacer(Modifier.width(8.dp))
                            CrmButton("Add", { AiLogic.addPhrase(d.triggers, phrase)?.let { d = d.copy(triggers = it); phrase = "" } },
                                enabled = phrase.trim().length >= 3 && d.triggers.size < 5, icon = CrmIcons.Plus)
                        }
                        CrmTextField(d.instructions, { d = d.copy(instructions = it.take(2000)) }, label = "General instructions", singleLine = false, minLines = 3,
                            supporting = "Optional, up to 2000 letters. Given to every AI step. They can only narrow what the AI does, never give it more.")
                    }
                }
                SectionCard("Who can use it", icon = CrmIcons.Users, hint = "Tick none for everyone who can use the assistant.") {
                    Column(Modifier.padding(bottom = 8.dp)) {
                        roles.forEach { r -> CheckRow(roleLabel(r), r in d.roles, { on -> d = d.copy(roles = if (on) d.roles + r else d.roles - r) }) }
                    }
                }
                SectionCard("How it runs", icon = CrmIcons.SlidersHorizontal) {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ChoiceField("AI model", listOf("main" to "Main", "fast" to "Fast and cheaper"), d.model, { d = d.copy(model = it) },
                            hint = "Fast uses the fast model set in The brain. Without one, the main model is used.")
                        ChoiceField("Changes need", listOf("employee" to "Employee's Yes", "admin" to "Admin approves"), d.approval, { d = d.copy(approval = it) },
                            hint = "Admin must approve: the employee's Yes sends the change to an admin first.")
                        FieldTitle("Answer format")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            AiLogic.OUTPUTS.forEach { (v, l) -> CrmChip(l, d.output == v, { d = d.copy(output = v) }) }
                        }
                        NumberField("Look-ups per AI step", d.maxToolCalls.toDouble(), { d = d.copy(maxToolCalls = it.toInt()) }, hint = "1 to 20", min = 1.0, max = 20.0)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            NumberField("Changes per run", d.maxChanges.toDouble(), { d = d.copy(maxChanges = it.toInt()) }, Modifier.weight(1f), hint = "0 to 3. 0: only looks up.", min = 0.0, max = 3.0)
                            NumberField("Longest run (min)", d.maxMinutes.toDouble(), { d = d.copy(maxMinutes = it.toInt()) }, Modifier.weight(1f), hint = "1 to 30", min = 1.0, max = 30.0)
                        }
                    }
                }
                SectionCard("Steps", icon = CrmIcons.ListChecks, count = d.steps.size,
                    hint = "Up to $maxSteps steps, at most 4 of them AI steps. Look-ups run without the AI. The last step must be an AI step: it writes the answer.") {
                    Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        d.steps.forEachIndexed { i, s ->
                            Column(Modifier.fillMaxWidth().border(1.dp, c.line, CrmShape.card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Step ${i + 1}: ${if (s.kind == "lookup") "Look up" else "AI step"}", style = CrmText.label.copy(fontWeight = FontWeight.Bold), color = c.ink, modifier = Modifier.weight(1f))
                                    IconAction(CrmIcons.ArrowUp, "Move step ${i + 1} up", { move(i, -1) }, enabled = i > 0)
                                    IconAction(CrmIcons.ArrowDown, "Move step ${i + 1} down", { move(i, 1) }, enabled = i < d.steps.size - 1)
                                    IconAction(CrmIcons.Trash2, "Remove step ${i + 1}", { d = d.copy(steps = d.steps.filter { it.key != s.key }) }, enabled = d.steps.size > 1)
                                }
                                CrmTextField(s.label, { v -> setStep(s.key) { it.copy(label = v.take(60)) } }, label = "Label", supporting = "Optional. Shown while it runs, e.g. 'Hot leads'.")
                                if (s.kind == "lookup") {
                                    val tool = readTools.firstOrNull { it.str("name") == s.tool }
                                    FieldTitle("What to look up")
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 52.dp).border(1.dp, if (tool == null) c.warn else c.line, CrmShape.field)
                                            .clickable { pickingTool = s.key }.padding(horizontal = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(tool?.str("label") ?: if (s.tool.isNotEmpty()) "${s.tool} (not available)" else "Choose…", style = CrmText.body, color = c.ink, modifier = Modifier.weight(1f))
                                        androidx.compose.material3.Icon(CrmIcons.ArrowDown, null, tint = c.muted)
                                    }
                                    CrmTextField(s.argsText, { v -> setStep(s.key) { it.copy(argsText = v) } }, label = "Details", singleLine = false, minLines = 2, supporting = AiLogic.DATE_WORDS)
                                } else {
                                    CrmTextField(s.instructions, { v -> setStep(s.key) { it.copy(instructions = v.take(2000)) } }, label = "What the AI does in this step", singleLine = false, minLines = 3, supporting = "Up to 2000 letters.")
                                    FieldTitle("Tools the AI may use in this step", "Tick none to use only the results of earlier steps." + if (d.maxChanges == 0) " Tools that change data need \"Changes per run\" above 0." else "")
                                    tools.forEach { t ->
                                        val name = t.str("name")
                                        val write = t.str("kind") == "write"
                                        val off = write && d.maxChanges == 0
                                        Box(Modifier.alpha(if (off) 0.5f else 1f)) {
                                            CheckRow(
                                                t.str("label", name) + if (write) " · needs the employee's Yes" else "", name in s.tools && !off,
                                                { on -> if (!off) setStep(s.key) { it.copy(tools = if (on) it.tools + name else it.tools - name) } },
                                            )
                                        }
                                    }
                                    val unknown = s.tools.filter { !known(it) }
                                    if (unknown.isNotEmpty()) Text("Not available: ${unknown.joinToString(", ")}. Untick or remove them before saving.", style = CrmText.caption, color = c.warnInk)
                                    if (unknown.isNotEmpty()) CrmButton("Remove the unavailable ones", { setStep(s.key) { it.copy(tools = it.tools.filter(::known)) } }, size = ButtonSize.Sm)
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CrmButton("Look-up step", { d = d.copy(steps = d.steps + AiLogic.lookup(readTools.firstOrNull()?.str("name") ?: "")) }, Modifier.weight(1f),
                                size = ButtonSize.Sm, icon = CrmIcons.Plus, enabled = d.steps.size < maxSteps)
                            CrmButton("AI step", { d = d.copy(steps = d.steps + AiLogic.aiStep("")) }, Modifier.weight(1f),
                                size = ButtonSize.Sm, icon = CrmIcons.Plus, enabled = d.steps.size < maxSteps && aiCount < 4)
                        }
                        if (d.steps.lastOrNull()?.kind != "ai") Text("The last step must be an AI step.", style = CrmText.caption, color = c.warnInk)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().cardShadow(raised = true).background(c.surface).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (error.isNotEmpty()) Text(error, style = CrmText.hint, color = c.dangerInk)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrmButton("Save and test", { save(true) }, Modifier.weight(1f), loading = busy == "test", enabled = busy == null, icon = CrmIcons.FlaskConical)
                    CrmButton("Save", { save(false) }, Modifier.weight(1f), ButtonVariant.Primary, loading = busy == "save", enabled = busy == null, haptic = true, icon = CrmIcons.Check)
                }
            }
        }
    }
    pickingTool?.let { key ->
        val cur = d.steps.firstOrNull { it.key == key }?.tool ?: ""
        PickSheet("What to look up", readTools.map { it.str("name") to it.str("label", it.str("name")) }, cur, { v -> setStep(key) { it.copy(tool = v) } }, { pickingTool = null }, clearLabel = null, icon = CrmIcons.Search)
    }
    if (leaving) ConfirmDialog("Leave without saving?", "Your changes to this command are not saved.", "Leave", onConfirm = { leaving = false; onClose() }, onDismiss = { leaving = false }, dismiss = "Stay", danger = true)
}
