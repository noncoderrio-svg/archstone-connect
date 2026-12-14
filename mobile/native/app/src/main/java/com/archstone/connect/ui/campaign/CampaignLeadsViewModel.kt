package com.archstone.connect.ui.campaign

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.about
import com.archstone.connect.ui.calls.CallController
import com.archstone.connect.ui.calls.CallTarget
import com.archstone.connect.ui.queue.work
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CampaignUi(
    val query: String = "",
    val stage: String? = null,
    val result: String? = null,
    val list: Long? = null,
    val leads: List<LeadSummary> = emptyList(),
    val extras: Map<Long, CampaignExtra> = emptyMap(),
    val total: Int = 0,
    val page: Int = 0,
    val stageCounts: Map<String, Int> = emptyMap(),
    val resultCounts: Map<String, Int> = emptyMap(),
    val lists: List<CallListInfo> = emptyList(),
    val stages: List<String> = Domain.STAGES,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
) {
    val canLoadMore get() = leads.size < total && !loadingMore && !loading
    val filtered get() = query.isNotBlank() || stage != null || result != null || list != null
}

/** Campaign leads (web Leads.tsx in campaign mode): numbers from CP lists and old databases, with call results. */
@OptIn(FlowPreview::class)
class CampaignLeadsViewModel(private val graph: AppGraph) : ViewModel() {
    private val _ui = MutableStateFlow(CampaignUi())
    val ui: StateFlow<CampaignUi> = _ui.asStateFlow()
    private var job: Job? = null
    private var searchJob: Job? = null

    val calls = CallController(graph, viewModelScope, onSaved = { load(reset = true, quiet = true) })

    init {
        load(reset = true)
        loadLists()
        viewModelScope.launch {
            graph.directory()?.let { d -> _ui.update { it.copy(stages = Domain.STAGES + d.customStages.filter { s -> s !in Domain.STAGES }) } }
        }
        viewModelScope.launch { graph.live.topics.about("leads").debounce(600).collect { load(reset = true, quiet = true); loadLists() } }
    }

    fun setQuery(q: String) {
        _ui.update { it.copy(query = q) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch { delay(350); load(reset = true) }
    }

    fun setStage(s: String?) { _ui.update { it.copy(stage = s) }; load(reset = true) }
    fun setResult(r: String?) { _ui.update { it.copy(result = if (it.result == r) null else r) }; load(reset = true) }
    fun setList(id: Long?) { _ui.update { it.copy(list = if (it.list == id) null else id) }; load(reset = true) }
    fun clear() { _ui.update { it.copy(query = "", stage = null, result = null, list = null) }; load(reset = true) }
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(reset = true, quiet = true); loadLists() }
    fun loadMore() { if (_ui.value.canLoadMore) load(reset = false) }

    fun call(l: LeadSummary) = calls.call(CallTarget(l.id, l.name, l.phone, l.phoneMasked, l.doNotContact))

    private fun loadLists() {
        viewModelScope.launch { graph.work { callLists() }.onSuccess { r -> _ui.update { it.copy(lists = r.lists) } } }
    }

    private fun load(reset: Boolean, quiet: Boolean = false) {
        if (reset) job?.cancel() else if (job?.isActive == true) return
        val s = _ui.value
        val page = if (reset) 1 else s.page + 1
        _ui.update { if (reset) it.copy(loading = !quiet || it.leads.isEmpty(), error = null) else it.copy(loadingMore = true) }
        job = viewModelScope.launch {
            graph.work { leads(CampaignRules.query(s.query, s.stage, s.result, s.list, page)) }
                .mapCatching(CampaignRules::parse)
                .onSuccess { r ->
                    _ui.update { u ->
                        u.copy(
                            leads = if (reset) r.leads else (u.leads + r.leads).distinctBy { it.id },
                            extras = if (reset) r.extras else u.extras + r.extras,
                            total = r.total, page = page, stageCounts = r.stageCounts, resultCounts = r.resultCounts,
                            loading = false, refreshing = false, loadingMore = false, error = null,
                        )
                    }
                }
                .onFailure { e ->
                    val msg = (e as? ApiError)?.message ?: "Something went wrong. Please try again."
                    _ui.update { it.copy(loading = false, refreshing = false, loadingMore = false, error = msg) }
                }
        }
    }
}
