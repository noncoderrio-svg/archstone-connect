package com.archstone.connect.ui.hot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.ui.calls.CallController
import com.archstone.connect.ui.calls.CallTarget
import com.archstone.connect.ui.queue.Choice
import com.archstone.connect.ui.queue.work
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HotLeadsUi(
    val board: HotBoard? = null,
    val column: String? = null,
    val owner: String = "",
    val project: String = "",
    /** Managers only: who they may filter by (web: lead roles in their team). */
    val owners: List<Choice> = emptyList(),
    val projects: List<Choice> = emptyList(),
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
) {
    val selected: HotColumn? get() = board?.columns?.firstOrNull { it.key == column } ?: board?.columns?.firstOrNull()
}

/** Hot leads board (web HotLeads.tsx, GET /api/hot-board), one column at a time on a phone. */
@OptIn(FlowPreview::class)
class HotLeadsViewModel(private val graph: AppGraph, session: Session) : ViewModel() {
    private val _ui = MutableStateFlow(HotLeadsUi())
    val ui: StateFlow<HotLeadsUi> = _ui.asStateFlow()
    private var job: Job? = null

    /** Web: the owner picker is for managers (isManager). */
    val canPickOwner = session.isManager

    val calls = CallController(graph, viewModelScope, onSaved = { load(quiet = true) })

    init {
        load()
        viewModelScope.launch {
            graph.work { projects() }.onSuccess { r ->
                _ui.update { it.copy(projects = r.projects.map { p -> Choice(p.id.toString(), p.name) }) }
            }
        }
        if (canPickOwner) viewModelScope.launch {
            graph.work { directory() }.onSuccess { d ->
                _ui.update { it.copy(owners = d.callers().map { u -> Choice(u.id.toString(), u.name) }) }
            }
        }
        viewModelScope.launch { graph.live.topics.about("leads", "visits").debounce(600).collect { load(quiet = true) } }
    }

    fun setColumn(key: String) = _ui.update { it.copy(column = key) }
    fun setOwner(v: String) { _ui.update { it.copy(owner = v, column = null) }; load() }
    fun setProject(v: String) { _ui.update { it.copy(project = v, column = null) }; load() }
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun call(l: HotLead) = calls.call(CallTarget(l.id, l.name, l.phone, l.phoneMasked, l.doNotContact))

    private fun load(quiet: Boolean = false) {
        job?.cancel()
        val s = _ui.value
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            graph.work { hotBoard(HotRules.query(s.owner, s.project)) }
                .onSuccess { b ->
                    _ui.update {
                        // Keep the column the person chose; pick the most urgent one the first time.
                        val keep = it.column?.takeIf { k -> b.columns.any { c -> c.key == k } }
                        it.copy(board = b, column = keep ?: HotRules.firstColumn(b), loading = false, refreshing = false, error = null)
                    }
                }
                .onFailure { e -> _ui.update { it.copy(loading = false, refreshing = false, error = e.message) } }
        }
    }
}
