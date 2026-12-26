package com.archstone.connect.ui.leads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.QuickFilter
import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.LiveViewer
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.calls.CallController
import com.archstone.connect.ui.lead.PeopleOptions
import com.archstone.connect.ui.lead.ShareResult
import com.archstone.connect.ui.lead.SharedLeads
import com.archstone.connect.ui.lead.SharedRules
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Clock

data class LeadsUi(
    /** What is typed in the search box (sent as `q` after a short pause). */
    val query: String = "",
    val filters: LeadFilters = LeadFilters(),
    val leads: List<LeadSummary> = emptyList(),
    val total: Int = 0,
    val page: Int = 0,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val stageCounts: Map<String, Int> = emptyMap(),
    val resultCounts: Map<String, Int> = emptyMap(),
    val unassigned: Int = 0,
    val severalCallers: Int? = null,
    val duplicateGroups: Int? = null,
    val campaignHidden: Int? = null,
    val actions: List<String> = emptyList(),
    val live: Map<Long, List<LiveViewer>> = emptyMap(),
    val labelColors: Map<String, String> = emptyMap(),
    val labels: List<String> = emptyList(),
    val stages: List<String> = Domain.STAGES,
    val projects: List<LeadProject> = emptyList(),
    val people: List<DirectoryUser> = emptyList(),
    val campaigns: LeadCampaigns = LeadCampaigns(),
    val saved: List<SavedFilter> = emptyList(),
    val selected: Set<Long> = emptySet(),
    /** A bulk action or other write is running. */
    val busy: Boolean = false,
    /** Moving protected leads: the server's question, shown until a reason is given or the move is cancelled. */
    val reasonPrompt: String? = null,
    /** Admins only: the switch for shared leads is on. Always false for everyone else. */
    val sharing: Boolean = false,
    val shareOptions: PeopleOptions? = null,
    val shareError: String? = null,
    /** Leads a share left out, with the reason for each, shown until closed. */
    val skipped: ShareResult? = null,
    val add: AddLeadUi = AddLeadUi(),
    val import: ImportUi = ImportUi(),
) {
    val canLoadMore get() = leads.size < total && !loadingMore && !loading
    val selecting get() = selected.isNotEmpty()
    /** web firstRun: nothing at all yet and no filter on. */
    val firstRun get() = loaded && total == 0 && filters.active.isEmpty()
    val allOnPageSelected get() = leads.isNotEmpty() && leads.all { it.id in selected }
}

data class AddLeadUi(val saving: Boolean = false, val error: String? = null)

data class ImportUi(
    val fileName: String? = null,
    val rows: List<Map<String, String>> = emptyList(),
    val reading: Boolean = false,
    val fileError: String? = null,
    val importing: Boolean = false,
    val error: String? = null,
    val result: ImportResult? = null,
)

/** A one-off message for the screen: a toast (with Undo when the change can be put back) or a lead to open. */
sealed interface LeadsEvent {
    data class Toast(val text: String, val undo: (() -> Unit)? = null) : LeadsEvent
    data class OpenLead(val id: Long) : LeadsEvent
}

@OptIn(FlowPreview::class)
class LeadsViewModel(
    private val graph: AppGraph,
    private val session: Session,
    private val clock: Clock = Clock.systemUTC(),
) : ViewModel() {
    private val _ui = MutableStateFlow(LeadsUi())
    val ui: StateFlow<LeadsUi> = _ui.asStateFlow()
    private val _events = Channel<LeadsEvent>(Channel.BUFFERED)
    val events: Flow<LeadsEvent> = _events.receiveAsFlow()
    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var pendingAssign: Long? = null
    private val api get() = Leads.api(graph.client)
    private val me get() = session.user.id
    /** The signed-in person's id (the "My leads" chip). */
    val meId: Long get() = session.user.id

    val calls = CallController(graph, viewModelScope)
    val gates = LeadsGates.of(session)
    /** Quick filter chips this person sees (web `quick`). */
    val quick: List<Quick> = Quick.forRole(session.user.role)

    init {
        load(reset = true)
        viewModelScope.launch { loadLookups() }
        viewModelScope.launch { loadSaved() }
        viewModelScope.launch { loadCampaigns(LeadFilters()) }
        viewModelScope.launch { graph.live.topics.about("leads").debounce(600).collect { liveRefresh() } }
        viewModelScope.launch { graph.live.topics.about("presence").debounce(400).collect { refreshLive() } }
    }

    private suspend fun loadLookups() {
        call { api.directory() }.onSuccess { d ->
            _ui.update {
                it.copy(
                    labelColors = d.labels.associate { l -> l.name to l.color },
                    labels = d.labels.map { l -> l.name },
                    stages = Domain.STAGES + d.customStages.filter { s -> s !in Domain.STAGES },
                    people = LeadsRules.assignees(d),
                )
            }
        }
        call { api.projects() }.onSuccess { p -> _ui.update { it.copy(projects = p.projects) } }
        // Only an admin's app asks; an older server has no such route, and then nothing about sharing shows.
        if (gates.admin) call { SharedLeads.api(graph.client).settings() }.onSuccess { s -> _ui.update { it.copy(sharing = s.settings.enabled) } }
    }

    private suspend fun loadSaved() {
        call { api.savedFilters() }.onSuccess { s -> _ui.update { it.copy(saved = s.filters) } }
    }

    /** Campaign, ad set and ad lists; each narrows to the one before (web /leads-campaigns). */
    fun loadCampaigns(f: LeadFilters) {
        viewModelScope.launch {
            val q = buildMap { if (f.campaign.isNotEmpty()) put("campaign", f.campaign); if (f.adset.isNotEmpty()) put("adset", f.adset) }
            call { api.campaigns(q) }.onSuccess { c -> _ui.update { it.copy(campaigns = c) } }
        }
    }

    // ---------- Filters ----------

    fun setQuery(q: String) {
        _ui.update { it.copy(query = q) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch { delay(350); setFilters(_ui.value.filters.copy(q = q.trim())) }
    }

    fun setFilters(f: LeadFilters) {
        val clean = f.copy(q = f.q.trim())
        _ui.update { it.copy(filters = clean, selected = emptySet(), query = if (it.query.trim() == clean.q) it.query else clean.q) }
        load(reset = true)
    }

    fun set(key: String, value: String) = setFilters(_ui.value.filters.with(key, value))
    fun toggleQuick(q: Quick) = setFilters(q.toggle(_ui.value.filters, me))
    fun clearFilters() = setFilters(_ui.value.filters.cleared())
    fun applyPreset(p: QuickFilter) = setFilters(Quick.fromPreset(p, me))
    /** A web leads query (the dashboard's links): the same parser as saved views. */
    fun applyQuery(query: String) = setFilters(LeadFilters.fromSaved(query))
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(reset = true, quiet = true) }
    fun loadMore() { if (_ui.value.canLoadMore) load(reset = false) }

    // ---------- Saved views ----------

    fun applySaved(view: SavedFilter) = setFilters(LeadFilters.fromSaved(view.query))

    fun saveView(name: String) {
        val clean = name.trim()
        if (clean.length < 2) { toast("Give the view a name of at least 2 letters."); return }
        viewModelScope.launch {
            call { api.saveFilter(SaveFilterBody(clean.take(40), _ui.value.filters.savedQuery())) }
                .onSuccess { toast("View saved"); loadSaved() }
                .onFailure { toast(it.message ?: "Could not save the view.") }
        }
    }

    fun deleteSaved(view: SavedFilter) {
        viewModelScope.launch {
            call { api.deleteFilter(view.id) }
                .onSuccess { toast("\"${view.name}\" removed"); loadSaved() }
                .onFailure { toast(it.message ?: "Could not remove the view.") }
        }
    }

    // ---------- Selection and bulk actions ----------

    fun toggleSelect(id: Long) = _ui.update { it.copy(selected = if (id in it.selected) it.selected - id else it.selected + id) }
    fun selectAllOnPage() = _ui.update { u -> u.copy(selected = if (u.allOnPageSelected) emptySet() else u.leads.map { it.id }.toSet()) }
    fun clearSelection() = _ui.update { it.copy(selected = emptySet()) }

    /** Bulk reassign (web assignLeads): a 428 means some leads are protected and a reason is needed. */
    fun assign(ownerId: Long, reason: String? = null) {
        val ids = _ui.value.selected.toList()
        if (ids.isEmpty() || _ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { api.assign(AssignBody(ids, ownerId, reason?.trim())) }
                .onSuccess {
                    pendingAssign = null
                    val who = if (ownerId == me) "you" else _ui.value.people.firstOrNull { p -> p.id == ownerId }?.name ?: "them"
                    _ui.update { u -> u.copy(busy = false, reasonPrompt = null, selected = emptySet()) }
                    toast(if (ownerId == me) "${ids.size} leads assigned to you" else "${ids.size} leads reassigned to $who")
                    load(reset = true, quiet = true)
                }
                .onFailure { e ->
                    val err = e as? ApiError
                    if (err?.status == 428 && reason == null) {
                        pendingAssign = ownerId
                        _ui.update { it.copy(busy = false, reasonPrompt = err.message) }
                    } else {
                        _ui.update { it.copy(busy = false) }
                        toast(e.message ?: "Nothing was moved.")
                    }
                }
        }
    }

    fun assignToMe() = assign(me)

    // ---------- Share with several people (admins) ----------

    fun loadShareOptions() {
        if (!gates.admin) return
        _ui.update { it.copy(shareOptions = null, shareError = null) }
        viewModelScope.launch {
            call { SharedLeads.api(graph.client).options() }
                .onSuccess { o -> _ui.update { it.copy(shareOptions = o) } }
                .onFailure { e -> _ui.update { it.copy(shareError = e.message ?: "The people could not be loaded.") } }
        }
    }

    /** Shares the picked leads. One that cannot be shared (booked, stopped, full) comes back with its reason and is shown. */
    fun share(onDuty: Boolean, picks: Map<Long, Long?>, main: Long?, onDone: () -> Unit) {
        val ids = _ui.value.selected.toList()
        if (!gates.admin || ids.isEmpty() || _ui.value.busy) return
        if (ids.size > SharedRules.MAX_LEADS) { toast("Share up to ${SharedRules.MAX_LEADS} leads at a time."); return }
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { SharedLeads.api(graph.client).share(SharedRules.shareBody(ids, onDuty, picks, main)) }
                .onSuccess { r ->
                    _ui.update { it.copy(busy = false, selected = emptySet(), skipped = r.takeIf { it.skipped.isNotEmpty() }) }
                    onDone()
                    if (r.skipped.isEmpty()) toast(SharedRules.shareSummary(r))
                    load(reset = true, quiet = true)
                }
                .onFailure { e -> _ui.update { it.copy(busy = false) }; toast(e.message ?: "Nothing was shared.") }
        }
    }

    fun closeSkipped() = _ui.update { it.copy(skipped = null) }

    fun confirmReason(reason: String) {
        val owner = pendingAssign ?: return
        if (!LeadsRules.reasonOk(reason)) { toast("Nothing was moved. Protected leads need a reason of at least 5 characters."); return }
        assign(owner, reason)
    }

    fun cancelReason() { pendingAssign = null; _ui.update { it.copy(reasonPrompt = null) } }

    /** Moves every selected lead to [stage] (POST /leads/:id/stage each, the server checks each lead). Undo puts back what it can. */
    fun bulkStage(stage: String, lostReason: String? = null) {
        val chosen = _ui.value.leads.filter { it.id in _ui.value.selected }
        if (chosen.isEmpty() || _ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            val failures = mutableListOf<String>()
            val moved = mutableListOf<LeadSummary>()
            chosen.forEach { l ->
                call { api.setStage(l.id, StageChange(stage, if (stage == "Lost") lostReason else null)) }
                    .onSuccess { moved += l }.onFailure { failures += "${l.name}: ${it.message}" }
            }
            _ui.update { it.copy(busy = false, selected = emptySet()) }
            // Undo: back to the old stage, except Lost (needs its reason again) and Booked (bookings need approval).
            val undoable = moved.filter { it.stage != stage && it.stage != "Lost" && it.stage != "Booked" }
            toast(LeadsRules.bulkSummary(moved.size, "moved to $stage", failures), if (undoable.isEmpty()) null else {
                { undoStages(undoable) }
            })
            load(reset = true, quiet = true)
        }
    }

    private fun undoStages(leads: List<LeadSummary>) {
        viewModelScope.launch {
            var ok = 0
            leads.forEach { l -> call { api.setStage(l.id, StageChange(l.stage)) }.onSuccess { ok++ } }
            toast(if (ok == leads.size) "Stage change undone" else "$ok of ${leads.size} put back")
            load(reset = true, quiet = true)
        }
    }

    /** Adds or removes one label on every selected lead (POST /leads/:id/labels each). Undo restores the old labels. */
    fun bulkLabel(label: String, add: Boolean) {
        val chosen = _ui.value.leads.filter { it.id in _ui.value.selected }
        if (chosen.isEmpty() || _ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            val failures = mutableListOf<String>()
            val changed = mutableListOf<LeadSummary>()
            chosen.forEach { l ->
                val next = LeadsRules.relabel(l.labels, label, add) ?: return@forEach
                call { api.setLabels(l.id, LabelsChange(next)) }
                    .onSuccess { changed += l }.onFailure { failures += "${l.name}: ${it.message}" }
            }
            _ui.update { it.copy(busy = false, selected = emptySet()) }
            val verb = if (add) "labelled $label" else "no longer labelled $label"
            toast(LeadsRules.bulkSummary(changed.size, verb, failures), if (changed.isEmpty()) null else {
                { undoLabels(changed) }
            })
            load(reset = true, quiet = true)
        }
    }

    private fun undoLabels(leads: List<LeadSummary>) {
        viewModelScope.launch {
            var ok = 0
            leads.forEach { l -> call { api.setLabels(l.id, LabelsChange(l.labels)) }.onSuccess { ok++ } }
            toast(if (ok == leads.size) "Labels put back" else "$ok of ${leads.size} put back")
            load(reset = true, quiet = true)
        }
    }

    /** Shares unassigned leads out by the routing rule (lead.reassign). */
    fun autoDistribute() {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { api.autoDistribute() }
                .onSuccess { r -> _ui.update { it.copy(busy = false) }; toast(LeadsRules.distributeMessage(r)); load(reset = true, quiet = true) }
                .onFailure { e -> _ui.update { it.copy(busy = false) }; toast(e.message ?: "Could not share the leads out.") }
        }
    }

    // ---------- Add lead ----------

    fun resetAdd() = _ui.update { it.copy(add = AddLeadUi()) }

    fun addLead(body: NewLeadBody, onDone: () -> Unit) {
        if (_ui.value.add.saving) return
        _ui.update { it.copy(add = AddLeadUi(saving = true)) }
        viewModelScope.launch {
            call { api.create(body) }
                .onSuccess { r ->
                    _ui.update { it.copy(add = AddLeadUi()) }
                    onDone()
                    toast(if (r.created) "Lead added" else "This number is already in the CRM. Opening that lead.")
                    _events.send(LeadsEvent.OpenLead(r.id))
                    load(reset = true, quiet = true)
                }
                .onFailure { e -> _ui.update { it.copy(add = AddLeadUi(error = e.message)) } }
        }
    }

    // ---------- Import ----------

    fun resetImport() = _ui.update { it.copy(import = ImportUi()) }

    /** A picked file: .xlsx goes to the server to be read (POST /leads/parse-xlsx), CSV is read here. */
    fun readFile(name: String, bytes: ByteArray) {
        _ui.update { it.copy(import = ImportUi(fileName = name, reading = true)) }
        viewModelScope.launch {
            val parsed: Result<List<Map<String, String>>> = if (ImportFile.isXlsx(name)) {
                call { api.parseXlsx(bytes.toRequestBody("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet".toMediaType())).rows }
            } else runCatching { ImportFile.parseCsv(bytes.toString(Charsets.UTF_8)) }
            parsed.onSuccess { rows ->
                val problem = ImportFile.problem(rows)
                _ui.update { it.copy(import = ImportUi(fileName = name, rows = if (problem == null) rows else emptyList(), fileError = problem)) }
            }.onFailure { e ->
                _ui.update { it.copy(import = ImportUi(fileName = name, fileError = e.message ?: "Could not read that file.")) }
            }
        }
    }

    fun fileFailed(message: String) = _ui.update { it.copy(import = ImportUi(fileError = message)) }

    fun importRows(consent: String) {
        val s = _ui.value.import
        if (s.rows.isEmpty() || s.importing) return
        _ui.update { it.copy(import = s.copy(importing = true, error = null)) }
        viewModelScope.launch {
            call { api.import(ImportBody(s.rows, consent.trim().ifEmpty { null })) }
                .onSuccess { r -> _ui.update { it.copy(import = it.import.copy(importing = false, result = r)) }; load(reset = true, quiet = true) }
                .onFailure { e -> _ui.update { it.copy(import = it.import.copy(importing = false, error = e.message)) } }
        }
    }

    // ---------- Export ----------

    /** The export link for the current filters (lead.export), like the web's Download Excel / CSV. */
    fun exportUrl(xlsx: Boolean): String? =
        graph.client.absolute("/api/leads/${if (xlsx) "export.xlsx" else "export"}?${_ui.value.filters.exportQuery(clock.instant())}")

    /** The signed-in HTTP client (cookie jar inside); exports are fetched with it, never with DownloadManager. */
    val http: okhttp3.OkHttpClient get() = graph.client.http

    // ---------- Loading ----------

    private fun toast(text: String, undo: (() -> Unit)? = null) { _events.trySend(LeadsEvent.Toast(text, undo)) }

    private fun load(reset: Boolean, quiet: Boolean = false) {
        if (reset) loadJob?.cancel() else if (loadJob?.isActive == true) return
        val s = _ui.value
        val page = if (reset) 1 else s.page + 1
        _ui.update { if (reset) it.copy(loading = !quiet || it.leads.isEmpty(), error = null) else it.copy(loadingMore = true) }
        loadJob = viewModelScope.launch {
            call { api.leads(s.filters.toQuery(page, clock.instant())) }
                .onSuccess { r ->
                    _ui.update { u ->
                        val rows = SharedRules.listFor(gates.admin, r.leads)
                        val merged = if (reset) rows else (u.leads + rows).distinctBy { it.id }
                        u.copy(
                            leads = merged, total = r.total, page = page, loading = false, refreshing = false, loadingMore = false, loaded = true,
                            error = null, stageCounts = r.stageCounts, resultCounts = r.resultCounts, unassigned = r.unassigned,
                            severalCallers = r.severalCallers, duplicateGroups = r.duplicateGroups, campaignHidden = r.campaignHidden,
                            actions = r.actions,
                            live = if (reset) r.leads.associate { it.id to it.live } else u.live + r.leads.associate { it.id to it.live },
                            selected = u.selected.filter { id -> merged.any { it.id == id } }.toSet(),
                        )
                    }
                }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, loadingMore = false, error = e.message) }
                }
        }
    }

    /** Something changed on the server: re-read page 1 without losing the scroll position. */
    private fun liveRefresh() {
        val s = _ui.value
        if (s.page <= 1 || loadJob?.isActive == true) { load(reset = true, quiet = true); return }
        viewModelScope.launch {
            call { api.leads(s.filters.toQuery(1, clock.instant())) }.onSuccess { r ->
                _ui.update { u ->
                    val rows = SharedRules.listFor(gates.admin, r.leads)
                    val fresh = rows.associateBy { it.id }
                    val rest = u.leads.filter { it.id !in fresh }
                    u.copy(
                        leads = rows + rest, total = r.total, stageCounts = r.stageCounts, resultCounts = r.resultCounts,
                        unassigned = r.unassigned, severalCallers = r.severalCallers, duplicateGroups = r.duplicateGroups,
                        campaignHidden = r.campaignHidden, live = u.live + r.leads.associate { it.id to it.live },
                    )
                }
            }
        }
    }

    /** Who has which lead open right now (GET /leads-live), re-read when the server says presence changed. */
    private suspend fun refreshLive() {
        val ids = _ui.value.leads.take(300).map { it.id }
        if (ids.isEmpty()) return
        call { graph.client.api.leadsLive(ids.joinToString(",")) }.onSuccess { r ->
            _ui.update { it.copy(live = ids.associateWith { id -> r.live[id.toString()].orEmpty() }) }
        }
    }

}
