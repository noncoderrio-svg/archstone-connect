package com.archstone.connect.ui.admin.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SuccessNote
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal val ROLES = listOf("admin", "site_head", "sourcing_manager", "closing_manager", "payment_followup", "telecaller")
internal val ROLE_LABELS = mapOf(
    "admin" to "Admin", "site_head" to "Site Head", "sourcing_manager" to "Sourcing Manager", "closing_manager" to "Closing Manager",
    "payment_followup" to "Payment Follow-up", "telecaller" to "Telecaller",
)

/** The PUT /settings body problems (server zod ranges), in plain words; null when it can be saved. */
internal fun rulesProblem(f: JsonObject): String? {
    fun bad(k: String, lo: Long, hi: Long) = f.long(k)?.let { it !in lo..hi } ?: true
    val bh = f.obj("business_hours")
    return when {
        bad("sla_minutes", 1, 1440) -> "First response alert: 1 to 1440 minutes."
        bad("hold_hours", 1, 168) -> "Unit hold time: 1 to 168 hours."
        (f.double("discount_limit_percent") ?: -1.0) !in 0.0..50.0 -> "Discount limit: 0 to 50%."
        bh.long("start")?.let { it !in 0..23 } ?: true -> "Office opens: an hour from 0 to 23."
        bh.long("end")?.let { it !in 1..24 } ?: true -> "Office closes: an hour from 1 to 24."
        bad("inactive_alert_days", 0, 90) -> "Quiet lead alert: 0 to 90 days."
        bad("auto_reassign_days", 0, 90) -> "Auto-reassign: 0 to 90 days."
        bad("drip_wait_days", 1, 30) -> "Follow-up nudge: 1 to 30 days."
        bad("wa_daily_limit", 1, 1_000_000) -> "Daily WhatsApp limit: at least 1."
        (f.double("wa_cost_per_message") ?: 0.0) !in 0.0..100.0 -> "Cost per message: 0 to 100."
        f.long("recording_retention_days")?.let { it !in 0..3650 } == true -> "Keep recordings: 0 to 3650 days."
        f.strings("custom_stages").map { it.trim() }.filter { it.isNotEmpty() }.let { s -> s.size > 10 || s.any { it.length !in 2..40 } } -> "Extra stages: up to 10, each 2 to 40 letters."
        f.objects("payment_plan").any { it.str("label").trim().length < 2 || (it.double("percent") ?: 0.0) <= 0.0 || (it.double("percent") ?: 0.0) > 100.0 } ->
            "Each payment milestone needs a name and a percent above 0, up to 100."
        else -> null
    }
}

/** Settings, Rules (+ Lead scoring for admins): the company's working rules, one sticky Save. */
@Composable
internal fun RulesTab(api: SettingsApi, hub: JsonObject, isAdmin: Boolean, featureOn: (String) -> Boolean, onBack: () -> Unit, reloadHub: () -> Unit) {
    val saved = hub.obj("settings")
    var f by remember(saved) { mutableStateOf(saved) }
    var stagesText by remember(saved) { mutableStateOf(saved.strings("custom_stages").joinToString(", ")) }
    val run = rememberRunner()
    val body = f.with("custom_stages", strArray(stagesText.split(',').map { it.trim() }.filter { it.isNotEmpty() }))
    val dirty = body != saved.with("custom_stages", strArray(saved.strings("custom_stages")))
    val problem = rulesProblem(body)
    fun num(k: String) = f.long(k)
    fun set(k: String, v: Long?) { f = f.with(k, v) }
    SettingsPage(
        "Rules", onBack, subtitle = "How the CRM works for everyone",
        bottom = {
            SaveBar(dirty, run.busy, enabled = problem == null, note = if (dirty) problem else null,
                onUndo = { f = saved; stagesText = saved.strings("custom_stages").joinToString(", ") },
                onSave = { run.run("Settings saved", onDone = { reloadHub() }) { api.put("/settings", body.without("alert_rules")) } })
        },
    ) {
        SectionCard("Response and office hours", icon = Icons.Outlined.Schedule, iconTone = Tone.Brand) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                NumField("First response alert (minutes)", num("sla_minutes"), { set("sla_minutes", it) }, hint = "Alerts the assigned person and managers.", min = 1, max = 1440)
                NumField("Unit hold time (hours)", num("hold_hours"), { set("hold_hours", it) }, hint = "Holds release automatically.", min = 1, max = 168)
                // Discount approvals switched off: the limit is hidden and kept as it is (web).
                if (featureOn("discounts")) DecimalField("Site head discount limit (%)", f.double("discount_limit_percent"), { f = f.with("discount_limit_percent", it) }, hint = "Above this needs admin approval.", allowEmpty = false, max = 50.0)
                val bh = f.obj("business_hours")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HourField("Office opens", bh.int("start", 9), { f = f.with("business_hours", bh.with("start", it)) }, Modifier.weight(1f), 0..23)
                    HourField("Office closes", bh.int("end", 19), { f = f.with("business_hours", bh.with("end", it)) }, Modifier.weight(1f), 1..24)
                }
            }
        }
        SectionCard("Leads and messages", icon = Icons.Outlined.Rule, iconTone = Tone.Gold) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceField("Lead assignment", f.str("routing_mode").ifBlank { "round_robin" }, listOf("round_robin" to "Round robin", "workload" to "Fewest open leads"), { f = f.with("routing_mode", it) })
                NumField("Quiet lead alert (days)", num("inactive_alert_days"), { set("inactive_alert_days", it) }, hint = "0 turns it off.", min = 0, max = 90)
                NumField("Auto-reassign after (days)", num("auto_reassign_days"), { set("auto_reassign_days", it) }, hint = "0 turns it off.", min = 0, max = 90)
                NumField("Follow-up nudge after (days)", num("drip_wait_days"), { set("drip_wait_days", it) }, min = 1, max = 30)
                NumField("Daily WhatsApp broadcast limit", num("wa_daily_limit"), { set("wa_daily_limit", it) }, hint = "Keep within your Meta messaging tier.", min = 1, max = 1_000_000)
                DecimalField("Cost per marketing message (₹)", f.double("wa_cost_per_message"), { f = f.with("wa_cost_per_message", it) }, hint = "Enter your current Meta rate for estimates.", max = 100.0)
                CrmTextField(stagesText, { stagesText = it }, label = "Extra pipeline stages", supporting = "Separate with commas. Up to 10.")
                CheckRow("Require a call result before the next lead", f.flag("enforce_call_updates"), { f = f.with("enforce_call_updates", it) }, line = "Staff must save each outcome in Calling.")
            }
        }
        SectionCard("Privacy and recordings", icon = Icons.Outlined.Visibility, iconTone = Tone.Violet) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FormTitle("Hide customer phone numbers from")
                val masked = f.strings("mask_phone_roles")
                ROLES.filter { it != "admin" }.forEach { r ->
                    CheckRow(ROLE_LABELS[r] ?: r, r in masked, { on -> f = f.with("mask_phone_roles", strArray(if (on) masked + r else masked - r)) })
                }
                CheckRow("Record office line calls", f.flag("record_calls"), { f = f.with("record_calls", it) }, line = "Customers must be told that calls are recorded, for example by a message at the start of the call.")
                NumField("Keep call recordings for (days)", f.long("recording_retention_days") ?: 0, { set("recording_retention_days", it) }, hint = "0 keeps them for ever. Older recordings are deleted each night.", min = 0, max = 3650)
            }
        }
        SectionCard("Default payment plan", icon = Icons.Outlined.Payments, iconTone = Tone.Ok, hint = "Pre-fills new booking schedules. Percentages should add up to 100.") {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val plan = f.objects("payment_plan")
                fun setPlan(p: List<JsonObject>) { f = f.with("payment_plan", JsonArray(p)) }
                plan.forEachIndexed { i, row ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CrmTextField(row.str("label"), { v -> setPlan(plan.mapIndexed { n, x -> if (n == i) x.with("label", v.take(80)) else x }) }, Modifier.weight(1f), label = "Milestone")
                        DecimalField("%", row.double("percent"), { v -> setPlan(plan.mapIndexed { n, x -> if (n == i) x.with("percent", v ?: 0.0) else x }) }, Modifier.width(92.dp), allowEmpty = false, max = 100.0)
                        IconAction(Icons.Outlined.DeleteOutline, "Remove milestone", { setPlan(plan.filterIndexed { n, _ -> n != i }) })
                    }
                }
                SettingsFormat.planNote(plan.map { it.double("percent") ?: 0.0 })?.let { Text(it, style = CrmText.label, color = Crm.colors.warnInk) }
                CrmButton("Add milestone", { setPlan(plan + JsonObject(mapOf("label" to JsonPrimitive(""), "percent" to JsonPrimitive(10)))) }, size = ButtonSize.Sm, icon = Icons.Outlined.Add)
            }
        }
        if (isAdmin) ScoringCard(api)
    }
}

/** Admin: points for each fact about a lead, and where Hot and Warm start. Saving works every lead's score out again. */
@Composable
private fun ScoringCard(api: SettingsApi) {
    val load = rememberLoad(Unit) { api.get("/scoring") }
    val run = rememberRunner()
    var f by remember { mutableStateOf<JsonObject?>(null) }
    var done by remember { mutableStateOf("") }
    LaunchedEffect(load.data) { load.data?.let { f = it.obj("rules") } }
    val data = load.data ?: return
    val rules = f ?: return
    val weights = rules.obj("weights")
    SectionCard("Lead scoring", icon = Icons.Outlined.AutoAwesome, iconTone = Tone.Gold, tone = Tone.Gold,
        hint = "Points for each fact about a lead. The score decides Hot, Warm and Cold unless a person sets it. AI only suggests.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            data.objects("factors").forEach { x ->
                val key = x.str("key")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(x.str("label"), style = CrmText.body, color = Crm.colors.ink)
                        Muted(x.str("source"))
                    }
                    NumField("Points", weights.long(key), { v -> f = rules.with("weights", weights.with(key, (v ?: 0).coerceIn(0, 100))) }, Modifier.width(110.dp), min = 0, max = 100)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumField("Hot from", rules.long("hot"), { f = rules.with("hot", it) }, Modifier.weight(1f), min = 2, max = 100)
                NumField("Warm from", rules.long("warm"), { f = rules.with("warm", it) }, Modifier.weight(1f), min = 1, max = 99)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumField("WhatsApp replies, most", rules.long("replies_max"), { f = rules.with("replies_max", it) }, Modifier.weight(1f), min = 0, max = 100)
                NumField("Lost or unqualified, at most", rules.long("low_stage_cap"), { f = rules.with("low_stage_cap", it) }, Modifier.weight(1f), min = 0, max = 100)
            }
            val bad = (rules.long("warm") ?: 0) >= (rules.long("hot") ?: 0)
            if (bad) Text("Warm must start below Hot.", style = CrmText.label, color = Crm.colors.dangerInk)
            if (done.isNotEmpty()) SuccessNote(done)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Save and rescore", {
                    run.run(onDone = { r -> done = "Saved. ${r.int("rescoring")} lead scores are being worked out again in the background; each change shows in the lead's score history."; load.reload() }) { api.put("/scoring", rules) }
                }, variant = ButtonVariant.Primary, enabled = !bad, loading = run.busy, haptic = true)
                CrmButton("Back to the defaults", { f = data.obj("defaults"); done = "" }, variant = ButtonVariant.Ghost)
            }
        }
    }
}
