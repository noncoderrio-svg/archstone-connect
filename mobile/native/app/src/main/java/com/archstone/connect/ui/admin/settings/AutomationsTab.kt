package com.archstone.connect.ui.admin.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoMode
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
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmSwitch
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun automationBody(enabled: Boolean, templateId: Long?) =
    JsonObject(mapOf("enabled" to JsonPrimitive(enabled), "template_id" to (templateId?.let(::JsonPrimitive) ?: JsonNull)))

/** Settings, Automations: each automatic message with its on/off, description and WhatsApp template. */
@Composable
internal fun AutomationsTab(api: SettingsApi, hub: JsonObject, onBack: () -> Unit, reloadHub: () -> Unit) {
    val items = hub.objects("automations")
    val run = rememberRunner()
    val templates = rememberLoad(Unit) { runCatching { api.get("/templates") }.getOrNull() }
    val flipped = remember { mutableStateMapOf<String, Boolean>() }
    var open by remember { mutableStateOf<String?>(null) }
    SettingsPage("Automations", onBack, subtitle = "Automatic WhatsApp messages") {
        SectionCard("Automations", icon = Icons.Outlined.AutoMode, iconTone = Tone.Wa, tone = Tone.Wa, count = items.size) {
            if (items.isEmpty()) EmptyState(Icons.Outlined.AutoMode, "No automations", "Automatic messages appear here when the server has them.", t = Tone.Wa)
            items.forEachIndexed { i, a ->
                if (i > 0) Hairline()
                val key = a.str("key")
                val on = flipped[key] ?: a.flag("enabled")
                val tid = a.long("template_id")
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.str("name"), style = CrmText.rowTitle, color = Crm.colors.ink)
                            if (a.str("description").isNotBlank()) Muted(a.str("description"))
                        }
                        CrmSwitch(on, { next ->
                            // The Runner takes one change at a time; a tap during a save is refused here rather than
                            // shown on screen and never sent.
                            if (run.busy) { run.toast("Saving the last change. Try again in a moment."); return@CrmSwitch }
                            flipped[key] = next
                            run.run(if (next) "${a.str("name")} is on" else "${a.str("name")} is off", onDone = { reloadHub() }) {
                                try { api.put("/automations/$key", automationBody(next, tid)) } catch (e: Throwable) { flipped.remove(key); throw e }
                            }
                        }, a.str("name"))
                    }
                    if (a.str("template_name").isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Muted("Template: ${a.str("template_name")}")
                        Pill(a.str("template_status"), if (a.str("template_status") == "approved") Tone.Ok else Tone.Warn)
                    }
                    val list = templates.data?.objects("templates").orEmpty().filter { it.str("status") == "approved" }
                    if (open == key && list.isNotEmpty()) {
                        ChoiceField("WhatsApp template", tid ?: 0L, listOf(0L to "No template") + list.map { (it.long("id") ?: 0L) to it.str("name") }, { pick ->
                            open = null
                            run.run("Template saved", onDone = { reloadHub() }) { api.put("/automations/$key", automationBody(on, pick.takeIf { it != 0L })) }
                        })
                    } else if (list.isNotEmpty()) CrmButton("Change template", { open = key }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
                }
            }
        }
    }
}
