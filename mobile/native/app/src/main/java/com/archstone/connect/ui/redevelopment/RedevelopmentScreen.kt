@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.redevelopment

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.call
import com.archstone.connect.ui.account.Choice
import com.archstone.connect.ui.account.Field
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.account.ManageNav
import com.archstone.connect.ui.account.PickChip
import com.archstone.connect.ui.account.manageService
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path

// server/routes/growth.ts (redevelopment pipeline)
interface RedevelopmentApi {
    @GET("redevelopment") suspend fun list(): Deals
    @POST("redevelopment") suspend fun create(@Body body: DealBody): Created
    @GET("redevelopment/{id}") suspend fun one(@Path("id") id: Long): DealDetail
    @PUT("redevelopment/{id}") suspend fun update(@Path("id") id: Long, @Body body: DealBody): Ok
    @POST("redevelopment/{id}/stage") suspend fun stage(@Path("id") id: Long, @Body body: StageBody): Ok
    @POST("redevelopment/{id}/log") suspend fun log(@Path("id") id: Long, @Body body: LogBody): Ok
}

@Serializable data class Ok(val ok: Boolean = false)
@Serializable data class Created(val id: Long = 0)
@Serializable data class StageBody(val stage: String)
@Serializable data class LogBody(val body: String)

@Serializable
data class Deal(
    val id: Long = 0,
    val name: String = "",
    val scheme: String = "SRA",
    val location: String? = null,
    @SerialName("area_sqft") val areaSqft: Double? = null,
    val tenements: Int? = null,
    @SerialName("contact_name") val contactName: String? = null,
    @SerialName("contact_phone") val contactPhone: String? = null,
    @SerialName("owner_id") val ownerId: Long? = null,
    @SerialName("owner_name") val ownerName: String? = null,
    val stage: String = "Identified",
    val notes: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable data class Deals(val deals: List<Deal> = emptyList())

@Serializable
data class DealLog(val id: Long = 0, val body: String = "", val actor: String? = null, @SerialName("created_at") val createdAt: String? = null)

@Serializable data class DealDetail(val deal: Deal = Deal(), val log: List<DealLog> = emptyList())

@Serializable
data class DealBody(
    val name: String,
    val scheme: String,
    val location: String = "",
    @SerialName("area_sqft") val areaSqft: Double? = null,
    val tenements: Int? = null,
    @SerialName("contact_name") val contactName: String = "",
    @SerialName("contact_phone") val contactPhone: String = "",
    @SerialName("owner_id") val ownerId: Long? = null,
    val notes: String = "",
)

/** shared/domain.ts REDEVELOPMENT_SCHEMES / REDEVELOPMENT_STAGES and the web page's rules. */
object RedevRules {
    val SCHEMES = listOf("SRA", "Private Land", "Government Land", "BMC Land")
    val STAGES = listOf("Identified", "Site Survey", "Feasibility", "Society Talks", "Consent / LOI", "Agreement", "Approvals", "Construction", "Closed", "Dropped")

    /** The next stage after this one, skipping Dropped; none once Dropped or Closed. */
    fun next(stage: String): String? {
        val i = STAGES.indexOf(stage)
        if (i < 0 || stage == "Dropped") return null
        return STAGES.drop(i + 1).firstOrNull { it != "Dropped" }
    }

    /** Dropped is shown only when something is in it. */
    fun stagesShown(rows: List<Deal>) = STAGES.filter { it != "Dropped" || rows.any { d -> d.stage == it } }

    fun filter(deals: List<Deal>, q: String, scheme: String, owner: String): List<Deal> {
        val w = q.trim().lowercase()
        return deals.filter { d ->
            (scheme.isEmpty() || d.scheme == scheme) && (owner.isEmpty() || d.ownerName == owner) &&
                (w.isEmpty() || listOf(d.name, d.ownerName, d.scheme, d.location).any { it.orEmpty().lowercase().contains(w) })
        }
    }

    fun size(d: Deal) = listOfNotNull(d.tenements?.let { "$it tenements" }, d.areaSqft?.let { "${Fmt.indian(Math.round(it))} sq ft" }).joinToString(" · ")

    fun summary(d: Deal) = listOfNotNull(d.scheme, d.location?.takeIf { it.isNotBlank() }, d.areaSqft?.let { "${Fmt.indian(Math.round(it))} sq ft" }, d.tenements?.let { "$it tenements" }).joinToString(" · ")
}

data class RedevUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val deals: List<Deal> = emptyList(),
    val open: DealDetail? = null,
    val openLoading: Boolean = false,
    val busy: Boolean = false,
)

class RedevelopmentViewModel(private val graph: AppGraph) : ViewModel() {
    private val api: RedevelopmentApi = graph.manageService()
    private val _ui = MutableStateFlow(RedevUi())
    val ui: StateFlow<RedevUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    init { load() }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            call { api.list() }
                .onSuccess { r -> _ui.update { it.copy(loading = false, refreshing = false, deals = r.deals, error = null) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, error = e.message) }
                }
        }
    }

    fun open(id: Long) {
        _ui.update { it.copy(openLoading = true, open = it.open?.takeIf { o -> o.deal.id == id }) }
        viewModelScope.launch {
            call { api.one(id) }
                .onSuccess { r -> _ui.update { it.copy(open = r, openLoading = false) } }
                .onFailure { e -> _ui.update { it.copy(openLoading = false) }; _messages.tryEmit(e.message ?: "Could not open it.") }
        }
    }

    fun close() { _ui.update { it.copy(open = null, openLoading = false) }; load(quiet = true) }

    private fun act(done: String?, block: suspend () -> Unit, after: () -> Unit = {}) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { block() }
                .onSuccess { done?.let { _messages.tryEmit(it) }; after() }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }

    fun save(deal: Deal?, body: DealBody, onDone: () -> Unit) = act("Saved", {
        if (deal == null) api.create(body) else api.update(deal.id, body)
    }) { onDone(); load(quiet = true); deal?.let { open(it.id) } }

    fun setStage(id: Long, stage: String) = act("Stage updated", { api.stage(id, StageBody(stage)) }) { open(id) }
    fun addNote(id: Long, text: String, onDone: () -> Unit) = act(null, { api.log(id, LogBody(text.trim())) }) { onDone(); open(id) }
}

@Composable
fun RedevelopmentScreen(graph: AppGraph, @Suppress("UNUSED_PARAMETER") session: Session, nav: ManageNav) {
    val vm: RedevelopmentViewModel = viewModel { RedevelopmentViewModel(graph) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    RedevelopmentContent(ui, nav, RedevActions(vm::refresh, { vm.load() }, vm::open, vm::close, vm::save, vm::setStage, vm::addNote))
}

data class RedevActions(
    val refresh: () -> Unit = {},
    val retry: () -> Unit = {},
    val open: (Long) -> Unit = {},
    val close: () -> Unit = {},
    val save: (Deal?, DealBody, () -> Unit) -> Unit = { _, _, _ -> },
    val stage: (Long, String) -> Unit = { _, _ -> },
    val note: (Long, String, () -> Unit) -> Unit = { _, _, _ -> },
)

@Composable
fun RedevelopmentContent(ui: RedevUi, nav: ManageNav, act: RedevActions) {
    var q by rememberSaveable { mutableStateOf("") }
    var scheme by rememberSaveable { mutableStateOf("") }
    var owner by rememberSaveable { mutableStateOf("") }
    var stageIndex by rememberSaveable { mutableStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Deal?>(null) }
    val rows = RedevRules.filter(ui.deals, q, scheme, owner)
    val stages = RedevRules.stagesShown(rows)
    val stage = stages.getOrElse(stageIndex.coerceIn(0, (stages.size - 1).coerceAtLeast(0))) { stages.first() }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_redevelopment), subtitle = androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_redevelopment_sub), onBack = nav.back) {
                IconAction(CrmIcons.Plus, "Add opportunity", { adding = true }, t = Tone.Brand)
            }
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = act.refresh, modifier = Modifier.fillMaxSize()) {
                when {
                    ui.loading && ui.deals.isEmpty() -> SkeletonCards(4)
                    ui.error != null && ui.deals.isEmpty() -> ErrorState(ui.error, act.retry)
                    ui.deals.isEmpty() -> EmptyState(CrmIcons.Landmark, "No opportunities yet", "Add a society or land parcel to start tracking it.", t = Tone.Violet) {
                        BigButton("Add opportunity", { adding = true }, icon = CrmIcons.Plus)
                    }
                    else -> LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SearchField(q, { q = it }, "Search opportunities")
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    StatTile("Opportunities", rows.size.toString(), Modifier.weight(1f), Tone.Violet, CrmIcons.Landmark)
                                    StatTile("Tenements", Fmt.indian(rows.sumOf { (it.tenements ?: 0).toLong() }), Modifier.weight(1f), Tone.Accent, CrmIcons.Users)
                                }
                                StatTile("Plot area (sq ft)", Fmt.indian(rows.sumOf { Math.round(it.areaSqft ?: 0.0) }), t = Tone.Brand, icon = CrmIcons.Ruler)
                            }
                        }
                        item {
                            ChipRow {
                                PickChip("Scheme", scheme, RedevRules.SCHEMES.map { Choice(it, it) }, { scheme = it })
                                PickChip("Assigned to", owner, ui.deals.mapNotNull { it.ownerName }.distinct().sorted().map { Choice(it, it) }, { owner = it })
                            }
                        }
                        item {
                            CrmTabs(stages.map { s -> TabItem(s, rows.count { it.stage == s }) }, stages.indexOf(stage), { stageIndex = it })
                        }
                        val inStage = rows.filter { it.stage == stage }
                        if (inStage.isEmpty()) item { Text("Nothing in $stage.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) }
                        items(inStage, key = { it.id }) { d ->
                            CrmCard(Modifier.padding(horizontal = 16.dp), onClick = { act.open(d.id) }) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(d.name, style = CrmText.rowTitle, color = Crm.colors.ink)
                                    d.location?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = Crm.colors.muted) }
                                    RedevRules.size(d).takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = Crm.colors.muted) }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Pill(d.scheme, Tone.Brand)
                                        Text(d.ownerName.orEmpty(), style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f).padding(start = 8.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (ui.open != null || ui.openLoading) DealSheet(ui, act, onEdit = { editing = it })
    if (adding || editing != null) DealForm(editing, ui.busy, onDismiss = { adding = false; editing = null }) { body ->
        act.save(editing, body) { adding = false; editing = null }
    }
}

@Composable
private fun DealSheet(ui: RedevUi, act: RedevActions, onEdit: (Deal) -> Unit) {
    val detail = ui.open
    var note by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    CrmBottomSheet(onDismiss = act.close, title = detail?.deal?.name ?: "Opportunity", icon = CrmIcons.Landmark, iconTone = Tone.Violet) {
        if (detail == null) { InlineLoader(); return@CrmBottomSheet }
        val d = detail.deal
        Column(Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(RedevRules.summary(d), style = CrmText.body, color = Crm.colors.muted)
            d.contactName?.takeIf { it.isNotBlank() }?.let { Field("Contact", "$it ${d.contactPhone.orEmpty()}".trim()) }
            d.notes?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.body, color = Crm.colors.body) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CrmButton("Stage: ${d.stage}", { picking = true }, Modifier.weight(1f), size = ButtonSize.Md)
                CrmButton("Edit details", { onEdit(d) }, size = ButtonSize.Md, icon = CrmIcons.Pencil)
            }
            RedevRules.next(d.stage)?.let { n -> CrmButton("Next: $n", { act.stage(d.id, n) }, Modifier.fillMaxWidth(), variant = ButtonVariant.Primary, icon = CrmIcons.ArrowRight, loading = ui.busy, haptic = true) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmTextField(note, { note = it.take(2000) }, Modifier.weight(1f), label = "Add an update", singleLine = false, maxLines = 4)
                CrmButton("Add", { act.note(d.id, note) { note = "" } }, enabled = note.isNotBlank() && !ui.busy)
            }
            detail.log.forEachIndexed { i, l ->
                if (i > 0) Hairline()
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(l.body, style = CrmText.body, color = Crm.colors.ink)
                    Text("${l.actor ?: "System"} · ${Fmt.dateTime(l.createdAt)}", style = CrmText.hint, color = Crm.colors.muted)
                }
            }
        }
        if (picking) com.archstone.connect.ui.account.ChoiceSheet("Stage", RedevRules.STAGES.map { Choice(it, it) }, d.stage, onDismiss = { picking = false }) {
            picking = false
            if (it != d.stage) act.stage(d.id, it)
        }
    }
}

@Composable
private fun DealForm(deal: Deal?, busy: Boolean, onDismiss: () -> Unit, onSave: (DealBody) -> Unit) {
    var name by remember { mutableStateOf(deal?.name ?: "") }
    var scheme by remember { mutableStateOf(deal?.scheme ?: "SRA") }
    var location by remember { mutableStateOf(deal?.location ?: "") }
    var area by remember { mutableStateOf(deal?.areaSqft?.let { Fmt.trimNum(it) } ?: "") }
    var tenements by remember { mutableStateOf(deal?.tenements?.toString() ?: "") }
    var contact by remember { mutableStateOf(deal?.contactName ?: "") }
    var phone by remember { mutableStateOf(deal?.contactPhone ?: "") }
    var notes by remember { mutableStateOf(deal?.notes ?: "") }
    CrmBottomSheet(onDismiss = onDismiss, title = if (deal != null) "Edit ${deal.name}" else "Add opportunity", icon = CrmIcons.Landmark, iconTone = Tone.Violet) {
        Column(Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmTextField(name, { name = it }, label = "Society or land name")
            ChipRow(contentPadding = PaddingValues(0.dp)) { PickChip("Scheme", scheme, RedevRules.SCHEMES.map { Choice(it, it) }, { scheme = it }, clearable = false) }
            CrmTextField(location, { location = it }, label = "Location")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CrmTextField(area, { area = it.filter { c -> c.isDigit() || c == '.' } }, Modifier.weight(1f), label = "Plot area (sq ft)", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                CrmTextField(tenements, { tenements = it.filter(Char::isDigit) }, Modifier.weight(1f), label = "Tenements", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            CrmTextField(contact, { contact = it }, label = "Contact name")
            CrmTextField(phone, { phone = it }, label = "Contact phone", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
            CrmTextField(notes, { notes = it.take(2000) }, label = "Notes", singleLine = false, minLines = 3)
            SheetActions(
                "Save",
                {
                    onSave(DealBody(
                        name = name.trim(), scheme = scheme, location = location.trim(), areaSqft = area.toDoubleOrNull()?.takeIf { it > 0 },
                        tenements = tenements.toIntOrNull()?.takeIf { it > 0 }, contactName = contact.trim(), contactPhone = phone.trim(),
                        ownerId = deal?.ownerId, notes = notes,
                    ))
                },
                secondary = "Cancel", onSecondary = onDismiss, enabled = name.trim().length >= 2, loading = busy,
            )
        }
    }
}
