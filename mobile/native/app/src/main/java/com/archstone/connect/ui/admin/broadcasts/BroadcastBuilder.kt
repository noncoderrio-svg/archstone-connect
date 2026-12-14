@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.admin.broadcasts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.marketing.ChipPicker
import com.archstone.connect.ui.admin.marketing.Fmt
import com.archstone.connect.ui.admin.marketing.Growth
import com.archstone.connect.ui.admin.marketing.OptionField
import com.archstone.connect.ui.admin.marketing.jsonOf
import com.archstone.connect.ui.admin.marketing.list
import com.archstone.connect.ui.admin.marketing.long
import com.archstone.connect.ui.admin.marketing.rememberGrowthApi
import com.archstone.connect.ui.admin.marketing.rememberLaunch
import com.archstone.connect.ui.admin.marketing.rememberRemote
import com.archstone.connect.ui.admin.marketing.rememberRunner
import com.archstone.connect.ui.admin.marketing.str
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.DateTimePicker
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.SheetActions
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import java.time.Instant

/**
 * New broadcast (web CampaignBuilder): name, approved template (its text shown), project (RERA warning), Stage, Lead
 * score, Labels, Source, budget range, inactive days and send later. The live audience count (POST /campaigns/preview)
 * updates as filters change; only people who agreed to hear from the company are counted.
 */
@Composable
fun BroadcastBuilder(graph: AppGraph, session: Session, onClose: () -> Unit) {
    val api = rememberGrowthApi(graph)
    val runner = rememberRunner()
    val launch = rememberLaunch()
    val templates = rememberRemote(graph, "templates")
    val projects = rememberRemote(graph, "projects")
    val directory by produceState<com.archstone.connect.data.Directory?>(null) { value = graph.directory() }
    var name by remember { mutableStateOf("") }
    var templateId by remember { mutableStateOf("") }
    var seg by remember { mutableStateOf(Growth.Segment()) }
    var whenAt by remember { mutableStateOf<Instant?>(null) }
    var picking by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<JsonElement?>(null) }
    val approved = templates.data.list("templates").filter { it.str("status") == "approved" }
    val template = approved.firstOrNull { it.long("id").toString() == templateId }
    val project = projects.data.list("projects").firstOrNull { it.long("id").toString() == seg.projectId }
    val direct = session.can("campaign.direct")

    LaunchedEffect(seg, templateId) {
        delay(250)
        preview = api.post("campaigns/preview", jsonOf("segment" to Growth.segmentBody(seg), "template_id" to templateId.toLongOrNull())).getOrNull()
    }

    CrmBottomSheet(onDismiss = onClose, title = "New broadcast", subtitle = "Sent only to people who agreed to hear from you", icon = CrmIcons.Megaphone) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CrmTextField(name, { name = it }, label = "Broadcast name")
            OptionField("Approved template", templateId, approved.map { it.long("id").toString() to it.str("name") }, { templateId = it },
                hint = if (approved.isEmpty()) "No approved templates yet" else null, enabled = approved.isNotEmpty())
            template?.let { CrmCard { Text(it.str("body"), style = CrmText.body, color = Crm.colors.ink) } }
            OptionField("Project", seg.projectId, listOf("" to "All projects") + projects.data.list("projects").map { it.long("id").toString() to it.str("name") }, { seg = seg.copy(projectId = it) })
            if (project != null && project.str("rera_number").isBlank()) Notice("${project.str("name")} has no MahaRERA number, so this campaign cannot be sent until one is added.")
            ChipPicker("Stage", Domain.STAGES + (directory?.customStages ?: emptyList()), seg.stages) { seg = seg.copy(stages = it) }
            ChipPicker("Lead score", Domain.TEMPERATURES, seg.temperature) { seg = seg.copy(temperature = it) }
            ChipPicker("Labels", directory?.labels?.map { it.name } ?: emptyList(), seg.labels) { seg = seg.copy(labels = it) }
            ChipPicker("Source", Growth.SOURCES, seg.sources) { seg = seg.copy(sources = it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val num = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                CrmTextField(seg.budgetMin, { seg = seg.copy(budgetMin = it.filter { c -> c.isDigit() || c == '.' }) }, Modifier.weight(1f), label = "Budget from (₹L)", keyboardOptions = num)
                CrmTextField(seg.budgetMax, { seg = seg.copy(budgetMax = it.filter { c -> c.isDigit() || c == '.' }) }, Modifier.weight(1f), label = "Budget to (₹L)", keyboardOptions = num)
            }
            CrmTextField(seg.inactiveDays, { seg = seg.copy(inactiveDays = it.filter(Char::isDigit)) }, label = "Inactive days", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                supporting = "Only leads nobody has touched for this many days.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton(whenAt?.let { "Send at ${CrmTime.friendly(CrmTime.toDb(it))}" } ?: "Send later (optional)", { picking = true }, Modifier.weight(1f), icon = CrmIcons.CalendarClock)
                if (whenAt != null) CrmButton("Now", { whenAt = null }, icon = CrmIcons.X)
            }
            preview?.let { p ->
                InfoNote(Growth.audienceLine(p) + Growth.excludedLines(p).joinToString("") { "\n$it" }, CrmIcons.Users)
            }
            InfoNote("Only people who agreed to hear from you on WhatsApp receive broadcasts.", CrmIcons.ShieldCheck)
            SheetActions(if (direct) (if (whenAt != null) "Schedule" else "Send now") else "Send for approval", {
                launch {
                    val body = Growth.broadcastBody(name, templateId, seg, whenAt?.let { CrmTime.toDb(it) })
                    if (runner.run(if (direct) "Broadcast started" else "Broadcast sent for approval") { api.post("campaigns", body) } != null) onClose()
                }
            }, secondary = "Cancel", onSecondary = onClose, enabled = name.isNotBlank() && templateId.isNotBlank(), loading = runner.busy)
        }
    }
    if (picking) DateTimePicker(onPicked = { whenAt = it; picking = false }, onDismiss = { picking = false })
}
