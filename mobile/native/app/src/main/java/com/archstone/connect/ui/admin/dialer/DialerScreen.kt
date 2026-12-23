@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.dialer

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.workplace.FilterPill
import com.archstone.connect.ui.admin.workplace.FormColumn
import com.archstone.connect.ui.admin.workplace.OpsApi
import com.archstone.connect.ui.admin.workplace.OpsDomain
import com.archstone.connect.ui.admin.workplace.OpsFiles
import com.archstone.connect.ui.admin.workplace.OpsTime
import com.archstone.connect.ui.admin.workplace.SelectBox
import com.archstone.connect.ui.admin.workplace.ShownLine
import com.archstone.connect.ui.admin.workplace.a
import com.archstone.connect.ui.admin.workplace.b
import com.archstone.connect.ui.admin.workplace.get
import com.archstone.connect.ui.admin.workplace.i
import com.archstone.connect.ui.admin.workplace.jArr
import com.archstone.connect.ui.admin.workplace.jNum
import com.archstone.connect.ui.admin.workplace.jObj
import com.archstone.connect.ui.admin.workplace.jObjOmit
import com.archstone.connect.ui.admin.workplace.jStr
import com.archstone.connect.ui.admin.workplace.l
import com.archstone.connect.ui.admin.workplace.o
import com.archstone.connect.ui.admin.workplace.rememberLoad
import com.archstone.connect.ui.admin.workplace.rememberRunner
import com.archstone.connect.ui.admin.workplace.s
import com.archstone.connect.ui.calls.CallingScreen
import com.archstone.connect.ui.calls.CallingViewModel
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InfoRow
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.SuccessNote
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class DialerNav(val back: () -> Unit, val openLead: (Long) -> Unit)

private fun JsonElement.toCard() = DialerLogic.ListCard(
    id = l("id") ?: 0, name = s("name").orEmpty(), kind = s("kind"), project = s("project_name"), rolling = b("rolling"), paused = b("paused"),
    total = i("total"), untouched = i("untouched"), waiting = i("waiting"), interested = i("interested"),
)

/** People who can be given numbers: lead roles, within the manager's team when the server sends team_ids (web callers). */
private fun callers(dir: JsonElement?): List<Pair<Long, String>> {
    val team = dir["team_ids"]?.a?.mapNotNull { (it as? JsonPrimitive)?.content?.toLongOrNull() }?.toSet()
    return dir["users"].a.filter { it.s("role") in OpsDomain.LEAD_ROLES }
        .mapNotNull { u -> u.l("id")?.let { id -> id to u.s("name").orEmpty() } }
        .filter { team == null || it.first in team }
}

/**
 * Calling lists (web /dial): lists with progress, filters and per-list Sharing / Re-split / Delete, "New list" from an
 * Excel or CSV file, and the calling session (the app's native session: one lead at a time, result, notes, follow-up).
 */
@Composable
fun DialerScreen(graph: AppGraph, session: Session, nav: DialerNav, startList: Long? = null, startNow: Boolean = false) {
    var active by rememberSaveable { mutableStateOf(if (startNow) (startList ?: 0L) else -1L) } // -1 lists, 0 my queue, >0 a list
    val load = rememberLoad(graph, "/dialer/lists", "leads")
    if (active >= 0) {
        BackHandler { active = -1; load.reload() }
        val vm: CallingViewModel = viewModel(key = "p6-dialer-session") { CallingViewModel(graph, session) }
        LaunchedEffect(active) { vm.pickList(active.takeIf { it > 0 }) }
        val name = load.data["lists"].a.firstOrNull { it.l("id") == active }?.s("name") ?: "My queue"
        PageBackground {
            Column(Modifier.fillMaxSize()) {
                CrmTopBar("Calling", subtitle = name, onBack = { active = -1; load.reload() })
                Box(Modifier.weight(1f)) { CallingScreen(vm, onOpenLead = nav.openLead, showTitle = false) }
            }
        }
        return
    }

    val api = remember(graph) { OpsApi(graph) }
    var creating by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf<DialerLogic.ListCard?>(null) }
    var resplit by remember { mutableStateOf<DialerLogic.ListCard?>(null) }
    var deleting by remember { mutableStateOf<DialerLogic.ListCard?>(null) }
    var q by rememberSaveable { mutableStateOf("") }
    var project by rememberSaveable { mutableStateOf("") }
    var progress by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("") }

    if (creating) {
        BackHandler { creating = false }
        NewListScreen(graph, api, onClose = { creating = false; load.reload() })
        return
    }

    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Calling", subtitle = "One lead at a time, with every result saved", onBack = nav.back)
            val all = load.data["lists"].a.map { it.toCard() }
            val lists = DialerLogic.filterLists(all, q, project, progress, sort)
            Box(Modifier.weight(1f)) {
                LazyColumn(contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Box(Modifier.padding(horizontal = 16.dp)) {
                            PageBand("Calling lists", subtitle = "Cold-calling files shared out to the team", icon = CrmIcons.Phone, iconTone = Tone.Ok,
                                actions = if (session.can("lead.import")) ({ CrmButton("New list", { creating = true }, icon = CrmIcons.Upload, size = ButtonSize.Sm) }) else null)
                        }
                    }
                    if (load.data == null) {
                        item { if (load.error != null) ErrorState(load.error, load.reload) else SkeletonCards(3, Modifier.padding(16.dp)) }
                    } else if (all.isEmpty()) {
                        item { EmptyState(CrmIcons.Phone, "No calling lists yet", "Start calling works through your assigned leads. Create a list to work a cold-calling file.", t = Tone.Ok) }
                    } else {
                        item { Box(Modifier.padding(horizontal = 16.dp)) { SearchField(q, { q = it }, "Search lists") } }
                        item {
                            ChipRow {
                                FilterPill("Project", project, all.mapNotNull { it.project }.distinct().sorted().map { it to it }, { project = it })
                                FilterPill("Progress", progress, listOf("open" to "Calls remaining", "done" to "Finished"), { progress = it })
                                FilterPill("Sort", sort, listOf("" to "Newest first", "left" to "Most calls left", "interested" to "Most interested"), { sort = it }, clearable = false)
                            }
                        }
                        item { ShownLine(lists.size, all.size, "lists", listOf(q, project, progress).count { it.isNotEmpty() }) { q = ""; project = ""; progress = "" } }
                        if (lists.isEmpty()) item { EmptyState(CrmIcons.Search, "No lists match", "Change or reset the filters.") }
                        items(lists, key = { it.id }) { l ->
                            ListCardView(l, session, onCall = { active = l.id }, onShare = { sharing = l }, onResplit = { resplit = l }, onDelete = { deleting = l })
                        }
                    }
                }
                BigButton("Start calling", { active = 0L }, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp), icon = CrmIcons.Phone)
            }
        }
    }
    sharing?.let { l -> SharingSheet(graph, api, l, onClose = { sharing = null; load.reload() }) }
    resplit?.let { l -> ResplitSheet(graph, api, l, onClose = { resplit = null; load.reload() }) }
    deleting?.let { l -> DeleteListSheet(graph, api, l, onClose = { deleting = null; load.reload() }) }
}

@Composable
private fun ListCardView(l: DialerLogic.ListCard, session: Session, onCall: () -> Unit, onShare: () -> Unit, onResplit: () -> Unit, onDelete: () -> Unit) {
    CrmCard(Modifier.padding(horizontal = 16.dp), tone = if (l.finished) Tone.Ok else Tone.Brand, onClick = onCall) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(l.name, style = CrmText.rowTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (l.kind != null && l.kind != "Database") Pill(if (l.kind == "CP") "CP list" else l.kind, Tone.Violet)
                    if (l.rolling) Pill(if (l.paused) "Paused" else "Rolling", if (l.paused) Tone.Warn else Tone.Teal)
                    if (l.finished) Pill("Finished", Tone.Ok)
                }
            }
            Text("${l.project ?: "No project"} · ${l.all} contacts${if (l.waiting > 0) " · ${l.waiting} waiting to go out" else ""}", style = CrmText.hint, color = Crm.colors.muted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProgressBar(l.percent / 100f, Modifier.weight(1f), if (l.finished) Tone.Ok else Tone.Brand)
                Spacer(Modifier.width(8.dp))
                Text("${l.percent}%", style = CrmText.label, color = Crm.colors.ink)
            }
            Text("${l.worked} worked · ${l.interested} interested", style = CrmText.hint, color = Crm.colors.body)
            // Wraps to a second line on a narrow phone, so "Delete list" is never pushed off the card.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Call this list", onCall, variant = ButtonVariant.Primary, size = ButtonSize.Sm, icon = CrmIcons.Phone)
                if (session.can("lead.reassign")) {
                    CrmButton("Sharing", onShare, size = ButtonSize.Sm, icon = CrmIcons.Users)
                    CrmButton("Re-split", onResplit, size = ButtonSize.Sm, icon = CrmIcons.Shuffle)
                }
                if (session.user.role == "admin") CrmButton("Delete list", onDelete, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.Trash2)
            }
        }
    }
}

/**
 * Downloads the rejected rows CSV with the session (the cookie stays in the app's jar) and asks where to keep it with
 * the system "Save as" picker. "Saved" shows only after the file was actually written.
 */
@Composable
private fun RejectedDownload(graph: AppGraph, api: OpsApi, listId: Long, label: String) {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri: Uri? ->
        val b = pending
        if (uri != null && b != null) {
            runCatching { OpsFiles.writeTo(context, uri, b) }
                .onSuccess { scope.launch { snackbar.showSnackbar("Saved") } }
                .onFailure { scope.launch { snackbar.showSnackbar("The file could not be saved there. Try another place.") } }
        }
        pending = null
    }
    CrmButton(label, {
        scope.launch {
            runCatching { api.bytes("/dialer/lists/$listId/rejected.csv") }
                .onSuccess { bytes -> pending = bytes; saveAs.launch("rejected-list-$listId.csv") }
                .onFailure { snackbar.showSnackbar(it.message ?: "The download failed.") }
        }
    }, variant = ButtonVariant.Soft, size = ButtonSize.Sm, icon = CrmIcons.Download)
}

// ---------------- New calling list ----------------

@Composable
private fun NewListScreen(graph: AppGraph, api: OpsApi, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val people = rememberLoad(graph, "/directory")
    val projects = rememberLoad(graph, "/projects")
    val runner = rememberRunner()
    var name by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("Database") }
    var projectId by rememberSaveable { mutableStateOf("") }
    var consent by rememberSaveable { mutableStateOf("") }
    var idle by rememberSaveable { mutableStateOf("0") }
    var share by rememberSaveable { mutableStateOf("rolling") }
    var batch by rememberSaveable { mutableStateOf("50") }
    var below by rememberSaveable { mutableStateOf("10") }
    var refill by rememberSaveable { mutableStateOf("25") }
    var fileName by remember { mutableStateOf<String?>(null) }
    var fileError by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    var raw by remember { mutableStateOf<List<Map<String, String>>>(emptyList()) }
    val map = remember { mutableStateMapOf<String, String>() }
    val agents = remember { mutableStateMapOf<Long, String>() } // id -> typed count ("" = equal share)
    var report by remember { mutableStateOf<JsonElement?>(null) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val fname = OpsFiles.displayName(context, uri)
        fileName = fname; fileError = null; reading = true
        scope.launch {
            val parsed = runCatching {
                val bytes = OpsFiles.readAll(context, uri) ?: error("The file could not be read.")
                if (fname.endsWith(".xlsx", ignoreCase = true)) {
                    api.upload("/leads/parse-xlsx", bytes)["rows"].a.map { r -> r.o.mapValues { (_, v) -> (v as? JsonPrimitive)?.content.orEmpty() } }
                } else DialerLogic.parseCsv(String(bytes, Charsets.UTF_8))
            }
            reading = false
            parsed.onSuccess { rows ->
                if (rows.isEmpty()) { raw = emptyList(); fileError = "The file has no rows under its header line." }
                else { raw = rows; map.clear(); map.putAll(DialerLogic.guessColumns(rows.first().keys.toList())) }
            }.onFailure { raw = emptyList(); fileError = it.message ?: "The file could not be read." }
        }
    }

    val columns = raw.firstOrNull()?.keys?.toList().orEmpty()
    val rows = DialerLogic.mapRows(raw, map)
    val prev = DialerLogic.preview(rows)
    val rolling = share == "rolling"
    val rollOk = !rolling || ((batch.toIntOrNull() ?: 0) >= 1 && (refill.toIntOrNull() ?: 0) >= 1)
    val callers = callers(people.data)
    val typed = agents.values.sumOf { it.toIntOrNull() ?: 0 }

    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("New calling list", onBack = onClose)
            val r = report
            if (r != null) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SuccessNote("List ready")
                    CrmCard {
                        Column {
                            InfoRow("Shared out now", "${r.i("added")} contacts")
                            if (r.b("rolling") || r["rolling"] is JsonObject) InfoRow("Waiting", "${r.i("waiting")} handed out automatically as people work through theirs")
                            InfoRow("Repeats removed", r.i("repeated_in_file").toString())
                            InfoRow("Already in the CRM", "${r.i("already_in_crm")} (owner kept, a new enquiry added to their lead)")
                            InfoRow("Invalid numbers removed", r.i("invalid").toString())
                        }
                    }
                    if (r.i("rejected") > 0) RejectedDownload(graph, api, r.l("id") ?: 0, "Download the ${r.i("rejected")} rows that were not added")
                    val per = r["per_agent"].o
                    if (per.isNotEmpty()) CrmCard(padding = PaddingValues(0.dp)) {
                        Column {
                            per.entries.forEachIndexed { idx, (id, n) ->
                                if (idx > 0) Hairline()
                                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                    Text(callers.firstOrNull { it.first.toString() == id }?.second ?: "Someone", style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                                    Text((n as? JsonPrimitive)?.content.orEmpty(), style = CrmText.rowTitle, color = Crm.colors.ink)
                                }
                            }
                        }
                    }
                }
                Box(Modifier.background(Crm.colors.surface).navigationBarsPadding().padding(16.dp)) { BigButton("Done", onClose) }
                return@Column
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                CrmTextField(name, { name = it }, label = "List name", placeholder = "e.g. Property expo contacts")
                Text("Type of list", style = CrmText.label, color = Crm.colors.ink)
                Segmented(DialerLogic.KINDS.map { SegmentOption(it.first, it.second) }, kind, { kind = it })
                SelectBox("Project", projectId, listOf("" to "No project") + projects.data["projects"].a.map { (it.l("id")?.toString().orEmpty()) to it.s("name").orEmpty() }, { projectId = it })

                CrmCard(tone = Tone.Brand) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("File", style = CrmText.cardTitle, color = Crm.colors.ink)
                        Text("Excel or CSV, up to 20,000 rows. Repeats and invalid numbers are removed and listed for download.", style = CrmText.hint, color = Crm.colors.muted)
                        CrmButton(fileName ?: "Choose Excel or CSV file", {
                            pick.launch(arrayOf("text/csv", "text/comma-separated-values", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/octet-stream", "text/plain"))
                        }, Modifier.fillMaxWidth(), ButtonVariant.Soft, icon = CrmIcons.Upload, loading = reading)
                        fileError?.let { ErrorNote(it) }
                    }
                }

                if (raw.isNotEmpty()) {
                    CrmCard {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Match the columns", style = CrmText.cardTitle, color = Crm.colors.ink)
                            Text("${raw.size} rows found. Pick which column holds each detail. Only Phone is needed.", style = CrmText.hint, color = Crm.colors.muted)
                            DialerLogic.LIST_FIELDS.forEach { f ->
                                SelectBox(f.label + if (f.required) " *" else "", map[f.key].orEmpty(),
                                    listOf("" to if (f.required) "Choose a column" else "Not in this file") + columns.map { it to it },
                                    { v -> if (v.isEmpty()) map.remove(f.key) else map[f.key] = v })
                            }
                            if (map["phone"].isNullOrEmpty()) ErrorNote("Choose the column that holds the phone numbers.")
                            else {
                                val shownFields = DialerLogic.LIST_FIELDS.filter { !map[it.key].isNullOrEmpty() }
                                rows.take(5).forEach { row ->
                                    Hairline()
                                    Text(
                                        shownFields.joinToString(" · ") { row[it.key]?.ifEmpty { "—" } ?: "—" },
                                        style = CrmText.hint,
                                        color = if (DialerLogic.looksValid(row["phone"].orEmpty())) Crm.colors.body else Crm.colors.danger,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    "First 5 rows shown. About ${prev.invalid} invalid number${if (prev.invalid == 1) "" else "s"} and ${prev.repeats} repeat${if (prev.repeats == 1) "" else "s"} in the file. Numbers already in the CRM keep their owner and get a new enquiry note.",
                                    style = CrmText.hint, color = Crm.colors.muted,
                                )
                            }
                        }
                    }
                }

                CrmCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("How to share the numbers", style = CrmText.cardTitle, color = Crm.colors.ink)
                        Segmented(listOf(SegmentOption("rolling", "Rolling (recommended)"), SegmentOption("all", "All at once")), share, { share = it })
                        if (rolling) {
                            Text("Everyone starts with a batch and gets more as they work through it, so fast callers never wait and nobody sits on a pile.", style = CrmText.hint, color = Crm.colors.muted)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                NumberBox("Numbers each person starts with", batch, { batch = it }, Modifier.weight(1f))
                                NumberBox("Top-up size", refill, { refill = it }, Modifier.weight(1f))
                            }
                            NumberBox("Top up when untouched numbers fall below", below, { below = it })
                        } else {
                            Text("Every number is shared out now, by the counts you type or equally.", style = CrmText.hint, color = Crm.colors.muted)
                        }
                        SelectBox("If someone stops working the list", idle, DialerLogic.IDLE_NEW, { idle = it })
                    }
                }

                CrmCard(padding = PaddingValues(0.dp)) {
                    Column {
                        Column(Modifier.padding(16.dp)) {
                            Text("Who gets these numbers", style = CrmText.cardTitle, color = Crm.colors.ink)
                            Text(if (rolling) "Tick the people working this list. You can add or take people off later." else "Type how many each person gets, or leave it empty. Anything beyond the counts is shared equally.", style = CrmText.hint, color = Crm.colors.muted)
                        }
                        if (people.data == null) InlineLoader("Loading people")
                        callers.forEach { (id, n) ->
                            Hairline()
                            Row(Modifier.padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                CheckRow(n, id in agents, { on -> if (on) agents[id] = "" else agents.remove(id) }, Modifier.weight(1f))
                                if (!rolling && id in agents) NumberBox("Equal share", agents[id].orEmpty(), { agents[id] = it }, Modifier.width(120.dp))
                            }
                        }
                        if (rows.isNotEmpty() && agents.isNotEmpty()) {
                            Text(DialerLogic.shareLine(rows.size, agents.size, rolling, batch.toIntOrNull() ?: 0, typed), style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
                        }
                    }
                }
                CrmTextField(consent, { consent = it }, label = "WhatsApp consent source (optional)", supporting = "Fill this in only if these people agreed to WhatsApp messages.")
            }
            Column(Modifier.fillMaxWidth().background(Crm.colors.surface).navigationBarsPadding()) {
                Hairline()
                Box(Modifier.padding(16.dp)) {
                    BigButton("Create list", {
                        // consent_source and counts are `.optional()` on the server: left out (not null) when unused.
                        val body = jObjOmit(
                            "name" to jStr(name.trim()), "kind" to jStr(kind),
                            "project_id" to (projectId.toLongOrNull()?.let { jNum(it) } ?: JsonNull),
                            "agent_ids" to jArr(agents.keys.map { jNum(it) }),
                            "rows" to jArr(rows.map { r -> JsonObject(r.mapValues { JsonPrimitive(it.value) }) }),
                            "consent_source" to consent.trim().takeIf { it.isNotEmpty() }?.let { jStr(it) },
                            "counts" to (if (!rolling) JsonObject(agents.filter { (it.value.toIntOrNull() ?: 0) > 0 }.map { (k, v) -> k.toString() to jNum(v.toInt()) }.toMap()) else null),
                            "rolling" to (if (rolling) jObj("batch_size" to jNum(batch.toIntOrNull() ?: 0), "refill_below" to jNum(maxOf(1, below.toIntOrNull() ?: 1)), "refill_size" to jNum(refill.toIntOrNull() ?: 0)) else JsonNull),
                            "idle_hours" to jNum(idle.toInt()),
                        )
                        var answer: JsonElement? = null
                        runner.run(null, { answer = api.post("/dialer/lists", body) }) { report = answer }
                    }, enabled = rows.isNotEmpty() && agents.isNotEmpty() && name.trim().length >= 2 && rollOk, loading = runner.busy, icon = CrmIcons.Check)
                }
            }
        }
    }
}

@Composable
private fun NumberBox(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    CrmTextField(value, { onChange(it.filter(Char::isDigit).take(6)) }, modifier, label = label, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

// ---------------- Sharing ----------------

@Composable
private fun SharingSheet(graph: AppGraph, api: OpsApi, list: DialerLogic.ListCard, onClose: () -> Unit) {
    val load = rememberLoad(graph, "/dialer/lists/${list.id}/setup")
    val people = rememberLoad(graph, "/directory")
    val runner = rememberRunner()
    var form by remember { mutableStateOf<Map<String, String>?>(null) }
    var adding by remember { mutableStateOf("") }
    LaunchedEffect(load.data) {
        val l = load.data["list"]
        if (load.data != null && form == null) form = mapOf(
            "rolling" to l.b("rolling").toString(), "paused" to l.b("paused").toString(), "idle" to (l.l("idle_hours") ?: 0).toString(),
            "batch" to (l.l("batch_size") ?: 50).toString(), "below" to (l.l("refill_below") ?: 10).toString(), "refill" to (l.l("refill_size") ?: 25).toString(),
        )
    }
    CrmBottomSheet(onClose, title = "Sharing: ${list.name}", icon = CrmIcons.Users) {
        val f = form
        val data = load.data
        if (load.error != null) { ErrorNote(load.error); return@CrmBottomSheet }
        if (data == null || f == null) { InlineLoader("Loading list"); return@CrmBottomSheet }
        val rows = data["rows"]
        val members = data["members"].a
        val memberIds = members.mapNotNull { it.l("id") }.toSet()
        val addable = callers(people.data).filter { it.first !in memberIds }
        fun send(body: JsonObject, done: String) = runner.run(done, { api.patch("/dialer/lists/${list.id}", body) }) { load.reload() }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Shared out" to rows.i("assigned"), "Waiting" to rows.i("waiting"), "Already in CRM" to rows.i("existing"), "Rejected" to (rows.i("invalid") + rows.i("repeat"))).forEach { (k, v) ->
                    CrmCard(Modifier.weight(1f), padding = PaddingValues(10.dp)) {
                        Column { Text(v.toString(), style = CrmText.cardTitle, color = Crm.colors.ink); Text(k, style = CrmText.caption, color = Crm.colors.muted, maxLines = 2) }
                    }
                }
            }
            if (rows.i("invalid") + rows.i("repeat") + rows.i("existing") > 0) RejectedDownload(graph, api, list.id, "Download rows not added, with the reason")
            Text("How numbers go out", style = CrmText.cardTitle, color = Crm.colors.ink)
            val rollingOn = f["rolling"] == "true"
            val paused = f["paused"] == "true"
            SwitchRow("Rolling top-ups", rollingOn, { form = f + ("rolling" to it.toString()) })
            if (!rollingOn && data["list"].b("rolling") && rows.i("waiting") > 0) {
                Notice(if (paused) "The list is paused, so its ${rows.i("waiting")} waiting numbers stay waiting. Un-pausing shares them out."
                else "Saving with Rolling off shares the ${rows.i("waiting")} waiting numbers out now, equally among the people on this list.")
            }
            if (rollingOn) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberBox("Top-up size", f["refill"].orEmpty(), { form = f + ("refill" to it) }, Modifier.weight(1f))
                NumberBox("Top up when below", f["below"].orEmpty(), { form = f + ("below" to it) }, Modifier.weight(1f))
            }
            SwitchRow("Pause top-ups", paused, { form = f + ("paused" to it.toString()) }, line = "Numbers already given out stay")
            SelectBox("If someone stops working the list", f["idle"].orEmpty(), DialerLogic.IDLE_EDIT, { form = f + ("idle" to it) })
            CrmButton("Save settings", {
                send(jObj(
                    "rolling" to (if (rollingOn) jObj("batch_size" to jNum((f["batch"]?.toIntOrNull() ?: 1).coerceAtLeast(1)), "refill_below" to jNum(maxOf(1, f["below"]?.toIntOrNull() ?: 1)), "refill_size" to jNum((f["refill"]?.toIntOrNull() ?: 1).coerceAtLeast(1))) else JsonNull),
                    "paused" to JsonPrimitive(paused), "idle_hours" to jNum(f["idle"]?.toIntOrNull() ?: 0),
                ), "Saved")
            }, Modifier.fillMaxWidth(), ButtonVariant.Primary, loading = runner.busy)
            Hairline()
            Text("People on this list", style = CrmText.cardTitle, color = Crm.colors.ink)
            Text("Untouched: given out but not called yet. Taking someone off moves their untouched numbers to the others; numbers they already called stay with them.", style = CrmText.hint, color = Crm.colors.muted)
            members.forEach { m ->
                val on = m.b("active")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.s("name").orEmpty(), style = CrmText.rowTitle, color = if (on) Crm.colors.ink else Crm.colors.muted)
                        Text("${m.i("untouched")} untouched · ${m.i("worked")} worked${m.s("last_seen")?.let { " · seen ${OpsTime.ago(it)} ago" } ?: ""}", style = CrmText.hint, color = Crm.colors.muted)
                        if (m.s("account") != null && m.s("account") != "active") Pill("Switched off", Tone.Warn)
                    }
                    CrmButton(if (on) "Take off" else "Put back", {
                        send(jObj("members" to jArr(listOf(jObj("user_id" to jNum(m.l("id") ?: 0), "active" to JsonPrimitive(!on))))),
                            if (!on) "Added to the list" else "Taken off the list; their untouched numbers move to the others")
                    }, size = ButtonSize.Sm, loading = runner.busy)
                }
            }
            if (addable.isNotEmpty()) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectBox("Add a person", adding, listOf("" to "Add a person…") + addable.map { it.first.toString() to it.second }, { adding = it }, Modifier.weight(1f))
                    CrmButton("Add", {
                        val id = adding.toLongOrNull() ?: return@CrmButton
                        runner.run("Added to the list", { api.patch("/dialer/lists/${list.id}", jObj("members" to jArr(listOf(jObj("user_id" to jNum(id), "active" to JsonPrimitive(true)))))) }) { adding = ""; load.reload() }
                    }, enabled = adding.isNotEmpty(), variant = ButtonVariant.Primary, loading = runner.busy)
                }
            }
            Spacer(Modifier.padding(4.dp))
        }
    }
}

// ---------------- Re-split ----------------

@Composable
private fun ResplitSheet(graph: AppGraph, api: OpsApi, list: DialerLogic.ListCard, onClose: () -> Unit) {
    val load = rememberLoad(graph, "/dialer/lists/${list.id}/people")
    val people = rememberLoad(graph, "/directory")
    val runner = rememberRunner()
    var from by remember { mutableStateOf(setOf<Long>()) }
    var to by remember { mutableStateOf(setOf<Long>()) }
    var mode by remember { mutableStateOf("equal") }
    val counts = remember { mutableStateMapOf<Long, String>() }
    var result by remember { mutableStateOf<JsonElement?>(null) }
    CrmBottomSheet(onClose, title = if (result != null) "Numbers moved" else "Re-split: ${list.name}", icon = CrmIcons.Shuffle) {
        val r = result
        if (r != null) {
            Text("${r.i("moved")} uncalled numbers moved.${if (r.i("left") > 0) " ${r.i("left")} stayed where they were." else ""} Each person has been told once.", style = CrmText.body, color = Crm.colors.ink)
            SheetActions("Done", onClose)
            return@CrmBottomSheet
        }
        val data = load.data
        if (data == null) { if (load.error != null) ErrorNote(load.error) else InlineLoader("Loading people"); return@CrmBottomSheet }
        val holders = data["people"].a.map { Triple(it.l("id") ?: 0L, it.i("uncalled"), it.i("total")) to it.s("name").orEmpty() }
        val available = DialerLogic.available(holders.map { it.first }, from)
        val callers = callers(people.data)
        FormColumn {
            Text("Only numbers nobody has called yet are moved. Numbers already called stay with their caller.", style = CrmText.hint, color = Crm.colors.muted)
            Text("Take uncalled numbers from", style = CrmText.cardTitle, color = Crm.colors.ink)
            holders.forEach { (h, n) ->
                if (h.second > 0) CheckRow(n, h.first in from, { from = if (it) from + h.first else from - h.first }, line = "${h.second} uncalled of ${h.third}")
                else Text("$n · 0 uncalled of ${h.third}", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(vertical = 8.dp))
            }
            Text("Give them to", style = CrmText.cardTitle, color = Crm.colors.ink)
            Segmented(listOf(SegmentOption("equal", "Share equally"), SegmentOption("count", "By count")), mode, { mode = it })
            callers.forEach { (id, n) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CheckRow(n, id in to, { to = if (it) to + id else to - id }, Modifier.weight(1f))
                    if (mode == "count" && id in to) NumberBox("How many", counts[id].orEmpty(), { counts[id] = it }, Modifier.width(110.dp))
                }
            }
            Text("$available uncalled number${if (available == 1) "" else "s"} selected${if (mode == "equal" && to.isNotEmpty()) ", about ${(available + to.size - 1) / to.size} each" else ""}.", style = CrmText.body, color = Crm.colors.ink)
            SheetActions("Move numbers", {
                // counts is `.optional()` on the server: only sent for "count" mode, left out otherwise.
                val body = jObjOmit(
                    "from_ids" to jArr(from.map { jNum(it) }), "to_ids" to jArr(to.map { jNum(it) }), "mode" to jStr(mode),
                    "counts" to (if (mode == "count") JsonObject(to.associate { it.toString() to jNum(counts[it]?.toIntOrNull() ?: 0) }) else null),
                )
                var answer: JsonElement? = null
                runner.run(null, { answer = api.post("/dialer/lists/${list.id}/resplit", body) }) { result = answer }
            }, secondary = "Cancel", onSecondary = onClose, enabled = from.isNotEmpty() && to.isNotEmpty() && available > 0, loading = runner.busy)
        }
    }
}

// ---------------- Delete ----------------

@Composable
private fun DeleteListSheet(graph: AppGraph, api: OpsApi, list: DialerLogic.ListCard, onClose: () -> Unit) {
    val load = rememberLoad(graph, "/erase/call-lists/${list.id}")
    val runner = rememberRunner()
    var mode by remember { mutableStateOf("keep") }
    CrmBottomSheet(onClose, title = "Delete list: ${list.name}", icon = CrmIcons.Trash2, iconTone = Tone.Danger) {
        val data = load.data
        if (data == null) { if (load.error != null) ErrorNote(load.error) else InlineLoader("Loading list"); return@CrmBottomSheet }
        FormColumn {
            Text("${data.i("numbers")} numbers, ${data.i("uncalled")} not called yet.", style = CrmText.body, color = Crm.colors.ink)
            CheckRow("Keep all numbers as leads", mode == "keep", { if (it) mode = "keep" }, line = "Only the list goes.")
            CheckRow("Also move the ${data.i("uncalled")} uncalled numbers to Deleted leads", mode == "move_uncalled", { if (it) mode = "move_uncalled" },
                line = "They can be restored from Settings, Deleted leads. Called numbers stay.")
            Notice("Deleting the list cannot be undone. It is written to the audit log.")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CrmButton("Cancel", onClose, Modifier.weight(1f), size = ButtonSize.Lg)
                CrmButton("Delete list", { runner.run("List deleted", { api.post("/erase/call-lists/${list.id}", jObj("mode" to jStr(mode))) }, onClose) },
                    Modifier.weight(1.4f), ButtonVariant.Danger, ButtonSize.Lg, loading = runner.busy, haptic = true)
            }
        }
    }
}
