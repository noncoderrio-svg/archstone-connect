package com.archstone.connect.ui.followups

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.Domain
import com.archstone.connect.data.FollowupCounts
import com.archstone.connect.data.FollowupTask
import com.archstone.connect.data.Session
import com.archstone.connect.data.SnoozeBody
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.account.manageService
import com.archstone.connect.ui.calls.CallController
import com.archstone.connect.ui.calls.CallTarget
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import retrofit2.http.GET
import java.time.Instant

/** GET /api/projects (server/routes/sales.ts), for the Project filter. Only id and name are used here. */
interface FollowUpsApi {
    @GET("projects") suspend fun projects(): FollowProjects
}

@Serializable data class FollowProject(val id: Long = 0, val name: String = "")
@Serializable data class FollowProjects(val projects: List<FollowProject> = emptyList())

enum class FollowView(val key: String, val label: String) { Overdue("overdue", "Overdue"), Today("today", "Today"), Upcoming("upcoming", "Upcoming"), Done("done", "Done") }

data class FollowUi(
    val view: FollowView = FollowView.Today,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val tasks: List<FollowupTask> = emptyList(),
    val counts: FollowupCounts = FollowupCounts(),
    /** Every follow-up type the CRM has (the Action filter). */
    val types: List<String> = emptyList(),
    val error: String? = null,
    val working: Set<Long> = emptySet(),
    val filters: FollowUpRules.Filters = FollowUpRules.Filters(),
    /** What is in the search box now (the list follows it a moment later). */
    val search: String = "",
    val projects: List<FollowProject> = emptyList(),
    val owners: List<DirectoryUser> = emptyList(),
    /** Managers see everyone's follow-ups, the owner on each card and the "Assigned to" filter. */
    val manager: Boolean = false,
    /** Long-press selection for bulk Done / Tomorrow 10 am. */
    val picked: Set<Long> = emptySet(),
    /** Marked done and waiting out the Undo time: hidden from the list, not sent yet. */
    val leaving: Set<Long> = emptySet(),
    val bulkBusy: Boolean = false,
) {
    val visible: List<FollowupTask> get() = tasks.filterNot { it.id in leaving }
    val open: Boolean get() = view != FollowView.Done
    val chosen: Set<Long> get() = FollowUpRules.chosen(picked, visible.map { it.id })
    val selecting: Boolean get() = open && chosen.isNotEmpty()
}

/** One-off messages for the screen: a toast, or a toast with Undo for follow-ups waiting to be marked done. */
sealed interface FollowEvent {
    data class Toast(val text: String) : FollowEvent
    data class Undo(val batch: Long, val text: String) : FollowEvent
}

/**
 * The Follow-ups screen's state (web pages/FollowUps.tsx): status views with counts, search and filters, Done with
 * Undo, Snooze / Reschedule, and bulk Done / Tomorrow 10 am. Every write is the server's own route; a success
 * toast shows only after the server said yes.
 */
@OptIn(FlowPreview::class)
class FollowUpsViewModel(private val graph: AppGraph, private val undoMs: Long = UNDO_MS) : ViewModel() {
    private val _ui = MutableStateFlow(FollowUi(manager = graph.auth.session?.isManager == true))
    val ui: StateFlow<FollowUi> = _ui.asStateFlow()
    private val _events = MutableSharedFlow<FollowEvent>(extraBufferCapacity = 16)
    val events = _events.asSharedFlow()
    private var job: Job? = null
    private var picked = false
    private var searchJob: Job? = null
    private val api by lazy { runCatching { graph.manageService<FollowUpsApi>() }.getOrNull() }

    private data class Batch(val ids: List<Long>, val job: Job)
    private val batches = mutableMapOf<Long, Batch>()
    private var nextBatch = 1L

    val calls = CallController(graph, viewModelScope, onSaved = { load(quiet = true) })

    init {
        load()
        loadChoices()
        viewModelScope.launch { graph.live.topics.about("leads", "notifications", "tasks").debounce(600).collect { load(quiet = true) } }
    }

    /** The signed-in person, when the shell passes it (managers get the Assigned to filter). */
    fun useSession(s: Session) {
        if (_ui.value.manager == s.isManager) return
        _ui.update { it.copy(manager = s.isManager, filters = if (s.isManager) it.filters else it.filters.copy(owner = null)) }
        if (s.isManager) loadOwners()
    }

    private fun loadChoices() {
        viewModelScope.launch {
            api?.let { a -> call { a.projects() }.onSuccess { r -> _ui.update { it.copy(projects = r.projects) } } }
        }
        if (_ui.value.manager) loadOwners()
    }

    private fun loadOwners() {
        viewModelScope.launch {
            call { graph.client.api.directory() }.onSuccess { d -> _ui.update { it.copy(owners = FollowUpRules.ownerChoices(d.users)) } }
        }
    }

    fun setView(v: FollowView) { picked = true; _ui.update { it.copy(view = v, tasks = emptyList(), picked = emptySet()) }; load() }
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    /** The list follows the search box 400 ms after the last key (the wait runs off the main thread). */
    fun setSearch(q: String) {
        _ui.update { it.copy(search = q) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            withContext(Dispatchers.Default) { delay(SEARCH_MS) }
            if (_ui.value.filters.q == q.trim()) return@launch
            _ui.update { it.copy(filters = it.filters.copy(q = q.trim()), picked = emptySet()) }
            load()
        }
    }

    fun setFilters(f: FollowUpRules.Filters) {
        _ui.update { it.copy(filters = f.copy(q = it.filters.q), picked = emptySet(), tasks = emptyList()) }
        load()
    }

    /** Clears every filter (and the search) but keeps the status view, like the web's Clear. */
    fun clearFilters() {
        searchJob?.cancel()
        _ui.update { it.copy(filters = FollowUpRules.Filters(), search = "", picked = emptySet(), tasks = emptyList()) }
        load()
    }

    fun load(quiet: Boolean = false) {
        job?.cancel()
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            val s = _ui.value
            call { graph.client.api.followups(FollowUpRules.query(s.view, s.filters, Instant.now())) }
                .onSuccess { r ->
                    _ui.update { it.copy(loading = false, refreshing = false, tasks = r.tasks, counts = r.counts, types = r.types.ifEmpty { it.types }, error = null) }
                    // First open: start on Overdue when anything is late (that's what needs doing first).
                    if (!picked && _ui.value.view == FollowView.Today && r.counts.overdue > 0) { picked = true; setView(FollowView.Overdue) }
                }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, error = e.message) }
                }
        }
    }

    // ---------- Selection ----------

    fun togglePick(id: Long) = _ui.update { if (it.open) it.copy(picked = FollowUpRules.toggle(it.chosen, id)) else it }
    fun pickAll() = _ui.update { if (it.open) it.copy(picked = it.visible.map { t -> t.id }.toSet()) else it }
    fun clearPicks() = _ui.update { it.copy(picked = emptySet()) }

    // ---------- Done, with Undo ----------

    /**
     * Done leaves the list at once and can be undone for a few seconds before it is sent (web useDeferredDone). The
     * send runs on the app's scope, so leaving the screen never loses it; "Follow-up completed" shows only after the
     * server said yes.
     */
    fun markDone(ids: Collection<Long>) {
        val s = _ui.value
        val fresh = ids.filter { it !in s.leaving && s.tasks.any { t -> t.id == it } }
        if (fresh.isEmpty()) return
        val b: Long
        synchronized(batches) { b = nextBatch++ }
        _ui.update { it.copy(leaving = it.leaving + fresh, picked = it.picked - fresh.toSet()) }
        val sending = graph.scope.launch {
            delay(undoMs)
            commit(b)
        }
        synchronized(batches) { batches[b] = Batch(fresh, sending) }
        _events.tryEmit(FollowEvent.Undo(b, FollowUpRules.pendingDoneText(fresh.size)))
    }

    fun complete(t: FollowupTask) = markDone(listOf(t.id))

    /** Undo: puts the follow-ups back. Does nothing once they are on their way to the server. */
    fun undo(batch: Long) {
        val gone = synchronized(batches) { batches.remove(batch) } ?: return
        gone.job.cancel()
        _ui.update { it.copy(leaving = it.leaving - gone.ids.toSet()) }
    }

    /** Sends every batch still waiting (the screen is being left for good). */
    fun flushDone() {
        val waiting = synchronized(batches) { batches.keys.toList() }
        waiting.forEach { b -> graph.scope.launch { commit(b) } }
    }

    private suspend fun commit(batch: Long) {
        val b = synchronized(batches) { batches.remove(batch) } ?: return
        var failed: String? = null
        val ok = mutableListOf<Long>()
        for (id in b.ids) {
            call { graph.client.api.completeTask(id) }
                .onSuccess { ok += id }
                .onFailure { e -> failed = e.message ?: "Could not save. Please try again." }
        }
        _ui.update { it.copy(tasks = it.tasks.filterNot { t -> t.id in ok }, leaving = it.leaving - b.ids.toSet()) }
        if (ok.isNotEmpty()) _events.tryEmit(FollowEvent.Toast(FollowUpRules.doneText(ok.size)))
        failed?.let { _events.tryEmit(FollowEvent.Toast(it)) }
        if (ok.isNotEmpty()) graph.live.emit("tasks")
        load(quiet = true)
    }

    // ---------- Snooze / Reschedule ----------

    private fun work(id: Long, done: String, block: suspend () -> Unit) {
        if (id in _ui.value.working) return
        _ui.update { it.copy(working = it.working + id) }
        viewModelScope.launch {
            call { block() }
                .onSuccess {
                    _ui.update { it.copy(tasks = it.tasks.filterNot { t -> t.id == id }) }
                    _events.tryEmit(FollowEvent.Toast(done))
                    graph.live.emit("tasks")
                    load(quiet = true)
                }
                .onFailure { e -> _events.tryEmit(FollowEvent.Toast(e.message ?: "Something went wrong. Please try again.")) }
            _ui.update { it.copy(working = it.working - id) }
        }
    }

    /** A quick choice from the Snooze menu (minutes, or a set time). */
    fun snooze(t: FollowupTask, s: Domain.Snooze) = work(t.id, "Follow-up moved") {
        graph.client.api.snoozeTask(t.id, SnoozeBody(minutes = s.minutes, dueAt = s.at?.let { CrmTime.toDb(it) }))
    }

    /** "Choose date and time": the server refuses a time that has passed, and so does the sheet. */
    fun reschedule(t: FollowupTask, at: Instant) = work(t.id, "Follow-up moved") {
        graph.client.api.snoozeTask(t.id, SnoozeBody(dueAt = CrmTime.toDb(at)))
    }

    /** Bulk "Tomorrow 10 am" (India time), every chosen follow-up at once. */
    fun moveTomorrow(ids: Collection<Long>) {
        val list = ids.toList()
        if (list.isEmpty() || _ui.value.bulkBusy) return
        _ui.update { it.copy(bulkBusy = true) }
        val due = CrmTime.toDb(FollowUpRules.tomorrowMorning(Instant.now()))
        viewModelScope.launch {
            val results = list.map { id -> async { call { graph.client.api.snoozeTask(id, SnoozeBody(dueAt = due)) } } }.awaitAll()
            val failure = results.firstOrNull { it.isFailure }?.exceptionOrNull()
            if (failure == null) {
                _events.tryEmit(FollowEvent.Toast(FollowUpRules.movedTomorrowText(list.size)))
                _ui.update { it.copy(picked = emptySet()) }
            } else {
                _events.tryEmit(FollowEvent.Toast(failure.message ?: "Something went wrong. Please try again."))
            }
            if (results.any { it.isSuccess }) graph.live.emit("tasks")
            _ui.update { it.copy(bulkBusy = false) }
            load(quiet = true)
        }
    }

    fun callLead(t: FollowupTask) {
        val id = t.leadId ?: return
        calls.call(CallTarget(id, t.leadName ?: "Lead", t.phone, t.masked, false))
    }

    override fun onCleared() {
        flushDone()
        super.onCleared()
    }

    companion object {
        /** How long Done can be undone before it is sent (web useDeferredDone's 4 seconds). */
        const val UNDO_MS = 4000L
        const val SEARCH_MS = 400L
    }
}
