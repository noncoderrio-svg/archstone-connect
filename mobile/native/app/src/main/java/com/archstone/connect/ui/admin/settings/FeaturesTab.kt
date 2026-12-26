package com.archstone.connect.ui.admin.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.ToggleOn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.CenteredLoading
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmSwitch
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Settings, Features (admin only): company-wide on/off switches, Undo changes, and a "Save feature switches?" check. */
@Composable
internal fun FeaturesTab(api: SettingsApi, onBack: () -> Unit) {
    val load = rememberLoad(Unit) { api.get("/features") }
    val run = rememberRunner()
    var draft by remember { mutableStateOf<Map<String, Boolean>?>(null) }
    var confirming by remember { mutableStateOf(false) }
    val data = load.data
    val saved: Map<String, Boolean> = data?.obj("features")?.mapValues { (k, _) -> data.obj("features").flag(k) } ?: emptyMap()
    LaunchedEffect(data) { if (data != null) draft = saved }
    val defs = FeatureLogic.catalog(data?.objects("catalog") ?: emptyList())
    val f = draft ?: saved
    val changed = FeatureLogic.changed(saved, f, defs)
    SettingsPage(
        "Features", onBack, subtitle = "For the whole company",
        bottom = if (data != null) ({ SaveBar(changed, run.busy, onSave = { confirming = true }, onUndo = { draft = saved }) }) else null,
    ) {
        when {
            data == null && load.loading -> CenteredLoading()
            data == null -> ErrorState(load.error ?: "Could not load the features.", load.reload)
            else -> {
                Muted("Switch parts of the CRM on or off for the whole company. A part that is off is hidden from the menu and the dashboard, and the server refuses it too. No data is deleted: switching it back on brings everything back. Who can use a part that is on is still set in Team, Permissions.")
                FeatureLogic.grouped(defs).forEach { (group, rows) ->
                    SectionCard(group, icon = Icons.Outlined.ToggleOn, iconTone = Tone.Brand, tone = Tone.Brand) {
                        rows.forEachIndexed { i, d ->
                            if (i > 0) Hairline()
                            val waiting = d.needs != null && f[d.needs] != true
                            val dependants = defs.filter { it.needs == d.key }
                            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).alpha(if (waiting) 0.6f else 1f).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(d.label, style = CrmText.rowTitle, color = Crm.colors.ink)
                                    if (d.hint.isNotBlank()) Text(d.hint, style = CrmText.hint, color = Crm.colors.muted)
                                    if (waiting) Text("Unavailable while ${defs.firstOrNull { it.key == d.needs }?.label ?: d.needs} is off. Your choice here is kept for when it comes back on.", style = CrmText.label, color = Crm.colors.warnInk)
                                    else if (dependants.isNotEmpty()) Text("Switching this off also hides ${dependants.joinToString(", ") { it.label }}.", style = CrmText.hint, color = Crm.colors.muted)
                                }
                                Text(if (FeatureLogic.live(f, d)) "On" else "Off", style = CrmText.caption, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 6.dp))
                                CrmSwitch(f[d.key] == true, { draft = f + (d.key to it) }, "${d.label}: ${if (f[d.key] == true) "on" else "off"}", enabled = !waiting)
                            }
                        }
                    }
                }
                SharedLeadsCard()
                ResetPinsCard()
            }
        }
    }
    if (confirming && data != null) {
        val diff = FeatureLogic.diff(saved, f, defs)
        val text = buildString {
            if (diff.off.isNotEmpty()) append("You are switching off: ${diff.off.joinToString(", ")}.\n")
            if (diff.on.isNotEmpty()) append("You are switching on: ${diff.on.joinToString(", ")}.\n")
            if (diff.off.isEmpty() && diff.on.isEmpty()) append("Your choices are saved. Nothing changes for anyone yet.")
            if (diff.off.isNotEmpty()) append("\nThese parts are hidden for everyone and the server refuses them. Their data is kept, and switching them back on brings everything back.")
        }.trim()
        ConfirmDialog(
            "Save feature switches?", text, confirm = "Save", dismiss = "Go back", onDismiss = { confirming = false },
            onConfirm = {
                run.run("Features saved", onDone = { confirming = false; draft = null; load.reload() }) {
                    api.put("/features", JsonObject(f.mapValues { JsonPrimitive(it.value) }))
                }
            },
        )
    }
}

/**
 * The switch and limits of shared leads (admins only, PUT /shared-leads/settings). It is not one of the company switches
 * above on purpose: those go to every signed-in person, and callers must not learn that this one exists. When the
 * server does not answer (an older one), the card is not there.
 */
@Composable
internal fun SharedLeadsCard() {
    val api = LocalSettingsApi.current ?: return
    val load = rememberLoad(Unit) { api.get("/shared-leads/settings") }
    val run = rememberRunner()
    val saved = load.data?.obj("settings")?.takeIf { it.containsKey("enabled") } ?: return
    var s by remember(saved) { mutableStateOf(saved) }
    val ranges = listOf(Triple("max_people", 2L, 20L), Triple("gap_minutes", 0L, 1440L), Triple("daily_limit", 0L, 20L))
    val ok = ranges.all { (k, lo, hi) -> s.long(k)?.let { it in lo..hi } == true }
    SectionCard("Shared leads", icon = Icons.Outlined.Groups, iconTone = Tone.Brand, hint = "Only admins see this. Callers never learn that a lead is shared.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Let several people work one lead", style = CrmText.rowTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                CrmSwitch(s.flag("enabled"), { s = s.with("enabled", it) }, "Shared leads: ${if (s.flag("enabled")) "on" else "off"}")
            }
            Muted("When this is off, nothing new can be shared. Leads already shared stay private to each person.")
            NumField("Most people on one lead", s.long("max_people"), { s = s.with("max_people", it) }, min = 2, max = 20)
            NumField("Minutes between callers", s.long("gap_minutes"), { s = s.with("gap_minutes", it) }, min = 0, max = 1440)
            NumField("Calls to one customer a day", s.long("daily_limit"), { s = s.with("daily_limit", it) }, hint = "0 means no limit. The queue waits quietly; nobody is refused.", min = 0, max = 20)
            CrmButton("Save shared leads", { run.run("Shared leads saved", onDone = { load.reload() }) { api.put("/shared-leads/settings", s) } }, enabled = ok && s != saved, loading = run.busy)
        }
    }
}

/** Puts everyone's pinned menu pages back to the starting pins for their role (admin; the server audits it). */
@Composable
internal fun ResetPinsCard() {
    val api = LocalSettingsApi.current ?: return
    val run = rememberRunner()
    var asking by remember { mutableStateOf(false) }
    SectionCard("Menu pins", icon = Icons.Outlined.PushPin, iconTone = Tone.Gold, tone = Tone.Gold) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Muted("Each person can pin up to 8 pages to the top of their menu. Use this to start everyone again from the default pins for their role.")
            CrmButton("Reset everyone's pins to the default", { asking = true }, loading = run.busy)
        }
    }
    if (asking) ConfirmDialog(
        "Reset everyone's pins?",
        "Every person's pinned menu pages go back to the starting pins for their role. Anyone who pinned their own pages loses that choice. Nothing else changes. This is written to the audit log.",
        confirm = "Reset pins", danger = true, onDismiss = { asking = false },
        onConfirm = { asking = false; run.run("Everyone's pins were reset") { api.post("/account/pins/reset-all", JsonObject(mapOf("confirm" to JsonPrimitive(true)))) } },
    )
}

/** The settings API for small cards placed on more than one tab. */
internal val LocalSettingsApi = androidx.compose.runtime.staticCompositionLocalOf<SettingsApi?> { null }

