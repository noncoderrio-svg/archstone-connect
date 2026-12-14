package com.archstone.connect.ui.admin.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.ui.admin.ai.AiLogic.AuditTab
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.time.ZoneId

/** One filtered, paged audit list (web usePaged): pages of 50, "Load more" adds the next page. */
data class AuditList(
    val filters: AiLogic.Filters = AiLogic.Filters(),
    val rows: List<JsonObject> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = false,
    val error: ApiError? = null,
    val loaded: Boolean = false,
)

/** AI Audit's data (web AiAudit.tsx). Read only; the server lets only admins see it and records every chat opened and file downloaded. */
class AiAuditModel(private val graph: AppGraph) : ViewModel() {
    val api = AiAdminApi(graph.client)
    val lists = mutableStateMapOf<AuditTab, AuditList>()
    var people by mutableStateOf<List<Pair<String, String>>>(emptyList()); private set
    var toolOptions by mutableStateOf<List<Pair<String, String>>>(emptyList()); private set

    var costDays by mutableStateOf("30"); private set
    var cost by mutableStateOf<JsonObject?>(null); private set
    var costError by mutableStateOf<ApiError?>(null); private set
    var keep by mutableStateOf<JsonObject?>(null); private set
    var keepError by mutableStateOf<ApiError?>(null); private set

    var chat by mutableStateOf<JsonObject?>(null); private set
    var chatError by mutableStateOf<ApiError?>(null); private set

    private val jobs = mutableMapOf<AuditTab, Job>()

    init {
        viewModelScope.launch {
            people = graph.directory()?.users?.map { it.id.toString() to it.name }?.sortedBy { it.second.lowercase() }.orEmpty()
        }
        viewModelScope.launch {
            api.get("ai/exec/settings").onSuccess { r -> toolOptions = r.obj().a("tools").map { it.str("name") to it.str("label").ifBlank { it.str("name") } } }
        }
    }

    fun today(): LocalDate = LocalDate.now(ZoneId.of("Asia/Kolkata"))

    fun list(tab: AuditTab): AuditList = lists[tab] ?: AuditList()

    fun query(tab: AuditTab): List<Pair<String, String>> = AiLogic.auditQuery(list(tab).filters, AiLogic.SPECS.getValue(tab).extra, today())

    fun setFilters(tab: AuditTab, f: AiLogic.Filters) {
        lists[tab] = list(tab).copy(filters = f, rows = emptyList(), total = 0, loaded = false)
        load(tab, 0)
    }

    fun ensure(tab: AuditTab) {
        when (tab) {
            AuditTab.Cost -> if (cost == null) loadCost()
            AuditTab.Keep -> if (keep == null) loadKeep()
            else -> if (!list(tab).loaded && !list(tab).loading) load(tab, 0)
        }
    }

    fun refresh(tab: AuditTab) = when (tab) {
        AuditTab.Cost -> loadCost()
        AuditTab.Keep -> loadKeep()
        else -> load(tab, 0)
    }

    fun more(tab: AuditTab) = load(tab, list(tab).rows.size)

    private fun load(tab: AuditTab, offset: Int) {
        val spec = AiLogic.SPECS[tab] ?: return
        jobs[tab]?.cancel()
        lists[tab] = list(tab).copy(loading = true)
        jobs[tab] = viewModelScope.launch {
            val q = AiLogic.queryString(query(tab) + listOf("limit" to "50", "offset" to offset.toString()))
            api.get("ai/audit/${spec.path}?$q")
                .onSuccess { r ->
                    val o = r.obj()
                    val cur = list(tab)
                    lists[tab] = cur.copy(
                        rows = if (offset == 0) o.a("rows") else cur.rows + o.a("rows"), total = o.int("total"), loading = false, error = null, loaded = true,
                    )
                }
                .onFailure { lists[tab] = list(tab).copy(loading = false, error = it as? ApiError, loaded = true) }
        }
    }

    fun setDays(days: String) { costDays = days; cost = null; loadCost() }

    fun loadCost() = viewModelScope.launch {
        api.get("ai/audit/cost?days=$costDays").onSuccess { cost = it.obj(); costError = null }.onFailure { costError = it as? ApiError }
    }

    fun loadKeep() = viewModelScope.launch {
        api.get("ai/audit/retention").onSuccess { keep = it.obj(); keepError = null }.onFailure { keepError = it as? ApiError }
    }

    /** Opening a chat is recorded by the server (ai.audit.view_conversation). */
    fun openChat(id: Long) {
        chat = null; chatError = null
        viewModelScope.launch {
            api.get("ai/audit/conversations/$id").onSuccess { chat = it.obj() }.onFailure { chatError = it as? ApiError }
        }
    }

    /** The CSV for a view with the current filters (the server records every download). */
    suspend fun export(view: String, q: List<Pair<String, String>>): Result<Pair<String, String?>> = api.file(AiLogic.exportPath(view, q))
}
