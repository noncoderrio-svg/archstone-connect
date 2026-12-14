@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.calls

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.MoreLink
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.time.Instant

private val KINDS = listOf("unknown" to "Needs review", "partner" to "Channel partners", "staff" to "Staff", "ignored" to "Ignored numbers", "hidden" to "Hidden numbers", "all" to "All")
private const val PAGE = 25

/**
 * Calls → Review queue (web pages/calls/Queue.tsx): calls whose number matched no lead, or more than one. Link each to
 * a lead, create a lead from it, or set it aside. Nothing here creates a lead by itself.
 */
@OptIn(FlowPreview::class)
@Composable
fun CallsReviewQueueTab(graph: AppGraph, session: Session, onOpenLead: (Long) -> Unit = {}, modifier: Modifier = Modifier) {
    if (!session.can("recording.manage")) { NoAccess(); return }
    val api = remember(graph) { CallsAdminApi(graph.client) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var kind by remember { mutableStateOf("unknown") }
    var q by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var recording by remember { mutableStateOf("") }
    var match by remember { mutableStateOf("") }
    var employee by remember { mutableStateOf("") }
    var people by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    val rows = remember { mutableStateListOf<JsonObject>() }
    var total by remember { mutableIntStateOf(0) }
    var counts by remember { mutableStateOf<JsonObject?>(null) }
    var page by remember { mutableIntStateOf(1) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var dialog by remember { mutableStateOf<Pair<String, JsonObject>?>(null) }
    var filters by remember { mutableStateOf(false) }
    val reload: () -> Unit = { page = 1; reloadKey++ }
    val del = rememberDeleteFlow(api, snackbar) { reload() }
    val player = rememberRecordingPlayer(graph)
    val canDelete = session.can("calls.delete")
    val listen = session.can("recording.listen")

    LaunchedEffect(Unit) {
        runCatching { api.get("directory") }.getOrNull()?.objs("users")?.let { u -> people = u.map { it.long("id").toString() to it.str("name") } }
    }
    LaunchedEffect(Unit) { graph.live.topics.about("calls", "leads", "recordings").debounce(800).collect { reload() } }
    LaunchedEffect(kind, q, type, status, recording, match, employee, reloadKey, page) {
        if (page == 1) delay(if (q.isNotEmpty()) 300 else 0)
        loading = true; error = null
        try {
            val d = api.get(
                "phone-calls/queue?" + CallsAdminApi.q(
                    "kind" to kind, "q" to q.trim(), "type" to type, "status" to status, "recording" to recording, "match" to match,
                    "employee" to employee, "page" to page.toString(), "page_size" to PAGE.toString(),
                ),
            )
            if (page == 1) rows.clear()
            rows.addAll(d.objs("rows")); total = d.int("total"); counts = d.obj("counts")
        } catch (e: Exception) {
            error = e.plain
        } finally {
            loading = false
        }
    }
    val filtered = listOf(q, type, status, recording, match, employee).any { it.isNotEmpty() }
    val nFilters = listOf(type, status, recording, match, employee).count { it.isNotEmpty() }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Hint(
                "These calls could not be put on a lead automatically. Link each one to the right lead, create a lead from it, or set it aside. Nothing here creates a lead by itself.",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        item {
            val c = counts
            CrmTabs(
                KINDS.map { (v, l) -> TabItem(l, if (v == "unknown" && kind == "unknown" && c != null) c.int("unmatched") + c.int("ambiguous") else null) },
                KINDS.indexOfFirst { it.first == kind }, { kind = KINDS[it].first; reload() },
            )
        }
        item {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                SearchField(q, { q = it; page = 1 }, "Number or employee", Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                IconAction(CrmIcons.Filter, if (nFilters > 0) "Filters ($nFilters on)" else "Filters", { filters = true }, t = if (nFilters > 0) Tone.Brand else null)
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (loading && rows.isEmpty()) "Loading…" else CallsAdminRules.plural(total.toLong(), "call"), style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f))
                if (canDelete && total > 0) MoreLink("Delete all older than 30 days…", { del.oldQueueCalls(kind) })
            }
        }
        if (kind == "ignored") item { IgnoreList(api) { reload() } }
        counts?.takeIf { kind == "unknown" && total > 0 }?.let { c ->
            item {
                Hint(
                    "${c.int("unmatched")} with no lead found · ${c.int("ambiguous")} matching more than one lead · ${c.int("with_recording")} with a recording waiting",
                    Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        when {
            loading && rows.isEmpty() -> item { SkeletonCards(4) }
            error != null && rows.isEmpty() -> item { ErrorState(error!!, { reload() }) }
            rows.isEmpty() -> item {
                when {
                    filtered -> EmptyState(CrmIcons.Search, "No calls match these filters", "Try other filters.") {
                        SmallButton("Clear the filters", { q = ""; type = ""; status = ""; recording = ""; match = ""; employee = ""; reload() })
                    }
                    kind == "unknown" -> EmptyState(CrmIcons.CheckCheck, "Nothing is waiting for review", "Every synced call is on a lead or has been set aside. New calls from unknown numbers appear here after the phone syncs.", t = Tone.Ok)
                    else -> EmptyState(CrmIcons.Phone, "No calls of this kind are waiting", "")
                }
            }
            else -> {
                // A copy taken in composition: a live reload clears and refills [rows], and the list must not
                // measure items against a list that changed after it was composed (IndexOutOfBounds in getKey).
                val shown = rows.toList()
                items(shown, key = { it.str("key").ifEmpty { it.long("phone_call_id").toString() } }) { c ->
                    QueueCard(
                        c, session, listen, canDelete, player,
                        onLink = { dialog = "link" to it }, onCreate = { dialog = "create" to c }, onDismiss = { dialog = "dismiss" to c },
                        onDeleteCall = { del.calls(listOf(c.long("phone_call_id"))) },
                        onDeleteRecording = { ref -> del.recordings(listOf(ref)) },
                    )
                }
                if (rows.size < total) item {
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                        SmallButton(if (loading) "Loading…" else "Show more (${total - rows.size} left)", { page++ }, enabled = !loading)
                    }
                }
            }
        }
    }

    if (filters) QueueFilters(
        type, status, recording, match, employee, people,
        onApply = { t, s, r, m, e -> type = t; status = s; recording = r; match = m; employee = e; filters = false; reload() },
        onClose = { filters = false },
    )
    DeleteFlowHost(del)
    dialog?.let { (k, call) ->
        val done: () -> Unit = { dialog = null; reload() }
        when (k) {
            "link" -> LinkSheet(api, call, onClose = { dialog = null }, onDone = done)
            "create" -> CreateLeadSheet(api, call, onClose = { dialog = null }, onDone = done)
            "dismiss" -> DismissSheet(api, call, onClose = { dialog = null }, onDone = done)
        }
    }
}

@Composable
private fun QueueCard(
    c: JsonObject, session: Session, listen: Boolean, canDelete: Boolean, player: RecordingPlayer,
    onLink: (JsonObject) -> Unit, onCreate: () -> Unit, onDismiss: () -> Unit, onDeleteCall: () -> Unit, onDeleteRecording: (String) -> Unit,
) {
    val type = c.str("type"); val status = c.str("status")
    val candidates = c.objs("candidates")
    val rec = c.obj("recording")
    CrmCard(Modifier.padding(horizontal = 16.dp), padding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(callIcon(type), null, tint = when (type) { "missed", "rejected" -> Crm.colors.danger; "incoming" -> Crm.colors.ok; else -> Crm.colors.brand })
                Spacer(Modifier.width(8.dp))
                Text(CallsAdminRules.numberText(c.str("number")), style = CrmText.rowTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
            }
            Hint(
                listOf(
                    CallsAdminRules.callLabel(type, status), c.long("duration_seconds").takeIf { it > 0 }?.let { CallsAdminRules.callLength(it) }.orEmpty(),
                    CrmTime.friendly(c.str("started_at")), c.obj("employee").str("name"), c.obj("device").str("name"),
                ).filter { it.isNotBlank() }.joinToString(" · "),
            )
            val kindWords = CallsAdminRules.contactWords(c.str("contact_kind"), c.str("contact_label"))
            if (kindWords.isNotEmpty() && c.str("contact_kind") != "hidden") Text(kindWords, style = CrmText.hint, color = Crm.colors.body)
            c.long("same_number_calls").takeIf { it > 0 }?.let { Text("$it more waiting ${if (it == 1L) "call" else "calls"} with this number", style = CrmText.hint, color = Crm.colors.body) }
            BadgeRow { MatchBadge(c); RecordingBadge(c.str("recording_status")) }
            if (candidates.isNotEmpty()) {
                CrmCard(padding = PaddingValues(10.dp)) {
                    Column {
                        Text("This number is on more than one lead. Which one was it?", style = CrmText.label, color = Crm.colors.body)
                        candidates.forEach { l ->
                            ListRow(
                                l.str("name"),
                                subtitle = listOf(l.str("stage"), l.str("project_name"), l.str("owner_name").takeIf { it.isNotEmpty() }?.let { "with $it" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "),
                                trailing = { SmallButton("This lead", { onLink(JsonObject(c + ("candidates" to listOf(l).toJson()))) }, CrmIcons.Link2) },
                            )
                        }
                    }
                }
            }
            if (c.str("match_status") == "ambiguous" && candidates.isEmpty()) Hint("This number is on more than one lead, but they are leads you cannot see. Ask an admin to link this call.")
            if (rec != null && !listen) Hint("Ask an admin for permission to listen.")
            ActionRow {
                if (rec != null && listen) {
                    val playing = player.playing == rec.str("ref")
                    SmallButton(if (playing) "Stop" else "Play", { player.toggle(rec.str("ref"), rec.str("play_url")) }, if (playing) CrmIcons.Pause else CrmIcons.Play)
                }
                SmallButton("Link to a lead", { onLink(c) }, CrmIcons.Link2)
                if (session.can("lead.create") && c.str("number").isNotEmpty() && candidates.isEmpty() && c.str("match_status") != "ambiguous") SmallButton("Create lead", onCreate, CrmIcons.UserPlus)
                SmallButton("Not a customer", onDismiss, CrmIcons.Ban, ButtonVariant.Ghost)
                if (canDelete) {
                    var menu by remember { mutableStateOf(false) }
                    Column {
                        IconAction(CrmIcons.Ellipsis, "More actions for this call", { menu = true })
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Delete this call…", color = Crm.colors.dangerInk) }, { menu = false; onDeleteCall() }, leadingIcon = { Icon(CrmIcons.Trash2, null, tint = Crm.colors.danger) })
                            if (rec != null) DropdownMenuItem({ Text("Delete only the recording…", color = Crm.colors.dangerInk) }, { menu = false; onDeleteRecording(rec.str("ref")) }, leadingIcon = { Icon(CrmIcons.Trash2, null, tint = Crm.colors.danger) })
                        }
                    }
                }
            }
        }
    }
}

fun callIcon(type: String) = when (type) {
    "missed" -> CrmIcons.PhoneMissed; "rejected" -> CrmIcons.PhoneOff; "incoming" -> CrmIcons.PhoneIncoming; "outgoing" -> CrmIcons.PhoneOutgoing
    else -> CrmIcons.Phone
}

@Composable
fun MatchBadge(c: JsonObject) = when {
    c.bool("dismissed") -> Badge("Set aside")
    c.str("match_status") == "matched" -> Badge("On a lead", "green")
    c.str("match_status") == "ambiguous" -> Badge("More than one lead", "amber")
    c.str("contact_kind").isNotEmpty() -> Badge("Not a lead")
    else -> Badge("No lead found", "amber")
}

@Composable
fun RecordingBadge(status: String) {
    val (text, t) = when (status) {
        "none" -> "No recording" to "neutral"; "pending" -> "Recording still on the phone" to "amber"; "uploaded" -> "Recorded" to "green"
        "parked" -> "Recording not linked yet" to "amber"; "deleted" -> "Recording deleted" to "neutral"; "" -> return
        else -> status to "neutral"
    }
    Badge(text, t)
}

@Composable
private fun QueueFilters(
    type: String, status: String, recording: String, match: String, employee: String, people: List<Pair<String, String>>,
    onApply: (String, String, String, String, String) -> Unit, onClose: () -> Unit,
) {
    var t by remember { mutableStateOf(type) }
    var s by remember { mutableStateOf(status) }
    var r by remember { mutableStateOf(recording) }
    var m by remember { mutableStateOf(match) }
    var e by remember { mutableStateOf(employee) }
    CrmBottomSheet(onDismiss = onClose, title = "Filters", icon = CrmIcons.Filter) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (people.isNotEmpty()) ChoiceField("Employee", listOf("" to "Everyone") + people, e, { e = it })
            FilterChips("Type of call", listOf("" to "All", "incoming" to "Incoming", "outgoing" to "Outgoing", "missed" to "Missed", "rejected" to "Rejected"), t) { t = it }
            FilterChips("Answered", listOf("" to "All", "answered" to "Answered", "not_answered" to "Not answered"), s) { s = it }
            FilterChips(
                "Recording",
                listOf("" to "All", "with" to "Has a recording", "captured" to "Recorded (incl. still on the phone)", "without" to "No recording", "parked" to "Recording not linked yet", "flagged" to "Flagged"),
                r,
            ) { r = it }
            FilterChips("Lead match", listOf("" to "All", "unmatched" to "No lead found", "ambiguous" to "More than one lead"), m) { m = it }
        }
        SheetActions("Show calls", { onApply(t, s, r, m, e) }, secondary = "Clear", onSecondary = { onApply("", "", "", "", "") })
    }
}

@Composable
private fun FilterChips(label: String, options: List<Pair<String, String>>, value: String, onChange: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = CrmText.label, color = Crm.colors.body)
        ChipRow(contentPadding = PaddingValues(0.dp)) { options.forEach { (v, l) -> CrmChip(l, v == value, { onChange(v) }) } }
    }
}

@Composable
private fun IgnoreList(api: CallsAdminApi, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var list by remember { mutableStateOf<List<JsonObject>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var key by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(key) { error = null; try { list = api.get("call-ignored-numbers").objs("numbers") } catch (e: Exception) { error = e.plain } }
    val now = Instant.now()
    SectionCard("Ignored numbers", Modifier.padding(horizontal = 16.dp), icon = CrmIcons.Ban, iconTone = Tone.Slate, hint = "Calls with these numbers stay out of the review list, and their recordings are never uploaded") {
        val l = list
        when {
            l == null && error != null -> ErrorNote(error!!, Modifier.padding(16.dp)) { key++ }
            l == null -> InlineLoader()
            l.isEmpty() -> Hint("No ignored numbers. To ignore a number, choose \"Not a customer\" on one of its calls and tick \"Ignore this number\".", Modifier.padding(16.dp))
            else -> l.forEachIndexed { i, n ->
                if (i > 0) Hairline()
                ListRow(
                    n.str("phone"),
                    subtitle = listOf(n.str("note"), n.str("created_by_name").takeIf { it.isNotEmpty() }?.let { "added by $it" }.orEmpty(), Domain.ago(CrmTime.parse(n.str("created_at")), now))
                        .filter { it.isNotEmpty() }.joinToString(" · "),
                    trailing = {
                        SmallButton("Stop ignoring", {
                            scope.launch {
                                busy = true
                                try {
                                    api.delete("call-ignored-numbers/" + Uri.encode(n.str("key")))
                                    snackbar.showSnackbar("Number taken off the ignore list. Its waiting calls are back in the review list.")
                                    key++; onChanged()
                                } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
                            }
                        }, enabled = !busy)
                    },
                )
            }
        }
    }
}

// ---------- Dialogs (web pages/calls/Dialogs.tsx) ----------

@OptIn(FlowPreview::class)
@Composable
internal fun LinkSheet(api: CallsAdminApi, call: JsonObject, onClose: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    val candidates = call.objs("candidates")
    var picked by remember { mutableStateOf(candidates.singleOrNull()) }
    var text by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<JsonObject>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var keepNumber by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val others = call.long("same_number_calls")
    LaunchedEffect(text) {
        val q = text.trim()
        if (q.length < 2) { hits = null; return@LaunchedEffect }
        delay(300)
        searching = true; searchError = null
        try { hits = api.get("leads?" + CallsAdminApi.q("q" to q, "page" to "1")).objs("leads").take(8) } catch (e: Exception) { searchError = e.plain } finally { searching = false }
    }
    CrmBottomSheet(onDismiss = onClose, title = "Link this call to a lead", subtitle = "Call with ${CallsAdminRules.numberText(call.str("number"))}. The call and its recording will show on the lead you choose.", icon = CrmIcons.Link2) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (candidates.isNotEmpty()) {
                Text("Leads with this number", style = CrmText.label, color = Crm.colors.body)
                candidates.forEach { l -> LeadChoice(l, picked?.long("id") == l.long("id")) { picked = l } }
            }
            Text(if (candidates.isNotEmpty()) "Or find another lead" else "Find the lead", style = CrmText.label, color = Crm.colors.body)
            SearchField(text, { text = it }, "Type a name or phone number")
            when {
                text.trim().length < 2 -> {}
                searching -> InlineLoader("Searching")
                searchError != null -> ErrorNote(searchError!!)
                hits.isNullOrEmpty() -> Hint("No lead found for \"${text.trim()}\". Check the spelling, or create a new lead from this call.")
                else -> hits!!.forEach { l -> LeadChoice(l, picked?.long("id") == l.long("id")) { picked = l } }
            }
            picked?.let { Row(verticalAlignment = Alignment.CenterVertically) { Text("Chosen lead: ", style = CrmText.body, color = Crm.colors.body); Badge(it.str("name"), "brand") } }
            if (call.str("number").isNotEmpty()) TickRow(
                "Save this number on the lead as another number, so later calls from it link by themselves." +
                    if (others > 0) " $others more waiting ${if (others == 1L) "call" else "calls"} from this number will be linked too." else "",
                keepNumber, { keepNumber = it },
            )
        }
        SheetActions("Link call", {
            val p = picked ?: return@SheetActions
            scope.launch {
                busy = true
                try {
                    val r = api.post("phone-calls/${call.long("phone_call_id")}/link", jsonOf("lead_id" to p.long("id"), "remember" to keepNumber))
                    val moved = r.long("moved_recordings"); val also = r.long("also_linked")
                    val extra = listOfNotNull(
                        moved.takeIf { it > 0 }?.let { "$it ${if (it == 1L) "recording" else "recordings"} filed on the lead" },
                        also.takeIf { it > 0 }?.let { "$it more ${if (it == 1L) "call" else "calls"} from this number linked too" },
                    ).joinToString(", ")
                    onDone()
                    snackbar.showSnackbar("Call linked to ${p.str("name")}.${if (extra.isNotEmpty()) " $extra." else ""}")
                } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
            }
        }, secondary = "Cancel", onSecondary = onClose, enabled = picked != null, loading = busy)
    }
}

@Composable
private fun LeadChoice(l: JsonObject, selected: Boolean, onPick: () -> Unit) {
    CrmCard(onClick = onPick, padding = PaddingValues(0.dp), tone = if (selected) Tone.Brand else null) {
        ListRow(
            l.str("name"),
            subtitle = listOf(l.str("phone"), l.str("stage"), l.str("project_name"), l.str("owner_name").takeIf { it.isNotEmpty() }?.let { "with $it" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "),
            trailing = { if (selected) Icon(CrmIcons.Check, null, tint = Crm.colors.brand) },
        )
    }
}

@Composable
private fun CreateLeadSheet(api: CallsAdminApi, call: JsonObject, onClose: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    val masked = call.bool("number_masked")
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf(if (masked) "" else call.str("number")) }
    var source by remember { mutableStateOf("Manual") }
    var project by remember { mutableStateOf("") }
    var config by remember { mutableStateOf("") }
    var budget by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var projects by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { api.get("projects") }.getOrNull()?.objs("projects")?.let { p -> projects = p.map { it.long("id").toString() to it.str("name") } } }
    CrmBottomSheet(onDismiss = onClose, title = "Create a lead from this call", subtitle = "This is the normal Add lead form. The lead is created only when you save it.", icon = CrmIcons.UserPlus) {
        Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CrmTextField(name, { name = it }, label = "Full name")
            CrmTextField(
                phone, { phone = it }, label = "Phone", placeholder = "98XXXXXXXX",
                supporting = if (masked) "Phone numbers are hidden for your role, so type the number if you know it." else null,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone),
            )
            ChoiceField("Source", CallsAdminRules.SOURCES.map { it to it }, source, { source = it })
            ChoiceField("Project", listOf("" to "Not decided") + projects, project, { project = it })
            CrmTextField(config, { config = it }, label = "Configuration", placeholder = "e.g. 2 BHK")
            CrmTextField(budget, { budget = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = "Budget (₹ Lakhs)", keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
            CrmTextField(notes, { notes = it }, label = "Notes", singleLine = false, minLines = 3)
        }
        SheetActions("Create lead and link call", {
            scope.launch {
                busy = true
                try {
                    val lead = api.post(
                        "leads",
                        mapOf(
                            "name" to name.trim(), "phone" to phone.trim(), "email" to "", "source" to source,
                            "project_id" to project.toLongOrNull(), "configuration" to config, "budget_lakhs" to budget.toDoubleOrNull(),
                            "timeline" to "", "notes" to notes, "wa_opt_in" to false,
                        ).toJson(),
                    )
                    try {
                        api.post("phone-calls/${call.long("phone_call_id")}/link", jsonOf("lead_id" to lead.long("id"), "remember" to false))
                        snackbar.showSnackbar(if (lead.bool("created")) "Lead created and the call linked to it." else "A lead with this number already existed. The call was linked to it.")
                    } catch (e: Exception) {
                        // The lead is saved. Calls from its number are also matched by the server within about ten minutes.
                        snackbar.showSnackbar("The lead was saved, but the call could not be linked: ${e.plain}")
                    }
                    onDone()
                } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
            }
        }, secondary = "Cancel", onSecondary = onClose, enabled = name.isNotBlank() && phone.isNotBlank(), loading = busy)
    }
}

@Composable
internal fun DismissSheet(api: CallsAdminApi, call: JsonObject, onClose: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var reason by remember { mutableStateOf("personal") }
    var ignore by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val hasRecording = call.obj("recording") != null || call.str("recording_status") == "parked"
    CrmBottomSheet(onDismiss = onClose, title = "Not a customer call", icon = CrmIcons.Ban, iconTone = Tone.Slate) {
        Text(
            "The call with ${CallsAdminRules.numberText(call.str("number"))} leaves the review list. It is kept, not deleted, and can be brought back from the Calls tab.",
            style = CrmText.body, color = Crm.colors.body,
        )
        ChoiceField("Why?", CallsAdminRules.DISMISS_REASONS, reason, { reason = it })
        if (call.str("number").isNotEmpty()) TickRow("Ignore this number from now on. Its calls stay out of the review list and its recordings are not uploaded.", ignore, { ignore = it })
        if (hasRecording) TickRow("Delete the recording of this call from the CRM. This cannot be undone. The copy on the phone is not touched.", remove, { remove = it })
        SheetActions("Set aside", {
            scope.launch {
                busy = true
                try {
                    val r = api.post("phone-calls/${call.long("phone_call_id")}/dismiss", jsonOf("reason" to reason, "ignore_number" to ignore, "delete_recording" to remove))
                    onDone()
                    snackbar.showSnackbar(listOf("Call set aside.", if (r.bool("ignored")) "The number is now ignored." else "", if (r.long("deleted_recordings") > 0) "Its recording was deleted." else "").filter { it.isNotEmpty() }.joinToString(" "))
                } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
            }
        }, secondary = "Cancel", onSecondary = onClose, loading = busy)
    }
}

// ---------- A small recording player (the CRM streams the file with the person's sign-in) ----------

class RecordingPlayer(private val graph: AppGraph, private val context: android.content.Context) {
    var playing by mutableStateOf<String?>(null)
        private set
    private var mp: MediaPlayer? = null

    fun toggle(ref: String, playUrl: String) {
        if (playing == ref) { stop(); return }
        stop()
        val url = graph.client.absolute(playUrl) ?: return
        val headers = graph.cookieHeader(url)?.let { mapOf("Cookie" to it) } ?: emptyMap()
        runCatching {
            mp = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                setDataSource(context, Uri.parse(url), headers)
                setOnPreparedListener { it.start() }
                setOnCompletionListener { stop() }
                setOnErrorListener { _, _, _ -> stop(); true }
                prepareAsync()
            }
            playing = ref
        }
    }

    fun stop() {
        mp?.runCatching { stop(); release() }
        mp = null
        playing = null
    }
}

@Composable
fun rememberRecordingPlayer(graph: AppGraph): RecordingPlayer {
    val context = LocalContext.current
    val p = remember(graph) { RecordingPlayer(graph, context.applicationContext) }
    DisposableEffect(p) { onDispose { p.stop() } }
    return p
}

@Composable
fun NoAccess() = EmptyState(CrmIcons.Lock, "You do not have access to this section", "Ask an admin if you need it.", t = Tone.Slate)
