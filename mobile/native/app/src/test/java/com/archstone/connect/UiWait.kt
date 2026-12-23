package com.archstone.connect

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.ComposeTestRule
import org.robolectric.Shadows.shadowOf

/**
 * `waitUntil` for screens that load in the background. The Compose test rule carries on after `withContext(IO)` on the worker
 * thread (a phone returns to the main thread), so now and then a change is missed and part of a screen stays undrawn.
 * Passing changes on by hand before each look makes that rarer, not impossible: if a wait still times out, run the test
 * again on its own. The condition and the time limit are the caller's own.
 */
fun ComposeTestRule.waitUntilDrawn(timeoutMillis: Long, condition: () -> Boolean) = waitUntil(timeoutMillis) {
    Snapshot.sendApplyNotifications()
    shadowOf(Looper.getMainLooper()).idle()
    condition()
}
