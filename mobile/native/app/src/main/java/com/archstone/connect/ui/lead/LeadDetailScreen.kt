package com.archstone.connect.ui.lead

import com.archstone.connect.ui.design.nowInstant
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Assignment
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhoneForwarded
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.AlarmAdd
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.outlined.Check
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.LeadDetail
import com.archstone.connect.data.LeadTask
import com.archstone.connect.data.TimelineItem
import com.archstone.connect.data.profileFields
import com.archstone.connect.ui.calls.CallHost
import com.archstone.connect.ui.design.ActionTile
import com.archstone.connect.ui.design.ConfirmDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.InfoRow
import com.archstone.connect.ui.design.LiveBanner
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.CrmUnderlineTabs
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.TabItem
import androidx.compose.foundation.layout.navigationBarsPadding
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.WinCelebration
import com.archstone.connect.ui.design.StageChip
import com.archstone.connect.ui.design.TagRow
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.theme.Crm
import java.time.Instant

private enum class Sheet {
    None, Note, Stage, Temperature, FollowUp, Team, Duplicates, Labels,
    Actions, Edit, Script, Handoff, Assign, Book, Cost, Kyc, Upload, ManagerNote, Erase,
}

/**
 * The lead page (web LeadDetail.tsx), fully native. Navigation outside this screen goes through callbacks the shell
 * wires; a null callback hides that control (nothing opens a web page).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LeadDetailScreen(
    vm: LeadDetailViewModel,
    onBack: () -> Unit,
    onOpenLead: (Long) -> Unit,
    /** Opened from the + sheet or a "Call now" alert: "call" starts the call check, "followup" opens that sheet. */
    open: String = "",
    onOpened: () -> Unit = {},
    /** Book a site visit for this lead (null when Site visits are off for this person). */
    onBookVisit: (() -> Unit)? = null,
    /** The CRM's WhatsApp inbox for this lead (native chat); used when the phone's WhatsApp can't be used. */
    onOpenInbox: ((Long) -> Unit)? = null,
    /** The native Duplicates page, focused on this lead. */
    onOpenDuplicates: ((Long) -> Unit)? = null,
    /** The AI assistant, asked this question (web openAssistant('What should I say to this customer next?')). */
    onAskAi: ((String) -> Unit)? = null,
    /** The native Cost sheet screen for this lead, unit and discount % (web /leads/:id/cost-sheet?unit=&discount=). */
    onOpenCostSheet: ((leadId: Long, unitId: Long, discount: Double) -> Unit)? = null,
    /** The lead's active booking (web "View booking"). */
    onOpenBooking: ((Long) -> Unit)? = null,
    /** A project's page (Matching homes rows). */
    onOpenProject: ((Long) -> Unit)? = null,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val callUi by vm.calls.state.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val context = LocalContext.current
    var sheet by rememberSaveable { mutableStateOf(Sheet.None) }
    var tab by rememberSaveable { mutableStateOf(0) }
    var historyQ by rememberSaveable { mutableStateOf("") }
    var historyKind by rememberSaveable { mutableStateOf("") }
    val historyNow = nowInstant()
    var uploadType by rememberSaveable { mutableStateOf(LeadRules.DOCUMENT_TYPES.first()) }
    var deleting by remember { mutableStateOf<LeadDocument?>(null) }
    val scope = rememberCoroutineScope()
    val showMsg: (String) -> Unit = { m -> scope.launch { snackbar.showSnackbar(m) } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.uploadDocument(context.contentResolver, uri, uploadType)
    }

    // Presence follows the screen: on screen = viewing (every 20 s), off screen = leave (unless on a call).
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> vm.setVisible(true)
                Lifecycle.Event.ON_STOP -> vm.setVisible(false)
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs); vm.setVisible(false) }
    }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    var winName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(vm) { vm.wins.collect { winName = it } }

    val d = ui.detail
    val lead = d?.lead
    val x = ui.extras
    val viewOnly = vm.session.viewOnly
    val canDial = lead != null && Domain.dialable(lead.phone, lead.phoneMasked) && !lead.doNotContact
    val leader = vm.session.isManager
    val showDocs = LeadRules.showFiles(vm.session) || LeadRules.showKycNumbers(vm.session)

    // What the person came here to do, once the lead has loaded (only once per arrival).
    LaunchedEffect(open, lead != null) {
        if (open.isEmpty() || lead == null) return@LaunchedEffect
        when (open) {
            "call" -> if (canDial && !viewOnly) vm.startCall()
            "followup" -> if (!viewOnly) sheet = Sheet.FollowUp
        }
        onOpened()
    }

    fun openWhatsApp(l: com.archstone.connect.data.LeadFull) {
        val viaPhone = Domain.dialable(l.phone, l.phoneMasked) && l.waOptedOutAt == null &&
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Domain.whatsappUri(l.phone!!))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (!viaPhone) {
            if (onOpenInbox != null) onOpenInbox(l.id)
            else showMsg(if (l.waOptedOutAt != null) "This person opted out of WhatsApp. No messages can be sent." else "WhatsApp can't be opened on this phone.")
        }
    }

    fun pickAction(key: String) {
        val l = lead ?: return
        sheet = Sheet.None
        when (key) {
            "stage" -> sheet = Sheet.Stage
            "temperature" -> sheet = Sheet.Temperature
            "labels" -> sheet = Sheet.Labels
            "edit" -> { vm.loadProjects(); sheet = Sheet.Edit }
            "log" -> vm.logCall()
            "followup" -> sheet = Sheet.FollowUp
            "office" -> vm.startOfficeCall()
            "sms" -> {
                vm.touched("sms")
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(LeadFacts.smsUri(l.phone!!, l.name))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { showMsg("No messages app on this phone.") }
            }
            "email" -> {
                vm.touched("email")
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(LeadFacts.emailUri(l.email!!))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { showMsg("No email app on this phone.") }
            }
            "script" -> sheet = Sheet.Script
            "ask" -> onAskAi?.invoke(LeadRules.ASK_AI_QUESTION)
            "visit" -> onBookVisit?.invoke()
            "handoff" -> { vm.loadPeople(); sheet = Sheet.Handoff }
            "assign" -> { vm.loadPeople(); vm.clearAssignReason(); sheet = Sheet.Assign }
            "cost" -> { l.projectId?.let { vm.loadUnits(it) }; sheet = Sheet.Cost }
            "book" -> { l.projectId?.let { vm.loadUnits(it) }; sheet = Sheet.Book }
            "booking" -> x.booking?.let { b -> onOpenBooking?.invoke(b.id) }
            "contact" -> LeadDevice.saveContact(context, l.name, l.phone.orEmpty(), l.email) { showMsg(it) }
            "upload" -> sheet = Sheet.Upload
            "dnc" -> vm.toggleDoNotContact()
        }
    }

    Column(Modifier.fillMaxSize().background(Crm.colors.bg)) {
        CrmTopBar(lead?.name ?: "Lead", onBack = onBack) {
            // Every other lead action, natively (web header buttons), in one sheet.
            if (lead != null && !viewOnly) IconAction(Icons.Outlined.MoreVert, "More actions", { sheet = Sheet.Actions })
        }
        Box(Modifier.weight(1f)) { when {
            d == null && ui.loading -> SkeletonCards(4)
            d == null -> ErrorState(ui.error ?: "This lead couldn't be loaded.", { vm.load() })
            else -> PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { HeaderCard(d, ui.labelColors, viewOnly, onStage = { sheet = Sheet.Stage }, onTemp = { sheet = Sheet.Temperature }, onTag = { k -> sheet = if (k == "duplicate") Sheet.Duplicates else Sheet.Team }) }
                    if (x.lead.sentiment != null || x.lead.intent != null || d.lead.language != null) item { InsightChips(d, x.lead) }
                    item { KeyFacts(d) { tab = 1 } }
                    if (LeadFacts.stageIndex(d.lead.stage) >= 0) item {
                        // A booked lead moves only for admins and site heads (same rule as the stage sheet).
                        val locked = d.lead.stage == "Booked" && !vm.session.hasRole("admin", "site_head")
                        StageStepper(d.lead.stage, enabled = !viewOnly && !ui.busy && !locked) { st -> vm.setStage(st, null) {} }
                    }
                    if (ui.live.isNotEmpty()) item { LiveBanner(ui.live) }
                    if (lead!!.doNotContact) item { Notice(Icons.Outlined.Block, "Marked do not contact. Calls and messages are off.", Tone.Danger) }
                    else if (lead.phoneMasked && !viewOnly) item { Notice(Icons.Outlined.Shield, "The number is hidden for your role. Use the CRM's office line or WhatsApp inbox.", Tone.Slate) }
                    if (lead.waOptedOutAt != null) item { Notice(Icons.Outlined.Block, "This person opted out of WhatsApp. No messages can be sent.", Tone.Warn) }
                    d.protection?.takeIf { it.isNotBlank() }?.let { p -> item { Notice(Icons.Outlined.Shield, "Protected: $p. Only a manager can move this lead, with a reason.", Tone.Violet) } }
                    ui.next?.takeIf { it.action.isNotBlank() }?.let { n -> item {
                        NextActionCard(n.action, n.reason, onAsk = if (onAskAi != null && vm.session.on("ai")) ({ onAskAi(LeadRules.ASK_AI_QUESTION) }) else null)
                    } }
                    if (vm.session.on("ai")) item {
                        AiCard(vm.session, ui.summary, ui.summarizing, vm::summarize, onAskAi?.let { f -> { f(LeadRules.ASK_AI_QUESTION) } })
                    }
                    item {
                        val openTasks = d.tasks.count { it.completedAt == null }
                        CrmUnderlineTabs(
                            listOfNotNull(
                                TabItem("Activity"), TabItem("Follow-ups", openTasks.takeIf { it > 0 }), TabItem("Details"),
                                if (showDocs && !viewOnly) TabItem("Documents", x.documents.size.takeIf { it > 0 }) else null,
                            ),
                            selected = tab, onSelect = { tab = it; if (it == 2) vm.loadPartners() },
                        )
                    }
                    when (tab) {
                        0 -> {
                            val others = ui.live.filter { it.mode == "viewing" }.map { it.name }
                            if (!viewOnly && others.isNotEmpty()) item { AlsoHereNote(others) }
                            if (!viewOnly) item {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CrmButton("Add a note", { sheet = Sheet.Note }, Modifier.weight(1f), ButtonVariant.Soft, icon = Icons.Outlined.EditNote)
                                    if (leader) CrmButton("Manager note", { sheet = Sheet.ManagerNote }, Modifier.weight(1f), ButtonVariant.Secondary)
                                }
                            }
                            // web LeadDetail: the lead's Call history (calls feature, not for view-only roles).
                            if (!viewOnly && vm.session.on("calls")) item("call-history") {
                                CallHistoryCard(vm.graph, vm.session, vm.leadId, numbersHidden = lead.phoneMasked, onOpenLead = onOpenLead)
                            }
                            if (d.timeline.isEmpty()) item { EmptyState(Icons.Outlined.History, "Nothing yet", "Calls, notes, messages and stage changes will show here.") }
                            else {
                                // web ActivityTimeline: "Search this history", "Show activity" chips with counts, day headings
                                // and "No contact for N days" notes.
                                item("t-search") { com.archstone.connect.ui.design.SearchField(historyQ, { historyQ = it }, "Search this history") }
                                item("t-chips") {
                                    com.archstone.connect.ui.design.ChipRow(contentPadding = PaddingValues(0.dp)) {
                                        com.archstone.connect.ui.design.CrmChip("All", historyKind.isEmpty(), { historyKind = "" }, count = d.timeline.size)
                                        TimelineRules.chips(d.timeline).forEach { (g, n) ->
                                            com.archstone.connect.ui.design.CrmChip(g.label, historyKind == g.value, { historyKind = if (historyKind == g.value) "" else g.value }, count = n)
                                        }
                                    }
                                }
                                val rows = TimelineRules.rows(d.timeline, historyKind, historyQ, historyNow)
                                if (rows.none { it is TimelineRules.Row.Entry }) item("t-none") {
                                    EmptyState(com.archstone.connect.ui.design.CrmIcons.Search, "Nothing matches", "Try another word or choose All.")
                                }
                                rows.forEachIndexed { i, r ->
                                    when (r) {
                                        is TimelineRules.Row.Day -> item("td$i") { Text(r.label, style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.padding(top = 6.dp)) }
                                        is TimelineRules.Row.Gap -> item("tg$i") { GapNote(TimelineRules.gapText(r)) }
                                        is TimelineRules.Row.Entry -> item("t" + r.item.id + r.item.type + i) { TimelineRow(r.item) }
                                    }
                                }
                            }
                        }
                        1 -> {
                            val tasks = d.tasks.sortedWith(compareBy<LeadTask> { it.completedAt != null }.thenBy { it.dueAt })
                            if (tasks.isEmpty()) item {
                                EmptyState(Icons.Outlined.CalendarMonth, "No follow-ups", "Set one so this lead isn't forgotten.") {
                                    if (!viewOnly) CrmButton("Add a follow-up", { sheet = Sheet.FollowUp }, variant = ButtonVariant.Primary, icon = Icons.Outlined.AlarmAdd)
                                }
                            } else items(tasks, key = { "k" + it.id }) { t -> TaskRow(t, viewOnly || ui.busy) { vm.completeTask(t.id) } }
                            if (x.visits.isNotEmpty()) item {
                                VisitsCard(lead.name, x.visits) { link ->
                                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                        .onFailure { showMsg("No calendar or browser on this phone.") }
                                }
                            }
                            if (onBookVisit != null && !viewOnly) item {
                                CrmButton("Schedule site visit", onBookVisit, Modifier.fillMaxWidth(), ButtonVariant.Soft, icon = Icons.Outlined.EventAvailable)
                            }
                        }
                        2 -> {
                            item {
                                RequirementCard(d, x, canEdit = !viewOnly, canAssign = LeadRules.canAssign(vm.session),
                                    onEdit = { vm.loadProjects(); sheet = Sheet.Edit },
                                    onAssign = { vm.loadPeople(); vm.clearAssignReason(); sheet = Sheet.Assign })
                            }
                            ui.matches?.takeIf { it.homes.isNotEmpty() }?.let { m -> item { MatchingHomesCard(m, onOpenProject) } }
                            item { PartnerCard(vm.session, x.lead.partnerId, lead.partnerName, ui.partners, ui.busy) { vm.setPartner(it) } }
                            if (x.approvals.isNotEmpty()) item { RequestsCard(x.approvals) }
                            item {
                                ConsentCard(viewOnly, lead.doNotContact, lead.phoneMasked || lead.phone.isNullOrBlank(), x.lead, ui.busy,
                                    onDnc = vm::toggleDoNotContact,
                                    onSaveContact = { LeadDevice.saveContact(context, lead.name, lead.phone.orEmpty(), lead.email) { showMsg(it) } },
                                    onGoogle = vm::saveToGoogle)
                            }
                            // web LeadDetail ScoreCard: why this lead has its score, AI temperature suggestions to confirm.
                            item("score") { ScoreCard(vm.graph, vm.leadId, canEdit = !viewOnly) }
                            item { DetailsCard(d) }
                            if (vm.session.can("lead.delete")) item { DangerCard { sheet = Sheet.Erase } }
                        }
                        else -> item {
                            DocumentsCard(
                                vm.session, x.documents, ui.kyc, ui.busy, ui.uploading,
                                onUpload = { sheet = Sheet.Upload },
                                onEditKyc = { sheet = Sheet.Kyc },
                                onRemoveKyc = vm::removeKyc,
                                onOpen = { doc -> vm.fetchDocument(context.cacheDir, doc) { f, mime -> LeadDevice.view(context, f, mime) { showMsg(it) } } },
                                onReview = { doc, st -> vm.reviewDocument(doc.id, st) },
                                onDrive = { doc -> vm.documentToDrive(doc.id) },
                                onDelete = { doc -> deleting = doc },
                                onOpenLead = onOpenLead,
                            )
                        }
                    }
                }
            }
        } }
        // Sticky actions at the bottom, in thumb reach (the web keeps them at the top of the page).
        if (lead != null && !viewOnly) {
            Column(Modifier.fillMaxWidth().background(Crm.colors.surface).navigationBarsPadding()) {
                Hairline()
                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionTile(if (callUi.checkingLeadId != null) "Checking…" else "Call", Icons.Outlined.Call, Tone.Brand, enabled = canDial && callUi.checkingLeadId == null, solid = true) { vm.startCall() }
                    ActionTile("WhatsApp", Icons.AutoMirrored.Outlined.Chat, Tone.Wa, enabled = !lead.doNotContact, solid = true) { openWhatsApp(lead) }
                    ActionTile("Note", Icons.Outlined.EditNote, Tone.Warn) { sheet = Sheet.Note }
                    ActionTile("Follow-up", Icons.Outlined.AlarmAdd, Tone.Accent) { sheet = Sheet.FollowUp }
                }
            }
        }
    }

    WinCelebration(visible = winName != null, title = "Booked!", subtitle = winName?.takeIf { it.isNotBlank() }) { winName = null }

    if (d != null) when (sheet) {
        Sheet.Note -> NoteSheet(ui.busy, onDismiss = { sheet = Sheet.None }) { text -> vm.addNote(text) { sheet = Sheet.None } }
        Sheet.Stage -> StageSheet(d.lead.stage, ui.stages, vm.session, ui.busy, onDismiss = { sheet = Sheet.None }) { s, r -> vm.setStage(s, r) { sheet = Sheet.None } }
        Sheet.Temperature -> TemperatureSheet(d.lead.temperature, onDismiss = { sheet = Sheet.None }) { t -> vm.setTemperature(t) { sheet = Sheet.None } }
        Sheet.FollowUp -> FollowUpSheet(ui.busy, onDismiss = { sheet = Sheet.None }) { type, at, notes -> vm.addTask(type, at, notes) { sheet = Sheet.None } }
        Sheet.Labels -> LabelsSheet(d.lead.labels, ui.labelColors, ui.busy, onDismiss = { sheet = Sheet.None }) { l -> vm.setLabels(l) { sheet = Sheet.None } }
        Sheet.Team -> TeamDialog(d.flags) { sheet = Sheet.None }
        Sheet.Duplicates -> DuplicatesDialog(d.duplicates, onOpen = { id -> sheet = Sheet.None; onOpenLead(id) },
            onAll = onOpenDuplicates?.let { f -> { sheet = Sheet.None; f(vm.leadId) } }) { sheet = Sheet.None }
        Sheet.Actions -> ActionsSheet(
            leadActions(vm.session, d.lead, d.project, x.booking != null, canSms = Domain.dialable(d.lead.phone, d.lead.phoneMasked),
                onAskAi = onAskAi != null, onCostSheet = onOpenCostSheet != null, onBookVisit = onBookVisit != null, onBooking = onOpenBooking != null),
            onDismiss = { sheet = Sheet.None }, onPick = ::pickAction,
        )
        Sheet.Edit -> EditRequirementSheet(LeadRules.editForm(d.lead, profileFields(d.lead.profile)), ui.projects, ui.busy, onDismiss = { sheet = Sheet.None }) { f ->
            vm.saveEdit(f) { sheet = Sheet.None }
        }
        Sheet.Script -> d.project?.let { ScriptSheet(it) { sheet = Sheet.None } } ?: run { sheet = Sheet.None }
        Sheet.Handoff -> HandoffSheet(ui.people, ui.busy, onDismiss = { sheet = Sheet.None }) { id, notes -> vm.handoff(id, notes) { sheet = Sheet.None } }
        Sheet.Assign -> AssignSheet(d.lead, ui.people, ui.assignReason, ui.busy, onDismiss = { vm.clearAssignReason(); sheet = Sheet.None }) { id, reason ->
            vm.assign(id, reason) { sheet = Sheet.None }
        }
        Sheet.Book -> BookUnitSheet(vm.session, d.lead, ui.units?.takeIf { it.first == d.lead.projectId }?.second, ui.busy, onDismiss = { sheet = Sheet.None }) { unit, amount, discount, note ->
            vm.book(unit, amount, discount, note) { sheet = Sheet.None }
        }
        Sheet.Cost -> CostSheetPickSheet(vm.session, d.lead, ui.units?.takeIf { it.first == d.lead.projectId }?.second, onDismiss = { sheet = Sheet.None }) { unit, discount ->
            sheet = Sheet.None
            onOpenCostSheet?.invoke(vm.leadId, unit, discount)
        }
        Sheet.Kyc -> KycSheet(ui.busy, onDismiss = { sheet = Sheet.None }) { pan, aadhaar -> vm.saveKyc(pan, aadhaar) { sheet = Sheet.None } }
        Sheet.Upload -> UploadDocumentSheet(ui.uploading, onDismiss = { sheet = Sheet.None }) { type ->
            uploadType = type
            sheet = Sheet.None
            runCatching { picker.launch(LeadRules.DOCUMENT_MIME) }.onFailure { showMsg("No file picker on this phone.") }
        }
        Sheet.ManagerNote -> ManagerNoteSheet(ui.busy, onDismiss = { sheet = Sheet.None }) { text -> vm.addManagerNote(text) { sheet = Sheet.None } }
        Sheet.Erase -> ConfirmDialog(
            "Erase this person's personal data?", "This cannot be undone. Name, phone, email, notes, messages and documents are removed; anonymous counts stay.",
            "Erase data", onConfirm = { sheet = Sheet.None; vm.erase { onBack() } }, onDismiss = { sheet = Sheet.None }, danger = true,
        )
        Sheet.None -> Unit
    }
    deleting?.let { doc ->
        ConfirmDialog(
            "Delete ${doc.type}", "\"${doc.filename.orEmpty()}\" is deleted from the server's disk and from this customer's record. The customer is kept.",
            "Delete file", onConfirm = { deleting = null; vm.deleteDocument(doc.id) }, onDismiss = { deleting = null }, danger = true,
        )
    }
    CallHost(vm.calls)
}

@Composable
private fun HeaderCard(d: LeadDetail, labelColors: Map<String, String>, viewOnly: Boolean, onStage: () -> Unit, onTemp: () -> Unit, onTag: (String) -> Unit) {
    val l = d.lead
    val c = Crm.colors
    CrmCard(padding = PaddingValues(18.dp), tone = Tone.Brand) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(l.name, if (l.temperature != null) Domain.temperatureTone(l.temperature) else Tone.Brand, 60.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(l.name.ifBlank { "No name" }, style = CrmText.pageTitle, color = c.ink)
                    l.phone?.takeIf { it.isNotBlank() }?.let { Text(Domain.prettyPhone(it), style = CrmText.body, color = c.body) }
                    l.email?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                l.score?.let { s ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(s.toString(), style = CrmText.barTitle, color = c.brandInk)
                        Text("score", style = CrmText.caption, color = c.muted)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StageChip(l.stage, onClick = if (viewOnly) null else onStage)
                TemperatureChip(l.temperature, onClick = if (viewOnly) null else onTemp)
                if (l.unreadCount > 0) Pill("${l.unreadCount} unread", Tone.Wa)
            }
            TagRow(l.labels, d.flags, labelColors, onTag = onTag)
            val facts = listOfNotNull(
                (l.ownerName ?: "Unassigned").let { "Owner: $it" },
                d.project?.name,
                Domain.lakhs(l.budgetLakhs),
                l.configuration,
            )
            Text(facts.joinToString(" · "), style = CrmText.hint, color = c.muted)
        }
    }
}

@Composable
private fun Notice(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, t: Tone) {
    val p = tone(t)
    Row(Modifier.fillMaxWidth().clip(CrmShape.field).background(p.bg).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = p.fg, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = CrmText.hint, color = p.fg)
    }
}

@Composable
private fun NextActionCard(action: String, reason: String, onAsk: (() -> Unit)?) {
    val c = Crm.colors
    CrmCard(tone = Tone.Gold) {
        Row(verticalAlignment = Alignment.Top) {
            IconChip(Icons.Outlined.Lightbulb, t = Tone.Gold, size = ChipSize.Sm)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Suggested next step", style = CrmText.label, color = c.muted)
                Text(action, style = CrmText.rowTitle, color = c.ink)
                if (reason.isNotBlank()) Text(reason, style = CrmText.hint, color = c.body)
                // Web "Ask AI": opens the assistant with "What should I say to this customer next?".
                if (onAsk != null) CrmButton("Ask AI", onAsk, Modifier.padding(top = 8.dp), ButtonVariant.Soft, ButtonSize.Sm)
            }
        }
    }
}

private fun timelineTone(type: String): Tone = when (type) {
    "call", "phone_call", "recording", "ai_call" -> Tone.Brand
    "whatsapp", "bot", "automation" -> Tone.Wa
    "note", "manager_note" -> Tone.Warn
    "visit", "payment" -> Tone.Ok
    "compliance" -> Tone.Danger
    else -> Tone.Slate
}

private fun timelineIcon(type: String) = when (type) {
    "call", "phone_call", "ai_call" -> Icons.Outlined.Call
    "whatsapp", "bot", "automation" -> Icons.AutoMirrored.Outlined.Chat
    "note", "manager_note" -> Icons.Outlined.EditNote
    "visit" -> Icons.Outlined.CalendarMonth
    "task" -> Icons.Outlined.AlarmAdd
    else -> Icons.Outlined.History
}

/** web GapNote: a quiet line with rules either side. */
@Composable
private fun GapNote(text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        com.archstone.connect.ui.design.Hairline(Modifier.weight(1f))
        Text(text, style = CrmText.caption, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 8.dp))
        com.archstone.connect.ui.design.Hairline(Modifier.weight(1f))
    }
}

@Composable
private fun TimelineRow(e: TimelineItem) {
    val c = Crm.colors
    val p = tone(timelineTone(e.type))
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        IconChip(timelineIcon(e.type), t = timelineTone(e.type), size = ChipSize.Sm)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(e.title, style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f, fill = false))
            }
            if (!e.body.isNullOrBlank()) Text(e.body, style = CrmText.body, color = c.body)
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // "by name" chip: who did it.
                e.actor?.takeIf { it.isNotBlank() }?.let { Pill("by $it", Tone.Slate, icon = Icons.Outlined.Person) }
                Text(Domain.ago(CrmTime.parse(e.createdAt), nowInstant()) + " · " + CrmTime.friendly(e.createdAt),
                    style = CrmText.caption, color = c.muted)
            }
        }
    }
}

@Composable
private fun TaskRow(t: LeadTask, readOnly: Boolean, onDone: () -> Unit) {
    val c = Crm.colors
    val due = CrmTime.parse(t.dueAt)
    val done = t.completedAt != null
    val overdue = !done && due != null && due.isBefore(nowInstant())
    CrmCard(padding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.type, style = CrmText.rowTitle, color = if (done) c.muted else c.ink)
                Text(if (done) "Done" else Domain.dueLabel(due, nowInstant()), style = CrmText.hint,
                    color = if (overdue) c.dangerInk else c.muted)
                t.notes?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body) }
                t.ownerName?.let { Text(it, style = CrmText.caption, color = c.muted) }
            }
            if (!done && !readOnly) IconAction(Icons.Outlined.CheckCircle, "Mark done", onDone, tint = c.ok)
        }
    }
}

/** Everything else the server knows about the lead (source, language, last result...) and its recent calls. */
@Composable
private fun DetailsCard(d: LeadDetail) {
    val l = d.lead
    CrmCard {
        Column {
            Text("More details", style = CrmText.cardTitle, color = Crm.colors.ink)
            InfoRow("Source", l.source)
            InfoRow("Language", when (l.language) { "en" -> "English"; "hi" -> "Hindi"; "mr" -> "Marathi"; else -> l.language })
            InfoRow("Last result", l.lastDisposition)
            InfoRow("Lost reason", l.lostReason)
            InfoRow("Score", l.score?.toString())
            InfoRow("Score reason", l.scoreReason)
            InfoRow("Created", CrmTime.friendly(l.createdAt).ifBlank { null })
            InfoRow("Last activity", CrmTime.friendly(l.lastActivityAt).ifBlank { null })
            InfoRow("Notes", l.notes)
            if (d.calls.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("Recent calls", style = CrmText.rowTitle, color = Crm.colors.ink)
                d.calls.take(5).forEach { call ->
                    val secs = call.durationSeconds ?: 0
                    InfoRow(CrmTime.friendly(call.createdAt), listOfNotNull(call.status, call.caller, if (secs > 0) "${secs / 60}m ${secs % 60}s" else null).joinToString(" · "))
                }
            }
        }
    }
}

/** The web's four Stat tiles, compact: Last activity, Next follow-up, Site visits, In this stage. */
@Composable
private fun KeyFacts(d: LeadDetail, onFollowUps: () -> Unit) {
    val now = nowInstant()
    val next = LeadFacts.nextTask(d.tasks)
    val nextDue = CrmTime.parse(next?.dueAt)
    val overdue = nextDue != null && nextDue.isBefore(now)
    val days = LeadFacts.daysInStage(d, now)
    val calls = LeadFacts.callCount(d)
    CrmCard(padding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)) {
        Column {
            Row(Modifier.fillMaxWidth()) {
                KeyFact(Modifier.weight(1f), Icons.Outlined.History, Tone.Accent, "Last activity", LeadFacts.lastActivity(d)?.let { Domain.ago(it, now) } ?: "—")
                KeyFact(Modifier.weight(1f), Icons.Outlined.AlarmAdd, if (overdue) Tone.Danger else Tone.Warn, "Next follow-up",
                    if (next == null) "None set" else Domain.dueLabel(nextDue, now), next?.type, onClick = onFollowUps)
            }
            Row(Modifier.fillMaxWidth()) {
                KeyFact(Modifier.weight(1f), Icons.Outlined.EventAvailable, Tone.Violet, "Site visits", d.visits.size.toString())
                KeyFact(Modifier.weight(1f), Icons.Outlined.Schedule, Tone.Gold, "In this stage", LeadFacts.inStageLabel(days),
                    if (calls > 0) "$calls ${if (calls == 1) "call" else "calls"} so far" else null)
            }
        }
    }
}

@Composable
private fun KeyFact(
    modifier: Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    t: Tone,
    label: String,
    value: String,
    hint: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val c = Crm.colors
    Row(
        modifier.clip(CrmShape.field).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 56.dp).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconChip(icon, t = t, size = ChipSize.Sm)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = CrmText.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, style = CrmText.rowTitle, color = if (t == Tone.Danger) c.dangerInk else c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            hint?.let { Text(it, style = CrmText.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** Web Stepper over BOARD_STAGES: done steps filled, the current one ringed; tap a step to move the lead there. */
@Composable
private fun StageStepper(stage: String, enabled: Boolean, onPick: (String) -> Unit) {
    val c = Crm.colors
    val current = LeadFacts.stageIndex(stage)
    CrmCard(padding = PaddingValues(vertical = 10.dp)) {
        Column {
            Text("Stage", style = CrmText.label, color = c.muted, modifier = Modifier.padding(horizontal = 14.dp))
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.Top) {
                LeadFacts.BOARD_STAGES.forEachIndexed { i, st ->
                    val done = i < current
                    val now = i == current
                    val pickable = enabled && LeadFacts.canPick(st, stage)
                    Column(
                        Modifier.width(76.dp).clip(CrmShape.field)
                            .then(if (pickable) Modifier.clickable(role = Role.Button, onClickLabel = "Move to $st") { onPick(st) } else Modifier)
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(26.dp).clip(CircleShape)
                                .background(if (done || now) c.brand else c.surface2)
                                .then(if (now) Modifier.border(3.dp, c.brandSoft, CircleShape) else Modifier),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (done) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp), tint = c.onBrand)
                            else Text((i + 1).toString(), style = CrmText.count, color = if (now) c.onBrand else c.muted)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(st, style = CrmText.caption, color = if (now) c.ink else c.muted, textAlign = TextAlign.Center, maxLines = 2)
                    }
                }
            }
        }
    }
}
