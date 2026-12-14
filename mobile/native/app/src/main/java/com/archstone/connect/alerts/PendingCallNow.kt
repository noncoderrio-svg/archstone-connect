package com.archstone.connect.alerts

import android.os.SystemClock

/**
 * "Call now" from the ring screen or the alert's button, handed to MainActivity inside this process only.
 *
 * MainActivity is exported (it is the launcher), so any app on the phone can start it with any extras. A call must
 * never start from such an intent: only [AlertActivity] (not exported) sets this, right before it opens the app,
 * and MainActivity takes it once. It expires after [TTL_MS] so a stale tap can't start a call later.
 */
object PendingCallNow {
    const val TTL_MS = 30_000L

    private var leadId = 0L
    private var at = 0L

    @Synchronized fun set(id: Long, now: Long = SystemClock.elapsedRealtime()) { leadId = id; at = now }

    /** The lead to call, once; 0 when none is waiting or it is older than [TTL_MS]. */
    @Synchronized fun take(now: Long = SystemClock.elapsedRealtime()): Long {
        val id = leadId
        val fresh = id > 0 && now - at in 0..TTL_MS
        leadId = 0L
        at = 0L
        return if (fresh) id else 0L
    }
}
