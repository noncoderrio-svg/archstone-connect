package com.archstone.connect.ui.lead

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.LabelsBody
import com.archstone.connect.data.LeadDetail
import com.archstone.connect.data.LiveViewer
import com.archstone.connect.data.NextAction
import com.archstone.connect.data.NoteBody
import com.archstone.connect.data.PresenceBody
import com.archstone.connect.data.Session
import com.archstone.connect.data.StageBody
import com.archstone.connect.data.TaskBody
import com.archstone.connect.data.TemperatureBody
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import com.archstone.connect.ui.calls.CallController
import com.archstone.connect.ui.calls.CallTarget
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody

data class LeadUi(
    val loading: Boolean = true,
    val detail: LeadDetail? = null,
    val next: NextAction? = null,
    val error: String? = null,
    /** Others on this lead right now (from the presence heartbeat; never includes me). */
    val live: List<LiveViewer> = emptyList(),
    val busy: Boolean = false,
    val refreshing: Boolean = false,
    val labelColors: Map<String, String> = emptyMap(),
    val stages: List<String> = com.archstone.connect.data.Domain.STAGES,
    /** What only the lead page shows (documents, requests, booking, consent...), from the same GET /leads/:id. */
    val extras: LeadExtras = LeadExtras(),
    /** PAN and Aadhaar (only for people with kyc.view, KYC number checks on). */
    val kyc: KycNumbers? = null,
    val matches: MatchesResponse? = null,
    /** The AI summary of this lead's own history, once asked for. */
    val summary: String? = null,
    val summarizing: Boolean = false,
    val people: PeopleDirectory? = null,
    val projects: List<ProjectPick>? = null,
    val partners: List<PartnerRow>? = null,
    /** Units of one project, for Book unit and Cost sheet (project id to its units). */
    val units: Pair<Long, List<UnitPick>>? = null,
    val uploading: Boolean = false,
    /** Set when a reassignment needs a reason (server 428): the server's own words. */
    val assignReason: String? = null,
)

@OptIn(FlowPreview::class)
class LeadDetailViewModel(internal val graph: AppGraph, val session: Session, val leadId: Long) : ViewModel() {
    private val _ui = MutableStateFlow(LeadUi())
    val ui: StateFlow<LeadUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()
    /** A flat was booked at once (not sent for approval): the lead's name, for the "Booked!" celebration. */
    private val _wins = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val wins: SharedFlow<String> = _wins.asSharedFlow()

    @Volatile private var visible = false
    @Volatile private var calling = false
    private var beatJob: Job? = null

    /** The people on a shared lead (admins, and managers for their own people). Empty for everyone else. */
    val people = PeopleController(graph, viewModelScope, session, leadId, say = { _messages.tryEmit(it) }, onChanged = { load(quiet = true) })

    /** Whose part the next site visit is for, chosen by an admin on a shared lead just before the visit sheet opens. */
    var visitFor: PersonCard? = null

    val calls = CallController(
        graph, viewModelScope,
        onCalling = { _, on -> calling = on; syncHeartbeat() },
        onSaved = { load(quiet = true) },
        idleMode = "viewing",
    )

    init {
        load()
        viewModelScope.launch {
            graph.directory()?.let { d ->
                _ui.update { it.copy(labelColors = d.labels.associate { l -> l.name to l.color }, stages = com.archstone.connect.data.Domain.STAGES + d.customStages) }
            }
        }
        viewModelScope.launch { graph.live.topics.about("leads", "inbox", "visits", "approvals").debounce(500).collect { load(quiet = true) } }
        viewModelScope.launch { graph.live.topics.about("presence").debounce(300).collect { refreshLive() } }
    }

    fun load(quiet: Boolean = false) {
        if (!quiet) _ui.update { it.copy(loading = it.detail == null, error = null) }
        viewModelScope.launch {
            val next = async { call { graph.client.api.nextAction(leadId) }.getOrNull() }
            call { Leads.parse(leadApi.leadRaw(leadId)) }
                .onSuccess { (d, x) ->
                    _ui.update { it.copy(loading = false, detail = d, extras = x, error = null, live = d.live) }
                    loadSideCards()
                    people.refresh(x)
                }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, error = e.message) }
                }
            _ui.update { it.copy(next = next.await() ?: it.next, refreshing = false) }
        }
    }

    private val leadApi get() = Leads.api(graph)

    /** KYC numbers and matching homes: their own reads, only when this person may see them (web KycNumbers, MatchingHomes). */
    private fun loadSideCards() {
        viewModelScope.launch {
            if (LeadRules.showKycNumbers(session)) call { leadApi.kyc(leadId) }.onSuccess { k -> _ui.update { it.copy(kyc = k) } }
        }
        viewModelScope.launch {
            if (session.on("projects")) call { leadApi.matches(leadId) }.onSuccess { m -> _ui.update { it.copy(matches = m) } }
        }
    }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    // ---- Presence: "viewing" every 20 s while on screen, "calling" while a call is on (even off screen) ----

    fun setVisible(on: Boolean) { visible = on; syncHeartbeat() }

    private fun syncHeartbeat() {
        val keep = visible || calling
        if (keep && beatJob?.isActive != true) {
            beatJob = viewModelScope.launch {
                while (isActive) {
                    beat(if (calling) "calling" else "viewing")
                    delay(HEARTBEAT_MS)
                }
            }
        } else if (keep) {
            viewModelScope.launch { beat(if (calling) "calling" else "viewing") }
        } else {
            beatJob?.cancel()
            beatJob = null
            graph.scope.launch { call { graph.client.api.presence(leadId, PresenceBody("leave")) } }
        }
    }

    private suspend fun beat(mode: String) {
        call { graph.client.api.presence(leadId, PresenceBody(mode)) }.onSuccess { r -> _ui.update { it.copy(live = r.live) } }
    }

    private suspend fun refreshLive() {
        call { graph.client.api.leadsLive(leadId.toString()) }.onSuccess { r -> _ui.update { it.copy(live = r.live[leadId.toString()].orEmpty()) } }
    }

    override fun onCleared() {
        // The screen is gone: say so (the view model's own scope is already cancelled).
        graph.scope.launch { call { graph.client.api.presence(leadId, PresenceBody("leave")) } }
        super.onCleared()
    }

    // ---- Actions ----

    fun startCall() {
        val l = _ui.value.detail?.lead ?: return
        calls.call(CallTarget(l.id, l.name, l.phone, l.phoneMasked, l.doNotContact))
    }

    /** The CRM's office line (telephony on and the person may use it): their phone rings first, then the customer. */
    fun startOfficeCall() {
        val l = _ui.value.detail?.lead ?: return
        calls.call(CallTarget(l.id, l.name, l.phone, l.phoneMasked, l.doNotContact), office = true)
    }

    /** "Log call": save a call made outside the app (web Log call modal), with the same result sheet. */
    fun logCall() {
        val l = _ui.value.detail?.lead ?: return
        calls.openResult(l.id, l.name, dialer = false)
    }

    // [person]: whose part of a shared lead this is for. Only an admin on a shared lead is asked; null everywhere else.

    fun setLabels(labels: List<String>, person: Long? = null, after: () -> Unit) =
        act("Labels saved.", { graph.client.api.setLabels(leadId, LabelsBody(labels.map { it.trim().take(30) }.filter { it.isNotEmpty() }.distinct().take(12), person)) }, after)

    /** SMS / email opened from the lead page: the server logs it on the timeline (web smsLink / emailLink onClick). */
    fun touched(channel: String) {
        viewModelScope.launch { call { graph.client.api.touch(leadId, mapOf("channel" to channel)) } }
    }

    private fun act(done: String, block: suspend () -> Unit, after: () -> Unit = {}) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { block() }
                .onSuccess { _messages.tryEmit(done); after(); load(quiet = true) }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }

    fun addNote(text: String, person: Long? = null, after: () -> Unit) =
        act("Note added.", { graph.client.api.addNote(leadId, NoteBody(text.trim().take(2000), person)) }, after)

    fun setStage(stage: String, lostReason: String?, person: Long? = null, after: () -> Unit) =
        act("Stage changed to $stage.", { graph.client.api.setStage(leadId, StageBody(stage, lostReason, person)) }, after)

    fun setTemperature(t: String?, person: Long? = null, after: () -> Unit) =
        act(if (t == null) "Temperature cleared." else "Marked $t.", { graph.client.api.setTemperature(leadId, TemperatureBody(t, person)) }, after)

    fun addTask(type: String, at: Instant, notes: String, person: Long? = null, after: () -> Unit) =
        act("Follow-up added.", { graph.client.api.addTask(leadId, TaskBody(type, CrmTime.toDb(at), notes.trim().take(500).ifEmpty { null }, person)) }) {
            graph.live.emit("tasks") // follow-up alarms on this phone are re-synced (alerts/FollowUpSync)
            after()
        }

    fun completeTask(id: Long) = act("Follow-up done.", { graph.client.api.completeTask(id) }) { graph.live.emit("tasks") }

    // ---- The rest of the web lead page ----

    /**
     * Edit requirement (web EditModal): PATCH /leads/:id with every field; "Lead updated" only once the server says so.
     * [opened]: an admin on a shared lead sends only what changed since the form opened. Null = one owner.
     */
    fun saveEdit(f: LeadRules.EditForm, opened: LeadRules.EditForm? = null, after: () -> Unit) {
        val body = if (opened == null) LeadRules.editBody(f) else LeadRules.sharedEditBody(f, opened)
        if (body.isEmpty()) after() else act("Lead updated.", { leadApi.patchLead(leadId, body) }, after)
    }

    fun toggleDoNotContact() {
        val on = _ui.value.detail?.lead?.doNotContact ?: return
        act(if (on) "Do not contact removed." else "Marked do not contact.", {
            leadApi.patchLead(leadId, kotlinx.serialization.json.buildJsonObject { put("do_not_contact", kotlinx.serialization.json.JsonPrimitive(!on)) })
        })
    }

    fun addManagerNote(text: String, after: () -> Unit) =
        act("Manager note added.", { leadApi.managerNote(leadId, TextBody(text.trim().take(1000))) }, after)

    fun handoff(salesId: Long, notes: String, after: () -> Unit) =
        act("Lead handed to closing manager.", { leadApi.handoff(leadId, HandoffBody(salesId, notes.trim().take(1000))) }, after)

    /** Lists for the sheets, read when a sheet opens. */
    fun loadPeople() {
        if (_ui.value.people != null) return
        viewModelScope.launch { call { leadApi.directory() }.onSuccess { d -> _ui.update { it.copy(people = d) } }.onFailure { e -> _messages.tryEmit(e.message ?: "") } }
    }

    fun loadProjects() {
        if (_ui.value.projects != null) return
        viewModelScope.launch { call { leadApi.projects() }.onSuccess { p -> _ui.update { it.copy(projects = p.projects) } }.onFailure { e -> _messages.tryEmit(e.message ?: "") } }
    }

    fun loadPartners() {
        if (_ui.value.partners != null || !session.can("partner.manage")) return
        viewModelScope.launch { call { leadApi.partners() }.onSuccess { p -> _ui.update { it.copy(partners = p.partners) } } }
    }

    fun loadUnits(projectId: Long) {
        viewModelScope.launch {
            call { leadApi.units(projectId) }.onSuccess { u -> _ui.update { it.copy(units = projectId to u.units) } }
                .onFailure { e -> _messages.tryEmit(e.message ?: "") }
        }
    }

    /**
     * Change "Assigned to" (POST /leads/assign). A protected lead (hot, follow-up, visit, negotiation, booked) comes back
     * 428 with the server's words: the sheet then asks for a reason and sends again (web lib/assign.ts).
     */
    fun assign(ownerId: Long, reason: String?, after: () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { leadApi.assign(AssignBody(listOf(leadId), ownerId, reason?.trim()?.takeIf { it.isNotEmpty() })) }
                .onSuccess { _ui.update { it.copy(assignReason = null) }; _messages.tryEmit("Lead reassigned."); after(); load(quiet = true) }
                .onFailure { e ->
                    if ((e as? ApiError)?.status == 428) _ui.update { it.copy(assignReason = e.message) }
                    else _messages.tryEmit(e.message ?: "Something went wrong. Please try again.")
                }
            _ui.update { it.copy(busy = false) }
        }
    }

    fun clearAssignReason() = _ui.update { it.copy(assignReason = null) }

    /** Book unit (web BookingModal): "Flat booked" for an admin, "Booking sent for approval" for anyone else. */
    fun book(unitId: Long, amount: Double, discount: Double, note: String, person: Long? = null, after: () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { leadApi.book(unitId, BookBody(leadId, amount, discount, note.trim().take(500), person)) }
                .onSuccess { r ->
                    _messages.tryEmit(if (r.status == "booked") "Flat booked." else "Booking sent for approval.")
                    if (r.status == "booked") _wins.tryEmit(_ui.value.detail?.lead?.name.orEmpty())
                    graph.live.emit("approvals")
                    after(); load(quiet = true)
                }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }

    fun saveKyc(pan: String, aadhaar: String, after: () -> Unit) =
        act("KYC details saved.", { leadApi.saveKyc(leadId, LeadRules.kycBody(pan, aadhaar)) }) { after(); reloadKyc() }

    fun removeKyc(field: String) =
        act("Removed.", { leadApi.saveKyc(leadId, kotlinx.serialization.json.buildJsonObject { put(field, kotlinx.serialization.json.JsonNull) }) }) { reloadKyc() }

    private fun reloadKyc() {
        viewModelScope.launch { call { leadApi.kyc(leadId) }.onSuccess { k -> _ui.update { it.copy(kyc = k) } } }
    }

    fun reviewDocument(id: Long, status: String) =
        act(if (status == "verified") "Document verified." else "Document rejected.", { leadApi.reviewDocument(id, ReviewBody(status)) })

    fun documentToDrive(id: Long) = act("Copied to Google Drive.", { leadApi.documentToDrive(id) })

    fun deleteDocument(id: Long, after: () -> Unit = {}) = act("File deleted.", { leadApi.deleteDocument(id) }, after)

    fun saveToGoogle() = act("Saved to Google Contacts.", { leadApi.googleContact(leadId) })

    fun setPartner(id: Long?) = act("Partner updated.", { leadApi.setPartner(leadId, PartnerBody(id)) })

    fun summarize() {
        if (_ui.value.summarizing) return
        _ui.update { it.copy(summarizing = true) }
        viewModelScope.launch {
            call { leadApi.aiSummary(leadId) }
                .onSuccess { r -> _ui.update { it.copy(summary = r.text) } }
                .onFailure { e -> _messages.tryEmit(e.message ?: "The AI couldn't answer. Please try again.") }
            _ui.update { it.copy(summarizing = false) }
        }
    }

    /** Erase personal data (lead.delete): cannot be undone; the screen asks first. */
    fun erase(after: () -> Unit) = act("Personal data erased.", { leadApi.erase(leadId) }, after)

    /**
     * Upload a KYC document (web Documents): the file's bytes as the raw body of POST /leads/:id/documents?type=&name=.
     * Only PDF, JPG or PNG up to 10 MB; the server checks the bytes again.
     */
    fun uploadDocument(resolver: android.content.ContentResolver, uri: android.net.Uri, type: String) {
        if (_ui.value.uploading) return
        _ui.update { it.copy(uploading = true) }
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    var name = "document"
                    var size = -1L
                    runCatching {
                        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                            if (c.moveToFirst()) { c.getString(0)?.let { name = it }; if (!c.isNull(1)) size = c.getLong(1) }
                        }
                    }
                    if (size > LeadRules.MAX_DOCUMENT_BYTES) throw ApiError(413, "That file is over 10 MB. Choose a smaller one.")
                    val bytes = resolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > LeadRules.MAX_DOCUMENT_BYTES) throw ApiError(413, "That file is over 10 MB. Choose a smaller one.")
                        }
                        out.toByteArray()
                    } ?: throw ApiError(-1, "The file could not be opened.")
                    if (bytes.isEmpty()) throw ApiError(400, "The file is empty.")
                    val url = graph.client.serverUrl.resolve("api/leads/$leadId/documents")!!.newBuilder()
                        .addQueryParameter("type", type).addQueryParameter("name", name.take(160)).build()
                    val mime = resolver.getType(uri) ?: "application/octet-stream"
                    val body = bytes.toRequestBody(mime.toMediaTypeOrNull())
                    graph.client.http.newCall(okhttp3.Request.Builder().url(url).post(body).build()).execute().use { r ->
                        if (!r.isSuccessful) throw ApiError(r.code, com.archstone.connect.data.errorMessage(r.code, r.body?.string()))
                    }
                }
            }
            result.onSuccess { _messages.tryEmit("Document uploaded."); load(quiet = true) }
                .onFailure { e -> _messages.tryEmit((e as? ApiError)?.message ?: "The upload stopped. Check your internet and try again.") }
            _ui.update { it.copy(uploading = false) }
        }
    }

    /** Opens a KYC document (kyc.view; every look is logged by the server) from the app's private cache. */
    fun fetchDocument(cacheDir: java.io.File, d: LeadDocument, onReady: (java.io.File, String) -> Unit) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(cacheDir, "attachments").apply { mkdirs() }
                    dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.delete() }
                    val url = graph.client.serverUrl.resolve("api/documents/${d.id}/file")!!
                    graph.client.http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                        if (!r.isSuccessful) throw ApiError(r.code, com.archstone.connect.data.errorMessage(r.code, r.body?.string()))
                        val body = r.body ?: throw ApiError(-1, "The file is empty.")
                        val mime = body.contentType()?.let { "${it.type}/${it.subtype}" } ?: "application/octet-stream"
                        val file = java.io.File(dir, LeadRules.documentFileName(d.id, mime))
                        file.outputStream().use { out -> body.byteStream().use { it.copyTo(out) } }
                        file to mime
                    }
                }
            }
            result.onSuccess { (f, mime) -> onReady(f, mime) }
                .onFailure { e -> _messages.tryEmit((e as? ApiError)?.message ?: "This file couldn't be downloaded. Check the internet and try again.") }
        }
    }

    companion object {
        const val HEARTBEAT_MS = 20_000L
    }
}
