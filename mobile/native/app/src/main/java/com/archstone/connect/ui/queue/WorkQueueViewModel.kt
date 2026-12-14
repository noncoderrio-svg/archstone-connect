package com.archstone.connect.ui.queue

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.about
import com.archstone.connect.ui.calls.CallController
import com.archstone.connect.ui.calls.CallTarget
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WorkQueueUi(
    val tab: String = "fresh",
    val tabs: List<QueueTab> = emptyList(),
    /** Rows of [tab] only: never the last tab's leads under a new tab (web rule). */
    val rows: List<WorkRow>? = null,
    val today: QueueToday? = null,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
)

/** My work queue (web WorkQueue.tsx, GET /api/queue?tab=...): the person's own leads in work tabs, today's numbers. */
@OptIn(FlowPreview::class)
class WorkQueueViewModel(private val graph: AppGraph) : ViewModel() {
    private val _ui = MutableStateFlow(WorkQueueUi())
    val ui: StateFlow<WorkQueueUi> = _ui.asStateFlow()
    private var job: Job? = null

    val calls = CallController(graph, viewModelScope, onSaved = { load(quiet = true) })

    init {
        load()
        // The web page re-reads on 'leads' and 'visits'.
        viewModelScope.launch { graph.live.topics.about("leads", "visits").debounce(600).collect { load(quiet = true) } }
    }

    fun setTab(key: String) {
        if (key == _ui.value.tab) return
        _ui.update { it.copy(tab = key, rows = null, error = null) }
        load()
    }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun call(row: WorkRow) = calls.call(CallTarget(row.id, row.name, row.phone, row.phoneMasked, row.doNotContact))

    private fun load(quiet: Boolean = false) {
        job?.cancel()
        val tab = _ui.value.tab
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            graph.work { queue(mapOf("tab" to tab)) }
                .onSuccess { r ->
                    _ui.update {
                        if (it.tab != tab) it
                        else it.copy(
                            tabs = r.tabs, today = r.today, rows = if (r.tab == tab) r.rows else null,
                            loading = false, refreshing = false, error = null,
                        )
                    }
                }
                .onFailure { e -> _ui.update { it.copy(loading = false, refreshing = false, error = e.message) } }
        }
    }
}
