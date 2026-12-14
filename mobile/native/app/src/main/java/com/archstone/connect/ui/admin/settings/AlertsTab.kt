package com.archstone.connect.ui.admin.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SwitchRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Company spoken-alert defaults, used when the saved rules are from before spoken alerts existed (web SPOKEN_RULE_DEFAULTS). */
internal val SPOKEN_DEFAULTS = JsonObject(mapOf(
    "spoken_enabled" to JsonPrimitive(false), "spoken_roles" to strArray(emptyList()), "spoken_blocked_users" to longArray(emptyList()),
    "spoken_min_priority" to JsonPrimitive("normal"), "spoken_respect_duty" to JsonPrimitive(true),
))

/** The PUT /settings/alerts problems (server ranges), or null. */
internal fun alertsProblem(f: JsonObject): String? {
    fun bad(k: String, lo: Long, hi: Long) = f.long(k)?.let { it !in lo..hi } ?: true
    return when {
        bad("reminder_minutes", 0, 1440) -> "Remind before due: 0 to 1440 minutes."
        bad("overdue_repeat_minutes", 10, 1440) -> "Repeat overdue alert: 10 to 1440 minutes."
        bad("overdue_max_alerts", 0, 10) -> "Overdue alerts per follow-up: 0 to 10."
        bad("escalate_after_minutes", 0, 10080) -> "Tell the manager after: 0 to 10080 minutes."
        else -> null
    }
}

/** Settings, Alerts: follow-up reminders, morning summary, quiet hours, WhatsApp to staff, spoken alerts, menu pins. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AlertsTab(api: SettingsApi, hub: JsonObject, isAdmin: Boolean, onBack: () -> Unit, reloadHub: () -> Unit) {
    val saved = JsonObject(SPOKEN_DEFAULTS + hub.obj("settings").obj("alert_rules"))
    var f by remember(saved) { mutableStateOf(saved) }
    val run = rememberRunner()
    val people = rememberLoad(Unit) { runCatching { api.get("/users") }.getOrElse { api.get("/directory") } }
    val dirty = f != saved
    val problem = alertsProblem(f)
    fun num(k: String) = f.long(k)
    fun set(k: String, v: Long?) { f = f.with(k, v) }
    SettingsPage(
        "Alerts", onBack, subtitle = "Reminders and quiet hours for everyone",
        bottom = {
            SaveBar(dirty, run.busy, enabled = problem == null, note = if (dirty) problem else null, onUndo = { f = saved },
                onSave = { run.run("Alert rules saved", onDone = { reloadHub() }) { api.put("/settings/alerts", f) } })
        },
    ) {
        SectionCard("Follow-up reminders", icon = Icons.Outlined.AlarmOn, iconTone = Tone.Warn) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                NumField("Remind before due (minutes)", num("reminder_minutes"), { set("reminder_minutes", it) }, min = 0, max = 1440)
                NumField("Repeat overdue alert every (minutes)", num("overdue_repeat_minutes"), { set("overdue_repeat_minutes", it) }, min = 10, max = 1440)
                NumField("Overdue alerts per follow-up", num("overdue_max_alerts"), { set("overdue_max_alerts", it) }, hint = "0 turns overdue alerts off.", min = 0, max = 10)
                NumField("Tell the manager after (minutes)", num("escalate_after_minutes"), { set("escalate_after_minutes", it) }, hint = "0 turns this off.", min = 0, max = 10080)
            }
        }
        SectionCard("Morning summary", icon = Icons.Outlined.WbSunny, iconTone = Tone.Gold) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow("Send each person their overdue and due-today count", f.flag("morning_summary"), { f = f.with("morning_summary", it) })
                HourField("Send at", f.int("summary_hour", 9), { f = f.with("summary_hour", it) })
            }
        }
        SectionCard("Quiet hours", icon = Icons.Outlined.Bedtime, iconTone = Tone.Violet, hint = "Alerts still appear in the bell. Overdue alerts wait until quiet hours end.") {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow("No phone or WhatsApp alerts during these hours", f.flag("quiet_enabled"), { f = f.with("quiet_enabled", it) })
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HourField("From", f.int("quiet_start", 21), { f = f.with("quiet_start", it) }, Modifier.weight(1f))
                    HourField("Until", f.int("quiet_end", 8), { f = f.with("quiet_end", it) }, Modifier.weight(1f))
                }
            }
        }
        SectionCard("WhatsApp messages to staff", icon = Icons.AutoMirrored.Outlined.Chat, iconTone = Tone.Wa,
            hint = "These use staff_ templates, which Meta must approve first. Send them for approval under Broadcasts, Templates.") {
            Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
                CheckRow("New lead assigned", f.flag("whatsapp_new_lead"), { f = f.with("whatsapp_new_lead", it) })
                CheckRow("Follow-up reminder and morning summary", f.flag("whatsapp_followup"), { f = f.with("whatsapp_followup", it) })
                CheckRow("Overdue follow-up", f.flag("whatsapp_overdue"), { f = f.with("whatsapp_overdue", it) })
            }
        }
        SectionCard("Spoken alerts", icon = Icons.Outlined.RecordVoiceOver, iconTone = Tone.Accent,
            hint = "Spoken alerts read a short fixed sentence, never a customer's name or number. They work only while the CRM is open in a browser tab, not in the Android app and not in a closed tab. Each person must also turn them on in their own account.") {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow("Allow spoken alerts", f.flag("spoken_enabled"), { f = f.with("spoken_enabled", it) })
                FormTitle("Roles that may hear them", "None picked means every role.")
                val roles = f.strings("spoken_roles")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ROLES.forEach { r -> CrmChip(ROLE_LABELS[r] ?: r, r in roles, { f = f.with("spoken_roles", strArray(if (r in roles) roles - r else roles + r)) }) }
                }
                ChoiceField("Read aloud", f.str("spoken_min_priority").ifBlank { "normal" },
                    listOf("high" to "Only urgent alerts", "normal" to "Urgent and normal alerts", "low" to "All alerts, even small ones"), { f = f.with("spoken_min_priority", it) })
                CheckRow("Not when off duty", f["spoken_respect_duty"].let { it == null || f.flag("spoken_respect_duty") }, { f = f.with("spoken_respect_duty", it) })
                FormTitle("People who never hear spoken alerts")
                val blocked = f.longs("spoken_blocked_users")
                val users = people.data?.objects("users").orEmpty()
                fun nameOf(id: Long) = users.firstOrNull { it.long("id") == id }?.str("name") ?: "Person #$id"
                if (blocked.isEmpty()) Muted("Nobody.")
                else ChipRow(contentPadding = PaddingValues(0.dp)) {
                    blocked.forEach { id -> CrmChip(nameOf(id), true, {}, onRemove = { f = f.with("spoken_blocked_users", longArray(blocked - id)) }) }
                }
                if (people.error != null && people.data == null) Muted("The team list could not be loaded, so nobody can be added here right now.")
                else {
                    var pick by remember { mutableLongStateOf(0L) }
                    val choices = users.filter { (it.str("status").ifBlank { "active" }) == "active" && (it.long("id") ?: 0) !in blocked }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChoiceField("Add a person", pick, listOf(0L to "Choose a person") + choices.map { (it.long("id") ?: 0L) to "${it.str("name")} · ${ROLE_LABELS[it.str("role")] ?: it.str("role")}" }, { pick = it }, Modifier.weight(1f))
                        CrmButton("Add", { f = f.with("spoken_blocked_users", longArray(blocked + pick)); pick = 0L }, size = ButtonSize.Sm, icon = Icons.Outlined.Add, enabled = pick != 0L)
                    }
                }
            }
        }
        if (isAdmin) ResetPinsCard()
    }
}
