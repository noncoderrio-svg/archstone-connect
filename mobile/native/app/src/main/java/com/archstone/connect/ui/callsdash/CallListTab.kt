@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.callsdash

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.admin.calls.Badge
import com.archstone.connect.ui.admin.calls.CallsAdminApi
import com.archstone.connect.ui.admin.calls.CallsAdminRules
import com.archstone.connect.ui.admin.calls.DeleteFlowHost
import com.archstone.connect.ui.admin.calls.DismissSheet
import com.archstone.connect.ui.admin.calls.LinkSheet
import com.archstone.connect.ui.admin.calls.MatchBadge
import com.archstone.connect.ui.admin.calls.RecordingBadge
import com.archstone.connect.ui.admin.calls.bool
import com.archstone.connect.ui.admin.calls.callIcon
import com.archstone.connect.ui.admin.calls.int
import com.archstone.connect.ui.admin.calls.long
import com.archstone.connect.ui.admin.calls.obj
import com.archstone.connect.ui.admin.calls.objs
import com.archstone.connect.ui.admin.calls.plain
import com.archstone.connect.ui.admin.calls.rememberDeleteFlow
import com.archstone.connect.ui.admin.calls.str
import com.archstone.connect.ui.admin.workplace.FilterPill
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InfoRow
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** One call row of GET /phone-calls as the player wants it (web playFromCall), or null when it has no recording. */
fun recordingOf(c: JsonObject): RecordingRow? {
    val r = c.obj("recording") ?: return null
    val lead = c.obj("lead")
    return RecordingRow(
        ref = r.str("ref"), id = r.long("id"), parked = r.bool("parked"), playUrl = r.str("play_url"),
        lead = lead?.let { Who(it.long("id"), it.str("name")) }, employee = c.obj("employee")?.let { Who(it.long("id"), it.str("name")) },
        number = c.str("number"), numberMasked = c.bool("number_masked"), recordedAt = c.str("started_at"),
        durationSeconds = c.int("duration_seconds").takeIf { it > 0 }, phoneCallId = c.long("phone_call_id"), type = c.str("type"),
        matchStatus = c.str("match_status"), flagged = r.bool("flagged"),
        ai = c.obj("ai")?.let { Ai(it.str("status"), it.str("summary").ifBlank { null }, it.str("qualification").ifBlank { null }) },
    )
}

/** Sorts this page's calls (web SortHead): only reorders what is shown. Pure, tested. */
fun sortCalls(rows: List<JsonObject>, sort: Pair<CallRules.Sort, Int>?): List<JsonObject> {
    if (sort == null) return rows
    val (k, dir) = sort
    val cmp: Comparator<JsonObject> = when (k) {
        CallRules.Sort.Who -> compareBy { (it.obj("lead")?.str("name") ?: it.str("number")).lowercase() }
        CallRules.Sort.When -> compareBy { it.str("started_at") }
        CallRules.Sort.Length -> compareBy { it.long("duration_seconds") }
        CallRules.Sort.Employee -> compareBy { it.obj("employee").str("name").lowercase() }
    }
    return rows.sortedWith(if (dir == 1) cmp else cmp.reversed())
}

/**
 * The Calls tab (web pages/calls/CallList.tsx): every synced call with the web's filters (type, answered, recording,
 * lead match, length, "To call back", "Show set-aside calls"), search, sort, select all on this page, play, link,
 * details, and delete for calls.delete. Tapping a call opens its lead, or the call details when it has none.
 */
@Composable
fun CallsListTab(ui: CallsUi, act: CallActions, onPlay: (RecordingRow) -> Unit, onLead: (Long) -> Unit) {
    val data = ui.calls
    val rows = sortCalls(data.objs("rows"), ui.callSort)
    val total = data.long("total").toInt()
    val f = ui.callFilters
    var details by remember { mutableStateOf<Long?>(null) }
    var linking by remember { mutableStateOf<JsonObject?>(null) }
    val graph = act.graph
    val api = remember(graph) { graph?.let { CallsAdminApi(it.client) } }
    val snackbar = LocalSnackbar.current
    val del = api?.let { rememberDeleteFlow(it, snackbar) { act.changed() } }
    val filtered = f.keys.any { it != "dismissed" } || ui.q.isNotBlank()
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = if (ui.picked.isNotEmpty()) 96.dp else 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { SearchField(ui.q, act.search, "Number, lead or employee") }
        item {
            ChipRow(contentPadding = PaddingValues(0.dp)) {
                CallRules.CALL_FILTERS.forEach { (key, label, options) -> FilterPill(label, f[key].orEmpty(), options, { act.callFilter(key, it) }) }
                CrmChip("To call back", f["to_call_back"] == "1", { act.callFilter("to_call_back", if (f["to_call_back"] == "1") "" else "1") }, icon = CrmIcons.PhoneForwarded)
                CrmChip(if (f["dismissed"] == "1") "Showing set-aside calls too" else "Show set-aside calls", f["dismissed"] == "1", { act.callFilter("dismissed", if (f["dismissed"] == "1") "" else "1") })
            }
        }
        item {
            ChipRow(contentPadding = PaddingValues(0.dp)) {
                Text("Sort this page:", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.align(Alignment.CenterVertically))
                CallRules.Sort.entries.forEach { k ->
                    val on = ui.callSort?.first == k
                    CrmChip(k.label + if (on) (if (ui.callSort?.second == 1) " ↑" else " ↓") else "", on, { act.sortCalls(k) })
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$total ${if (total == 1) "call" else "calls"}", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f))
                if (filtered) CrmButton("Clear the filters", act.clearCallFilters, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
            }
        }
        if (ui.canDelete && rows.isNotEmpty()) item {
            val ids = rows.map { it.long("phone_call_id") }
            val all = ids.all { it in ui.picked }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(all, { on -> act.pickAll(ids, on) }, colors = CheckboxDefaults.colors(checkedColor = Crm.colors.brand))
                Text("Select all on this page", style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
            }
        }
        if (rows.isEmpty()) item {
            CrmCard {
                if (filtered) EmptyState(CrmIcons.Search, "No calls match these filters", "Clear a filter or pick a longer period.", action = { CrmButton("Clear the filters", act.clearCallFilters, size = ButtonSize.Sm) })
                else EmptyState(CrmIcons.PhoneCall, "No calls were synced in this period", "Calls appear here after a company phone syncs. Check the Phones tab that each phone is signed in and online, or pick a longer period.")
            }
        }
        items(rows, key = { it.str("key").ifBlank { it.long("phone_call_id").toString() } }) { c ->
            val id = c.long("phone_call_id")
            val lead = c.obj("lead")
            val rec = recordingOf(c)
            CrmCard(onClick = { if (lead != null) onLead(lead.long("id")) else details = id }, padding = PaddingValues(12.dp), tone = if (c.bool("needs_callback")) Tone.Danger else null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        if (ui.canDelete) Checkbox(id in ui.picked, { on -> act.pick(id, on) }, colors = CheckboxDefaults.colors(checkedColor = Crm.colors.brand))
                        Icon(callIcon(c.str("type")), null, Modifier.padding(top = 12.dp), tint = if (c.str("type") in setOf("missed", "rejected")) Crm.colors.danger else Crm.colors.brandInk)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(lead?.str("name") ?: if (c.bool("lead_hidden")) "A lead you cannot see" else CallsAdminRules.numberText(c.str("number")),
                                style = CrmText.rowTitle, color = Crm.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(
                                CallRules.callLabel(c.str("type"), c.str("status")),
                                if (c.str("status") == "answered") CallRules.clock(c.int("duration_seconds")) else "",
                                Fmt.dateTime(c.str("started_at")), c.obj("employee").str("name"), c.obj("device").str("name"),
                            ).filter { it.isNotBlank() }.joinToString(" · "), style = CrmText.hint, color = Crm.colors.muted)
                            if (lead == null && c.str("contact_kind").isNotBlank() && c.str("contact_kind") != "hidden") Text(CallsAdminRules.contactWords(c.str("contact_kind"), c.str("contact_label")), style = CrmText.hint, color = Crm.colors.body)
                            c.obj("ai")?.str("summary")?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = Crm.colors.body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        MatchBadge(c)
                        if (c.bool("needs_callback")) Badge("To call back", "red")
                        if (c.str("recording_status") != "none") RecordingBadge(c.str("recording_status"))
                        if (c.obj("recording")?.bool("flagged") == true) Badge("Flagged", "red")
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (rec != null && ui.canListen && CallRules.canPlay(rec, Can(listen = ui.canListen, manage = ui.manage))) CrmButton("Play", { onPlay(rec) }, size = ButtonSize.Sm, icon = CrmIcons.Play)
                        if (ui.manage && lead == null && !c.bool("lead_hidden") && !c.bool("dismissed") && c.str("match_status") != "matched" && graph != null)
                            CrmButton("Link", { linking = c }, size = ButtonSize.Sm, icon = CrmIcons.Link2)
                        CrmButton("Details", { details = id }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
                        if (ui.canDelete && del != null) {
                            CrmButton("Delete call", { del.calls(listOf(id), lead?.str("name").orEmpty()) }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.Trash2)
                            if (rec != null) CrmButton("Delete only the recording", { del.recordings(listOf(rec.ref), lead?.str("name").orEmpty()) }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.Trash2)
                        }
                    }
                }
            }
        }
        if (total > CallRules.CALLS_PAGE_SIZE) item {
            val last = maxOf(1, (total + CallRules.CALLS_PAGE_SIZE - 1) / CallRules.CALLS_PAGE_SIZE)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Page ${ui.page} of $last", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f))
                CrmButton("Previous", { act.page(ui.page - 1) }, size = ButtonSize.Sm, enabled = ui.page > 1)
                Spacer(Modifier.width(8.dp))
                CrmButton("Next", { act.page(ui.page + 1) }, size = ButtonSize.Sm, enabled = ui.page < last)
            }
        }
    }
    if (ui.canDelete && ui.picked.isNotEmpty() && del != null) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
            CrmCard(padding = PaddingValues(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${ui.picked.size} selected", style = CrmText.label, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                    CrmButton("Clear", { act.pickAll(ui.picked.toList(), false) }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
                    CrmButton("Delete", { del.calls(ui.picked.toList()) }, variant = ButtonVariant.Danger, size = ButtonSize.Sm, icon = CrmIcons.Trash2)
                }
            }
        }
    }
    del?.let { DeleteFlowHost(it) }
    if (api != null) {
        linking?.let { c -> LinkSheet(api, c, onClose = { linking = null }, onDone = { linking = null; act.changed() }) }
        details?.let { id -> CallDetailSheet(api, act.session, id, onClose = { details = null }, onChanged = act.changed, onLead = { l -> details = null; onLead(l) }) }
    }
}

/**
 * Call details (web CallDetail): what the call was, how it was matched, note, tags, AI summary, then for
 * recording.manage: Link / Move to another lead, Take off the lead (with its warning), Bring back, Not a customer.
 * The audit trail ("What was done with this call") is listed at the bottom.
 */
@Composable
fun CallDetailSheet(api: CallsAdminApi, session: Session?, id: Long, onClose: () -> Unit, onChanged: () -> Unit, onLead: (Long) -> Unit) {
    var data by remember(id) { mutableStateOf<JsonObject?>(null) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var key by remember { mutableIntStateOf(0) }
    var dialog by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(id, key) {
        error = null
        try { data = api.get("phone-calls/$id") } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.plain }
    }
    val c = data?.obj("call")
    val manage = session?.can("recording.manage") == true
    val after: () -> Unit = { dialog = ""; key++; onChanged() }
    val post: (String, String) -> Unit = { path, done ->
        if (!busy) scope.launch {
            busy = true
            try { api.post("phone-calls/$id/$path"); snackbar.showSnackbar(done); after() } catch (e: CancellationException) { throw e } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
        }
    }
    if (dialog == "link" && c != null) { LinkSheet(api, c, onClose = { dialog = "" }, onDone = after); return }
    if (dialog == "dismiss" && c != null) { DismissSheet(api, c, onClose = { dialog = "" }, onDone = after); return }
    CrmBottomSheet(onDismiss = onClose, title = "Call details", icon = CrmIcons.PhoneCall) {
        Column(Modifier.heightIn(max = 600.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                error != null -> ErrorNote(error!!, onRetry = { key++ })
                c == null -> InlineLoader()
                else -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Badge(CallRules.callLabel(c.str("type"), c.str("status")), "brand", icon = callIcon(c.str("type")))
                        MatchBadge(c)
                        RecordingBadge(c.str("recording_status"))
                        c.obj("ai")?.let { Badge(CallsAdminRules.aiWords(it.str("status")), if (it.str("status") == "done") "green" else "neutral", icon = CrmIcons.Sparkles) }
                    }
                    val lead = c.obj("lead")
                    InfoRow("Number", CallsAdminRules.numberText(c.str("number")) + if (c.bool("number_masked")) " (hidden for your role)" else "")
                    InfoRow("When", Fmt.dateTime(c.str("started_at")))
                    InfoRow("Length", when (c.str("status")) {
                        "answered" -> CallRules.clock(c.int("duration_seconds"))
                        "unknown" -> "Not known yet. The phone has sent the recording but not its call list."
                        else -> "Not answered"
                    })
                    InfoRow("Employee", c.obj("employee").str("name"))
                    InfoRow("Phone", (c.obj("device")?.str("name") ?: "Not known") + c.str("sim_id").takeIf { it.isNotBlank() }?.let { " · SIM code $it" }.orEmpty())
                    InfoRow("Lead", when {
                        lead != null -> lead.str("name") + lead.str("project_name").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                        c.bool("lead_hidden") -> "On a lead you cannot see"
                        c.str("contact_kind").isNotBlank() -> CallsAdminRules.contactWords(c.str("contact_kind"), c.str("contact_label"))
                        else -> "Not linked to a lead"
                    })
                    if (c.str("match_status") == "matched") CallRules.MATCH_WORDS[c.str("match_method")]?.let { InfoRow("How it was matched", it) }
                    if (c.bool("dismissed")) InfoRow("Set aside as", CallRules.DISMISS_WORDS[c.str("dismiss_reason")] ?: "Not a customer call")
                    c.str("note").takeIf { it.isNotBlank() }?.let { InfoRow("Note", it) }
                    val tags = (c["tags"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
                    if (tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { tags.forEach { Badge(it) } }
                    c.obj("ai")?.str("summary")?.takeIf { it.isNotBlank() }?.let { InfoRow("AI summary", it) }
                    if (lead != null) CrmButton("Open lead", { onLead(lead.long("id")) }, size = ButtonSize.Sm, icon = CrmIcons.UserRound)

                    if (manage && !c.bool("lead_hidden")) {
                        if (dialog == "unlink") CrmCard(padding = PaddingValues(12.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Take this call off ${lead?.str("name") ?: "its lead"}? Its recording goes back to the review list, and any AI summary of it is removed.", style = CrmText.body, color = Crm.colors.body)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CrmButton("Cancel", { dialog = "" }, size = ButtonSize.Sm)
                                    CrmButton("Take off the lead", { post("unlink", "Call taken off the lead. It is back in the review list.") }, variant = ButtonVariant.Danger, size = ButtonSize.Sm, loading = busy)
                                }
                            }
                        } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (c.bool("dismissed")) CrmButton("Bring back", { post("restore", "Call brought back.") }, size = ButtonSize.Sm, icon = CrmIcons.Undo2, loading = busy)
                            else CrmButton(if (c.str("match_status") == "matched") "Move to another lead" else "Link to a lead", { dialog = "link" }, size = ButtonSize.Sm, icon = CrmIcons.Link2)
                            if (c.str("match_status") == "matched") CrmButton("Take off the lead", { dialog = "unlink" }, size = ButtonSize.Sm, icon = CrmIcons.Unlink)
                            if (c.str("match_status") != "matched" && !c.bool("dismissed")) CrmButton("Not a customer", { dialog = "dismiss" }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.Ban)
                        }
                    }
                    val audit = data.objs("audit")
                    if (audit.isNotEmpty()) {
                        Hairline()
                        Text("What was done with this call", style = CrmText.label, color = Crm.colors.body)
                        audit.forEach { a ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text("${a.str("actor")} · ${CallRules.AUDIT_WORDS[a.str("action")] ?: a.str("action")}", style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                                Text(Fmt.dateTime(a.str("created_at")), style = CrmText.caption, color = Crm.colors.muted)
                            }
                        }
                    }
                }
            }
        }
    }
}
