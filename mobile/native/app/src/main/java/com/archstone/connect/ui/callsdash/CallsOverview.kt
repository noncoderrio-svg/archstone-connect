@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.callsdash

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.admin.calls.bool
import com.archstone.connect.ui.admin.calls.has
import com.archstone.connect.ui.admin.calls.int
import com.archstone.connect.ui.admin.calls.long
import com.archstone.connect.ui.admin.calls.obj
import com.archstone.connect.ui.admin.calls.str
import com.archstone.connect.ui.admin.workplace.OpsDomain
import com.archstone.connect.ui.design.BarChart
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ChartPoint
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InfoRow
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonObject

/** The Overview's words and sums (web calls/Overview.tsx). Pure, tested. */
object OverviewRules {
    fun hourWords(h: Int): String {
        fun t(n: Int) = "${if (n % 12 == 0) 12 else n % 12} ${if (n % 24 < 12) "am" else "pm"}"
        return "${t(h)} to ${t(h + 1)}"
    }
    fun pct(part: Int, whole: Int) = if (whole > 0) Math.round(part * 100f / whole) else 0
    /** web: "Warm" counts warm + follow-up required, "Cold" counts cold + not interested. */
    fun temperatures(t: Map<String, Int>) = Triple(t["hot"] ?: 0, (t["warm"] ?: 0) + (t["follow_up_required"] ?: 0), (t["cold"] ?: 0) + (t["not_interested"] ?: 0))
    fun size(bytes: Long) = Fmt.size(bytes)
    fun idleRows(rows: List<JsonObject>, idle: Boolean) = if (idle) rows.filter { it.int("total") == 0 } else rows
}

/**
 * The Calls Overview (web calls/Overview.tsx): every tile opens the list that makes its number (the Calls tab already
 * filtered, the Phones tab narrowed, or the Employees table), then the Call mix, conversions and AI lead temperature,
 * calls by hour, Needs attention, the Employees table and Recording storage.
 */
@Composable
fun OverviewTab(ui: CallsUi, o: Overview, act: CallActions) {
    val c = o.cards
    val manage = ui.manage
    val notStarted = c.devicesTotal == 0 && c.total == 0
    LazyColumn(Modifier.testTag("calls-overview"), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (o.scope == "crm_only") item {
            Notice("Only calls started from the CRM are synced. To sync every call on company phones, change it in Settings, Calls and AI" + if (act.session?.can("settings.manage") == true) "." else " (ask an admin).")
        }
        if (notStarted) item {
            CrmCard {
                EmptyState(CrmIcons.PhoneCall, if (manage) "No company phone is connected yet" else "No company phone on your team is connected yet",
                    "The numbers below fill in once phones start syncing. Upload the Call Sync app in the Phones tab, install it on each company phone and sign in with that employee's CRM account.")
            }
        }
        item {
            val tiles = buildList<@Composable (Modifier) -> Unit> {
                add { m -> StatTile("Total calls", c.total.toString(), m, Tone.Brand, CrmIcons.PhoneCall, hint = "${c.answered} answered", onClick = { act.openCalls(emptyMap()) }) }
                add { m -> StatTile("Incoming", c.incoming.toString(), m, Tone.Ok, CrmIcons.PhoneIncoming, onClick = { act.openCalls(mapOf("type" to "incoming")) }) }
                add { m -> StatTile("Outgoing", c.outgoing.toString(), m, Tone.Teal, CrmIcons.PhoneOutgoing, hint = if (c.notAnswered > 0) "${c.notAnswered} not answered" else null, onClick = { act.openCalls(mapOf("type" to "outgoing")) }) }
                add { m -> StatTile("Missed", c.missed.toString(), m, Tone.Danger, CrmIcons.PhoneMissed, alert = c.missed > 0, hint = if (c.rejected > 0) "plus ${c.rejected} rejected" else null, onClick = { act.openCalls(mapOf("type" to "missed")) }) }
                add { m -> StatTile("To call back", o.toCallBack.toString(), m, Tone.Danger, CrmIcons.PhoneForwarded, alert = o.toCallBack > 0, hint = "missed, not returned yet", onClick = { act.openCalls(mapOf("to_call_back" to "1")) }) }
                add { m -> StatTile("Total talk time", if (c.talkSeconds > 0) CallRules.talk(c.talkSeconds) else "0m", m, Tone.Violet, CrmIcons.Clock, hint = "answered calls", onClick = { act.openCalls(mapOf("status" to "answered")) }) }
                add { m -> StatTile("Recordings captured", c.recordingsCaptured.toString(), m, Tone.Gold, CrmIcons.AudioLines,
                    hint = if (c.recordingsCaptured > c.recordingsUploaded) "${c.recordingsCaptured - c.recordingsUploaded} still on the phone" else "calls with a recording", onClick = { act.openCalls(mapOf("recording" to "captured")) }) }
                add { m -> StatTile("Recordings uploaded", c.recordingsUploaded.toString(), m, Tone.Ok, CrmIcons.Upload, hint = "safely in the CRM", onClick = { act.openCalls(mapOf("recording" to "with")) }) }
                add { m -> StatTile("Uploads waiting", c.uploadsPending.toString(), m, Tone.Warn, CrmIcons.Clock, hint = "on the phones right now", onClick = { act.openPhones("waiting") }) }
                add { m -> StatTile("Uploads failed", c.uploadsFailed.toString(), m, Tone.Danger, CrmIcons.AlertTriangle, alert = c.uploadsFailed > 0, hint = "on the phones right now", onClick = { act.openPhones("failed") }) }
                add { m ->
                    val n = if (manage) c.unmatched + c.ambiguous else o.unmatchedListed
                    StatTile("Unmatched calls", n.toString(), m, Tone.Warn, CrmIcons.Link2, alert = n > 0,
                        hint = if (c.ambiguous > 0) (if (manage) "${c.ambiguous} match more than one lead" else "plus ${c.ambiguous} matching more than one lead") else "no lead found for the number",
                        onClick = { act.openCalls(mapOf("match" to "unmatched")) })
                }
                add { m -> StatTile("Employees with no calls", c.employeesNoCalls.toString(), m, Tone.Slate, CrmIcons.UserX, alert = c.employeesNoCalls > 0, hint = "hold a phone, made no call", onClick = { act.idle(true) }) }
                add { m -> StatTile("Phones offline", c.devicesOffline.toString(), m, Tone.Danger, CrmIcons.WifiOff, alert = c.devicesOffline > 0, hint = "of ${c.devicesTotal} signed in", onClick = { act.openPhones("offline") }) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                tiles.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { it(Modifier.weight(1f)) }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                if (c.flagged > 0) StatTile("Flagged recordings", c.flagged.toString(), t = Tone.Danger, icon = CrmIcons.Flag, onClick = { act.tab(CallTab.Recordings); act.flagged(true) })
            }
        }
        if (c.total > 0) item {
            SectionCard("Call mix", icon = CrmIcons.ChartColumn, hint = "Tap a colour to open those calls") {
                val parts = listOf(
                    Triple("Incoming", c.incoming, Tone.Ok) to "incoming", Triple("Outgoing", c.outgoing, Tone.Brand) to "outgoing",
                    Triple("Missed", c.missed, Tone.Danger) to "missed", Triple("Rejected", c.rejected, Tone.Warn) to "rejected",
                )
                val total = parts.sumOf { it.first.second }.coerceAtLeast(1)
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth().height(14.dp).clip(CrmShape.chip)) {
                        parts.filter { it.first.second > 0 }.forEach { (p, type) ->
                            Box(Modifier.weight(p.second.toFloat() / total).fillMaxHeight().background(tone(p.third).dot).clickable(role = Role.Button) { act.openCalls(mapOf("type" to type)) })
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        parts.forEach { (p, type) -> Pill("${p.first} ${p.second}", p.third, dot = true, onClick = { act.openCalls(mapOf("type" to type)) }) }
                    }
                }
            }
        }
        if (c.total > 0) item {
            SectionCard("Call conversions & AI lead temperature", icon = CrmIcons.Target, iconTone = Tone.Ok, hint = "Outcomes and AI qualification distribution for calls in this period") {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                    InfoRow("Connected rate", "${OverviewRules.pct(c.answered, c.total)}%")
                    InfoRow("Recording success", "${OverviewRules.pct(c.recordingsUploaded, c.answered)}%")
                    InfoRow("Leads called", o.conversions.leadsCalled.toString())
                    InfoRow("Site visits / Booked", "${o.conversions.leadsVisited} visits · ${o.conversions.leadsBooked} booked")
                    val (hot, warm, cold) = OverviewRules.temperatures(o.aiTemperatures)
                    Text("AI lead temperatures", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(top = 4.dp))
                    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Pill("Hot: $hot", Tone.Danger); Pill("Warm: $warm", Tone.Warn); Pill("Cold: $cold", Tone.Slate)
                    }
                }
            }
        }
        item {
            SectionCard("Calls by hour", icon = CrmIcons.ChartColumn, hint = "India time") {
                val hours = o.byHour.filter { it.incoming + it.outgoing + it.missed > 0 }
                if (hours.isEmpty()) Text("No calls in this period.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
                else BarChart(hours.map { h -> ChartPoint("${OverviewRules.hourWords(h.hour)} · ${h.incoming} in, ${h.outgoing} out, ${h.missed} missed", (h.incoming + h.outgoing + h.missed).toFloat()) },
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
            }
        }
        item {
            val now = nowInstant()
            SectionCard("Needs attention", icon = CrmIcons.AlertTriangle, iconTone = Tone.Warn) {
                if (o.devicesOffline.isEmpty() && o.employeesNoCalls.isEmpty() && c.flagged == 0 && c.uploadsFailed == 0) {
                    EmptyState(CrmIcons.CircleCheck, "Nothing needs attention right now", "Phones are online, everyone has calls and uploads are going through.", t = Tone.Ok)
                } else Column {
                    o.devicesOffline.forEach { d ->
                        AttentionRow(d.userName, "${d.name} · " + (d.lastSeenAt?.let { "last seen ${Fmt.ago(it, now)}" } ?: "never seen")) { Pill("Phone offline", Tone.Danger) }
                    }
                    o.employeesNoCalls.forEach { e -> AttentionRow(e.name, null) { Pill("No calls", Tone.Warn) } }
                    if (c.uploadsFailed > 0) AttentionRow("${c.uploadsFailed} ${if (c.uploadsFailed == 1) "recording" else "recordings"} failed to upload", null) {
                        CrmButton("See the phones", { act.openPhones("failed") }, size = ButtonSize.Sm)
                    }
                    if (c.flagged > 0) AttentionRow("${c.flagged} flagged ${if (c.flagged == 1) "recording" else "recordings"} to review", null) {
                        CrmButton("Review", { act.tab(CallTab.Recordings); act.flagged(true) }, size = ButtonSize.Sm)
                    }
                }
            }
        }
        item { EmployeesCard(ui, act) }
        item {
            val st = o.storage
            SectionCard("Recording storage", icon = CrmIcons.AudioLines, hint = "Recordings are kept encrypted on the CRM server. There are no public links.") {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    InfoRow("On leads", "${Fmt.indian(st.recordings.toLong())} ${if (st.recordings == 1) "recording" else "recordings"} · ${OverviewRules.size(st.bytes)}")
                    InfoRow("Waiting for a lead", "${Fmt.indian(st.parked.toLong())} ${if (st.parked == 1) "recording" else "recordings"} · ${OverviewRules.size(st.parkedBytes)}")
                    InfoRow("Space", (if (st.limitMb > 0) "Limit ${Fmt.indian(st.limitMb)} MB" else "No limit set") + if (st.diskFreeBytes > 0) " · ${OverviewRules.size(st.diskFreeBytes)} free on the server" else "")
                    InfoRow("Kept for", if (st.retentionDays > 0) "${st.retentionDays} days, then deleted" else "Until someone deletes them")
                }
            }
        }
    }
}

@Composable
private fun AttentionRow(title: String, line: String?, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = CrmText.rowTitle, color = Crm.colors.ink)
            if (line != null) Text(line, style = CrmText.hint, color = Crm.colors.muted)
        }
        trailing()
    }
    Hairline()
}

/** The Employees table (web EmployeeTable) as cards: phone and live status, calls, talk time, upload rate, follow-ups. */
@Composable
private fun EmployeesCard(ui: CallsUi, act: CallActions) {
    val rows = OverviewRules.idleRows(ui.employees.orEmpty(), ui.idle)
    val now = nowInstant()
    SectionCard("Employees", icon = CrmIcons.Users, hint = "People who hold a company phone, or made calls in these dates",
        action = if (ui.idle) "Show everyone" else null, onAction = { act.idle(false) }) {
        when {
            ui.employees == null -> Text("Loading…", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
            rows.isEmpty() && ui.idle -> EmptyState(CrmIcons.CircleCheck, "Everyone with a company phone made calls in these dates", "Nobody is idle in this period.", t = Tone.Ok)
            rows.isEmpty() -> EmptyState(CrmIcons.Smartphone, "No company phones are signed in yet",
                "An employee shows here once they sign in to the Call Sync app on their company phone. An admin uploads the app in the Phones tab; each employee installs it and signs in with their CRM email and password.")
            else -> Column {
                rows.forEachIndexed { i, r ->
                    if (i > 0) Hairline(inset = 16.dp)
                    val d = r.obj("device")
                    val uid = r.long("user_id").toString()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.clickable(role = Role.Button, onClickLabel = "See this person's calls") { act.openCalls(mapOf("employee" to uid)) }, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(r.str("name"), style = CrmText.rowTitle, color = Crm.colors.brandInk)
                                Text(listOf(OpsDomain.roleLabel(r.str("role")), r.str("team")).filter { it.isNotBlank() }.joinToString(" · "), style = CrmText.caption, color = Crm.colors.muted)
                            }
                            Text("See this person's calls", style = CrmText.caption, color = Crm.colors.brandInk)
                        }
                        if (d != null) Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(CrmShape.chip).background(if (d.bool("online")) Crm.colors.ok else Crm.colors.danger))
                            Spacer(Modifier.width(6.dp))
                            val state = r.str("call_state")
                            Text(d.str("name") + " · " + when {
                                !d.bool("online") -> "Offline" + (d.str("last_seen_at").takeIf { it.isNotBlank() }?.let { ", seen ${Fmt.ago(it, now)}" }.orEmpty())
                                state == "offhook" -> "On call now"; state == "ringing" -> "Ringing now"; else -> "Online · Available"
                            } + (if (d.has("battery_percent")) " · ${d.int("battery_percent")}% battery" else ""), style = CrmText.hint, color = Crm.colors.body)
                        } else Text("No phone signed in", style = CrmText.hint, color = Crm.colors.muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Pill("${r.int("total")} calls" + if (r.int("daily_call_target") > 0) " of ${r.int("daily_call_target")}" else "", Tone.Brand)
                            Pill("${r.int("incoming")} in · ${r.int("outgoing")} out", Tone.Slate)
                            val missed = r.int("missed") + r.int("rejected")
                            if (missed > 0) Pill("$missed missed", Tone.Warn)
                            if (r.int("to_call_back") > 0) Pill("${r.int("to_call_back")} to call back", Tone.Danger, onClick = { act.openCalls(mapOf("employee" to uid, "to_call_back" to "1")) })
                            Pill("${r.int("connected")} connected", Tone.Ok)
                            Pill("Talk " + (if (r.long("talk_seconds") > 0) CallRules.talk(r.long("talk_seconds")) else "—") + if (r.int("daily_talk_minutes_target") > 0) " of ${r.int("daily_talk_minutes_target")}m" else "", Tone.Violet)
                            Pill("Avg " + if (r.long("avg_seconds") > 0) CallRules.clock(r.int("avg_seconds")) else "—", Tone.Slate)
                            Pill("Recorded " + (if (r.has("recording_upload_rate")) "${r.int("recording_upload_rate")}%" else "—") + " · ${r.int("recordings")} ${if (r.int("recordings") == 1) "file" else "files"}", Tone.Gold)
                            Pill("${r.int("follow_ups_done")} follow-ups done", Tone.Teal)
                        }
                        Text("Last activity " + (r.str("last_activity_at").takeIf { it.isNotBlank() }?.let { Fmt.ago(it, now) } ?: "—") +
                            (r.str("last_call_at").takeIf { it.isNotBlank() }?.let { " · last call ${Fmt.ago(it, now)}" }.orEmpty()), style = CrmText.caption, color = Crm.colors.muted)
                    }
                }
            }
        }
    }
}

