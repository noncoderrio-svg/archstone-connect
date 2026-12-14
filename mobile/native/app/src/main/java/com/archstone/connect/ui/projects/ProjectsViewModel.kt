package com.archstone.connect.ui.projects

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ProjectsUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val projects: List<Project> = emptyList(),
    val filters: ProjectRules.Filters = ProjectRules.Filters(),
)

/** Projects & Units (web /projects): GET /api/projects, re-read on 'inventory'. */
@OptIn(FlowPreview::class)
class ProjectsViewModel(graph: AppGraph, val session: Session? = null) : SalesViewModel(graph) {
    private val _ui = MutableStateFlow(ProjectsUi())
    val ui: StateFlow<ProjectsUi> = _ui.asStateFlow()
    private var job: Job? = null
    /** Loose-JSON calls for the project editor (same session). */
    val ops = com.archstone.connect.ui.admin.workplace.OpsApi(graph)
    /** web: "Add project" needs settings.manage (the server checks it too). */
    val canAdd get() = session?.can("settings.manage") == true

    fun saved() { graph.live.emit("inventory"); load(quiet = true) }

    init {
        load()
        viewModelScope.launch { graph.live.topics.about("inventory").debounce(500).collect { load(quiet = true) } }
    }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        job?.cancel()
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            call { api.projects() }
                .onSuccess { r -> _ui.update { it.copy(loading = false, refreshing = false, error = null, projects = r.projects) } }
                .onFailure { e -> val m = failed(e); _ui.update { it.copy(loading = false, refreshing = false, error = m) } }
        }
    }

    fun setQuery(q: String) = _ui.update { it.copy(filters = it.filters.copy(q = q)) }
    fun setFilter(key: String, value: String) = _ui.update { it.copy(filters = it.filters.with(key, value)) }
    fun clearFilters() = _ui.update { it.copy(filters = ProjectRules.Filters()) }
}

data class InventoryUi(
    val loading: Boolean = true,
    val error: String? = null,
    val project: Project? = null,
    val units: List<Flat> = emptyList(),
    val filters: ProjectRules.UnitFilters = ProjectRules.UnitFilters(),
    val buyers: List<Buyer>? = null,
    val qr: Bitmap? = null,
    val qrLink: String = "",
    /** The project's property files (web /media?project=), shown as chips. */
    val media: List<com.archstone.connect.ui.files.MediaItem> = emptyList(),
)

/** One project's flats (web Projects Inventory): /projects for the header, /projects/:id/units for the grid. */
@OptIn(FlowPreview::class)
class InventoryViewModel(graph: AppGraph, val session: Session, val projectId: Long) : SalesViewModel(graph) {
    private val _ui = MutableStateFlow(InventoryUi())
    val ui: StateFlow<InventoryUi> = _ui.asStateFlow()
    val isAdmin get() = session.user.role == "admin"
    /** Loose-JSON calls for the inventory tools and erase windows (same session). */
    val ops = com.archstone.connect.ui.admin.workplace.OpsApi(graph)
    /** web Projects.tsx gates: edit project (admin / its site head), manage flats (inventory.manage on a managed project), prices (admin). */
    val canEdit get() = InventoryRules.canEditProject(session.user.role, session.user.projectIds, projectId)
    val canManage get() = InventoryRules.canManageUnits(session.can("inventory.manage"), session.user.role, session.user.projectIds, projectId)
    val canEditFlats get() = session.can("inventory.manage")
    val pricing get() = InventoryRules.canPrice(session.user.role)

    /** After a tool saved: everyone's inventory re-reads. */
    fun saved() = changed()

    init {
        load()
        viewModelScope.launch { graph.live.topics.about("inventory").debounce(500).collect { load() } }
    }

    fun load() {
        viewModelScope.launch {
            runCatching { ops.get("/media?project=$projectId") }.onSuccess { r ->
                val list = runCatching { com.archstone.connect.data.CrmJson.decodeFromJsonElement(com.archstone.connect.ui.files.MediaList.serializer(), r).media }.getOrDefault(emptyList())
                _ui.update { it.copy(media = list) }
            }
        }
        viewModelScope.launch {
            val p = call { api.projects() }
            val u = call { api.units(projectId) }
            val err = p.exceptionOrNull() ?: u.exceptionOrNull()
            val project = p.getOrNull()?.projects?.firstOrNull { it.id == projectId }
            val message = if (err != null) failed(err) else if (p.isSuccess && project == null) "Project not found." else null
            _ui.update {
                it.copy(
                    loading = false,
                    error = message,
                    project = project ?: it.project,
                    units = u.getOrNull()?.units ?: it.units,
                )
            }
        }
    }

    fun setQuery(q: String) = _ui.update { it.copy(filters = it.filters.copy(q = q)) }
    fun setFilter(key: String, value: String) = _ui.update { it.copy(filters = it.filters.with(key, value)) }
    fun clearFilters() = _ui.update { it.copy(filters = ProjectRules.UnitFilters()) }

    fun loadBuyers() {
        _ui.update { it.copy(buyers = null) }
        viewModelScope.launch {
            call { api.buyers(projectId) }
                .onSuccess { r -> _ui.update { it.copy(buyers = r.buyers) } }
                .onFailure { e -> say(failed(e)); _ui.update { it.copy(buyers = emptyList()) } }
        }
    }

    /** The hoarding QR (a data: URL PNG from the server), decoded off the main thread. */
    fun loadQr(onReady: () -> Unit) = act(null, { api.projectQr(projectId) }) { r ->
        viewModelScope.launch {
            val bmp = withContext(Dispatchers.Default) { decodeDataUrl(r.qr) }
            _ui.update { it.copy(qr = bmp, qrLink = r.link) }
            if (bmp != null) onReady() else say("The QR code could not be shown.")
        }
    }

    private fun changed() { graph.live.emit("inventory"); load() }

    fun hold(u: Flat, leadId: Long, onResult: (Boolean) -> Unit) = act("Flat held", { api.holdUnit(u.id, LeadIdBody(leadId)) }, onResult) { changed() }
    fun release(u: Flat, onResult: (Boolean) -> Unit) = act("Hold released", { api.releaseUnit(u.id) }, onResult) { changed() }
    fun setCustomer(u: Flat, leadId: Long, onResult: (Boolean) -> Unit) = act("Customer updated", { api.setUnitCustomer(u.id, LeadIdBody(leadId)) }, onResult) { changed() }
    fun book(u: Flat, leadId: Long, amount: Double, onResult: (Boolean) -> Unit) =
        act(null, { api.bookUnit(u.id, BookUnitBody(leadId, amount)) }, onResult) { r ->
            say(if (r.status == "booked") "Flat booked" else "Booking sent for approval")
            graph.live.emit("bookings")
            changed()
        }

    companion object {
        fun decodeDataUrl(url: String): Bitmap? = runCatching {
            val b64 = url.substringAfter("base64,", "")
            if (b64.isEmpty()) return null
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }
}
