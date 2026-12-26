package com.archstone.connect.data

import kotlinx.coroutines.CancellationException

/**
 * The check before a call, ported from web LeadFlags.tsx `useCallCheck` (keep the order exactly):
 * 1. A second tap while a check runs is ignored.
 * 2. Ask the server who called recently; a failed check means "no warning" (it never blocks a call).
 * 3. With a warning, ask "Call anyway?"; No stops here.
 * 4. Place the call (presence `calling`, POST /dialer/start); a failure is shown and stops here.
 * 5. Only once the call really started, and only if there was a warning, leave the "called despite warning" note.
 */
class CallCheck(
    private val fetchWarning: suspend () -> String?,
    private val confirm: suspend (warning: String) -> Boolean,
    private val place: suspend () -> Unit,
    private val reportAnyway: suspend () -> Unit,
) {
    sealed interface Outcome {
        data object Placed : Outcome
        data object Busy : Outcome
        data object Cancelled : Outcome
        data class Failed(val message: String) : Outcome
    }

    @Volatile private var inFlight = false
    val busy get() = inFlight

    suspend fun run(): Outcome {
        if (inFlight) return Outcome.Busy
        inFlight = true
        try {
            val warning = try { fetchWarning()?.takeIf { it.isNotBlank() } } catch (e: CancellationException) { throw e } catch (_: Throwable) { null }
            if (warning != null && !confirm(warning)) return Outcome.Cancelled
            try {
                place()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return Outcome.Failed(e.toApiError().message)
            }
            if (warning != null) {
                try { reportAnyway() } catch (e: CancellationException) { throw e } catch (_: Throwable) { /* fire and forget */ }
            }
            return Outcome.Placed
        } finally {
            inFlight = false
        }
    }
}
