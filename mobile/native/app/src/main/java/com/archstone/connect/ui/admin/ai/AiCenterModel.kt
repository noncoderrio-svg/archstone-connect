package com.archstone.connect.ui.admin.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.ConverseRequest
import com.archstone.connect.data.call
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The AI Command Center's data (web AiCenter.tsx): the settings being edited, voice settings, usage, approvals and
 * custom commands. Settings are edited locally and saved together with the page's Save, as on the web.
 */
class AiCenterModel(private val graph: AppGraph) : ViewModel() {
    val api = AiAdminApi(graph.client)

    /** GET /ai/exec/settings: settings, keys, models, order, budget, roles, tools, running. */
    var state by mutableStateOf<JsonObject?>(null); private set
    var settings by mutableStateOf(JsonObject(emptyMap()))
    private var savedSettings = JsonObject(emptyMap())
    var loadError by mutableStateOf<ApiError?>(null); private set

    /** GET /ai/voice/settings: { settings, gemini_ready }. */
    var voiceState by mutableStateOf<JsonObject?>(null); private set
    var voice by mutableStateOf<JsonObject?>(null)
    private var voiceSaved: JsonObject? = null
    var voiceError by mutableStateOf<String?>(null); private set

    var usage by mutableStateOf<JsonObject?>(null); private set
    var usageError by mutableStateOf<String?>(null); private set
    var approvals by mutableStateOf<List<JsonObject>?>(null); private set
    var approvalsError by mutableStateOf<String?>(null); private set
    var commands by mutableStateOf<JsonObject?>(null); private set
    var commandsError by mutableStateOf<String?>(null); private set
    var runs by mutableStateOf<List<JsonObject>?>(null); private set
    var runsError by mutableStateOf<String?>(null); private set

    var saving by mutableStateOf(false); private set
    var busyRow by mutableStateOf<String?>(null); private set
    var refreshing by mutableStateOf(false); private set

    /** The connection test's answer, in plain words. */
    var testResult by mutableStateOf<String?>(null); private set
    var testing by mutableStateOf(false); private set

    /** A command just saved with "Save and test": its test sheet opens. */
    var pendingTest by mutableStateOf<JsonObject?>(null)

    val dirty get() = state != null && (settings != savedSettings || (voice != null && voice != voiceSaved))

    init { load() }

    fun load(withSpinner: Boolean = false) {
        viewModelScope.launch {
            if (withSpinner) refreshing = true
            api.get("ai/exec/settings").onSuccess { r -> applyState(r.obj()); loadError = null }.onFailure { loadError = it as? ApiError }
            refreshing = false
        }
        viewModelScope.launch {
            api.get("ai/voice/settings").onSuccess { r ->
                voiceState = r.obj(); voice = r.obj().o("settings"); voiceSaved = voice; voiceError = null
            }.onFailure { voiceError = it.message }
        }
        loadUsage(); loadApprovals(); loadCommands()
    }

    private fun applyState(st: JsonObject) {
        state = st
        settings = st.o("settings")
        savedSettings = settings
    }

    fun loadUsage() = viewModelScope.launch {
        api.get("ai/exec/usage?days=30").onSuccess { usage = it.obj(); usageError = null }.onFailure { usageError = it.message }
    }

    fun loadApprovals() = viewModelScope.launch {
        api.get("ai/approvals").onSuccess { r ->
            approvals = (if (r is kotlinx.serialization.json.JsonArray) r.arr() else r.obj().let { it["approvals"] ?: it["actions"] }.arr()).map { it.obj() }
            approvalsError = null
        }.onFailure { approvalsError = it.message }
    }

    fun loadCommands() {
        viewModelScope.launch {
            api.get("ai/commands").onSuccess { commands = it.obj(); commandsError = null }.onFailure { commandsError = it.message }
        }
        viewModelScope.launch {
            api.get("ai/jobs/all?limit=50").onSuccess { r ->
                runs = (if (r is kotlinx.serialization.json.JsonArray) r.arr() else r.obj()["jobs"].arr()).map { it.obj() }; runsError = null
            }.onFailure { runsError = it.message }
        }
    }

    fun set(k: String, v: kotlinx.serialization.json.JsonElement) { settings = settings.with(k, v) }

    /** Saves the AI settings, then the voice settings when they changed. Returns the message to show and whether it failed. */
    suspend fun save(): Pair<String, Boolean> {
        val v = voice
        val voiceChanged = v != null && v != voiceSaved
        if (voiceChanged) AiLogic.voiceProblem(v!!).takeIf { it.isNotEmpty() }?.let { return it to true }
        saving = true
        try {
            val exec = api.put("ai/exec/settings", settings).getOrElse { return (it.message ?: "Could not save.") to true }
            applyState(exec.obj())
            if (voiceChanged) {
                val saved = api.put("ai/voice/settings", v!!.with("voice_hint", v.str("voice_hint").trim()))
                    .getOrElse { return "AI settings saved. Voice settings were not saved: ${it.message}" to true }
                voiceState = saved.obj(); voice = saved.obj().o("settings"); voiceSaved = voice
            }
            loadUsage()
            return "AI settings saved" to false
        } finally {
            saving = false
        }
    }

    fun discard() { settings = savedSettings; voice = voiceSaved }

    /** Asks the assistant one tiny question to show which AI answers and how fast. Counts as one small AI call. */
    suspend fun testConnection() {
        testing = true
        testResult = null
        val started = System.currentTimeMillis()
        call { graph.client.api.converse(ConverseRequest("Reply with just the word OK.")) }
            .onSuccess { r ->
                val ms = r.ms ?: (System.currentTimeMillis() - started)
                val who = r.modelLabel.ifBlank { r.model }.ifBlank { r.provider }.ifBlank { "the AI" }
                testResult = "Working. Answered by $who in ${AiLogic.count(ms.toDouble())} ms: “${r.text.trim().take(80)}”"
            }
            .onFailure { testResult = "Not working: ${it.message}" }
        testing = false
    }

    private suspend fun <T> row(id: String, block: suspend () -> Result<T>): Result<T> {
        busyRow = id
        try { return block() } finally { busyRow = null }
    }

    suspend fun approve(a: JsonObject): Pair<String, Boolean> {
        val r = row("a${a.str("id")}") { api.post("ai/approvals/${a.str("id")}/approve") }
        loadApprovals()
        return r.fold({
            val act = it.obj().o("action")
            (act.s("outcome")?.takeIf { o -> o.isNotBlank() } ?: "Approved.") to (act.str("status") in setOf("failed", "stale"))
        }, { (it.message ?: "Could not approve.") to true })
    }

    suspend fun reject(a: JsonObject, note: String): Pair<String, Boolean> {
        val body = if (note.isBlank()) JsonObject(emptyMap()) else jsonOf("note" to JsonPrimitive(note.trim()))
        val r = row("r${a.str("id")}") { api.post("ai/approvals/${a.str("id")}/reject", body) }
        loadApprovals()
        return r.fold({ "Not approved. Nothing was changed." to false }, { (it.message ?: "Could not save.") to true })
    }

    suspend fun publish(c: JsonObject) = rowCall("p${c.str("id")}", "The command is live.") { api.post("ai/commands/${c.str("id")}/publish") }
    suspend fun toggle(c: JsonObject): Pair<String, Boolean> {
        val off = c.str("status") != "disabled"
        return rowCall("o${c.str("id")}", if (off) "Switched off. Runs in progress stop at their next step." else "Switched on.") {
            api.post("ai/commands/${c.str("id")}/${if (off) "disable" else "enable"}")
        }
    }
    suspend fun remove(c: JsonObject) = rowCall("d${c.str("id")}", "Deleted.") { api.delete("ai/commands/${c.str("id")}") }

    private suspend fun rowCall(id: String, ok: String, block: suspend () -> Result<*>): Pair<String, Boolean> {
        val r = row(id) { block() }
        loadCommands()
        return if (r.isSuccess) ok to false else (r.exceptionOrNull()?.message ?: "Something went wrong.") to true
    }

    /** Saves a command; returns the saved row (or a stand-in) or the server's words. */
    suspend fun saveCommand(id: Long?, def: JsonObject): Result<JsonObject> {
        val body = jsonOf("def" to def)
        val r = if (id != null) api.put("ai/commands/$id", body) else api.post("ai/commands", body)
        return r.map { res ->
            val o = res.obj()
            val row = o["command"]?.obj()?.takeIf { it.isNotEmpty() } ?: o.takeIf { it.long("id") != null }
            row ?: jsonOf("id" to JsonPrimitive(id ?: 0), "name" to JsonPrimitive(def.str("name")), "status" to JsonPrimitive("draft"), "version" to JsonPrimitive(0))
        }.also { loadCommands() }
    }

    // ---------- Test runs ----------

    var job by mutableStateOf<JsonObject?>(null); private set
    var jobError by mutableStateOf<String?>(null); private set
    var jobBusy by mutableStateOf<String?>(null); private set
    private var poller: Job? = null

    fun clearJob() { poller?.cancel(); job = null; jobError = null; jobBusy = null }

    fun startTest(commandId: Long, message: String) = viewModelScope.launch {
        jobBusy = "run"; jobError = null
        val body = if (message.isBlank()) JsonObject(emptyMap()) else jsonOf("message" to JsonPrimitive(message.trim()))
        api.post("ai/commands/$commandId/test", body)
            .onSuccess { r -> job = r.obj().o("job"); if (!active()) loadCommands() else poll() }
            .onFailure { jobError = it.message }
        jobBusy = null
    }

    fun stopTest() = viewModelScope.launch {
        val id = job?.str("id") ?: return@launch
        jobBusy = "stop"
        api.post("ai/jobs/$id/cancel").onSuccess { r -> r.obj()["job"]?.obj()?.takeIf { it.isNotEmpty() }?.let { job = it }; if (!active()) loadCommands() }
            .onFailure { jobError = it.message }
        jobBusy = null
    }

    private fun active() = job?.let { it.str("status") in AiLogic.JOB_ACTIVE } == true

    /** Checked every 1.5 s until the run ends (web TestPanel). */
    private fun poll() {
        poller?.cancel()
        poller = viewModelScope.launch {
            while (isActive && active()) {
                delay(1500)
                val id = job?.str("id") ?: break
                api.get("ai/jobs/$id").onSuccess { r -> r.obj()["job"]?.obj()?.takeIf { it.isNotEmpty() }?.let { job = it }; jobError = null }
                    .onFailure { jobError = it.message }
            }
            loadCommands()
        }
    }
}
