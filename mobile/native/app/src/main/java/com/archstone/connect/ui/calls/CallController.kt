package com.archstone.connect.ui.calls

import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CallAnywayBody
import com.archstone.connect.data.CallCheck
import com.archstone.connect.data.CallResultBody
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.PresenceBody
import com.archstone.connect.data.TaskBody
import com.archstone.connect.data.call
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

/** Who is being called. */
data class CallTarget(val leadId: Long, val name: String, val phone: String?, val masked: Boolean, val doNotContact: Boolean)

/** The open "save the result" sheet. */
data class ResultAsk(val leadId: Long, val name: String, val startedAt: Instant?, val dialer: Boolean)

data class CallUi(
    val checkingLeadId: Long? = null,
    /** "Call anyway?" question waiting for an answer. */
    val confirm: String? = null,
    val result: ResultAsk? = null,
    val saving: Boolean = false,
    val resultError: String? = null,
)

/** A follow-up picked in the result sheet. */
data class FollowUpChoice(val at: Instant, val type: String = "Call back", val notes: String? = null)

/**
 * One phone call from tap to saved result, shared by Leads, the lead page, Follow-ups and the calling session.
 * Mirrors web calling.ts + LeadFlags.tsx useCallCheck; the screen shows [state] with [CallHost].
 */
class CallController(
    private val graph: AppGraph,
    private val scope: CoroutineScope,
    /** The lead page keeps its presence heartbeat in step (calling / viewing). */
    private val onCalling: (leadId: Long, calling: Boolean) -> Unit = { _, _ -> },
    private val onSaved: (leadId: Long) -> Unit = {},
    /** Presence once the call is over: "viewing" on the lead page, "leave" anywhere else. */
    private val idleMode: String = "leave",
) {
    private val _state = MutableStateFlow(CallUi())
    val state: StateFlow<CallUi> = _state.asStateFlow()

    /** The screen starts the phone's dialer with this `tel:` address. */
    private val _dial = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val dial: SharedFlow<String> = _dial.asSharedFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var answer: CompletableDeferred<Boolean>? = null
    @Volatile private var inFlight = false

    /**
     * [office]: the CRM's office line rings the person's phone first, then the customer (POST /leads/:id/dial), so a
     * hidden number is fine and the phone's dialer is not opened.
     */
    fun call(target: CallTarget, dialer: Boolean = false, office: Boolean = false) {
        if (inFlight) return
        if (target.doNotContact) { _messages.tryEmit("This contact is marked do not contact."); return }
        if (!office && !Domain.dialable(target.phone, target.masked)) { _messages.tryEmit("The number is hidden for your role, so the call can't be placed from here."); return }
        inFlight = true
        _state.update { it.copy(checkingLeadId = target.leadId) }
        scope.launch {
            var started: Instant? = null
            val check = CallCheck(
                fetchWarning = { graph.client.api.recentCallers(target.leadId, if (dialer) 1 else null).warning },
                confirm = { w ->
                    val d = CompletableDeferred<Boolean>()
                    answer = d
                    _state.update { it.copy(confirm = w) }
                    d.await().also { _state.update { s -> s.copy(confirm = null) } }
                },
                place = {
                    onCalling(target.leadId, true)
                    call { graph.client.api.presence(target.leadId, PresenceBody("calling")) }
                    try {
                        if (office) graph.client.api.officeDial(target.leadId) else graph.client.api.dialerStart(target.leadId)
                    } catch (e: Throwable) {
                        onCalling(target.leadId, false)
                        call { graph.client.api.presence(target.leadId, PresenceBody(idleMode)) }
                        throw e
                    }
                    started = Instant.now()
                    if (office) _messages.tryEmit("Your phone will ring first, then the customer.")
                    else _dial.tryEmit(Domain.telUri(target.phone!!))
                },
                reportAnyway = { graph.client.api.callAnyway(target.leadId, CallAnywayBody(dialer)) },
            )
            when (val out = check.run()) {
                CallCheck.Outcome.Placed -> _state.update { it.copy(result = ResultAsk(target.leadId, target.name, started, dialer), resultError = null) }
                is CallCheck.Outcome.Failed -> _messages.tryEmit(out.message)
                else -> Unit
            }
            _state.update { it.copy(checkingLeadId = null) }
            inFlight = false
        }
    }

    fun answer(yes: Boolean) { answer?.complete(yes); answer = null }

    /** The calling session opens straight in the result step when the last call's result was not saved. */
    fun openResult(leadId: Long, name: String, dialer: Boolean) {
        _state.update { it.copy(result = ResultAsk(leadId, name, null, dialer), resultError = null) }
    }

    fun dismissResult() {
        val r = _state.value.result ?: return
        _state.update { it.copy(result = null, resultError = null) }
        onCalling(r.leadId, false)
        scope.launch { call { graph.client.api.presence(r.leadId, PresenceBody(idleMode)) } }
    }

    fun save(disposition: String, notes: String, followUp: FollowUpChoice?) {
        val r = _state.value.result ?: return
        if (_state.value.saving) return
        if (Domain.needsFollowUp(disposition) && followUp == null) {
            _state.update { it.copy(resultError = "Pick when to call back.") }
            return
        }
        _state.update { it.copy(saving = true, resultError = null) }
        scope.launch {
            val seconds = if (Domain.sendsDuration(disposition)) Domain.callSeconds(r.startedAt, Instant.now()) else null
            val saved = call {
                graph.client.api.saveCall(r.leadId, CallResultBody(disposition, notes.trim().take(1000).ifEmpty { null }, seconds))
            }
            saved.onFailure { e ->
                _state.update { it.copy(saving = false, resultError = (e as? ApiError)?.message ?: e.message) }
                return@launch
            }
            if (followUp != null) {
                call { graph.client.api.addTask(r.leadId, TaskBody(followUp.type, CrmTime.toDb(followUp.at), followUp.notes)) }
                    .onFailure { e -> _messages.tryEmit("Result saved, but the follow-up wasn't: ${e.message}") }
            }
            _state.update { it.copy(saving = false, result = null) }
            onCalling(r.leadId, false)
            call { graph.client.api.presence(r.leadId, PresenceBody(idleMode)) }
            _messages.tryEmit("Call result saved.")
            graph.live.emit("leads")
            onSaved(r.leadId)
        }
    }
}
