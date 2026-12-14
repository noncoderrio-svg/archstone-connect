package com.archstone.connect.ui.admin.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun runTone(status: String): Tone = when (status) {
    "sent", "simulated" -> Tone.Ok
    "failed", "error" -> Tone.Danger
    "skipped" -> Tone.Slate
    else -> Tone.Warn
}

/** Settings, Reports: the daily/weekly report schedule, "Send me one now" and the recent report runs. */
@Composable
internal fun ReportsTab(api: SettingsApi, hub: JsonObject, onBack: () -> Unit, reloadHub: () -> Unit) {
    val settings = hub.obj("settings")
    val saved = settings.obj("report_schedule")
    var s by remember(saved) { mutableStateOf(saved) }
    val run = rememberRunner()
    val send = rememberRunner()
    val hour = s.long("hour")
    SettingsPage(
        "Reports", onBack, subtitle = "Daily and weekly reports",
        bottom = {
            SaveBar(s != saved, run.busy, enabled = hour != null && hour in 0..23, onUndo = { s = saved },
                onSave = { run.run("Schedule saved", onDone = { reloadHub() }) { api.put("/settings", settings.without("alert_rules").with("report_schedule", s)) } })
        },
    ) {
        SectionCard("Report schedule", icon = Icons.Outlined.Assessment, iconTone = Tone.Brand, tone = Tone.Brand,
            hint = "Goes to admins, sales managers and site heads, each limited to what they may see.") {
            Column(Modifier.padding(start = 8.dp, end = 8.dp)) {
                CheckRow("Send a daily report", s.flag("daily"), { s = s.with("daily", it) })
                CheckRow("Send a weekly report on Mondays", s.flag("weekly"), { s = s.with("weekly", it) })
                CheckRow("By email, with Excel and PDF attached", s.flag("email"), { s = s.with("email", it) })
                CheckRow("By WhatsApp to their mobile number", s.flag("whatsapp"), { s = s.with("whatsapp", it) })
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HourField("Send at (IST)", s.int("hour", 8), { s = s.with("hour", it) })
                CrmButton("Send me one now", {
                    send.run(onDone = { r ->
                        val runs = r.objects("runs").map { it.str("channel") to it.str("status") }
                        send.toast(SettingsFormat.sendNowMessage(runs).first)
                        reloadHub()
                    }) { api.post("/reports/send-now", JsonObject(mapOf("period" to JsonPrimitive("daily")))) }
                }, Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Outlined.Send, loading = send.busy)
            }
        }
        val runs = hub.objects("report_runs")
        if (runs.isNotEmpty()) SectionCard("Recent reports", icon = Icons.Outlined.History, iconTone = Tone.Slate, count = runs.size) {
            runs.forEachIndexed { i, r ->
                if (i > 0) Hairline()
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${r.str("user_name")}, ${r.str("period")}, ${r.str("channel")}", style = CrmText.body, color = Crm.colors.ink)
                        Muted(CrmTime.friendly(r.str("created_at")))
                    }
                    Pill(r.str("status"), runTone(r.str("status")))
                }
            }
        }
    }
}
