package com.archstone.connect.ui.leads

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FilterAltOff
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.QuickFilter
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.ui.calls.CallHost
import com.archstone.connect.ui.calls.CallTarget
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.cardShadow
import com.archstone.connect.ui.lead.ProjectPick
import com.archstone.connect.ui.lead.ShareSheet
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which sheet is open on the Leads page. */
private enum class Sheet { Filters, Add, Import, Assign, Share, Stage, Label, SaveView }

/**
 * The Leads page (web/src/pages/Leads.tsx), built for a phone: search and a Filters sheet with every web filter, quick
 * filter chips, stage and call-result pills with counts, saved views, long press to pick leads for bulk assign / stage /
 * label (sticky bar at the bottom, Undo where a change can be put back), Add lead, Import from Excel or CSV, and the
 * web's More menu (downloads, duplicates, auto distribute). Swipe right to call, left to WhatsApp.
 *
 * [onOpenInbox] opens the native WhatsApp chat of a lead when the phone's WhatsApp can't be used (masked number, opted
 * out, not installed). [onOpenDuplicates] / [onOpenCampaignLeads] go to those native pages.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LeadsScreen(
    vm: LeadsViewModel,
    preset: StateFlow<QuickFilter?>,
    consumePreset: () -> Unit,
    onOpenLead: (Long) -> Unit,
    onOpenInbox: (Long) -> Unit = {},
    onOpenDuplicates: () -> Unit = {},
    onOpenCampaignLeads: () -> Unit = {},
    /** A web filter query from Home's dashboard cards ("stage=Booked&owner=9"), applied once then cleared. */
    queryPreset: StateFlow<String?>? = null,
    consumeQueryPreset: () -> Unit = {},
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val pending by preset.collectAsStateWithLifecycle()
    val pendingQuery = queryPreset?.collectAsStateWithLifecycle()?.value
    val callUi by vm.calls.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val list = rememberLazyListState()
    val gates = vm.gates
    var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
    var filterKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pending) { pending?.let { vm.applyPreset(it); consumePreset() } }
    LaunchedEffect(pendingQuery) { pendingQuery?.let { vm.applyQuery(it); consumeQueryPreset() } }
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                is LeadsEvent.OpenLead -> onOpenLead(e.id)
                is LeadsEvent.Toast -> scope.launch {
                    val r = snackbar.showSnackbar(e.text, actionLabel = if (e.undo != null) "Undo" else null,
                        duration = if (e.undo != null) SnackbarDuration.Long else SnackbarDuration.Short)
                    if (r == SnackbarResult.ActionPerformed) e.undo?.invoke()
                }
            }
        }
    }
    BackHandler(enabled = ui.selecting) { vm.clearSelection() }

    val nearEnd by remember { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 6 } }
    LaunchedEffect(nearEnd, ui.leads.size) { if (nearEnd) vm.loadMore() }

    // Voice search: the phone's own speech screen (no microphone permission for this app); the first phrase heard goes into the search.
    val speak = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val heard = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (r.resultCode == android.app.Activity.RESULT_OK && heard.isNotEmpty()) vm.setQuery(heard)
    }
    val startVoice: () -> Unit = {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a name or number")
        try { speak.launch(intent) }
        catch (_: android.content.ActivityNotFoundException) { scope.launch { snackbar.showSnackbar("Voice search isn't available on this phone") } }
    }

    // WhatsApp: the phone's app when the number may be used, else the CRM's own chat with this lead.
    val whatsapp: (LeadSummary) -> Unit = { l ->
        val usable = Domain.dialable(l.phone, l.phoneMasked) && l.waOptedOutAt == null
        val opened = usable && runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Domain.whatsappUri(l.phone!!))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!opened) onOpenInbox(l.id)
    }
    val callLead: (LeadSummary) -> Unit = { l -> vm.calls.call(CallTarget(l.id, l.name, l.phone, l.phoneMasked, l.doNotContact)) }

    // Import: the system file picker, then the file's bytes (read off the main thread, 20 MB at most like the server).
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val picked = withContext(Dispatchers.IO) { readPicked(context, uri) }
            if (picked == null) vm.fileFailed("Could not read that file. Choose an Excel (.xlsx) or CSV file up to 20 MB.")
            else vm.readFile(picked.first, picked.second)
        }
    }
    val saveTemplate = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(ImportFile.TEMPLATE.toByteArray()) } != null }.getOrDefault(false)
            }
            snackbar.showSnackbar(if (ok) "Template saved" else "Could not save the template.")
        }
    }
    // Export (server gate lead.export): fetched with the app's own HTTP client, so the session cookie never leaves
    // the encrypted jar, then written only to the place the person picks with "Save as". The file holds every lead's
    // name and phone, so it never goes to the shared Downloads folder on its own.
    var exportBytes by remember { mutableStateOf<ByteArray?>(null) }
    val onExportPicked: (Uri?) -> Unit = { uri ->
        val bytes = exportBytes
        exportBytes = null
        if (uri != null && bytes != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null }.getOrDefault(false)
            }
            snackbar.showSnackbar(if (ok) "Saved" else "Could not save the file there. Try another place.")
        }
    }
    val saveXlsx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(XLSX_MIME), onExportPicked)
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv"), onExportPicked)
    val download: (Boolean) -> Unit = { xlsx ->
        val url = vm.exportUrl(xlsx)
        scope.launch {
            if (url == null) { snackbar.showSnackbar("Could not start the download."); return@launch }
            snackbar.showSnackbar("Preparing the file…")
            val result = withContext(Dispatchers.IO) { fetchExport(vm.http, url) }
            result.onSuccess { bytes ->
                exportBytes = bytes
                if (xlsx) saveXlsx.launch("archstone-leads.xlsx") else saveCsv.launch("archstone-leads.csv")
            }.onFailure { snackbar.showSnackbar(it.message ?: "The download failed. Check the internet and try again.") }
        }
    }

    PageBackground { Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (ui.selecting) SelectionHeader(ui, vm::selectAllOnPage, vm::clearSelection)
        else Header(
            ui, gates,
            onSort = { vm.set("sort", it) },
            onAdd = { vm.resetAdd(); sheet = Sheet.Add },
            onImport = { vm.resetImport(); sheet = Sheet.Import },
            onDownload = download,
            onDuplicates = onOpenDuplicates,
            onDistribute = vm::autoDistribute,
            onSaveView = { sheet = Sheet.SaveView },
        )
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SearchField(ui.query, vm::setQuery, "Name, phone, email or ID", Modifier.weight(1f))
            Spacer(Modifier.width(4.dp))
            IconAction(CrmIcons.Mic, "Search by voice", startVoice)
            IconAction(CrmIcons.SlidersHorizontal, "Filters", { filterKey = null; sheet = Sheet.Filters },
                t = if (ui.filters.activeCount > 0) Tone.Brand else null, badge = ui.filters.activeCount)
        }
        Notes(ui, gates, onCallers = { vm.set("flag", "callers") }, onCampaignLeads = onOpenCampaignLeads)
        StageTabs(ui) { vm.set("stage", it) }
        // "Shared" is an admin's chip only: while sharing is on, or while the list is narrowed to shared leads.
        val sharedChip = gates.admin && (ui.sharing || ui.filters.flag == "shared")
        if (!ui.firstRun) QuickChips(vm.quick, ui, vm.meId, vm::toggleQuick, onShared = if (sharedChip) ({ vm.set("flag", if (ui.filters.flag == "shared") "" else "shared") }) else null) { vm.set("disposition", it) }
        ActiveFilters(ui, onRemove = { k -> if (k == "date") vm.setFilters(ui.filters.copy(date = "", from = "", to = "")) else vm.set(k, "") },
            onOpen = { k -> filterKey = k; sheet = Sheet.Filters }, onClear = vm::clearFilters)

        Box(Modifier.weight(1f)) {
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) {
                when {
                    ui.loading && ui.leads.isEmpty() -> SkeletonCards()
                    ui.error != null && ui.leads.isEmpty() -> ErrorState(ui.error!!, vm::refresh)
                    ui.leads.isEmpty() && ui.firstRun -> EmptyState(
                        CrmIcons.Building2, "No leads yet",
                        "Add your first lead" + if (gates.canImport) " or bring in a whole file of them." else ".",
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (gates.canAdd) CrmButton("Add lead", { vm.resetAdd(); sheet = Sheet.Add }, variant = ButtonVariant.Primary, icon = CrmIcons.Plus)
                            if (gates.canImport) CrmButton("Import", { vm.resetImport(); sheet = Sheet.Import }, icon = CrmIcons.Upload)
                        }
                    }
                    ui.leads.isEmpty() -> EmptyState(
                        if (ui.query.isNotBlank()) Icons.Outlined.SearchOff else Icons.Outlined.FilterAltOff,
                        if (ui.query.isNotBlank()) "No lead matches \"${ui.query.trim()}\"" else "No leads match",
                        "Try clearing a filter.",
                    ) {
                        if (ui.filters.active.isNotEmpty()) CrmButton("Clear filters", vm::clearFilters)
                    }
                    else -> LazyColumn(
                        state = list,
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = if (!ui.selecting) 96.dp else if (gates.admin && ui.sharing) 180.dp else 120.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(ui.leads, key = { it.id }) { lead ->
                            val picked = if (ui.selecting) lead.id in ui.selected else null
                            SwipeLead(
                                lead = lead,
                                // 3.0: rows glide into place when the list filters, sorts or refreshes.
                                modifier = Modifier.animateItem(),
                                enabled = !ui.selecting,
                                busy = callUi.checkingLeadId == lead.id,
                                onCall = { callLead(lead) },
                                onWhatsApp = { whatsapp(lead) },
                            ) {
                                LeadCard(
                                    lead,
                                    onClick = { if (ui.selecting) vm.toggleSelect(lead.id) else onOpenLead(lead.id) },
                                    live = ui.live[lead.id] ?: lead.live,
                                    labelColors = ui.labelColors,
                                    onLongClick = if (gates.canSelect) ({ haptics.performHapticFeedback(HapticFeedbackType.LongPress); vm.toggleSelect(lead.id) }) else null,
                                    selected = picked,
                                )
                            }
                        }
                        if (ui.loadingMore) item {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), color = Crm.colors.brand) }
                        } else if (ui.leads.size >= ui.total && ui.total > 20) item {
                            Text("That's all ${ui.total} leads.", style = CrmText.hint, color = Crm.colors.muted,
                                modifier = Modifier.fillMaxWidth().padding(16.dp), textAlign = TextAlign.Center)
                        }
                        if (gates.dialerOn && (ui.campaignHidden ?: 0) > 0 && ui.leads.size >= ui.total) item(key = "campaign-note") { CampaignNote(ui.campaignHidden ?: 0, onOpenCampaignLeads) }
                    }
                }
            }
            if (ui.selecting) BulkBar(
                ui, gates,
                onAssign = { sheet = Sheet.Assign },
                onShare = if (gates.admin && ui.sharing) ({ vm.loadShareOptions(); sheet = Sheet.Share }) else null,
                onStage = { sheet = Sheet.Stage },
                onLabel = { sheet = Sheet.Label },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    } }
    LaunchedEffect(ui.error, ui.leads.isNotEmpty()) {
        if (ui.error != null && ui.leads.isNotEmpty()) scope.launch { snackbar.showSnackbar(ui.error!!) }
    }

    val close = { sheet = null }
    when (sheet) {
        Sheet.Filters -> FilterSheet(
            current = ui.filters,
            choices = FilterChoices(
                projects = ui.projects,
                people = listOf(FilterOption("none", "Unassigned", ui.unassigned)) + ui.people.map { FilterOption(it.id.toString(), it.name) },
                labels = ui.labels, actions = ui.actions, campaigns = ui.campaigns, saved = ui.saved,
            ),
            onCampaignDraft = vm::loadCampaigns,
            onApply = { vm.setFilters(it); close() },
            onApplySaved = { vm.applySaved(it); close() },
            onDeleteSaved = vm::deleteSaved,
            onSaveView = { sheet = Sheet.SaveView },
            onDismiss = close,
            initialKey = filterKey,
        )
        Sheet.Add -> AddLeadSheet(ui.projects, ui.add, onSave = { vm.addLead(it, onDone = close) }, onDismiss = close)
        Sheet.Import -> ImportSheet(
            ui.import,
            onPick = { pickFile.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/octet-stream")) },
            onTemplate = { saveTemplate.launch("archstone-leads-template.csv") },
            onImport = vm::importRows,
            onDismiss = close,
        )
        Sheet.Assign -> AssignSheet(ui.selected.size, ui.people, ui.busy,
            onAssign = { vm.assign(it); close() }, onAssignToMe = { vm.assignToMe(); close() }, onDismiss = close)
        Sheet.Share -> ShareSheet(
            title = "Share ${ui.selected.size} ${if (ui.selected.size == 1) "lead" else "leads"}", subtitle = "Everyone chosen gets every lead",
            leads = ui.selected.size, adding = false, free = ui.shareOptions?.maxPeople ?: 5, options = ui.shareOptions, error = ui.shareError, onRetry = vm::loadShareOptions,
            ownerId = null, projects = ui.projects.map { ProjectPick(it.id, it.name) }, busy = ui.busy, onDismiss = close,
        ) { onDuty, picks, main -> vm.share(onDuty, picks, main, onDone = close) }
        Sheet.Stage -> StageSheet(ui.selected.size, ui.stages, ui.busy, onMove = { s, r -> vm.bulkStage(s, r); close() }, onDismiss = close)
        Sheet.Label -> LabelSheet(ui.selected.size, ui.labels, ui.busy, onApply = { l, add -> vm.bulkLabel(l, add); close() }, onDismiss = close)
        Sheet.SaveView -> SaveViewSheet(onSave = { vm.saveView(it); close() }, onDismiss = close)
        null -> Unit
    }
    ui.skipped?.let { r -> SkippedSheet(r, vm::closeSkipped) }
    ui.reasonPrompt?.let { q -> ReasonSheet(q, ui.busy, onConfirm = vm::confirmReason, onDismiss = vm::cancelReason) }
    CallHost(vm.calls)
}

@Composable
private fun Header(
    ui: LeadsUi,
    gates: LeadsGates,
    onSort: (String) -> Unit,
    onAdd: () -> Unit,
    onImport: () -> Unit,
    onDownload: (Boolean) -> Unit,
    onDuplicates: () -> Unit,
    onDistribute: () -> Unit,
    onSaveView: () -> Unit,
) {
    var sortOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    val sortLabel = LeadOptions.SORTS.firstOrNull { it.value == ui.filters.sort }?.label ?: LeadOptions.SORTS.first().label
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Leads", style = CrmText.pageTitle, color = Crm.colors.ink)
            Text(
                if (ui.loading && ui.leads.isEmpty()) "Loading…" else "${ui.total} ${if (ui.total == 1) "enquiry" else "enquiries"} · ${sortLabel.lowercase()}",
                style = CrmText.hint, color = Crm.colors.muted,
            )
        }
        Box {
            IconAction(Icons.Outlined.SwapVert, "Sort", { sortOpen = true })
            DropdownMenu(sortOpen, onDismissRequest = { sortOpen = false }) {
                LeadOptions.SORTS.forEach { s ->
                    DropdownMenuItem(
                        text = { Text(s.label) },
                        onClick = { sortOpen = false; onSort(s.value) },
                        leadingIcon = { if (s.value == ui.filters.sort) Icon(Icons.Outlined.Check, null) else Spacer(Modifier.size(24.dp)) },
                    )
                }
            }
        }
        Box {
            IconAction(CrmIcons.Ellipsis, "More lead actions", { moreOpen = true })
            DropdownMenu(moreOpen, onDismissRequest = { moreOpen = false }) {
                if (gates.canImport) DropdownMenuItem(text = { Text("Import from Excel or CSV") }, leadingIcon = { Icon(CrmIcons.Upload, null) }, onClick = { moreOpen = false; onImport() })
                if (gates.canExport) {
                    DropdownMenuItem(text = { Text("Download Excel") }, leadingIcon = { Icon(CrmIcons.Download, null) }, onClick = { moreOpen = false; onDownload(true) })
                    DropdownMenuItem(text = { Text("Download CSV") }, leadingIcon = { Icon(CrmIcons.Download, null) }, onClick = { moreOpen = false; onDownload(false) })
                }
                DropdownMenuItem(
                    text = { Text("Duplicates" + (ui.duplicateGroups?.takeIf { it > 0 }?.let { " ($it)" } ?: "")) },
                    leadingIcon = { Icon(CrmIcons.CopyCheck, null) }, onClick = { moreOpen = false; onDuplicates() },
                )
                if (gates.canReassign && ui.filters.owner == "none" && ui.total > 0) {
                    DropdownMenuItem(text = { Text("Auto distribute") }, leadingIcon = { Icon(CrmIcons.Shuffle, null) }, onClick = { moreOpen = false; onDistribute() })
                }
                if (ui.filters.active.isNotEmpty()) {
                    DropdownMenuItem(text = { Text("Save this view") }, leadingIcon = { Icon(CrmIcons.Pin, null) }, onClick = { moreOpen = false; onSaveView() })
                }
            }
        }
        if (gates.canAdd) CrmButton("Add lead", onAdd, Modifier.padding(start = 4.dp).heightIn(min = 48.dp), ButtonVariant.Primary, ButtonSize.Sm, icon = CrmIcons.Plus, haptic = true)
    }
}

/** While picking: how many, pick all on this page, and a close button (Back also stops picking). */
@Composable
private fun SelectionHeader(ui: LeadsUi, onAll: () -> Unit, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Icons.Outlined.Close, "Stop picking", onClose)
        Text("${ui.selected.size} selected", style = CrmText.pageTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
        CrmButton(if (ui.allOnPageSelected) "Unselect all" else "Select all on page", onAll, variant = ButtonVariant.Soft)
    }
}

/**
 * One slim line over the list (web notes): leads several people called this week (managers) and numbers kept on Campaign
 * leads. The longer explanation of the second sits at the end of the list.
 */
@Composable
private fun Notes(ui: LeadsUi, gates: LeadsGates, onCallers: () -> Unit, onCampaignLeads: () -> Unit) {
    val callers = (ui.severalCallers ?: 0).takeIf { gates.canReassign && ui.filters.flag != "callers" } ?: 0
    val hidden = (ui.campaignHidden ?: 0).takeIf { gates.dialerOn } ?: 0
    if (callers == 0 && hidden == 0) return
    ChipRow {
        if (callers > 0) NoteLink("$callers called by several people this week", CrmIcons.Users, Crm.colors.dangerInk, onCallers)
        if (hidden > 0) NoteLink("$hidden on Campaign leads", CrmIcons.ListChecks, Crm.colors.body, onCampaignLeads)
    }
}

/** A quiet line of text you can tap: an icon, the words and an arrow. 48dp tall to touch. */
@Composable
private fun NoteLink(text: String, icon: ImageVector, ink: Color, onClick: () -> Unit) {
    Row(
        Modifier.clip(CrmShape.chip).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(16.dp), tint = ink)
        Spacer(Modifier.width(6.dp))
        Text(text, style = CrmText.label, color = ink, maxLines = 1)
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = ink)
    }
}

/** The end of the list: where the numbers from CP lists and old databases are. */
@Composable
private fun CampaignNote(hidden: Int, onCampaignLeads: () -> Unit) {
    InfoNote(
        "$hidden number${if (hidden == 1) " from CP lists and old databases is" else "s from CP lists and old databases are"} on the Campaign leads page. " +
            "They show here once they are interested, book a visit or turn Hot.",
        CrmIcons.ListChecks, Modifier.padding(vertical = 4.dp), actionLabel = "Campaign leads", onAction = onCampaignLeads,
    )
}

/**
 * The second row of filters: the quick chips, then (after a thin divider) the call results with their counts (web second
 * CountTabs), only when some leads have a result. One row instead of two, so the first leads show sooner.
 */
@Composable
private fun QuickChips(quick: List<Quick>, ui: LeadsUi, me: Long, onToggle: (Quick) -> Unit, onShared: (() -> Unit)?, onResult: (String) -> Unit) {
    val results = LeadsRules.resultTabs(Domain.DISPOSITIONS, ui.resultCounts, ui.filters.disposition)
    ChipRow(Modifier.padding(vertical = 6.dp)) {
        quick.forEach { q ->
            val on = q.isOn(ui.filters, me)
            val count = when (q) {
                Quick.Unassigned -> ui.unassigned
                Quick.Callers -> ui.severalCallers ?: 0
                Quick.Duplicate -> ui.duplicateGroups ?: 0
                else -> 0
            }
            CrmChip(q.label, on, onClick = { onToggle(q) }, icon = if (on) Icons.Outlined.Check else quickIcon(q), count = count.takeIf { it > 0 })
        }
        if (onShared != null) {
            val on = ui.filters.flag == "shared"
            CrmChip("Shared", on, onClick = onShared, icon = if (on) Icons.Outlined.Check else CrmIcons.Users)
        }
        if (results.isNotEmpty()) {
            Box(Modifier.padding(horizontal = 4.dp).align(Alignment.CenterVertically).size(width = 1.dp, height = 24.dp).background(Crm.colors.muted.copy(alpha = 0.5f)))
            CrmChip("All call results", ui.filters.disposition.isEmpty(), onClick = { onResult("") })
            results.forEach { (d, n) -> CrmChip(d, ui.filters.disposition == d, onClick = { onResult(if (ui.filters.disposition == d) "" else d) }, count = n) }
        }
    }
}

private fun quickIcon(q: Quick) = when (q) {
    Quick.Mine -> CrmIcons.UserCheck; Quick.Hot -> CrmIcons.Flame; Quick.Overdue -> CrmIcons.AlarmClock; Quick.NewToday -> CrmIcons.Sparkles
    Quick.Unassigned -> CrmIcons.UserX; Quick.Unread -> CrmIcons.MessageCircle; Quick.Waiting -> CrmIcons.Hourglass
    Quick.Repeat -> CrmIcons.Repeat; Quick.Duplicate -> CrmIcons.CopyPlus; Quick.Callers -> CrmIcons.Users
}

@Composable
private fun StageTabs(ui: LeadsUi, onStage: (String) -> Unit) {
    if (!ui.loaded) return
    val tabs = LeadsRules.stageTabs(ui.stages, ui.stageCounts, ui.filters.stage)
    CrmTabs(
        tabs = tabs.map { (stage, n) -> TabItem(stage.ifEmpty { "All" }, n) },
        selected = tabs.indexOfFirst { it.first == ui.filters.stage }.coerceAtLeast(0),
        onSelect = { onStage(tabs[it].first) },
    )
}

/** What is narrowing the list, as removable chips; tap one to change it in the Filters sheet. */
@Composable
private fun ActiveFilters(ui: LeadsUi, onRemove: (String) -> Unit, onOpen: (String) -> Unit, onClear: () -> Unit) {
    val f = ui.filters
    val shown = buildList {
        if (f.date.isNotEmpty()) add(Triple("date", "Created", FilterText.created(f)))
        if (f.task.isNotEmpty()) add(Triple("task", "Task status", FilterText.tasks(f.task)))
        if (f.action.isNotEmpty()) add(Triple("action", "Action", f.action))
        if (f.disposition.isNotEmpty()) add(Triple("disposition", "Call result", f.disposition))
        if (f.source.isNotEmpty()) add(Triple("source", "Source", f.source))
        if (f.campaign.isNotEmpty()) add(Triple("campaign", "Campaign", f.campaign))
        if (f.adset.isNotEmpty()) add(Triple("adset", "Ad set", f.adset))
        if (f.ad.isNotEmpty()) add(Triple("ad", "Ad", f.ad))
        if (f.temperature.isNotEmpty() && f.temperature != "Hot") add(Triple("temperature", "Score", f.temperature))
        if (f.project.isNotEmpty()) add(Triple("project", "Project", ui.projects.firstOrNull { it.id.toString() == f.project }?.name ?: f.project))
        if (f.owner.isNotEmpty() && f.owner != "none") ui.people.firstOrNull { it.id.toString() == f.owner }?.let { add(Triple("owner", "Assigned to", it.name)) }
        if (f.label.isNotEmpty()) add(Triple("label", "Label", f.label))
        if (f.budget.isNotEmpty()) add(Triple("budget", "Budget", FilterText.pick(LeadOptions.BUDGETS, f.budget)))
        if (f.budgetMax.isNotEmpty()) add(Triple("budget_max", "Max budget", FilterText.budgetMax(f.budgetMax)))
        if (f.configuration.isNotEmpty()) add(Triple("configuration", "Home type", f.configuration))
    }
    if (shown.isEmpty()) return
    ChipRow(Modifier.padding(bottom = 6.dp)) {
        shown.forEach { (key, title, value) -> CrmChip("$title: $value", true, onClick = { onOpen(keyToSheet(key)) }, onRemove = { onRemove(key) }) }
        CrmChip("Clear all", false, onClick = onClear, icon = Icons.Outlined.FilterAltOff)
    }
}

private fun keyToSheet(key: String) = when (key) {
    "date" -> "Created"; "task" -> "Task"; "action" -> "Action"; "disposition" -> "Result"; "source" -> "Source"; "campaign" -> "Campaign"; "adset" -> "Adset"
    "ad" -> "Ad"; "temperature" -> "Score"; "project" -> "Project"; "owner" -> "Owner"; "label" -> "Label"; "budget" -> "Budget"
    "budget_max" -> "BudgetMax"; "configuration" -> "HomeType"; else -> ""
}

/** The sticky bar while picking leads: in thumb reach, one tap per bulk action. */
@Composable
private fun BulkBar(ui: LeadsUi, gates: LeadsGates, onAssign: () -> Unit, onShare: (() -> Unit)?, onStage: () -> Unit, onLabel: () -> Unit, modifier: Modifier = Modifier) {
    val c = Crm.colors
    Column(
        modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp).cardShadow(CrmShape.card, raised = true).clip(CrmShape.card)
            .background(c.surface).heightIn(min = 64.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // An admin who can share gets two rows: four buttons do not fit one row on a small phone.
        if (onShare != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (gates.canReassign) CrmButton("Assign", onAssign, Modifier.weight(1f), ButtonVariant.Primary, icon = CrmIcons.UserCheck, loading = ui.busy, haptic = true)
            CrmButton("Share with", onShare, Modifier.weight(1f), ButtonVariant.Primary, icon = CrmIcons.Users, enabled = !ui.busy, haptic = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onShare == null && gates.canReassign) CrmButton("Assign", onAssign, Modifier.weight(1f), ButtonVariant.Primary, icon = CrmIcons.UserCheck, loading = ui.busy, haptic = true)
            CrmButton("Stage", onStage, Modifier.weight(1f), ButtonVariant.Soft, icon = CrmIcons.ArrowRightLeft, enabled = !ui.busy)
            CrmButton("Label", onLabel, Modifier.weight(1f), ButtonVariant.Soft, icon = CrmIcons.Tag, enabled = !ui.busy)
        }
    }
}

/** Swipe right to call, left to WhatsApp. The card springs back; nothing is removed. Off while picking. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeLead(lead: LeadSummary, enabled: Boolean, busy: Boolean, onCall: () -> Unit, onWhatsApp: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val canCall = enabled && Domain.dialable(lead.phone, lead.phoneMasked) && !lead.doNotContact
    val canWa = enabled && !lead.doNotContact
    val state = rememberSwipeToDismissBoxState()
    val scope = rememberCoroutineScope()
    SwipeToDismissBox(
        state = state,
        modifier = modifier,
        onDismiss = { v ->
            when (v) {
                SwipeToDismissBoxValue.StartToEnd -> if (canCall && !busy) onCall()
                SwipeToDismissBoxValue.EndToStart -> if (canWa) onWhatsApp()
                SwipeToDismissBoxValue.Settled -> Unit
            }
            scope.launch { state.reset() }
        },
        enableDismissFromStartToEnd = canCall,
        enableDismissFromEndToStart = canWa,
        gesturesEnabled = enabled,
        backgroundContent = {
            val dir = state.dismissDirection
            val c = Crm.colors
            val bg = when (dir) { SwipeToDismissBoxValue.StartToEnd -> c.brand; SwipeToDismissBoxValue.EndToStart -> c.wa; else -> c.bg }
            val fg = when (dir) { SwipeToDismissBoxValue.StartToEnd -> c.onBrand; SwipeToDismissBoxValue.EndToStart -> androidx.compose.ui.graphics.Color.White; else -> c.muted }
            val label = when (dir) { SwipeToDismissBoxValue.StartToEnd -> "Call"; SwipeToDismissBoxValue.EndToStart -> "WhatsApp"; else -> "" }
            Row(
                Modifier.fillMaxSize().clip(CrmShape.card).background(bg).padding(horizontal = 24.dp),
                horizontalArrangement = if (dir == SwipeToDismissBoxValue.EndToStart) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (label.isNotEmpty()) {
                    Icon(if (dir == SwipeToDismissBoxValue.StartToEnd) Icons.Outlined.Call else Icons.AutoMirrored.Outlined.Chat, null, tint = fg)
                    Spacer(Modifier.width(8.dp))
                    Text(label, color = fg, style = CrmText.button)
                }
            }
        },
    ) { content() }
}

/** A picked file's name and bytes, or null when it can't be read or is over 20 MB (the server's limit). */
private fun readPicked(context: Context, uri: Uri): Pair<String, ByteArray>? = runCatching {
    val r = context.contentResolver
    var name = "leads.csv"
    var size = -1L
    r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            c.getString(0)?.let { name = it }
            if (!c.isNull(1)) size = c.getLong(1)
        }
    }
    if (size > MAX_FILE) return null
    val bytes = r.openInputStream(uri)?.use { it.readBytes() } ?: return null
    if (bytes.size > MAX_FILE) null else name to bytes
}.getOrNull()

private const val MAX_FILE = 20L * 1024 * 1024

private const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

/** The web's Download Excel / CSV, fetched in the app with this session (the CRM answers 403 without lead.export). */
private fun fetchExport(http: okhttp3.OkHttpClient, url: String): Result<ByteArray> = runCatching {
    http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { res ->
        when {
            res.code == 403 -> error("You don't have permission to download leads.")
            !res.isSuccessful -> error("The download failed (HTTP ${res.code}).")
            else -> res.body?.bytes() ?: error("The download was empty.")
        }
    }
}
