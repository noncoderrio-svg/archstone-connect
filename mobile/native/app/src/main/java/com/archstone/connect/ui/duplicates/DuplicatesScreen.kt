package com.archstone.connect.ui.duplicates

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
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
import com.archstone.connect.ui.account.Choice
import com.archstone.connect.ui.account.CommonApi
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.account.ManageNav
import com.archstone.connect.ui.account.PickChip
import com.archstone.connect.ui.account.PersonRef
import com.archstone.connect.ui.account.ProjectRef
import com.archstone.connect.ui.account.Roles
import com.archstone.connect.ui.account.manageService
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.QueryMap
import java.time.Instant

// server/routes/crm.ts: GET /leads-duplicates, POST /leads-duplicates/dismiss, POST /leads/merge (services/duplicates.ts)
interface DuplicatesApi {
    @GET("leads-duplicates") suspend fun page(@QueryMap q: Map<String, String>): DuplicatesPage
    @POST("leads-duplicates/dismiss") suspend fun dismiss(@Body body: DismissBody): Ok
    @POST("leads/merge") suspend fun merge(@Body body: MergeBody): Ok
}

@Serializable data class Ok(val ok: Boolean = false)
@Serializable data class DismissBody(val ids: List<Long>)
@Serializable data class MergeBody(@SerialName("keep_id") val keepId: Long, @SerialName("merge_id") val mergeId: Long)

@Serializable
data class DupLead(
    val id: Long = 0,
    val name: String = "",
    val phone: String = "",
    val email: String = "",
    val stage: String = "",
    val source: String = "",
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_activity_at") val lastActivityAt: String? = null,
    @SerialName("project_name") val projectName: String? = null,
    @SerialName("owner_name") val ownerName: String? = null,
    val enquiries: Int = 0,
    val callers: Int = 0,
    val people: List<String> = emptyList(),
    @SerialName("not_duplicate_of") val notDuplicateOf: List<Long> = emptyList(),
)

@Serializable
data class DupGroup(
    val key: String = "",
    val kind: String = "",
    val kinds: List<String> = emptyList(),
    val reason: String = "",
    val reasons: List<String> = emptyList(),
    val callers: Int = 0,
    val leads: List<DupLead> = emptyList(),
)

@Serializable
data class DuplicatesPage(
    val groups: List<DupGroup> = emptyList(),
    @SerialName("total_groups") val totalGroups: Int = 0,
    @SerialName("total_leads") val totalLeads: Int = 0,
    @SerialName("several_callers") val severalCallers: Int = 0,
    val page: Int = 1,
    val pageSize: Int = 20,
    @SerialName("phone_masked") val phoneMasked: Boolean = false,
    val sources: List<String> = emptyList(),
    @SerialName("can_merge") val canMerge: Boolean = false,
)

data class DupFilters(
    val reason: String = "", val project: String = "", val owner: String = "", val source: String = "", val added: String = "",
    val stage: String = "", val q: String = "", val sort: String = "", val lead: String = "", val page: Int = 1,
)

/** Rules of the web Duplicates page (pages/Duplicates.tsx). */
object DupRules {
    val REASONS = listOf(
        Choice("", "All"), Choice("email", "Same email"), Choice("name", "Same full name"), Choice("similar", "Similar name"),
        Choice("phone", "Same number history"), Choice("repeat", "Enquired again"), Choice("callers", "Called by several people"),
    )
    val HINTS = mapOf(
        "email" to "These leads have the same email.",
        "name" to "These leads have the same full name.",
        "similar" to "These names are nearly the same (titles like Mr or Dr left out, Md and Mohammed treated as one).",
        "phone" to "A number of one lead was merged before, or is the same number written another way.",
    )

    fun tone(kind: String) = when (kind) { "email" -> Tone.Accent; "name", "similar" -> Tone.Violet; "phone" -> Tone.Warn; else -> Tone.Brand }

    fun query(f: DupFilters): Map<String, String> = buildMap {
        listOf("reason" to f.reason, "project" to f.project, "owner" to f.owner, "source" to f.source, "added" to f.added, "stage" to f.stage,
            "q" to f.q, "sort" to f.sort, "lead" to f.lead).forEach { (k, v) -> if (v.isNotBlank()) put(k, v.trim()) }
        if (f.page > 1) put("page", f.page.toString())
    }

    /** Filters that hide groups (not the reason chip, the page or "this lead first"). */
    fun filterCount(f: DupFilters) = listOf(f.project, f.owner, f.source, f.added, f.stage, f.q).count { it.isNotBlank() }

    /** Leads that would merge into [keep]: everyone else, except leads already marked "Not duplicates" with it. */
    fun mergeInto(g: DupGroup, keep: DupLead): List<DupLead> = g.leads.filter { it.id != keep.id && it.id !in keep.notDuplicateOf }
    fun keptApart(g: DupGroup, keep: DupLead): List<DupLead> = g.leads.filter { it.id in keep.notDuplicateOf }
    fun canKeep(g: DupGroup, l: DupLead) = l.notDuplicateOf.size < g.leads.size - 1

    fun mergeTitle(keep: DupLead, others: List<DupLead>) =
        "Keep ${keep.name} and merge ${if (others.size == 1) others[0].name else "${others.size} other leads"} into it?"

    fun mergeBody(keep: DupLead, others: List<DupLead>, apart: List<DupLead>): String = buildString {
        if (apart.isNotEmpty()) append("${apart.joinToString(", ") { it.name }} ${if (apart.size == 1) "was" else "were"} marked as a different customer before, so ${if (apart.size == 1) "it is" else "they are"} not merged.\n\n")
        append("Calls, notes, follow-ups, site visits, WhatsApp messages and labels from ${others.joinToString(", ") { it.name }} move to ${keep.name}. ")
        append("The other ${if (others.size == 1) "number stays" else "numbers stay"} on record, so a new enquiry from ${if (others.size == 1) "it" else "them"} still reaches ${keep.name}.\n\n")
        append("WhatsApp consent stays with each number. This cannot be undone.")
    }

    fun lastPage(p: DuplicatesPage) = maxOf(1, (p.totalGroups + p.pageSize - 1) / maxOf(1, p.pageSize))
}

data class DupUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val data: DuplicatesPage? = null,
    val filters: DupFilters = DupFilters(),
    val projects: List<ProjectRef> = emptyList(),
    val owners: List<PersonRef> = emptyList(),
    val busy: Boolean = false,
)

@OptIn(FlowPreview::class)
class DuplicatesViewModel(private val graph: AppGraph, lead: Long?) : ViewModel() {
    private val api: DuplicatesApi = graph.manageService()
    private val common: CommonApi = graph.manageService()
    private val _ui = MutableStateFlow(DupUi(filters = DupFilters(lead = lead?.toString() ?: "")))
    val ui: StateFlow<DupUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()
    private var job: Job? = null

    init {
        load()
        viewModelScope.launch {
            call { common.projects() }.onSuccess { r -> _ui.update { it.copy(projects = r.projects) } }
            call { common.directory() }.onSuccess { r ->
                val team = r.teamIds?.toSet()
                _ui.update { it.copy(owners = r.users.filter { u -> Roles.isLeadRole(u.role) && (team == null || u.id in team) }) }
            }
        }
        viewModelScope.launch { graph.live.topics.about("leads").debounce(800).collect { load(quiet = true) } }
    }

    /** Any change of filter starts again from the first page (web setFilter). Typing waits a moment. */
    fun setFilters(f: DupFilters, typing: Boolean = false) {
        _ui.update { it.copy(filters = f) }
        load(delayMs = if (typing) 350 else 0)
    }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false, delayMs: Long = 0) {
        job?.cancel()
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            call { api.page(DupRules.query(_ui.value.filters)) }
                .onSuccess { d -> _ui.update { it.copy(loading = false, refreshing = false, data = d, error = null) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, error = e.message) }
                }
        }
    }

    /** The server merges two leads at a time, so a bigger group is merged one lead after another. */
    fun merge(g: DupGroup, keep: DupLead) {
        val others = DupRules.mergeInto(g, keep)
        if (others.isEmpty() || _ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            var failed: String? = null
            for (o in others) {
                call { api.merge(MergeBody(keep.id, o.id)) }.onFailure { e -> failed = e.message }
                if (failed != null) break
            }
            _messages.tryEmit(failed ?: "Leads merged")
            graph.live.emit("leads")
            _ui.update { it.copy(busy = false) }
            load(quiet = true)
        }
    }

    fun dismiss(g: DupGroup) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { api.dismiss(DismissBody(g.leads.map { it.id })) }
                .onSuccess { _messages.tryEmit("Hidden. Marked as not duplicates"); load(quiet = true) }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }
}

/** Duplicates (web /leads/duplicates). [lead] puts that lead's groups first, like `?lead=N`. */
@Composable
fun DuplicatesScreen(graph: AppGraph, @Suppress("UNUSED_PARAMETER") session: Session, nav: ManageNav, lead: Long? = null) {
    val vm: DuplicatesViewModel = viewModel(key = "duplicates-$lead") { DuplicatesViewModel(graph, lead) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    DuplicatesContent(ui, nav, onFilters = vm::setFilters, onRefresh = vm::refresh, onRetry = { vm.load() }, onMerge = vm::merge, onDismiss = vm::dismiss)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DuplicatesContent(
    ui: DupUi,
    nav: ManageNav,
    onFilters: (DupFilters, Boolean) -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onMerge: (DupGroup, DupLead) -> Unit,
    onDismiss: (DupGroup) -> Unit,
) {
    val f = ui.filters
    val d = ui.data
    val now = nowInstant()
    var merging by remember { mutableStateOf<Pair<DupGroup, DupLead>?>(null) }
    var dismissing by remember { mutableStateOf<DupGroup?>(null) }
    val set: (DupFilters) -> Unit = { onFilters(it.copy(page = 1), false) }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_duplicates), subtitle = androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_duplicates_sub), onBack = nav.back)
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (d != null) Text(
                                "${d.totalGroups} ${if (d.totalGroups == 1) "group" else "groups"} · ${d.totalLeads} ${if (d.totalLeads == 1) "lead" else "leads"} · ${d.severalCallers} called by several people",
                                style = CrmText.label, color = Crm.colors.body, modifier = Modifier.padding16(),
                            )
                            ChipRow {
                                DupRules.REASONS.forEach { r -> CrmChip(r.label, f.reason == r.value, { set(f.copy(reason = r.value)) }) }
                            }
                            SearchField(f.q, { onFilters(f.copy(q = it, page = 1), true) }, "Name, email or last 4 digits", Modifier.padding16())
                            ChipRow {
                                PickChip("Project", f.project, ui.projects.map { Choice(it.id.toString(), it.name) }, { set(f.copy(project = it)) })
                                PickChip("Owner", f.owner, listOf(Choice("none", "Unassigned")) + ui.owners.map { Choice(it.id.toString(), it.name) }, { set(f.copy(owner = it)) })
                                PickChip("Source", f.source, ((d?.sources ?: emptyList()) + com.archstone.connect.ui.account.CRM_SOURCES).distinct().map { Choice(it, it) }, { set(f.copy(source = it)) })
                                PickChip("Added", f.added, listOf(Choice("7", "Last 7 days"), Choice("30", "Last 30 days")), { set(f.copy(added = it)) }, all = "Any time")
                                PickChip("Stage", f.stage, Domain.STAGES.map { Choice(it, it) }, { set(f.copy(stage = it)) })
                                PickChip("Sort", f.sort, listOf(Choice("", "Newest group"), Choice("biggest", "Biggest group"), Choice("callers", "Most callers")), { set(f.copy(sort = it)) }, clearable = false)
                            }
                        }
                    }
                    when {
                        ui.loading && d == null -> item { SkeletonCards(3) }
                        ui.error != null && d == null -> item { ErrorState(ui.error, onRetry) }
                        d != null && d.groups.isEmpty() -> item {
                            val filtered = DupRules.filterCount(f) > 0
                            EmptyState(CrmIcons.CopyPlus, if (filtered) "No duplicates match these filters" else "No duplicates found",
                                if (filtered) "Try clearing a filter." else "Leads with the same email, name or number will show here.", t = Tone.Violet)
                        }
                        d != null -> {
                            if (ui.error != null) item { ErrorNote(ui.error, Modifier.padding16(), onRetry = onRetry) }
                            items(d.groups, key = { it.key }) { g ->
                                GroupCard(g, d.canMerge, ui.busy, f.lead.toLongOrNull(), now, nav,
                                    onKeep = { l -> merging = g to l }, onDismiss = { dismissing = g })
                            }
                            if (d.totalGroups > d.pageSize) item {
                                val last = DupRules.lastPage(d)
                                val shown = minOf(f.page, last)
                                Row(Modifier.padding16(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Page $shown of $last", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f))
                                    CrmButton("Previous", { onFilters(f.copy(page = shown - 1), false) }, size = ButtonSize.Sm, enabled = shown > 1)
                                    com.archstone.connect.ui.account.Gap()
                                    CrmButton("Next", { onFilters(f.copy(page = shown + 1), false) }, size = ButtonSize.Sm, enabled = shown < last)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    merging?.let { (g, keep) ->
        val others = DupRules.mergeInto(g, keep)
        ConfirmDialog(DupRules.mergeTitle(keep, others), DupRules.mergeBody(keep, others, DupRules.keptApart(g, keep)), "Merge",
            onConfirm = { merging = null; onMerge(g, keep) }, onDismiss = { merging = null }, danger = true)
    }
    dismissing?.let { g ->
        ConfirmDialog("Not the same customer?", "This group is hidden for everyone. It comes back only if another matching lead arrives.", "Not duplicates",
            onConfirm = { dismissing = null; onDismiss(g) }, onDismiss = { dismissing = null })
    }
}

private fun Modifier.padding16() = this.then(Modifier.padding(horizontal = 16.dp))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupCard(g: DupGroup, canMerge: Boolean, busy: Boolean, focus: Long?, now: Instant, nav: ManageNav, onKeep: (DupLead) -> Unit, onDismiss: () -> Unit) {
    val c = Crm.colors
    val kinds = g.kinds.ifEmpty { listOf(g.kind) }
    CrmCard(Modifier.padding16()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                kinds.forEachIndexed { i, k -> Pill(g.reasons.getOrNull(i) ?: g.reason, DupRules.tone(k)) }
            }
            Text("${g.leads.size} leads" + if (g.callers > 0) " · ${g.callers} ${if (g.callers == 1) "person" else "people"} worked them this week" else "", style = CrmText.hint, color = c.muted)
            kinds.mapNotNull { DupRules.HINTS[it] }.forEach { Text(it, style = CrmText.hint, color = c.muted) }
            g.leads.forEach { l ->
                CrmCard(onClick = { nav.lead(l.id) }, tone = if (focus == l.id) Tone.Brand else null, padding = PaddingValues(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(l.name, style = CrmText.rowTitle, color = c.brandInk)
                        if (l.phone.isNotBlank()) Text(l.phone, style = CrmText.body, color = c.body)
                        if (l.email.isNotBlank()) Text(l.email, style = CrmText.hint, color = c.body, maxLines = 1)
                        Text("${l.projectName ?: "No project"} · ${l.ownerName ?: "Unassigned"}", style = CrmText.hint, color = c.muted)
                        Text("${l.stage} · added ${Fmt.ago(l.createdAt, now)}" + (l.lastActivityAt?.let { " · last worked ${Fmt.ago(it, now)}" } ?: ""), style = CrmText.hint, color = c.muted)
                        if (l.notDuplicateOf.isNotEmpty()) Text(
                            "Marked not duplicates with " + g.leads.filter { it.id in l.notDuplicateOf }.joinToString(", ") { it.name },
                            style = CrmText.hint, color = c.muted,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (l.enquiries > 1) Pill("Enquired ${l.enquiries}×", Tone.Warn)
                            if (l.callers > 0) Pill(if (l.callers >= 2) "Called by ${l.callers} people" else "${l.people.firstOrNull() ?: "Someone"} worked it", if (l.callers >= 2) Tone.Danger else Tone.Slate)
                        }
                        if (canMerge && DupRules.canKeep(g, l)) CrmButton("Keep this one", { onKeep(l) }, size = ButtonSize.Sm, enabled = !busy, icon = CrmIcons.Check)
                    }
                }
            }
            if (canMerge) CrmButton("Not duplicates", onDismiss, Modifier.fillMaxWidth(), size = ButtonSize.Sm, icon = CrmIcons.EyeOff, enabled = !busy)
        }
    }
}
