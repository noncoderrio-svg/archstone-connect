package com.archstone.connect.ui.recordings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.callsync.ApiError
import com.archstone.callsync.CheckResult
import com.archstone.callsync.CheckState
import com.archstone.callsync.CheckStep
import com.archstone.callsync.RecordingSetup
import com.archstone.callsync.SelfCheck
import com.archstone.connect.data.ApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class CheckUi(
    val allowed: Boolean = true,
    val rows: List<CheckRow> = emptyList(),
    /** Upload the latest call's recording as part of the check (a real upload through the normal path). */
    val includeUpload: Boolean = true,
    val started: Boolean = false,
    val sending: Boolean = false,
) {
    val summary get() = CheckSummary.of(rows)
    val running get() = rows.any { it.running }
}

/** The answer to "Send report to admin". */
sealed class ReportOutcome {
    data class Sent(val verdict: ReportVerdict, val reasons: List<String>) : ReportOutcome()
    data class Failed(val message: String) : ReportOutcome()
    data object FolderDenied : ReportOutcome()
}

/**
 * "Test call recording" (phase-2 contract A.2) over com.archstone.callsync.SelfCheck. The steps run one after another off
 * the main thread (some ask the CRM); a fix re-runs its step and the later steps that build on it.
 */
class RecordingCheckViewModel(
    context: Context,
    private val role: String?,
    private var flag: CallSyncFlag?,
    private val client: ApiClient? = null,
) : ViewModel() {
    private val app = context.applicationContext
    private var check: SelfCheck? = null
    private val lock = Mutex()
    private var job: Job? = null

    private val _ui = MutableStateFlow(CheckUi(allowed = RecordingsGate.visible(role, flag)))
    val ui: StateFlow<CheckUi> = _ui.asStateFlow()

    private val _outcome = MutableSharedFlow<ReportOutcome>(extraBufferCapacity = 2)
    val outcome: SharedFlow<ReportOutcome> = _outcome

    init {
        viewModelScope.launch {
            if (flag == null && client != null) flag = RecordingsGate.load(client)
            val allowed = RecordingsGate.visible(role, flag)
            val steps = if (allowed) withContext(Dispatchers.IO) { engine().steps() } else emptyList()
            _ui.update { it.copy(allowed = allowed, rows = visibleSteps(steps, it.includeUpload).map { s -> CheckRow(s) }) }
        }
    }

    private fun engine(): SelfCheck = check ?: SelfCheck(app).also { check = it }

    private fun visibleSteps(steps: List<CheckStep>, upload: Boolean) = steps.filter { upload || it != CheckStep.TEST_UPLOAD }

    fun setIncludeUpload(on: Boolean) {
        if (_ui.value.running) return
        viewModelScope.launch {
            val steps = withContext(Dispatchers.IO) { engine().steps() }
            _ui.update { ui -> ui.copy(includeUpload = on, rows = visibleSteps(steps, on).map { s -> ui.rows.firstOrNull { it.step == s } ?: CheckRow(s) }) }
        }
    }

    /** Runs every step from the top, with a fresh check (the latest call and its match are looked up again). */
    fun runAll() {
        if (!_ui.value.allowed) return
        job?.cancel()
        job = viewModelScope.launch {
            val steps = withContext(Dispatchers.IO) { check = SelfCheck(app); engine().steps() }
            val shown = visibleSteps(steps, _ui.value.includeUpload)
            _ui.update { it.copy(started = true, rows = shown.map { s -> CheckRow(s) }) }
            for (s in shown) runStep(s)
        }
    }

    /** Runs one step again (after its fix), then the later steps that depend on it. */
    fun rerun(step: CheckStep) {
        if (!_ui.value.allowed) return
        job?.cancel()
        job = viewModelScope.launch {
            val shown = _ui.value.rows.map { it.step }
            for (s in FixRouting.rerunFrom(step, shown)) runStep(s)
        }
    }

    private suspend fun runStep(step: CheckStep) {
        setRow(step) { it.copy(running = true) }
        val result = withContext(Dispatchers.IO) { lock.withLock { engine().run(step) } }
        setRow(step) { it.copy(running = false, result = result) }
    }

    private fun setRow(step: CheckStep, change: (CheckRow) -> CheckRow) =
        _ui.update { ui -> ui.copy(rows = ui.rows.map { if (it.step == step) change(it) else it }) }

    /** The "Choose folder" fix: keep the picked folder, then check the folder and what builds on it again. */
    fun addFolder(uri: Uri?, step: CheckStep) {
        if (uri == null) return
        viewModelScope.launch {
            val info = withContext(Dispatchers.IO) { RecordingSetup(app).addManualFolder(uri) }
            if (info == null) _outcome.tryEmit(ReportOutcome.FolderDenied) else rerun(step)
        }
    }

    /** "Send report to admin": the results as this phone's device report (the existing /compat report). */
    fun sendReport() {
        val results: List<CheckResult> = _ui.value.rows.mapNotNull { it.result }
        if (results.isEmpty() || _ui.value.sending) return
        viewModelScope.launch {
            _ui.update { it.copy(sending = true) }
            val out = withContext(Dispatchers.IO) {
                try {
                    val answer = lock.withLock { engine().sendReport(results) }
                    val reasons = answer.optJSONArray("reasons")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty().filter { it.isNotBlank() }
                    ReportOutcome.Sent(ReportVerdict.of(answer.optString("status")), reasons)
                } catch (e: ApiError) {
                    ReportOutcome.Failed(e.message ?: "")
                } catch (e: Exception) {
                    ReportOutcome.Failed(e.message ?: "")
                }
            }
            _ui.update { it.copy(sending = false) }
            _outcome.tryEmit(out)
        }
    }

    companion object {
        /** True when at least one step is in a state worth a fix (for a badge on the Call recordings screen). */
        fun needsFix(results: List<CheckResult>) = results.any { it.state == CheckState.FAIL }
    }
}
