@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.partners

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.account.ActionItem
import com.archstone.connect.ui.account.ActionSheet
import com.archstone.connect.ui.account.Choice
import com.archstone.connect.ui.account.ChoiceSheet
import com.archstone.connect.ui.account.CommonApi
import com.archstone.connect.ui.account.Figures
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.account.ManageNav
import com.archstone.connect.ui.account.PersonRef
import com.archstone.connect.ui.account.PickChip
import com.archstone.connect.ui.account.ProjectRef
import com.archstone.connect.ui.account.Roles
import com.archstone.connect.ui.account.manageService
import com.archstone.connect.ui.account.openUri
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.BigButton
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
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.DateTimePicker
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.SuccessNote
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

data class PartnersUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val data: PartnersPage? = null,
    val filters: PartnerFilters = PartnerFilters(),
    val busy: Boolean = false,
    val projects: List<ProjectRef> = emptyList(),
    val people: List<PersonRef> = emptyList(),
    val contacts: Map<Long, List<com.archstone.connect.ui.partners.ContactRow>> = emptyMap(),
    val leadResult: PartnerLeadResult? = null,
    val impact: EraseImpact? = null,
    val admin: Boolean = false,
    val bookingManage: Boolean = false,
    val canReassign: Boolean = false,
    val meId: Long = 0,
)

@OptIn(FlowPreview::class)
class PartnersViewModel(private val graph: AppGraph, session: Session) : ViewModel() {
    private val api: PartnersApi = graph.manageService()
    private val common: CommonApi = graph.manageService()
    private val _ui = MutableStateFlow(
        PartnersUi(admin = session.user.role == "admin", bookingManage = session.can("booking.manage"), canReassign = session.can("lead.reassign"), meId = session.user.id),
    )
    val ui: StateFlow<PartnersUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    init {
        load()
        viewModelScope.launch {
            call { common.projects() }.onSuccess { r -> _ui.update { it.copy(projects = r.projects) } }
            call { common.directory() }.onSuccess { r -> _ui.update { it.copy(people = r.users.filter { u -> Roles.isLeadRole(u.role) }) } }
        }
        viewModelScope.launch { graph.live.topics.about("leads", "bookings", "partners", "visits").debounce(800).collect { load(quiet = true) } }
    }

    fun setFilters(f: PartnerFilters) = _ui.update { it.copy(filters = f) }
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            call { api.page() }
                .onSuccess { d -> _ui.update { it.copy(loading = false, refreshing = false, data = d, error = null) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, error = e.message) }
                }
        }
    }

    private fun <T> act(done: String?, block: suspend () -> T, after: (T) -> Unit = {}) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { block() }
                .onSuccess { r -> done?.let { _messages.tryEmit(it) }; after(r); load(quiet = true) }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }

    fun save(p: Partner?, body: PartnerBody, onDone: () -> Unit) = act("Partner saved", { if (p == null) api.create(body) else api.update(p.id, body) }) { onDone() }
    fun move(p: Partner, managerId: Long?) = act("Partner moved", { api.move(p.id, ManagerBody(managerId)) })
    fun logContact(p: Partner, body: ContactBody, onDone: () -> Unit) = act("Contact logged", { api.logContact(p.id, body) }) { onDone() }
    fun addLead(p: Partner, body: PartnerLeadBody) = act(null, { api.addLead(p.id, body) }) { r -> _ui.update { it.copy(leadResult = r) } }
    fun clearLeadResult() = _ui.update { it.copy(leadResult = null) }
    fun commission(c: Commission, status: String) = act(if (status == "paid") "Marked as paid" else "Commission approved", { api.commission(c.id, StatusBody(status)) })

    fun loadContacts(p: Partner) {
        viewModelScope.launch { call { api.contacts(p.id) }.onSuccess { r -> _ui.update { it.copy(contacts = it.contacts + (p.id to r.contacts)) } } }
    }

    fun startDelete(p: Partner) = act(null, { api.eraseImpact(p.id) }) { r -> _ui.update { it.copy(impact = r) } }
    fun cancelDelete() = _ui.update { it.copy(impact = null) }
    fun confirmDelete(i: EraseImpact) = act("Partner deleted", { api.erase(i.partner.id) }) { _ui.update { it.copy(impact = null) } }
}

@Composable
fun PartnersScreen(graph: AppGraph, session: Session, nav: ManageNav) {
    val vm: PartnersViewModel = viewModel { PartnersViewModel(graph, session) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    PartnersContent(ui, nav, PartnerActions(
        filters = vm::setFilters, refresh = vm::refresh, retry = { vm.load() }, save = vm::save, move = vm::move, logContact = vm::logContact,
        loadContacts = vm::loadContacts, addLead = vm::addLead, clearLeadResult = vm::clearLeadResult, commission = vm::commission,
        startDelete = vm::startDelete, cancelDelete = vm::cancelDelete, confirmDelete = vm::confirmDelete,
    ))
}

data class PartnerActions(
    val filters: (PartnerFilters) -> Unit = {},
    val refresh: () -> Unit = {},
    val retry: () -> Unit = {},
    val save: (Partner?, PartnerBody, () -> Unit) -> Unit = { _, _, _ -> },
    val move: (Partner, Long?) -> Unit = { _, _ -> },
    val logContact: (Partner, ContactBody, () -> Unit) -> Unit = { _, _, _ -> },
    val loadContacts: (Partner) -> Unit = {},
    val addLead: (Partner, PartnerLeadBody) -> Unit = { _, _ -> },
    val clearLeadResult: () -> Unit = {},
    val commission: (Commission, String) -> Unit = { _, _ -> },
    val startDelete: (Partner) -> Unit = {},
    val cancelDelete: () -> Unit = {},
    val confirmDelete: (EraseImpact) -> Unit = {},
)

@Composable
fun PartnersContent(ui: PartnersUi, nav: ManageNav, act: PartnerActions) {
    val d = ui.data
    val f = ui.filters
    val now = nowInstant()
    var editing by remember { mutableStateOf<Partner?>(null) }
    var adding by remember { mutableStateOf(false) }
    var contacting by remember { mutableStateOf<Partner?>(null) }
    var registering by remember { mutableStateOf<Partner?>(null) }
    var moving by remember { mutableStateOf<Partner?>(null) }
    var menuFor by remember { mutableStateOf<Partner?>(null) }
    val context = LocalContext.current
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_partners), subtitle = androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_partners_sub), onBack = nav.back) {
                IconAction(CrmIcons.Plus, "Add partner", { adding = true }, t = Tone.Brand)
            }
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = act.refresh, modifier = Modifier.fillMaxSize()) {
                when {
                    ui.loading && d == null -> SkeletonCards(4)
                    ui.error != null && d == null -> ErrorState(ui.error, act.retry)
                    d != null -> {
                        val due = d.partners.filter { it.due }
                        val rows = PartnerRules.filter(d.partners, f)
                        val commissions = d.commissions.filter { f.commission.isEmpty() || it.status == f.commission }
                        val row: @Composable (Partner) -> Unit = { p ->
                            PartnerRow(p, now,
                                onOpen = { editing = p },
                                onCall = { p.phone?.let { openUri(context, Domain.telUri(it)) } },
                                onWhatsApp = { p.phone?.let { openUri(context, Domain.whatsappUri(it)) } },
                                onContact = { contacting = p; act.loadContacts(p) },
                                onLead = { registering = p },
                                onMore = { menuFor = p })
                        }
                        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        StatTile("Contact today", due.size.toString(), Modifier.weight(1f), Tone.Warn, CrmIcons.UserRoundCheck, alert = due.isNotEmpty(),
                                            hint = "Follow-up date reached, or never contacted", onClick = { act.filters(f.copy(due = !f.due)) })
                                        StatTile("Commission due", Fmt.lakhs(PartnerRules.commissionDue(d.commissions)), Modifier.weight(1f), Tone.Gold, CrmIcons.BadgeIndianRupee,
                                            hint = "Waiting for approval", onClick = { act.filters(f.copy(commission = if (f.commission == "pending") "" else "pending")) })
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        StatTile("Partner leads, last 7 days", d.counts.leads7d.toString(), Modifier.weight(1f), Tone.Brand, CrmIcons.UserPlus)
                                        StatTile("Partner site visits, last 7 days", d.counts.visits7d.toString(), Modifier.weight(1f), Tone.Accent, CrmIcons.CalendarDays)
                                    }
                                    StatTile("Bookings this month", d.monthBookings.size.toString(), t = Tone.Ok, icon = CrmIcons.Handshake,
                                        hint = d.monthBookings.takeIf { it.isNotEmpty() }?.let { Fmt.lakhs(it.sumOf { b -> b.amountLakhs }) })
                                }
                            }
                            item {
                                SectionCard("Contact today", icon = CrmIcons.UserRoundCheck, iconTone = Tone.Warn, count = due.size) {
                                    if (due.isEmpty()) EmptyState(CrmIcons.CircleCheck, "Nobody is due today", "Partners appear here when their contact-again date arrives.", t = Tone.Ok)
                                    due.forEachIndexed { i, p -> if (i > 0) Hairline(); row(p) }
                                }
                            }
                            item {
                                SectionCard("Top partners", icon = CrmIcons.Trophy, iconTone = Tone.Gold, hint = "By bookings, then booking value") {
                                    if (d.topPartners.isEmpty()) Text("No partner bookings yet.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
                                    d.topPartners.forEachIndexed { i, p ->
                                        if (i > 0) Hairline()
                                        ListRow(p.name, subtitle = p.firm?.takeIf { it.isNotBlank() } ?: "Independent", leading = { Avatar("${i + 1}", Tone.Gold, 32.dp) },
                                            trailing = { Column(horizontalAlignment = Alignment.End) {
                                                Text("${p.bookings} booking${if (p.bookings > 1) "s" else ""}", style = CrmText.label, color = Crm.colors.ink)
                                                Text(Fmt.lakhs(p.bookingLakhs), style = CrmText.hint, color = Crm.colors.muted)
                                            } })
                                    }
                                }
                            }
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    SearchField(f.q, { act.filters(f.copy(q = it)) }, "Search partner, firm, area or phone")
                                    ChipRow(contentPadding = PaddingValues(0.dp)) {
                                        CrmChip("Due today", f.due, { act.filters(f.copy(due = !f.due)) }, icon = CrmIcons.UserRoundCheck)
                                        PickChip("Status", f.status, PartnerRules.options(d.partners.map { it.status }), { act.filters(f.copy(status = it)) })
                                        PickChip("Area", f.area, PartnerRules.options(d.partners.map { it.area }), { act.filters(f.copy(area = it)) })
                                        PickChip("Firm", f.firm, PartnerRules.options(d.partners.map { it.firm }), { act.filters(f.copy(firm = it)) })
                                        if (d.canMove) PickChip("Sourcing Manager", f.manager, PartnerRules.options(d.partners.map { it.managerName ?: "Not assigned" }), { act.filters(f.copy(manager = it)) })
                                        PickChip("Commission", f.commission, PartnerRules.options(d.commissions.map { it.status }), { act.filters(f.copy(commission = it)) })
                                        PickChip("Sort", f.sort, PartnerRules.SORTS, { act.filters(f.copy(sort = it)) }, clearable = false)
                                    }
                                    Text("${rows.size} of ${d.partners.size} partners", style = CrmText.hint, color = Crm.colors.muted)
                                }
                            }
                            item {
                                SectionCard("All partners", icon = CrmIcons.Handshake, count = rows.size) {
                                    if (d.partners.isEmpty()) EmptyState(CrmIcons.Users, "No channel partners yet", "Add the brokers and firms you work with.")
                                    else if (rows.isEmpty()) EmptyState(CrmIcons.Search, "No partners match", "Try clearing a filter.")
                                    rows.forEachIndexed { i, p -> if (i > 0) Hairline(); row(p) }
                                }
                            }
                            item {
                                SectionCard("Partner leads, last 7 days", icon = CrmIcons.UserPlus) {
                                    if (d.recentLeads.isEmpty()) Text("No new partner leads.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
                                    d.recentLeads.forEachIndexed { i, l ->
                                        if (i > 0) Hairline()
                                        ListRow(l.name, subtitle = "${l.partnerName.orEmpty()} · ${l.projectName ?: "No project"} · ${l.stage} · ${Fmt.ago(l.createdAt, now)}", chevron = true, onClick = { nav.lead(l.id) })
                                    }
                                }
                            }
                            item {
                                SectionCard("Partner site visits, last 7 days", icon = CrmIcons.CalendarClock, iconTone = Tone.Accent) {
                                    if (d.recentVisits.isEmpty()) Text("No partner site visits.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
                                    d.recentVisits.forEachIndexed { i, v ->
                                        if (i > 0) Hairline()
                                        ListRow(v.leadName, subtitle = "${Fmt.dateTime(v.scheduledAt)} · ${v.projectName.orEmpty()} · ${v.partnerName.orEmpty()} · ${v.status}", chevron = true, onClick = { nav.lead(v.leadId) })
                                    }
                                }
                            }
                            item {
                                SectionCard("Bookings this month", icon = CrmIcons.Building2, iconTone = Tone.Ok) {
                                    if (d.monthBookings.isEmpty()) Text("No partner bookings this month.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
                                    d.monthBookings.forEachIndexed { i, b ->
                                        if (i > 0) Hairline()
                                        ListRow(b.leadName, subtitle = "${b.partnerName.orEmpty()} · ${b.projectName.orEmpty()} ${b.tower.orEmpty()}-${b.unitNumber.orEmpty()}",
                                            trailing = { Text(Fmt.lakhs(b.amountLakhs), style = CrmText.label, color = Crm.colors.ink) }, onClick = { nav.lead(b.leadId) })
                                    }
                                }
                            }
                            if (commissions.isNotEmpty()) item {
                                SectionCard("Commissions", icon = CrmIcons.BadgeIndianRupee, iconTone = Tone.Gold, count = commissions.size) {
                                    commissions.forEachIndexed { i, c ->
                                        if (i > 0) Hairline()
                                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text("${c.partnerName} · ${c.leadName}", style = CrmText.rowTitle, color = Crm.colors.ink)
                                                    Text("${Fmt.trimNum(c.percent)}% of ${Fmt.lakhs(c.bookingLakhs)}", style = CrmText.hint, color = Crm.colors.muted)
                                                }
                                                Column(horizontalAlignment = Alignment.End) {
                                                    Text(Fmt.lakhs(c.amountLakhs), style = CrmText.rowTitle, color = Crm.colors.ink)
                                                    Pill(c.status.replaceFirstChar { it.uppercase() }, PartnerRules.commissionTone(c.status))
                                                }
                                            }
                                            if (PartnerRules.canApprove(c, ui.bookingManage)) CrmButton("Approve", { act.commission(c, "approved") }, Modifier.fillMaxWidth(), size = ButtonSize.Sm, enabled = !ui.busy)
                                            if (PartnerRules.canPay(c, ui.admin)) CrmButton("Mark paid", { act.commission(c, "paid") }, Modifier.fillMaxWidth(), variant = ButtonVariant.Primary, size = ButtonSize.Sm, enabled = !ui.busy)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    menuFor?.let { p ->
        ActionSheet(p.name, buildList {
            add(ActionItem("Edit", CrmIcons.Pencil) { editing = p })
            if (d?.canMove == true) add(ActionItem("Move to another manager", CrmIcons.ArrowRightLeft) { moving = p })
            if (ui.admin) add(ActionItem("Delete", CrmIcons.Trash2, danger = true) { act.startDelete(p) })
        }, onDismiss = { menuFor = null })
    }
    if (adding || editing != null) PartnerForm(editing, d?.managers.orEmpty(), d?.canMove == true, ui.busy, onDismiss = { adding = false; editing = null }) { body ->
        act.save(editing, body) { adding = false; editing = null }
    }
    contacting?.let { p -> ContactSheet(p, d?.kinds.orEmpty(), d?.today, ui.contacts[p.id], ui.busy, onDismiss = { contacting = null }) { body -> act.logContact(p, body) { contacting = null } } }
    registering?.let { p ->
        RegisterLeadSheet(p, ui, onDismiss = { registering = null; act.clearLeadResult() }, onOpen = { id -> registering = null; act.clearLeadResult(); nav.lead(id) }) { body -> act.addLead(p, body) }
    }
    moving?.let { p ->
        ChoiceSheet("Sourcing Manager", listOf(Choice("", "Not assigned")) + d?.managers.orEmpty().map { Choice(it.id.toString(), it.name) }, p.managerId?.toString() ?: "", onDismiss = { moving = null }) { v ->
            moving = null; act.move(p, v.toLongOrNull())
        }
    }
    ui.impact?.let { i ->
        val text = buildString {
            append("The partner and ${i.contacts} contact log entr${if (i.contacts == 1) "y" else "ies"} are removed. ")
            append("${i.customers} customer${if (i.customers == 1) "" else "s"} stay, without the partner credit.")
            if (i.commissions > 0) append("\n\n${i.commissions} booking${if (i.commissions == 1) " carries" else "s carry"} a commission for this partner. Erase ${if (i.commissions == 1) "that booking" else "those bookings"} first.")
        }
        ConfirmDialog("Delete ${i.partner.name}", text, "Delete", onConfirm = { act.confirmDelete(i) }, onDismiss = act.cancelDelete, danger = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartnerRow(p: Partner, now: java.time.Instant, onOpen: () -> Unit, onCall: () -> Unit, onWhatsApp: () -> Unit, onContact: () -> Unit, onLead: () -> Unit, onMore: () -> Unit) {
    val c = Crm.colors
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Open partner ${p.name}", onClick = onOpen).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Avatar(p.name, size = 40.dp)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(p.name, style = CrmText.rowTitle, color = c.ink)
                    if (p.status == "paused") Pill("Paused", Tone.Danger)
                    if (p.due) Pill("Due today", Tone.Warn)
                }
                Text(PartnerRules.line(p), style = CrmText.hint, color = c.muted, maxLines = 1)
                Text(PartnerRules.contactLine(p, now), style = CrmText.hint, color = c.muted, maxLines = 2)
            }
            IconAction(CrmIcons.Ellipsis, "More for ${p.name}", onMore)
        }
        Figures(listOf("Leads" to p.leads.toString(), "Bookings" to p.bookings.toString(), "Commission due" to Fmt.lakhs(p.dueLakhs)), Modifier.padding(start = 52.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!p.phone.isNullOrBlank()) {
                IconAction(CrmIcons.Phone, "Call ${p.name}", onCall, t = Tone.Brand)
                IconAction(CrmIcons.MessageCircle, "WhatsApp ${p.name}", onWhatsApp, t = Tone.Wa)
            }
            CrmButton("Log contact", onContact, Modifier.weight(1f), size = ButtonSize.Sm)
            CrmButton("Add lead", onLead, Modifier.weight(1f), size = ButtonSize.Sm, enabled = p.status == "active")
        }
    }
}

@Composable
private fun PartnerForm(p: Partner?, managers: List<Manager>, canMove: Boolean, busy: Boolean, onDismiss: () -> Unit, onSave: (PartnerBody) -> Unit) {
    var name by remember { mutableStateOf(p?.name ?: "") }
    var firm by remember { mutableStateOf(p?.firm ?: "") }
    var area by remember { mutableStateOf(p?.area ?: "") }
    var phone by remember { mutableStateOf(p?.phone ?: "") }
    var email by remember { mutableStateOf(p?.email ?: "") }
    var rera by remember { mutableStateOf(p?.reraAgentNumber ?: "") }
    var percent by remember { mutableStateOf(p?.commissionPercent?.let { Fmt.trimNum(it) } ?: "") }
    var status by remember { mutableStateOf(p?.status ?: "active") }
    var manager by remember { mutableStateOf("") }
    val pct = percent.toDoubleOrNull()
    CrmBottomSheet(onDismiss = onDismiss, title = if (p != null) "Edit ${p.name}" else "Add channel partner", icon = CrmIcons.Handshake) {
        Column(Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmTextField(name, { name = it }, label = "Name")
            CrmTextField(firm, { firm = it }, label = "Firm")
            CrmTextField(area, { area = it }, label = "Area", placeholder = "e.g. Andheri East")
            CrmTextField(phone, { phone = it }, label = "Phone", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
            CrmTextField(email, { email = it }, label = "Email", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            CrmTextField(rera, { rera = it }, label = "MahaRERA agent number")
            CrmTextField(percent, { percent = it.filter { c -> c.isDigit() || c == '.' } }, label = "Commission (%)", supporting = "0 to 20", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = percent.isNotEmpty() && (pct == null || pct > 20))
            Segmented(listOf(SegmentOption("active", "Active"), SegmentOption("paused", "Paused")), status, { status = it })
            if (p == null && canMove) ChipRow(contentPadding = PaddingValues(0.dp)) {
                PickChip("Sourcing Manager", manager, managers.map { Choice(it.id.toString(), it.name) }, { manager = it }, all = "Not assigned yet")
            }
            SheetActions(
                "Save",
                {
                    onSave(PartnerBody(name.trim(), firm.trim(), area.trim(), phone.trim(), email.trim(), rera.trim(), pct ?: 0.0, status,
                        managerId = if (p == null && canMove) manager.toLongOrNull() else null))
                },
                secondary = "Cancel", onSecondary = onDismiss, enabled = name.trim().length >= 2 && pct != null && pct in 0.0..20.0, loading = busy,
            )
        }
    }
}

@Composable
private fun ContactSheet(p: Partner, kinds: List<String>, today: String?, contacts: List<ContactRow>?, busy: Boolean, onDismiss: () -> Unit, onSave: (ContactBody) -> Unit) {
    val day = runCatching { LocalDate.parse(today) }.getOrNull() ?: Fmt.istToday(nowInstant())
    var kind by remember { mutableStateOf(kinds.firstOrNull() ?: "Call") }
    var notes by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    val choices = PartnerRules.nextChoices(day)
    CrmBottomSheet(onDismiss = onDismiss, title = "Contact log: ${p.name}", icon = CrmIcons.History) {
        Column(Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("How you contacted them", style = CrmText.label, color = Crm.colors.ink)
            ChipRow(contentPadding = PaddingValues(0.dp)) { kinds.forEach { k -> CrmChip(k, kind == k, { kind = k }) } }
            Text("Contact again on", style = CrmText.label, color = Crm.colors.ink)
            ChipRow(contentPadding = PaddingValues(0.dp)) {
                choices.forEach { c -> CrmChip(c.label, next == c.value, { next = c.value }) }
                CrmChip(if (next.isNotEmpty() && choices.none { it.value == next }) Fmt.day(next) else "Pick a date", next.isNotEmpty() && choices.none { it.value == next }, { picking = true }, icon = CrmIcons.CalendarDays)
            }
            CrmTextField(notes, { notes = it.take(1000) }, label = "Notes", singleLine = false, minLines = 2)
            SheetActions("Save contact", { onSave(ContactBody(kind, notes.trim(), next)) }, secondary = "Close", onSecondary = onDismiss, loading = busy)
            Text("Earlier contacts", style = CrmText.cardTitle, color = Crm.colors.ink)
            when {
                contacts == null -> InlineLoader()
                contacts.isEmpty() -> Text("Nobody has contacted this partner yet.", style = CrmText.hint, color = Crm.colors.muted)
                else -> contacts.forEachIndexed { i, c ->
                    if (i > 0) Hairline()
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Pill(c.kind, Tone.Slate)
                            Text(" ${Fmt.dateTime(c.createdAt)} · ${c.userName ?: "Someone"}" + (c.nextContactOn?.let { " · again on ${Fmt.day(it)}" } ?: ""), style = CrmText.hint, color = Crm.colors.muted)
                        }
                        c.notes?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.body, color = Crm.colors.body) }
                    }
                }
            }
        }
    }
    if (picking) DateTimePicker(onPicked = { t -> picking = false; next = t.atZone(Fmt.zone()).toLocalDate().toString() }, onDismiss = { picking = false })
}

@Composable
private fun RegisterLeadSheet(p: Partner, ui: PartnersUi, onDismiss: () -> Unit, onOpen: (Long) -> Unit, onSave: (PartnerLeadBody) -> Unit) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var project by remember { mutableStateOf("") }
    var owner by remember { mutableStateOf("") }
    val people = ui.people.filter { ui.canReassign || it.id == ui.meId }
    CrmBottomSheet(onDismiss = onDismiss, title = "Add a lead for ${p.name}", icon = CrmIcons.UserPlus) {
        val r = ui.leadResult
        if (r != null) {
            SuccessNote(PartnerRules.attributedText(r))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CrmButton("Open lead", { onOpen(r.id) }, Modifier.weight(1f))
                CrmButton("Done", onDismiss, Modifier.weight(1f), variant = ButtonVariant.Primary)
            }
            return@CrmBottomSheet
        }
        CrmTextField(name, { name = it }, label = "Buyer name")
        CrmTextField(phone, { phone = it }, label = "Buyer phone", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
        ChipRow(contentPadding = PaddingValues(0.dp)) {
            PickChip("Project", project, ui.projects.map { Choice(it.id.toString(), it.name) }, { project = it }, all = "Not decided yet")
            PickChip("Assign to", owner, people.map { Choice(it.id.toString(), it.name) }, { owner = it }, all = "Automatic routing")
        }
        Text("Automatic routing uses your lead routing rules, as for any new lead.", style = CrmText.hint, color = Crm.colors.muted)
        CrmTextField(notes, { notes = it.take(500) }, label = "Notes")
        SheetActions("Add lead", { onSave(PartnerLeadBody(name.trim(), phone.trim(), notes.trim(), project.toLongOrNull(), owner.toLongOrNull())) },
            secondary = "Cancel", onSecondary = onDismiss, enabled = name.trim().length >= 2 && phone.filter { it.isDigit() }.length >= 8, loading = ui.busy)
    }
}
