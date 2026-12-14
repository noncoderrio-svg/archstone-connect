package com.archstone.callsync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * One quiet notification channel, used only for problems a person has to fix:
 * signed out, a permission was removed, uploads keep failing, the app must be updated,
 * or the company's notice about this phone is new and has not been read.
 * Nothing is shown while everything works. If notifications are not allowed, nothing is shown at all.
 */
object Notifier {
    private const val CHANNEL = "problems"
    const val SIGNED_OUT = 1
    const val PERMISSION = 2
    const val UPLOADS = 3
    const val UPDATE = 4
    const val NOTICE = 5
    const val FOLDER = 6

    fun show(context: Context, id: Int, title: String, text: String) {
        val manager = NotificationManagerCompat.from(context)
        if (!DeviceInfo(context).notificationsAllowed()) return
        val system = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        system.createNotificationChannel(
            NotificationChannel(CHANNEL, "Problems that need you", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown only when call sync has stopped and needs a person: signed out, a permission removed, uploads failing, or an update."
                setShowBadge(false)
            },
        )
        val open = PendingIntent.getActivity(
            context, id, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        try {
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            // Notifications were switched off a moment ago. The dashboard still shows the problem.
        }
    }

    fun clear(context: Context, id: Int) {
        NotificationManagerCompat.from(context).cancel(id)
    }
}
