package com.archstone.connect.alerts

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.archstone.connect.AppVisibility
import com.archstone.connect.R
import java.time.Instant

/** Posts, settles and cancels the strong alerts. */
object AlertNotifier {
    /** A ringing alert rings at most this long, then stays as a normal notification. */
    const val RING_MS = 60_000L
    /** The same lead (or task) doesn't ring twice within this time (a push and a local alarm, or two pushes). */
    const val DEDUP_MS = 3 * 60_000L
    const val SNOOZE_MINUTES = 10

    fun show(context: Context, alert: AlertInfo, crmAllowsRing: Boolean = true) {
        val store = AlertSettingsStore(context)
        val s = store.load()
        val now = System.currentTimeMillis()
        // A test from the Alerts screen always rings, so the person hears exactly what an alert sounds like.
        var ring = alert.test || (crmAllowsRing && QuietHours.shouldRing(s, Instant.ofEpochMilli(now), alert.hot))
        if (ring && !alert.test && now - store.lastRing(alert.ringKey) < DEDUP_MS) ring = false
        val (leadChannel, followChannel) = AlertChannels.ensure(context, s)
        val channel = when {
            !ring -> AlertChannels.QUIET
            alert.kind == AlertKind.NewLead -> leadChannel
            else -> followChannel
        }
        val fullScreen = ring && s.fullScreen && alert.kind != AlertKind.FollowUpSoon
        val insistent = ring && s.insistent && alert.kind != AlertKind.FollowUpSoon
        val n = build(context, alert, channel, fullScreen, insistent, s.nameOnLockScreen)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(alert.notificationId, n) }
        if (ring) store.markRing(alert.ringKey, now)
        if (insistent) {
            schedule(context, AlertActions.settleIntent(context, alert), now + RING_MS, exact = true)
            track(context, AlertActions.SETTLE, alert.notificationId)
        }
        // On screen, Android shows a banner instead of the full screen: open the ring screen ourselves.
        if (fullScreen && AppVisibility.visible) {
            runCatching { context.startActivity(AlertActivity.ringIntent(context, alert).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    /** After the ring time: the same notification, without sound, so it stays in the list. */
    fun settle(context: Context, alert: AlertInfo) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val active = runCatching { nm.activeNotifications.any { it.id == alert.notificationId } }.getOrDefault(true)
        if (!active) return
        AlertChannels.ensure(context)
        val n = build(context, alert, AlertChannels.QUIET, fullScreen = false, insistent = false,
            nameOnLock = AlertSettingsStore(context).load().nameOnLockScreen)
        runCatching { nm.notify(alert.notificationId, n) }
    }

    fun cancel(context: Context, alert: AlertInfo) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(alert.notificationId) }
        context.getSystemService(AlarmManager::class.java)?.cancel(AlertActions.settleIntent(context, alert))
        untrack(context, AlertActions.SETTLE, alert.notificationId)
    }

    // ---- Alarms that carry an alert's details (snoozed "ring again", the 60 s settle): kept so sign-out finds them ----

    private const val KEY_PENDING = "alert_pending"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(AlertSettingsStore.PREFS, Context.MODE_PRIVATE)

    @Synchronized fun track(context: Context, action: String, notificationId: Int) {
        val set = prefs(context).getStringSet(KEY_PENDING, emptySet()).orEmpty() + "$action|$notificationId"
        prefs(context).edit().putStringSet(KEY_PENDING, set.toSet()).apply()
    }

    @Synchronized fun untrack(context: Context, action: String, notificationId: Int) {
        val set = prefs(context).getStringSet(KEY_PENDING, emptySet()).orEmpty() - "$action|$notificationId"
        prefs(context).edit().putStringSet(KEY_PENDING, set.toSet()).apply()
    }

    /**
     * Sign-out: cancel every snoozed "ring again" and settle alarm, and take every alert (new lead, follow-up) out of
     * the notification list, so nothing with the last person's customer names rings or stays on this phone.
     */
    @Synchronized fun clearAll(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        val nm = context.getSystemService(NotificationManager::class.java)
        prefs(context).getStringSet(KEY_PENDING, emptySet()).orEmpty().forEach { entry ->
            val action = entry.substringBefore('|')
            val id = entry.substringAfter('|').toIntOrNull() ?: return@forEach
            AlertActions.existing(context, action, id)?.let { pi -> am?.cancel(pi); pi.cancel() }
            runCatching { nm?.cancel(id) }
        }
        prefs(context).edit().remove(KEY_PENDING).apply()
        runCatching { nm?.activeNotifications?.filter { AlertInfo.isAlertId(it.id) }?.forEach { nm.cancel(it.id) } }
    }

    private fun build(context: Context, a: AlertInfo, channel: String, fullScreen: Boolean, insistent: Boolean, nameOnLock: Boolean): Notification {
        val title = if (!a.leadName.isNullOrBlank()) a.heading(true) else a.title.ifBlank { a.heading(false) }
        val text = listOfNotNull(
            a.taskType?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() },
            a.line.ifBlank { null },
        ).joinToString(" · ").ifBlank { if (a.kind == AlertKind.NewLead) "Call now while they are interested." else "Open the lead to follow up." }
        // The lock screen sees only this (no customer details unless the person allowed names; never a number).
        val public = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(a.heading(nameOnLock))
            .setContentText(if (a.line.isNotBlank()) a.line else "Unlock to see the details.")
            .build()
        val b = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(if (channel == AlertChannels.QUIET) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_MAX)
            .setCategory(if (a.kind == AlertKind.NewLead) NotificationCompat.CATEGORY_CALL else NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setAutoCancel(true)
            .setOnlyAlertOnce(channel == AlertChannels.QUIET)
            .setContentIntent(AlertActions.openIntent(context, a))
            .setDeleteIntent(AlertActions.broadcast(context, AlertActions.DISMISSED, a))
        if (a.leadId > 0) b.addAction(0, "Call now", AlertActions.callIntent(context, a))
        b.addAction(0, "Snooze $SNOOZE_MINUTES min", AlertActions.broadcast(context, AlertActions.SNOOZE, a))
        b.addAction(0, "Open", AlertActions.openIntent(context, a))
        if (fullScreen && canUseFullScreen(context)) b.setFullScreenIntent(AlertActions.ringPending(context, a), true)
        val n = b.build()
        if (insistent) n.flags = n.flags or Notification.FLAG_INSISTENT
        return n
    }

    fun canUseFullScreen(context: Context): Boolean =
        Build.VERSION.SDK_INT < 34 || context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true

    fun canExact(context: Context): Boolean {
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    /** A wake-up alarm: exact when allowed (the person granted exact alarms), else as close as Android allows. */
    fun schedule(context: Context, pi: PendingIntent, atMs: Long, exact: Boolean, alarmClock: PendingIntent? = null) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching {
            when {
                alarmClock != null && canExact(context) -> am.setAlarmClock(AlarmManager.AlarmClockInfo(atMs, alarmClock), pi)
                exact && canExact(context) -> am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
                else -> am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
            }
        }.onFailure {
            // SecurityException if exact alarms were taken away a moment ago.
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi) }
        }
    }
}
