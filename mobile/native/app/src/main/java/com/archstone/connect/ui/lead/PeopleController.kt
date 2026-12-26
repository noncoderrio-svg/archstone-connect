package com.archstone.connect.ui.lead

import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.data.call
import com.archstone.connect.ui.admin.calls.CallsAdminApi
import com.archstone.connect.ui.admin.calls.long
import com.archstone.connect.ui.admin.calls.obj
import com.archstone.connect.ui.admin.calls.objs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

data class PeopleUi(
    /** Null until the server sent it, and for ever for someone it answers "Not found". */
    val page: PeoplePage? = null,
    /** Shown to an admin only. */
    val error: String? = null,
    /** Whose work is on screen; null = everyone. */
    val person: Long? = null,
    val work: List<WorkRow> = emptyList(),
    val workMore: Boolean = false,
    val calls: List<JsonObject> = emptyList(),
    val callsPage: Int = 1,
    val callsMore: Boolean = false,
    /** What the server lets this person do with the calls (listen, manage, edit). */
    val can: JsonObject? = null,
    val timelineLoading: Boolean = false,
    val timelineError: String? = null,
    val olderLoading: Boolean = false,
    val busy: Boolean = false,
    val options: PeopleOptions? = null,
    val optionsError: String? = null,
) {
    val chosen: PersonCard? get() = page?.people?.firstOrNull { it.userId == person }
    val timeline: List<SharedRules.Entry> get() = SharedRules.merge(work, workMore, calls, callsMore)
}

/** The people on a shared lead and their combined timeline, for an admin (everyone) or a manager (their own people). */
class PeopleController(
    private val graph: AppGraph,
    private val scope: CoroutineScope,
    private val session: Session,
    private val leadId: Long,
    private val say: (String) -> Unit,
    private val onChanged: () -> Unit,
) {
    private val _ui = MutableStateFlow(PeopleUi())
    val ui: StateFlow<PeopleUi> = _ui.asStateFlow()
    private val api get() = SharedLeads.api(graph.client)
    private val callsApi by lazy { CallsAdminApi(graph.client) }
    private var pageJob: Job? = null
    private var timelineJob: Job? = null

    /** Reads the cards again. Someone who may not see the page never hears about it: no error, no empty box. */
    fun refresh(x: LeadExtras) {
        if (!SharedRules.mayAsk(session, x)) { clear(); return }
        reload()
    }

    fun reload() {
        pageJob?.cancel()
        pageJob = scope.launch {
            call { api.people(leadId) }
                .onSuccess { show(it) }
                .onFailure { e -> if (SharedRules.isAdmin(session)) _ui.update { it.copy(error = e.message) } else clear() }
        }
    }

    private fun clear() {
        timelineJob?.cancel()
        _ui.value = PeopleUi()
    }

    private fun show(page: PeoplePage) {
        // The person being looked at may have been removed meanwhile.
        _ui.update { u -> u.copy(page = page, error = null, person = u.person?.takeIf { id -> page.people.any { it.userId == id } || page.earlier.any { it.userId == id } }) }
        if (SharedRules.showPeople(session, page)) loadTimeline(quiet = true)
    }

    fun choose(person: Long?) {
        if (_ui.value.person == person) return
        _ui.update { it.copy(person = person, work = emptyList(), workMore = false, calls = emptyList(), callsPage = 1, callsMore = false) }
        loadTimeline(quiet = false)
    }

    private suspend fun readCalls(person: Long?, page: Int): Result<JsonObject?> =
        if (!session.on("calls") || session.viewOnly) Result.success(null)
        else call { callsApi.get("leads/$leadId/calls?" + CallsAdminApi.q("page" to page.toString(), "page_size" to SharedRules.PAGE.toString(), "person" to person?.toString())) }

    private fun more(d: JsonObject?, page: Int) = d != null && d.long("total") > page.toLong() * d.long("page_size", SharedRules.PAGE.toLong())

    fun loadTimeline(quiet: Boolean) {
        val person = _ui.value.person
        timelineJob?.cancel()
        _ui.update { it.copy(timelineLoading = !quiet || it.work.isEmpty() && it.calls.isEmpty(), timelineError = null, olderLoading = false) }
        timelineJob = scope.launch {
            val calls = async { readCalls(person, 1) }
            val work = call { api.work(leadId, person) }
            val c = calls.await()
            _ui.update { u ->
                if (u.person != person) return@update u
                val w = work.getOrNull()
                val d = c.getOrNull()
                val rows = SharedRules.callsOf(d.objs("rows"), person)
                val callsMore = more(d, 1)
                val keptCalls = if (d == null) u.calls.takeIf { c.isFailure }.orEmpty() else SharedRules.keepOlderCalls(rows, callsMore, u.calls)
                u.copy(
                    work = w?.let { SharedRules.keepOlderWork(it, u.work) } ?: u.work,
                    // Once "Show older" reached the end, a refresh of the top page does not bring the button back.
                    workMore = if (w == null) u.workMore else w.more && (u.workMore || u.work.isEmpty() || w.rows.none { r -> u.work.any { it.id == r.id } }),
                    calls = keptCalls,
                    callsPage = if (keptCalls.size > rows.size) u.callsPage else 1,
                    callsMore = if (d == null) u.callsMore && c.isFailure else if (keptCalls.size > rows.size) more(d, u.callsPage) else callsMore,
                    can = d?.obj("can") ?: u.can,
                    timelineLoading = false,
                    timelineError = (work.exceptionOrNull() ?: c.exceptionOrNull())?.message,
                )
            }
        }
    }

    fun loadOlder() {
        val s = _ui.value
        if (s.olderLoading || timelineJob?.isActive == true || (!s.workMore && !s.callsMore)) return
        _ui.update { it.copy(olderLoading = true, timelineError = null) }
        timelineJob = scope.launch {
            val calls = async { if (s.callsMore) readCalls(s.person, s.callsPage + 1) else null }
            val work = if (s.workMore) call { api.work(leadId, s.person, before = s.work.minOfOrNull { it.id }) } else null
            val c = calls.await()
            _ui.update { u ->
                if (u.person != s.person) return@update u
                val w = work?.getOrNull()
                val d = c?.getOrNull()
                u.copy(
                    work = if (w == null) u.work else (u.work + w.rows).distinctBy { it.id },
                    workMore = w?.more ?: u.workMore,
                    calls = if (d == null) u.calls else (u.calls + SharedRules.callsOf(d.objs("rows"), s.person)).distinctBy { it["key"] },
                    callsPage = if (d == null) u.callsPage else s.callsPage + 1,
                    callsMore = if (d == null) u.callsMore else more(d, s.callsPage + 1),
                    olderLoading = false,
                    timelineError = (work?.exceptionOrNull() ?: c?.exceptionOrNull())?.message,
                )
            }
        }
    }

    // ---------- Admin changes (the server answers each with the page as it is now) ----------

    private fun change(done: String, after: () -> Unit, block: suspend () -> PeoplePage) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        scope.launch {
            call { block() }
                .onSuccess { page -> pageJob?.cancel(); show(page); after(); say(done); onChanged() }
                .onFailure { e -> say(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }

    fun setProject(p: PersonCard, project: ProjectPick, after: () -> Unit) =
        change("${p.name} now works ${project.name}.", after) { api.change(leadId, p.userId, SharedRules.projectChange(project.id)) }

    fun makeMain(p: PersonCard, after: () -> Unit) = change("${p.name} is the main person.", after) { api.change(leadId, p.userId, SharedRules.mainChange()) }

    /** The open visits and follow-ups of someone else on this lead, or who was on it, go to this person. */
    fun giveWork(p: PersonCard, from: SharedRules.WorkOwner, after: () -> Unit) =
        change("${p.name} has the open work now.", after) { api.change(leadId, p.userId, SharedRules.workChange(from.id)) }

    fun setOpen(p: PersonCard, open: Boolean, after: () -> Unit) =
        change(if (open) "${p.name}'s part is open again." else "${p.name}'s part is closed.", after) { api.change(leadId, p.userId, SharedRules.statusChange(open)) }

    fun remove(p: PersonCard, after: () -> Unit) = change("${p.name} was removed from this lead.", after) { api.remove(leadId, p.userId) }

    fun stopEveryone(on: Boolean, reason: String, after: () -> Unit) =
        change(if (on) "Everyone is stopped on this lead." else "Stop everyone was undone.", after) { api.stop(leadId, StopBody(on, reason.trim().take(300))) }

    /** Read each time the share sheet opens: who is on duty changes through the day. */
    fun loadOptions() {
        _ui.update { it.copy(options = null, optionsError = null) }
        scope.launch {
            call { api.options(leadId) }
                .onSuccess { o -> _ui.update { it.copy(options = o) } }
                .onFailure { e -> _ui.update { it.copy(optionsError = e.message ?: "The people could not be loaded.") } }
        }
    }

    fun add(picks: Map<Long, Long?>, after: () -> Unit) =
        change("Added ${picks.size} ${if (picks.size == 1) "person" else "people"}.", after) { api.add(leadId, AddPeopleBody(SharedRules.pickList(picks))) }

    /** The first share of this lead. A refusal comes back as a skipped lead with its reason: that is not a success. */
    fun share(onDuty: Boolean, picks: Map<Long, Long?>, main: Long?, after: () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        scope.launch {
            call { api.share(SharedRules.shareBody(listOf(leadId), onDuty, picks, main)) }
                .onSuccess { r ->
                    if (r.shared.isEmpty()) say(r.skipped.firstOrNull()?.reason ?: "Nothing was shared.")
                    else { after(); say("Shared with ${r.people.size} people."); onChanged() }
                }
                .onFailure { e -> say(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }
}
