package com.archstone.connect.ui.admin.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CenteredLoading
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmSwitch
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal val BLANK_RULE = JsonObject(mapOf(
    "name" to JsonPrimitive(""), "enabled" to JsonPrimitive(true), "trigger" to JsonPrimitive("lead_created"),
    "conditions" to JsonObject(emptyMap()), "action" to JsonPrimitive("create_task"), "config" to JsonObject(emptyMap()),
))

/** Only the fields the server's workflowBody takes; flags become real booleans. */
internal fun ruleBody(r: JsonObject): JsonObject = JsonObject(mapOf(
    "name" to JsonPrimitive(r.str("name").trim()), "enabled" to JsonPrimitive(r.flag("enabled")), "trigger" to JsonPrimitive(r.str("trigger")),
    "conditions" to JsonObject(r.obj("conditions").filterValues { it !is JsonNull && !(it is JsonPrimitive && it.content.isEmpty()) }),
    "action" to JsonPrimitive(r.str("action")),
    "config" to JsonObject(r.obj("config").filterValues { it !is JsonNull && !(it is JsonPrimitive && it.content.isEmpty()) }),
))

/** Settings, Workflows: "If this happens, do that, automatically." List with on/off, edit and delete, and the rule editor. */
@Composable
internal fun WorkflowsTab(api: SettingsApi, onBack: () -> Unit) {
    val load = rememberLoad(Unit) { api.get("/workflows") }
    val run = rememberRunner()
    var editing by remember { mutableStateOf<JsonObject?>(null) }
    var deleting by remember { mutableStateOf<JsonObject?>(null) }
    // Optimistic on/off: shown at once, put back if the server refuses.
    val flipped = remember { mutableStateMapOf<Long, Boolean>() }
    editing?.let { rule ->
        RuleEditor(api, rule, onClose = { saved -> editing = null; if (saved) load.reload() })
        return
    }
    SettingsPage("Workflows", onBack, subtitle = "If this happens, do that, automatically") {
        val data = load.data
        when {
            data == null && load.loading -> CenteredLoading()
            data == null -> ErrorState(load.error ?: "Could not load the rules.", load.reload)
            else -> {
                val rules = data.objects("rules")
                SectionCard("Workflow rules", icon = Icons.Outlined.AccountTree, iconTone = Tone.Violet, tone = Tone.Violet, hint = "If this happens, do that, automatically.", count = rules.size) {
                    if (rules.isEmpty()) EmptyState(Icons.Outlined.AccountTree, "No rules yet", "Start with one, such as a follow-up five minutes after every new Meta lead.", t = Tone.Violet)
                    rules.forEachIndexed { i, r ->
                        if (i > 0) Hairline()
                        val id = r.long("id") ?: 0
                        val on = flipped[id] ?: r.flag("enabled")
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(r.str("name"), style = CrmText.rowTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                                Pill(if (on) "On" else "Off", if (on) Tone.Ok else Tone.Slate)
                                CrmSwitch(on, { next ->
                                    if (run.busy) { run.toast("Saving the last change. Try again in a moment."); return@CrmSwitch }
                                    flipped[id] = next
                                    run.run(if (next) "Rule turned on" else "Rule turned off", onDone = { load.reload() }) {
                                        try { api.put("/workflows/$id", ruleBody(r.with("enabled", next))) } catch (e: Throwable) { flipped.remove(id); throw e }
                                    }
                                }, if (on) "Turn off ${r.str("name")}" else "Turn on ${r.str("name")}")
                            }
                            Text(WorkflowLogic.summary(r), style = CrmText.hint, color = Crm.colors.body)
                            Text(WorkflowLogic.ranLine(r) { CrmTime.friendly(it) }, style = CrmText.caption, color = Crm.colors.muted)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CrmButton("Edit", { editing = r }, size = ButtonSize.Sm, icon = Icons.Outlined.Edit)
                                IconAction(Icons.Outlined.DeleteOutline, "Delete rule", { deleting = r })
                            }
                        }
                    }
                    Column(Modifier.padding(16.dp)) { CrmButton("New rule", { editing = BLANK_RULE }, variant = ButtonVariant.Primary, icon = Icons.Outlined.Add) }
                }
            }
        }
    }
    deleting?.let { r ->
        ConfirmDialog("Delete the rule \"${r.str("name")}\"?", "The rule stops running. This cannot be undone.", confirm = "Delete", danger = true,
            onDismiss = { deleting = null },
            onConfirm = { deleting = null; run.run("Rule deleted", onDone = { load.reload() }) { api.delete("/workflows/${r.long("id")}") } })
    }
}

/** New rule / Edit rule (web RuleForm), as its own page with Save at the bottom. */
@Composable
private fun RuleEditor(api: SettingsApi, start: JsonObject, onClose: (saved: Boolean) -> Unit) {
    val templates = rememberLoad(Unit) { api.get("/templates") }
    val directory = rememberLoad(Unit) { api.get("/directory") }
    val projects = rememberLoad(Unit) { api.get("/projects") }
    val run = rememberRunner()
    var f by remember { mutableStateOf(start) }
    val id = f.long("id")
    val cond = f.obj("conditions")
    val conf = f.obj("config")
    fun setCond(k: String, v: kotlinx.serialization.json.JsonElement?) { f = f.with("conditions", if (v == null) cond.without(k) else cond.with(k, v)) }
    fun setConf(k: String, v: kotlinx.serialization.json.JsonElement?) { f = f.with("config", if (v == null) conf.without(k) else conf.with(k, v)) }
    val problem = WorkflowLogic.problem(f)
    BackHandler { onClose(false) }
    SettingsPage(
        if (id != null) "Edit rule" else "New rule", { onClose(false) },
        bottom = {
            SaveBar(true, run.busy, saveLabel = "Save rule", enabled = problem == null, note = problem ?: "Ready to save", onUndo = { onClose(false) },
                onSave = { run.run("Rule saved", onDone = { onClose(true) }) { if (id != null) api.put("/workflows/$id", ruleBody(f)) else api.post("/workflows", ruleBody(f)) } })
        },
    ) {
        SectionCard("When") {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CrmTextField(f.str("name"), { f = f.with("name", it.take(80)) }, label = "Rule name", placeholder = "e.g. Call new Meta leads in 5 minutes")
                ChoiceField("When", f.str("trigger"), WorkflowLogic.TRIGGERS, { f = f.with("trigger", it) })
                if (f.str("trigger") == "stage_changed") {
                    val stages = Domain.STAGES + directory.data?.strings("customStages").orEmpty()
                    ChoiceField("Stage", cond.str("stage"), listOf("" to "Choose") + stages.map { it to it }, { setCond("stage", it.ifEmpty { null }?.let(::JsonPrimitive)) })
                }
                if (f.str("trigger") == "lead_idle") NumField("Quiet for (days)", cond.long("days"), { setCond("days", it?.let(::JsonPrimitive)) }, min = 1, max = 365)
                ChoiceField("Only for source", cond.str("source"), listOf("" to "Any") + WorkflowLogic.SOURCES.map { it to it }, { setCond("source", it.ifEmpty { null }?.let(::JsonPrimitive)) })
                ChoiceField("Only for score", cond.str("temperature"), listOf("" to "Any") + WorkflowLogic.TEMPERATURES.map { it to it }, { setCond("temperature", it.ifEmpty { null }?.let(::JsonPrimitive)) })
                ChoiceField("Only for project", cond.long("project_id") ?: 0L,
                    listOf(0L to "Any") + projects.data?.objects("projects").orEmpty().map { (it.long("id") ?: 0L) to it.str("name") },
                    { setCond("project_id", if (it == 0L) null else JsonPrimitive(it)) })
            }
        }
        SectionCard("Then") {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceField("Then", f.str("action"), WorkflowLogic.ACTIONS, { f = f.with("action", it).with("config", JsonObject(emptyMap())) })
                when (f.str("action")) {
                    "create_task" -> {
                        CrmTextField(conf.str("task_type"), { setConf("task_type", JsonPrimitive(it.take(30))) }, label = "Follow-up type", placeholder = "Call back")
                        NumField("Due after (minutes)", conf.long("after_minutes"), { setConf("after_minutes", it?.let(::JsonPrimitive)) }, min = 0, max = 43200, hint = "Empty means 60 minutes.", optional = true)
                    }
                    "add_label" -> {
                        val labels = directory.data?.objects("labels").orEmpty().map { it.str("name") }
                        if (labels.isNotEmpty()) ChoiceField("Label", conf.str("label"), listOf("" to "Choose") + labels.map { it to it }, { setConf("label", it.ifEmpty { null }?.let(::JsonPrimitive)) })
                        else CrmTextField(conf.str("label"), { setConf("label", JsonPrimitive(it.take(40))) }, label = "Label")
                    }
                    "notify_owner" -> CrmTextField(conf.str("text"), { setConf("text", JsonPrimitive(it.take(120))) }, label = "Alert text")
                    "assign_owner" -> ChoiceField("Assign to", conf.long("user_id") ?: 0L,
                        listOf(0L to "Choose") + directory.data?.objects("users").orEmpty().map { (it.long("id") ?: 0L) to it.str("name") },
                        { setConf("user_id", if (it == 0L) null else JsonPrimitive(it)) })
                    "send_template" -> {
                        ChoiceField("Template", conf.long("template_id") ?: 0L,
                            listOf(0L to "Choose") + templates.data?.objects("templates").orEmpty().filter { it.str("status") == "approved" }.map { (it.long("id") ?: 0L) to it.str("name") },
                            { setConf("template_id", if (it == 0L) null else JsonPrimitive(it)) }, hint = "Consent and MahaRERA checks still apply.")
                    }
                }
            }
        }
        com.archstone.connect.ui.design.SwitchRow("Rule is on", f.flag("enabled"), { f = f.with("enabled", it) }, line = "Turn off to keep the rule without running it.")
    }
}
