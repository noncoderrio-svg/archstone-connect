package com.archstone.connect.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.archstone.connect.MainActivity
import com.archstone.connect.R
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** CRM alerts from Firebase (server/services/fcm.ts sends data-only messages). Ported from app 1.5. */
class ArchstoneMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) = saveToken(this, token)

    override fun onMessageReceived(message: RemoteMessage) {
        // New-lead and follow-up alerts ring on the strong alert channels (full screen, alarm sound); others go on below.
        if (com.archstone.connect.alerts.AlertPush.handle(this, message.data)) return
        val data = message.data
        createChannels(this)
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_LINK, data["link"])
        }
        val id = System.currentTimeMillis().toInt()
        val tap = PendingIntent.getActivity(this, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // The channels are silent: the app plays the sound chosen in the CRM itself (AlertSound).
        val alert = NotificationCompat.Builder(this, channelFor(data["kind"]))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(data["title"])
            .setContentText(data["body"])
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(tap)
        runCatching { getSystemService(NotificationManager::class.java).notify(id, alert.build()) }
        AlertSound.play(this, data)
    }

    companion object {
        const val EXTRA_LINK = "archstone_link"
        // Version 2 channels are silent. Android never lets an app change a channel's sound once made, hence new ids.
        private const val GENERAL = "alerts_v2"
        private const val LEADS = "new_leads_v2"
        private const val FOLLOW_UPS = "follow_ups_v2"
        private val OLD_CHANNELS = listOf("alerts", "new_leads", "follow_ups")
        private const val PREFS = "archstone-push"
        private const val TOKEN = "token"

        fun savedToken(context: Context): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TOKEN, "").orEmpty()

        fun saveToken(context: Context, token: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(TOKEN, token).apply()
        }

        private fun silent(id: String, name: String, importance: Int) = NotificationChannel(id, name, importance).apply {
            setSound(null, null)
            enableVibration(true)
            description = "The sound is the one chosen in the CRM (My Account, Notification sounds)."
        }

        fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(silent(GENERAL, "General alerts", NotificationManager.IMPORTANCE_DEFAULT))
            nm.createNotificationChannel(silent(LEADS, "New leads", NotificationManager.IMPORTANCE_HIGH))
            nm.createNotificationChannel(silent(FOLLOW_UPS, "Follow-up reminders", NotificationManager.IMPORTANCE_HIGH))
            OLD_CHANNELS.forEach { nm.deleteNotificationChannel(it) }
        }

        fun channelFor(kind: String?): String = when (kind) {
            "new_lead" -> LEADS
            "followup", "overdue", "team" -> FOLLOW_UPS
            else -> GENERAL
        }
    }
}
