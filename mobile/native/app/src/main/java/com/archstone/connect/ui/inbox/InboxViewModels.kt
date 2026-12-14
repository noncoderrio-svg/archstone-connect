package com.archstone.connect.ui.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.ui.queue.Choice
import com.archstone.connect.ui.queue.work
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

/** What the inbox may show and do for this person (web useAuth: can, on, aiEnabled, demoMode, whatsappLive). */
data class InboxRights(
    val readOnly: Boolean,
    val canAssign: Boolean,
    val canDraft: Boolean,
    val canSendFiles: Boolean,
    val demo: Boolean,
) {
    companion object {
        fun of(s: Session) = InboxRights(
            readOnly = InboxRules.readOnly(s.can("whatsapp.send"), s.viewOnly),
            canAssign = s.can("lead.reassign"),
            canDraft = s.aiEnabled && s.can("ai.use"),
            canSendFiles = s.on("files"),
            // Demo only, and never once WhatsApp is live: people who manage settings can play the customer.
            demo = s.me.demoMode && !s.me.whatsappLive && s.can("settings.manage"),
        )
    }
}

/** Shared pick lists for both inbox screens: people, projects, the label catalogue (name -> colour). */
data class InboxCatalog(
    val owners: List<Choice> = emptyList(),
    val projects: List<Choice> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val stages: List<String> = Domain.STAGES,
)

data class InboxListUi(
    val filters: InboxRules.Filters = InboxRules.Filters(),
    val conversations: List<Conversation> = emptyList(),
    val numbers: WaNumbers? = null,
    val catalog: InboxCatalog = InboxCatalog(),
    val loading: Boolean = true,
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
    val error: String? = null,
)

private suspend fun AppGraph.inboxCatalog(): InboxCatalog {
    val dir = work { directory() }.getOrNull()
    val projects = work { projects() }.getOrNull()
    val stages = directory()?.customStages.orEmpty()
    return InboxCatalog(
        owners = dir?.callers().orEmpty().map { Choice(it.id.toString(), it.name) },
        projects = projects?.projects.orEmpty().map { Choice(it.id.toString(), it.name) },
        labels = dir?.labels.orEmpty().associate { it.name to it.color },
        stages = Domain.STAGES + stages.filter { it !in Domain.STAGES },
    )
}

/** The chat list (web Inbox.tsx aside): search, All / Unread / Waiting, the inbox picker and more filters. */
@OptIn(FlowPreview::class)
class InboxListViewModel(private val graph: AppGraph, session: Session) : ViewModel() {
    private val _ui = MutableStateFlow(InboxListUi())
    val ui: StateFlow<InboxListUi> = _ui.asStateFlow()
    val rights = InboxRights.of(session)
    private var job: Job? = null
    private var searchJob: Job? = null

    private val _opened = MutableSharedFlow<Long>(extraBufferCapacity = 2)
    /** A demo contact was created: open its chat. */
    val opened: SharedFlow<Long> = _opened.asSharedFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    init {
        load()
        viewModelScope.launch { graph.work { waNumbers() }.onSuccess { n -> _ui.update { it.copy(numbers = n) } } }
        viewModelScope.launch { val cat = graph.inboxCatalog(); _ui.update { it.copy(catalog = cat) } }
        viewModelScope.launch { graph.live.topics.about("inbox").debounce(500).collect { load(quiet = true) } }
    }

    fun setFilters(f: InboxRules.Filters) { _ui.update { it.copy(filters = f) }; load() }

    fun setQuery(q: String) {
        _ui.update { it.copy(filters = it.filters.copy(q = q)) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch { delay(350); load() }
    }

    fun clearMore() = setFilters(_ui.value.filters.copy(label = "", owner = "", project = "", stage = "", temperature = "", date = null))
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun demoNewContact() {
        viewModelScope.launch {
            graph.work { simulateNew() }
                .onSuccess { r -> r.id?.let { _opened.tryEmit(it) } }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
        }
    }

    private fun load(quiet: Boolean = false) {
        job?.cancel()
        val f = _ui.value.filters
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            graph.work { inbox(InboxRules.query(f, Instant.now())) }
                .onSuccess { r -> _ui.update { it.copy(conversations = r.conversations, loading = false, loaded = true, refreshing = false, error = null) } }
                .onFailure { e -> _ui.update { it.copy(loading = false, refreshing = false, error = e.message) } }
        }
    }
}

/** A reassignment the server held back: protected leads need a reason (HTTP 428). */
data class AssignAsk(val ownerId: Long, val message: String)

data class ThreadUi(
    val thread: InboxThread? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val text: String = "",
    val note: String = "",
    val simulate: String = "",
    val language: String = "English",
    val sending: Boolean = false,
    val drafting: Boolean = false,
    val templates: List<WaTemplate>? = null,
    val media: List<MediaItem>? = null,
    val assignAsk: AssignAsk? = null,
    val catalog: InboxCatalog = InboxCatalog(),
)

/** One conversation (web Inbox.tsx Thread): messages and notes, the reply box, templates, files, notes, labels. */
@OptIn(FlowPreview::class)
class InboxThreadViewModel(private val graph: AppGraph, session: Session, val leadId: Long) : ViewModel() {
    private val _ui = MutableStateFlow(ThreadUi())
    val ui: StateFlow<ThreadUi> = _ui.asStateFlow()
    val rights = InboxRights.of(session)
    private var job: Job? = null

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Plain-words results for a toast ("Template sent", or the server's reason it could not be sent). */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    init {
        load()
        viewModelScope.launch { val cat = graph.inboxCatalog(); _ui.update { it.copy(catalog = cat) } }
        viewModelScope.launch { graph.live.topics.about("inbox").debounce(300).collect { load(quiet = true) } }
    }

    fun setText(v: String) = _ui.update { it.copy(text = v) }
    fun setNote(v: String) = _ui.update { it.copy(note = v) }
    fun setSimulate(v: String) = _ui.update { it.copy(simulate = v) }
    fun setLanguage(v: String) = _ui.update { it.copy(language = v) }
    fun reload() = load(quiet = true)

    fun send() {
        val body = _ui.value.text.trim()
        if (body.isEmpty()) return
        act({ sendText(leadId, TextBody(body)) }) { _ui.update { it.copy(text = "") } }
    }

    fun addNote() {
        val body = _ui.value.note.trim()
        if (body.isEmpty()) return
        act({ note(leadId, TextBody(body)) }) { _ui.update { it.copy(note = "") } }
    }

    fun sendSimulated() {
        val body = _ui.value.simulate.trim()
        if (body.isEmpty()) return
        act({ simulate(leadId, TextBody(body)) }) { _ui.update { it.copy(simulate = "") } }
    }

    fun sendTemplate(id: Long, done: () -> Unit) = act({ sendTemplate(leadId, TemplateBody(id)) }, "Template sent") { done() }
    fun sendMedia(id: Long, done: () -> Unit) = act({ sendMedia(leadId, MediaBody(id)) }, "File sent") { done() }

    fun saveLabels(labels: List<String>, done: () -> Unit) =
        act({ labels(leadId, LabelsBody(labels.take(InboxRules.MAX_LABELS))) }, "Labels saved") { done() }

    /** AI draft in the chosen language; WhatsApp shows ** literally, so it goes into the box as plain text. */
    fun draft() {
        if (_ui.value.drafting) return
        _ui.update { it.copy(drafting = true) }
        viewModelScope.launch {
            graph.work { draft(leadId, DraftBody(_ui.value.language)) }
                .onSuccess { r -> _ui.update { it.copy(text = plain(r.text), drafting = false) } }
                .onFailure { e -> _ui.update { it.copy(drafting = false) }; _messages.tryEmit(e.message ?: "") }
        }
    }

    fun loadTemplates() {
        if (_ui.value.templates != null) return
        viewModelScope.launch {
            graph.work { templates() }
                .onSuccess { r -> _ui.update { it.copy(templates = InboxRules.approved(r.templates)) } }
                .onFailure { e -> _ui.update { it.copy(templates = emptyList()) }; _messages.tryEmit(e.message ?: "") }
        }
    }

    fun loadMedia() {
        if (_ui.value.media != null) return
        viewModelScope.launch {
            graph.work { media() }
                .onSuccess { r -> _ui.update { it.copy(media = r.media) } }
                .onFailure { e -> _ui.update { it.copy(media = emptyList()) }; _messages.tryEmit(e.message ?: "") }
        }
    }

    /** Web assignLeads(): a 428 means protected leads; ask for a reason and send again with it. */
    fun assign(ownerId: Long, reason: String? = null) {
        _ui.update { it.copy(assignAsk = null) }
        viewModelScope.launch {
            graph.work { assign(AssignBody(listOf(leadId), ownerId, reason)) }
                .onSuccess { _messages.tryEmit("Conversation assigned"); load(quiet = true) }
                .onFailure { e ->
                    val err = e as? ApiError
                    if (err?.status == 428 && reason == null) _ui.update { it.copy(assignAsk = AssignAsk(ownerId, err.message)) }
                    else _messages.tryEmit(e.message ?: "")
                }
        }
    }

    fun dismissAssign() = _ui.update { it.copy(assignAsk = null) }

    private fun act(block: suspend com.archstone.connect.ui.queue.WorkApi.() -> Any, done: String? = null, after: () -> Unit = {}) {
        if (_ui.value.sending) return
        _ui.update { it.copy(sending = true) }
        viewModelScope.launch {
            graph.work(block)
                .onSuccess { after(); done?.let { _messages.tryEmit(it) }; _ui.update { it.copy(sending = false) }; load(quiet = true) }
                .onFailure { e -> _ui.update { it.copy(sending = false) }; _messages.tryEmit(e.message ?: "") }
        }
    }

    private fun load(quiet: Boolean = false) {
        job?.cancel()
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            graph.work { thread(leadId) }
                .onSuccess { t -> _ui.update { it.copy(thread = t, loading = false, error = null) } }
                .onFailure { e -> _ui.update { it.copy(loading = false, error = e.message) } }
        }
    }

    companion object {
        /** Web plainText(): drop markdown emphasis and headings so WhatsApp does not show the marks. */
        fun plain(text: String): String = text
            .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
            .replace(Regex("__([^_]+)__"), "$1")
            .replace(Regex("(?m)^\\s*#{1,6}\\s+"), "")
            .replace(Regex("`([^`]+)`"), "$1")
    }
}
