@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.lead

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.admin.calls.Badge
import com.archstone.connect.ui.admin.calls.CallsAdminApi
import com.archstone.connect.ui.admin.calls.arr
import com.archstone.connect.ui.admin.calls.bool
import com.archstone.connect.ui.admin.calls.int
import com.archstone.connect.ui.admin.calls.jsonOf
import com.archstone.connect.ui.admin.calls.long
import com.archstone.connect.ui.admin.calls.obj
import com.archstone.connect.ui.admin.calls.objs
import com.archstone.connect.ui.admin.calls.plain
import com.archstone.connect.ui.admin.calls.rememberDeleteFlow
import com.archstone.connect.ui.admin.calls.DeleteFlowHost
import com.archstone.connect.ui.admin.calls.str
import com.archstone.connect.ui.admin.workplace.SelectBox
import com.archstone.connect.ui.admin.workplace.prettyPhone
import com.archstone.connect.ui.callsdash.Ai
import com.archstone.connect.ui.callsdash.CallAiRules
import com.archstone.connect.ui.callsdash.CallRules
import com.archstone.connect.ui.callsdash.RecordingPlayerSheet
import com.archstone.connect.ui.callsdash.RecordingRow
import com.archstone.connect.ui.callsdash.Who
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InfoRow
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Pure rules of web ScoreCard and CallHistory (tested). */
object LeadCallsRules {
    fun points(n: Long) = if (n > 0) "+$n" else n.toString()
    fun setByLabel(name: String) = if (name == "Earlier scoring") "Kept from the earlier scoring" else "Set by a person"

    /** web CallHistory search: every word somewhere in the row's text, or 3+ digits inside the number. */
    fun matches(c: JsonObject, q: String): Boolean {
        val words = q.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val digits = q.filter(Char::isDigit)
        val ai = c.obj("ai")
        val text = listOf(
            CallRules.callLabel(c.str("type"), c.str("status")), c.obj("employee").str("name"), c.obj("device").str("name"), c.str("number"), c.str("note"),
            c.arr("tags").mapNotNull { (it as? JsonPrimitive)?.content }.joinToString(" "), ai.str("summary"), CallAiRules.QUALIFICATIONS[ai.str("qualification")].orEmpty(),
            Fmt.dateTime(c.str("started_at")),
        ).joinToString(" ").lowercase()
        return words.all { it in text } || (digits.length >= 3 && c.str("number").filter(Char::isDigit).contains(digits))
    }

    /** Tags as the web keeps them: comma-split, trimmed, 30 characters, unique, at most 8. */
    fun withDraft(tags: List<String>, draft: String): List<String> =
        (tags + draft.split(',').map { it.trim().take(30) }.filter { it.isNotEmpty() }).distinct().take(8)

    val RECORDING = mapOf(
        "none" to ("No recording" to "Nothing to upload"), "pending" to ("Recorded on the phone" to "Waiting for the phone to upload it"),
        "uploaded" to ("Recorded" to "Uploaded to the CRM"), "deleted" to ("Recording deleted" to "Removed from the CRM"),
        "office_line" to ("Recorded on the office line" to "Kept by the office line service"),
    )
    val SOURCES = mapOf("phone" to "Company phone", "office_line" to "Office line", "crm" to "CRM Call button (the phone has not reported this call)")
    val MATCHED_BY = mapOf(
        "crm_call" to "Started from the CRM Call button", "exact" to "The number is this lead's number", "merged_number" to "The number belonged to a lead merged into this one",
        "alternate" to "The number is one of this lead's other numbers", "late" to "Matched later, when the number was added", "manual" to "Linked by a person",
    )
}

/**
 * Why this lead has its score (web ScoreCard): the points with their reasons, AI temperature suggestions with Confirm /
 * Dismiss (POST /suggestions/:id/:decision), who set the temperature, Set temperature with "Why (optional)", "Follow
 * the score again" (temperature null) and the score history.
 */
@Composable
fun ScoreCard(
    graph: AppGraph, leadId: Long, canEdit: Boolean,
    /** An admin on a shared lead sees the summary of several people here. Heat is set on one person's part instead. */
    summary: Boolean = false,
) {
    val api = remember(graph) { CallsAdminApi(graph.client) }
    var data by remember(leadId) { mutableStateOf<JsonObject?>(null) }
    var error by remember(leadId) { mutableStateOf<String?>(null) }
    var key by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var setting by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(leadId, key) { try { data = api.get("leads/$leadId/score"); error = null } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.plain } }
    val run: (String, suspend () -> Unit) -> Unit = { done, block ->
        if (!busy) scope.launch {
            busy = true
            try { block(); snackbar.showSnackbar(done); key++ } catch (e: CancellationException) { throw e } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
        }
    }
    val d = data
    SectionCard(if (d != null) "Score ${d.long("score")}" else "Score", icon = CrmIcons.Gauge, iconTone = Tone.Slate,
        hint = d?.obj("lines")?.let { "Hot from ${it.long("hot")}, Warm from ${it.long("warm")}. Every point below has a reason." }) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                error != null && d == null -> ErrorNote(error!!, onRetry = { key++ })
                d == null -> InlineLoader()
                else -> {
                    TemperatureChip(d.str("temperature").ifBlank { null })
                    val canDecide = canEdit && d.bool("can_decide")
                    d.objs("suggestions").forEach { s ->
                        CrmCard(padding = PaddingValues(12.dp), tone = Tone.Violet) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("AI suggestion, not a fact: " + if (s.str("kind") == "temperature") "make this lead ${s.str("value")}" else s.str("value"), style = CrmText.label, color = Crm.colors.ink)
                                Text("${s.str("source")} · ${s.str("reason")} · ${Fmt.ago(s.str("created_at"), com.archstone.connect.ui.design.nowInstant())}", style = CrmText.caption, color = Crm.colors.muted)
                                if (canDecide) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CrmButton("Confirm", { run("Temperature confirmed") { api.post("suggestions/${s.long("id")}/accept") } }, variant = ButtonVariant.Primary, size = ButtonSize.Sm, loading = busy)
                                    CrmButton("Dismiss", { run("Suggestion dismissed") { api.post("suggestions/${s.long("id")}/dismiss") } }, size = ButtonSize.Sm, enabled = !busy)
                                }
                            }
                        }
                    }
                    val factors = d.objs("factors")
                    CrmCard(padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                        Column {
                            if (factors.isEmpty()) Text("Nothing known yet. Budget, a project, a call or a reply all add points.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(vertical = 6.dp))
                            factors.forEachIndexed { i, f ->
                                if (i > 0) Hairline()
                                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(f.str("label"), style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(LeadCallsRules.points(f.long("points")), style = CrmText.label, color = if (f.long("points") < 0) Crm.colors.dangerInk else Crm.colors.okInk)
                                }
                            }
                        }
                    }
                    val setBy = d.obj("set_by")
                    if (setBy != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Badge(LeadCallsRules.setByLabel(setBy.str("name")), "amber")
                        Text("  ${setBy.str("name")}, ${Fmt.ago(setBy.str("at"), com.archstone.connect.ui.design.nowInstant())}${setBy.str("note").takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()}",
                            style = CrmText.hint, color = Crm.colors.muted)
                    } else Text("Temperature follows the score.", style = CrmText.hint, color = Crm.colors.muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (canDecide && !summary) CrmButton("Set temperature", { setting = true }, size = ButtonSize.Sm, icon = CrmIcons.Flame)
                        if (canDecide && !summary && setBy != null) CrmButton("Follow the score again", { run("Temperature follows the score again") { api.post("leads/$leadId/temperature", jsonOf("temperature" to null)) } }, size = ButtonSize.Sm, loading = busy)
                        if (d.objs("events").isNotEmpty()) CrmButton("Score history", { history = true }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
                    }
                }
            }
        }
    }
    if (setting && d != null) SetTemperatureSheet(d.str("temperature"), busy, { setting = false }) { t, note ->
        run("Temperature set") { api.post("leads/$leadId/temperature", jsonOf("temperature" to t, "note" to note)); setting = false }
    }
    if (history && d != null) CrmBottomSheet({ history = false }, title = "Score history", icon = CrmIcons.History) {
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
            d.objs("events").forEach { e ->
                Row(Modifier.padding(vertical = 6.dp)) {
                    val p = e.long("points")
                    Text(if (p == 0L) "·" else LeadCallsRules.points(p), style = CrmText.label, color = if (p < 0) Crm.colors.dangerInk else if (p > 0) Crm.colors.okInk else Crm.colors.muted, modifier = Modifier.width(44.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.str("reason"), style = CrmText.body, color = Crm.colors.ink)
                        Text(listOf(e.str("source"), e.str("actor"), Fmt.ago(e.str("created_at"), com.archstone.connect.ui.design.nowInstant()), "score ${e.long("score_after")}, ${e.str("temperature_after")}")
                            .filter { it.isNotBlank() }.joinToString(" · "), style = CrmText.caption, color = Crm.colors.muted)
                    }
                }
                Hairline()
            }
        }
    }
}

@Composable
private fun SetTemperatureSheet(current: String, busy: Boolean, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var t by remember { mutableStateOf(current.ifBlank { "Warm" }) }
    var note by remember { mutableStateOf("") }
    CrmBottomSheet(onDismiss, title = "Set temperature", icon = CrmIcons.Flame) {
        SelectBox("Temperature", t, listOf("Hot" to "Hot", "Warm" to "Warm", "Cold" to "Cold"), { t = it })
        CrmTextField(note, { note = it.take(200) }, label = "Why (optional)", placeholder = "e.g. Ready to book after the loan approval")
        Text("The score keeps counting, but the temperature stays as you set it until someone hands it back to the score.", style = CrmText.hint, color = Crm.colors.muted)
        com.archstone.connect.ui.design.SheetActions("Save", { onSave(t, note.trim()) }, secondary = "Cancel", onSecondary = onDismiss, loading = busy)
    }
}

/**
 * Every call with this lead (web CallHistory): counts, next follow-up, All / Incoming / Outgoing, search and filters,
 * day headings, each call's details (recording, AI panel through the player, flag, notes and tags, delete), and the
 * lead's other phone numbers (POST/DELETE /leads/:id/phones, "Whose number?").
 */
@Composable
fun CallHistoryCard(graph: AppGraph, session: Session, leadId: Long, numbersHidden: Boolean, onOpenLead: (Long) -> Unit) {
    val api = remember(graph) { CallsAdminApi(graph.client) }
    var direction by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var recording by remember { mutableStateOf("") }
    var q by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(1) }
    var showFilters by remember { mutableStateOf(false) }
    var key by remember { mutableIntStateOf(0) }
    var data by remember(leadId) { mutableStateOf<JsonObject?>(null) }
    var error by remember(leadId) { mutableStateOf<String?>(null) }
    var openKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(leadId, direction, status, recording, page, key) {
        try {
            data = api.get("leads/$leadId/calls?" + CallsAdminApi.q("page" to page.toString(), "page_size" to "100", "direction" to direction, "status" to status, "recording" to recording))
            error = null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.plain }
    }
    LaunchedEffect(Unit) { graph.live.topics.collect { t -> if (t == "leads") key++ } }
    val d = data
    val counts = d.obj("counts")
    val can = d.obj("can")
    val total = counts.int("total")
    val summary = if (total > 0) listOf(
        "$total ${if (total == 1) "call" else "calls"}", "${counts.int("answered")} answered", if (counts.int("missed") > 0) "${counts.int("missed")} missed" else "",
        "${counts.int("recorded")} recorded", if (counts.long("talk_seconds") > 0) "${CallRules.talk(counts.long("talk_seconds"))} talk time" else "",
    ).filter { it.isNotBlank() }.joinToString(" · ") else "Calls and recordings from the company phones"
    SectionCard("Call history", icon = CrmIcons.Phone, iconTone = Tone.Slate, hint = summary,
        action = if (total > 0) (if (showFilters) "Hide filters" else "Filter and search") else null, onAction = { showFilters = !showFilters }) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (d == null) { if (error != null) ErrorNote(error!!, onRetry = { key++ }) else InlineLoader(); return@Column }
            if (total > 0) {
                val follow = d.obj("next_follow_up")
                val overdue = follow != null && (CrmTime.parse(follow.str("due_at"))?.isBefore(java.time.Instant.now()) == true)
                Text(if (follow != null) "Next follow-up: ${follow.str("type")}, ${Fmt.dateTime(follow.str("due_at"))}${if (overdue) " (overdue)" else ""}" else "No follow-up is set for this lead.",
                    style = CrmText.hint, color = if (overdue) Crm.colors.dangerInk else Crm.colors.muted)
                ChipRow(contentPadding = PaddingValues(0.dp)) {
                    CrmChip("All", direction == "", { direction = ""; page = 1 }, count = total)
                    CrmChip("Incoming", direction == "incoming", { direction = "incoming"; page = 1 }, count = counts.int("incoming"))
                    CrmChip("Outgoing", direction == "outgoing", { direction = "outgoing"; page = 1 }, count = counts.int("outgoing"))
                }
                if (showFilters) {
                    SearchField(q, { q = it }, "Search name, number, notes, tags")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SelectBox("Call status", status, listOf("" to "Any status", "answered" to "Answered", "missed" to "Missed", "rejected" to "Rejected", "not_answered" to "Not answered"), { status = it; page = 1 }, Modifier.weight(1f))
                        SelectBox("Recording", recording, listOf("" to "Any recording", "with" to "With recording", "without" to "No recording"), { recording = it; page = 1 }, Modifier.weight(1f))
                    }
                }
            }
            if (error != null) ErrorNote("The call list could not be refreshed, so it may be out of date. ${error.orEmpty()}")
            val rows = d.objs("rows").filter { LeadCallsRules.matches(it, q) }
            when {
                total == 0 -> EmptyState(CrmIcons.Phone, "No calls yet", "Calls with this lead on a company phone appear here by themselves. If the phone records calls, the recording is added after the call.", t = Tone.Ok)
                rows.isEmpty() -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text("No calls match ${if (q.isNotBlank()) "this search" else "these filters"}.", style = CrmText.hint, color = Crm.colors.muted)
                    CrmButton("Clear filters", { direction = ""; status = ""; recording = ""; q = ""; page = 1 }, size = ButtonSize.Sm)
                }
                else -> {
                    var lastDay = ""
                    rows.forEach { c ->
                        val day = TimelineRules.dayHeading(c.str("started_at"), java.time.Instant.now())
                        if (day != lastDay) { lastDay = day; Text(day, style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.padding(top = 4.dp)) }
                        CallRow(c) { openKey = c.str("key") }
                    }
                }
            }
            val pages = maxOf(1, (d.long("total").toInt() + maxOf(1, d.int("page_size", 100)) - 1) / maxOf(1, d.int("page_size", 100)))
            if (pages > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                CrmButton("Newer", { page-- }, size = ButtonSize.Sm, enabled = page > 1)
                Text("Page $page of $pages", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                CrmButton("Older", { page++ }, size = ButtonSize.Sm, enabled = page < pages)
            }
            OtherNumbers(api, leadId, d.objs("other_numbers"), can.bool("edit") && !numbersHidden) { key++ }
        }
    }
    val opened = openKey?.let { k -> d.objs("rows").firstOrNull { it.str("key") == k } }
    if (opened != null) LeadCallSheet(graph, api, session, opened, can, onClose = { openKey = null }, onChanged = { key++ }, onOpenLead = onOpenLead)
}

@Composable
private fun CallRow(c: JsonObject, onOpen: () -> Unit) {
    val ai = c.obj("ai")
    val len = c.int("duration_seconds")
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onOpen).padding(vertical = 6.dp)) {
        val missed = c.str("status") in setOf("missed", "rejected")
        Icon(com.archstone.connect.ui.admin.calls.callIcon(if (missed) c.str("status") else c.str("direction")), null, tint = if (missed) Crm.colors.danger else if (c.str("status") == "answered") Crm.colors.ok else Crm.colors.muted,
            modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row {
                Text(CallRules.callLabel(c.str("type"), c.str("status")) + if (len > 0) " · ${CallRules.clock(len)}${if (c.bool("duration_exact")) "" else " (estimate)"}" else "",
                    style = CrmText.rowTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                Text(Fmt.dateTime(c.str("started_at")).substringAfterLast(", "), style = CrmText.caption, color = Crm.colors.muted)
            }
            Text(listOf(c.obj("employee").str("name"), c.str("number").takeIf { it.isNotBlank() }?.let { prettyPhone(it) }.orEmpty(), if (c.str("source") == "office_line") "office line" else "")
                .filter { it.isNotBlank() }.joinToString(" · "), style = CrmText.caption, color = Crm.colors.muted, maxLines = 1)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when (c.str("recording_status")) {
                    "uploaded", "office_line" -> Badge("Recorded", "green", icon = CrmIcons.Mic)
                    "pending" -> Badge("Waiting for upload", "amber", icon = CrmIcons.Upload)
                    "deleted" -> Badge("Recording deleted", icon = CrmIcons.MicOff)
                    else -> if (c.str("status") != "dialling") Badge("No recording", icon = CrmIcons.MicOff)
                }
                if (ai != null) when {
                    CallAiRules.working(ai.str("status")) -> Badge(if (ai.str("status") == "transcribing") "Transcribing" else if (ai.str("status") == "analysing") "AI analysing" else "In AI queue", "brand", icon = CrmIcons.Sparkles)
                    ai.str("status") == "failed" -> Badge("AI failed", "red", icon = CrmIcons.Sparkles)
                    ai.str("status") == "done" -> CallAiRules.QUALIFICATIONS[ai.str("qualification")]?.let { Badge("AI: $it", CallAiRules.QUALIFICATION_TONE[ai.str("qualification")] ?: "neutral", icon = CrmIcons.Sparkles) }
                        ?: Badge(if (ai.str("summary").isNotBlank()) "AI summary" else "Transcript", icon = CrmIcons.Sparkles)
                }
                if (ai.int("open_suggestions") > 0) Badge("${ai.int("open_suggestions")} to approve", "brand")
                if (c.obj("recording").bool("flagged")) Badge("Flagged", "red", icon = CrmIcons.Flag)
                c.arr("tags").mapNotNull { (it as? JsonPrimitive)?.content }.forEach { Badge(it, icon = CrmIcons.Tag) }
            }
            if (ai.str("status") == "done" && ai.str("summary").isNotBlank()) Text(ai.str("summary"), style = CrmText.hint, color = Crm.colors.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (c.str("note").isNotBlank()) Text("Note: ${c.str("note")}", style = CrmText.hint, color = Crm.colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    Hairline()
}

/** One call on the lead (web CallDetail): facts, recording, flag, notes and tags, delete. Playback and the AI panel use the player. */
@Composable
internal fun LeadCallSheet(
    graph: AppGraph, api: CallsAdminApi, session: Session, c: JsonObject, can: JsonObject?, onClose: () -> Unit, onChanged: () -> Unit, onOpenLead: (Long) -> Unit,
    /** Opened with Play on the row: the player starts at once and closing it closes everything. */
    playFirst: Boolean = false,
) {
    val rec = c.obj("recording")
    val canPlay = SharedRules.canPlay(rec, can)
    val (recWords, upload) = LeadCallsRules.RECORDING[c.str("recording_status")] ?: LeadCallsRules.RECORDING.getValue("none")
    var playing by remember { mutableStateOf(playFirst && canPlay) }
    var flagging by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    val del = rememberDeleteFlow(api, snackbar) { onChanged(); onClose() }
    val run: (String, suspend () -> Unit) -> Unit = { done, block ->
        if (!busy) scope.launch {
            busy = true
            try { block(); snackbar.showSnackbar(done); onChanged() } catch (e: CancellationException) { throw e } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
        }
    }
    val len = c.int("duration_seconds")
    if (!playing) CrmBottomSheet(onClose, title = "Call details", subtitle = "${Fmt.dateTime(c.str("started_at"))} · ${c.obj("employee").str("name")}", icon = CrmIcons.PhoneCall) {
        Column(Modifier.heightIn(max = 600.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            InfoRow("Direction", when (c.str("direction")) { "incoming" -> "Incoming (the customer called)"; "outgoing" -> "Outgoing (we called)"; else -> "Not known yet. The phone has sent the recording but not its call list." })
            InfoRow("Status", CallRules.callLabel(c.str("type"), c.str("status")))
            InfoRow("Duration", if (len > 0) CallRules.clock(len) + if (c.bool("duration_exact")) "" else " (estimate)" else if (c.str("status") == "answered") "Not known" else "Not connected")
            InfoRow("Employee", c.obj("employee").str("name"))
            InfoRow("Number", (c.str("number").takeIf { it.isNotBlank() }?.let { prettyPhone(it) } ?: "Hidden or not known") + if (c.bool("number_masked")) " (hidden for your role)" else "")
            InfoRow("Made on", (LeadCallsRules.SOURCES[c.str("source")] ?: c.str("source")) + c.obj("device")?.let { ": ${it.str("name")}" }.orEmpty() + c.str("sim_id").takeIf { it.isNotBlank() }?.let { " · SIM code $it" }.orEmpty())
            if (c.str("source") == "phone") LeadCallsRules.MATCHED_BY[c.str("match_method")]?.let { InfoRow("Filed here because", it) }
            InfoRow("Recording", recWords + if (rec != null) " · ${Fmt.size(rec.long("size"))}" else "")
            InfoRow("Upload", upload)
            if (c.bool("simulated") || rec.bool("simulated")) InfoRow("Note", "This is simulated demo data, not a real call.")
            Hairline()
            Text("Recording", style = CrmText.cardTitle, color = Crm.colors.ink)
            when {
                canPlay -> CrmButton("Play recording, AI summary and transcript", { playing = true }, Modifier.fillMaxWidth(), variant = ButtonVariant.Primary, icon = CrmIcons.Play)
                rec != null -> Text("This call has a recording. Ask an admin for permission to listen to recordings.", style = CrmText.hint, color = Crm.colors.muted)
                c.str("recording_status") == "pending" -> Text("Waiting for upload. The phone has a recording of this call and sends it by itself when it is online and allowed to upload.", style = CrmText.hint, color = Crm.colors.muted)
                c.str("recording_status") == "deleted" -> Text("The recording was deleted from the CRM, by a person or by the \"keep recordings for\" rule in Settings.", style = CrmText.hint, color = Crm.colors.muted)
                c.str("recording_status") == "office_line" -> Text("Recorded on the office line. AI analysis is not available for office line recordings in this version.", style = CrmText.hint, color = Crm.colors.muted)
                c.str("status") == "answered" -> Text("No recording. The phone did not send one for this call. Its dialer may not have recorded it, or the app cannot read the file.", style = CrmText.hint, color = Crm.colors.muted)
                else -> Text("No recording. The call was not connected, so there was nothing to record.", style = CrmText.hint, color = Crm.colors.muted)
            }
            if (rec != null) {
                if (rec.bool("flagged")) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Flagged for review${rec.str("flag_reason").takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()}", style = CrmText.body, color = Crm.colors.dangerInk, modifier = Modifier.weight(1f))
                    if (can.bool("manage")) CrmButton("Remove flag", { run("Flag removed") { api.delete("call-recordings/${rec.long("id")}/flag") } }, size = ButtonSize.Sm, loading = busy)
                } else if (canPlay && can.bool("edit")) {
                    if (flagging) {
                        CrmTextField(reason, { reason = it.take(300) }, label = "Why should a manager check this recording?", singleLine = false, minLines = 2,
                            placeholder = "For example: the customer complained about a promise made earlier")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CrmButton("Flag recording", { run("Recording flagged. Managers have been told.") { api.post("call-recordings/${rec.long("id")}/flag", jsonOf("reason" to reason.trim())); flagging = false; reason = "" } },
                                variant = ButtonVariant.Primary, size = ButtonSize.Sm, icon = CrmIcons.Flag, enabled = reason.trim().length >= 3, loading = busy)
                            CrmButton("Cancel", { flagging = false }, size = ButtonSize.Sm)
                        }
                    } else CrmButton("Flag for review", { flagging = true }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.Flag)
                }
            } else {
                Text(when (c.str("recording_status")) {
                    "pending" -> "The AI can transcribe and summarise this call once its recording is uploaded."
                    "office_line" -> "AI analysis is not available for office line recordings in this version."
                    else -> "The AI needs a recording to work from, and this call has none."
                }, style = CrmText.caption, color = Crm.colors.muted)
            }
            Hairline()
            NotesEditor(api, c, c.bool("editable") && can.bool("edit") && c.long("phone_call_id") > 0, onChanged)
            if (session.can("calls.delete") && c.long("phone_call_id") > 0) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Delete this call", { del.calls(listOf(c.long("phone_call_id"))) }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.Trash2)
                if (rec != null) CrmButton("Delete only the recording", { del.recordings(listOf("r${rec.long("id")}")) }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.Trash2)
            }
        }
    }
    DeleteFlowHost(del)
    if (playing && rec != null) {
        val url = graph.client.absolute(rec.str("play_url")) ?: rec.str("play_url")
        // The call is on this lead: a lead marker lets the player show the AI panel; "Open lead" is hidden here.
        val row = RecordingRow(
            ref = "r${rec.long("id")}", id = rec.long("id"), parked = false, playUrl = rec.str("play_url"), lead = null,
            employee = c.obj("employee")?.let { Who(it.long("id"), it.str("name")) }, number = c.str("number"), recordedAt = c.str("started_at"),
            durationSeconds = rec.int("duration_seconds").takeIf { it > 0 } ?: len.takeIf { it > 0 }, size = rec.long("size"), mime = rec.str("mime"),
            phoneCallId = c.long("phone_call_id"), type = c.str("type"), flagged = rec.bool("flagged"), flagReason = rec.str("flag_reason"),
            ai = c.obj("ai")?.let { Ai(it.str("status"), it.str("summary").ifBlank { null }, it.str("qualification").ifBlank { null }) },
        ).copy(lead = Who(-1, "This lead"))
        RecordingPlayerSheet(
            row, url, graph.cookieHeader(url), can.bool("manage"), busy, onDismiss = { if (playFirst) onClose() else playing = false }, onLead = { _ -> playing = false },
            onFlag = { why -> run("Recording flagged. Managers have been told.") { api.post("call-recordings/${rec.long("id")}/flag", jsonOf("reason" to why)) } },
            onUnflag = { run("Flag removed") { api.delete("call-recordings/${rec.long("id")}/flag") } },
            whenText = Fmt.dateTime(c.str("started_at")), graph = graph, session = session, onChanged = onChanged, showOpenLead = false,
        )
    }
}

/** The note and tags the team keeps on one call (web NoteEditor): PATCH /phone-calls/:id, "Save notes". */
@Composable
private fun NotesEditor(api: CallsAdminApi, c: JsonObject, editable: Boolean, onSaved: () -> Unit) {
    val savedTags = c.arr("tags").mapNotNull { (it as? JsonPrimitive)?.content }
    var note by remember(c.str("key")) { mutableStateOf(c.str("note")) }
    val tags = remember(c.str("key")) { mutableStateListOf<String>().apply { addAll(savedTags) } }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    Text("Notes and tags", style = CrmText.cardTitle, color = Crm.colors.ink)
    if (!editable) {
        if (c.str("note").isNotBlank() || savedTags.isNotEmpty()) {
            if (c.str("note").isNotBlank()) Text(c.str("note"), style = CrmText.body, color = Crm.colors.ink)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { savedTags.forEach { Badge(it, icon = CrmIcons.Tag) } }
        } else Text(if (c.long("phone_call_id") > 0) "No notes on this call." else "Notes can be added to a call once the company phone has reported it. Use Log call on the lead for the call result.",
            style = CrmText.hint, color = Crm.colors.muted)
        return
    }
    CrmTextField(note, { note = it.take(1000) }, label = "Call notes", placeholder = "What was said, and what to do next", singleLine = false, minLines = 3)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        tags.toList().forEach { t -> CrmChip(t, false, {}, icon = CrmIcons.Tag, onRemove = { tags.remove(t) }) }
    }
    if (tags.size < 8) CrmTextField(draft, { v ->
        if (v.endsWith(",")) { val next = LeadCallsRules.withDraft(tags, v); tags.clear(); tags.addAll(next); draft = "" } else draft = v.take(30)
    }, label = "Add a tag", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { val next = LeadCallsRules.withDraft(tags, draft); tags.clear(); tags.addAll(next); draft = "" }))
    Text("Up to 8 tags. Press Enter after each one.", style = CrmText.caption, color = Crm.colors.muted)
    val dirty = note.trim() != c.str("note") || tags.joinToString("|") != savedTags.joinToString("|") || draft.isNotBlank()
    CrmButton("Save notes", {
        val next = LeadCallsRules.withDraft(tags, draft)
        if (!busy) scope.launch {
            busy = true
            try {
                api.patch("phone-calls/${c.long("phone_call_id")}", jsonOf("note" to note.trim(), "tags" to next))
                tags.clear(); tags.addAll(next); draft = ""
                snackbar.showSnackbar("Call notes saved"); onSaved()
            } catch (e: CancellationException) { throw e } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
        }
    }, variant = ButtonVariant.Primary, size = ButtonSize.Sm, enabled = dirty, loading = busy)
}

/** Other phone numbers this customer calls from (web OtherNumbers). Calls from them are filed on this lead too. */
@Composable
private fun OtherNumbers(api: CallsAdminApi, leadId: Long, numbers: List<JsonObject>, canEdit: Boolean, onChanged: () -> Unit) {
    if (numbers.isEmpty() && !canEdit) return
    var adding by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<JsonObject?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    Hairline()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Other numbers" + if (numbers.isNotEmpty()) " (${numbers.size})" else "", style = CrmText.label, color = Crm.colors.ink, modifier = Modifier.weight(1f))
        if (canEdit && !adding) CrmButton("Add number", { adding = true }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.Plus)
    }
    if (numbers.isEmpty() && !adding) Text("If this customer also calls from another number, add it so those calls are filed here too.", style = CrmText.caption, color = Crm.colors.muted)
    numbers.forEach { n ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(prettyPhone(n.str("phone")) + n.str("label").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty() + if (n.str("source") == "call_link") " · added when a call was linked" else "",
                style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (canEdit) IconAction(CrmIcons.Trash2, "Remove ${n.str("phone")}", { removing = n }, enabled = !busy)
        }
    }
    if (adding) {
        CrmTextField(phone, { phone = it.take(30) }, label = "Other phone number", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
        CrmTextField(label, { label = it.take(40) }, label = "Whose number?", placeholder = "For example: wife, office")
        Text("Earlier calls from this number that were waiting are filed on this lead.", style = CrmText.caption, color = Crm.colors.muted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CrmButton("Add", {
                if (!busy) scope.launch {
                    busy = true
                    try {
                        val r = api.post("leads/$leadId/phones", jsonOf("phone" to phone.trim(), "label" to label.trim()))
                        val m = r.long("matched_calls")
                        snackbar.showSnackbar(if (m > 0) "Number added. $m earlier ${if (m == 1L) "call was" else "calls were"} filed on this lead." else "Number added")
                        phone = ""; label = ""; adding = false; onChanged()
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
                }
            }, variant = ButtonVariant.Primary, size = ButtonSize.Sm, enabled = phone.filter(Char::isDigit).length >= 7, loading = busy)
            CrmButton("Cancel", { adding = false }, size = ButtonSize.Sm)
        }
    }
    removing?.let { n ->
        ConfirmDialog("Remove ${n.str("phone")}?", "Calls already filed here stay here.", "Remove", danger = true, onDismiss = { removing = null }, onConfirm = {
            removing = null
            scope.launch {
                busy = true
                try { api.delete("leads/$leadId/phones/${n.long("id")}"); snackbar.showSnackbar("Number removed"); onChanged() }
                catch (e: CancellationException) { throw e } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
            }
        })
    }
}
