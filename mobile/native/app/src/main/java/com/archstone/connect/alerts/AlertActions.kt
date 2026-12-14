package com.archstone.connect.alerts

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.archstone.connect.ArchstoneApplication
import com.archstone.connect.data.SnoozeBody
import com.archstone.connect.data.call
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Notification buttons that need no screen (Snooze, dismiss, the 60-second settle, a snoozed lead ringing again).
 * "Call now" and "Open" go through [AlertActivity] (Android 12+ doesn't let a receiver open a screen).
 */
class AlertActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val alert = AlertInfo.from(intent) ?: return
        // Signed out (or someone else is about to sign in): never ring or re-post an earlier person's lead.
        if (intent.action != DISMISSED && !signedIn(context)) {
            AlertNotifier.cancel(context, alert)
            AlertNotifier.untrack(context, intent.action.orEmpty(), alert.notificationId)
            return
        }
        when (intent.action) {
            SETTLE -> AlertNotifier.settle(context, alert)
            DISMISSED -> context.getSystemService(AlarmManager::class.java)?.cancel(settleIntent(context, alert))
            RING_AGAIN -> AlertNotifier.show(context, alert)
            SNOOZE -> snooze(context, alert, goAsync())
        }
    }

    private fun snooze(context: Context, alert: AlertInfo, pending: PendingResult) {
        AlertNotifier.cancel(context, alert)
        val app = context.applicationContext as? ArchstoneApplication
        if (alert.kind == AlertKind.NewLead || alert.taskId <= 0 || alert.test || app == null) {
            ringLater(context, alert)
            pending.finish()
            return
        }
        // A follow-up is snoozed in the CRM too (POST /api/tasks/:id/snooze), so every device and the web agree.
        scope.launch {
            try {
                val ok = call { app.graph.client.api.snoozeTask(alert.taskId, SnoozeBody(minutes = AlertNotifier.SNOOZE_MINUTES)) }.isSuccess
                if (ok) FollowUpSync.requestNow(context) else ringLater(context, alert)
            } finally {
                pending.finish()
            }
        }
    }

    private fun ringLater(context: Context, alert: AlertInfo) {
        val at = System.currentTimeMillis() + AlertNotifier.SNOOZE_MINUTES * 60_000L
        AlertNotifier.schedule(context, broadcast(context, RING_AGAIN, alert), at, exact = true)
        AlertNotifier.track(context, RING_AGAIN, alert.notificationId) // so sign-out can cancel it
    }

    companion object {
        const val SETTLE = "com.archstone.connect.alerts.SETTLE"
        const val DISMISSED = "com.archstone.connect.alerts.DISMISSED"
        const val SNOOZE = "com.archstone.connect.alerts.SNOOZE"
        const val RING_AGAIN = "com.archstone.connect.alerts.RING_AGAIN"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** True while someone is signed in on this phone (the session cookie is in the app's jar). */
        fun signedIn(context: Context): Boolean =
            (context.applicationContext as? ArchstoneApplication)?.let { runCatching { it.graph.client.hasSession }.getOrDefault(false) } ?: false

        /** Each alert and action has its own PendingIntent (the data URI makes them distinct). */
        private fun uri(action: String, id: Int) = Uri.parse("archstone-alert://${action.substringAfterLast('.')}/$id")
        private fun uri(action: String, a: AlertInfo) = uri(action, a.notificationId)

        fun broadcast(context: Context, action: String, a: AlertInfo): PendingIntent {
            val i = a.putInto(Intent(context, AlertActions::class.java).setAction(action).setData(uri(action, a)))
            return PendingIntent.getBroadcast(context, a.notificationId, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        /**
         * The same PendingIntent as [broadcast] made for [action] and [notificationId] (extras don't matter for a
         * match), or null when none is set. Used to cancel a pending alarm without the alert's details.
         */
        fun existing(context: Context, action: String, notificationId: Int): PendingIntent? {
            val i = Intent(context, AlertActions::class.java).setAction(action).setData(uri(action, notificationId))
            return PendingIntent.getBroadcast(context, notificationId, i, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        }

        fun settleIntent(context: Context, a: AlertInfo) = broadcast(context, SETTLE, a)

        private fun activity(context: Context, action: String, a: AlertInfo): PendingIntent {
            val i = a.putInto(Intent(context, AlertActivity::class.java).setAction(action).setData(uri(action, a)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            return PendingIntent.getActivity(context, a.notificationId, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        fun ringPending(context: Context, a: AlertInfo) = activity(context, AlertActivity.ACTION_RING, a)
        fun callIntent(context: Context, a: AlertInfo) = activity(context, AlertActivity.ACTION_CALL, a)
        fun openIntent(context: Context, a: AlertInfo) = activity(context, AlertActivity.ACTION_OPEN, a)
    }
}
