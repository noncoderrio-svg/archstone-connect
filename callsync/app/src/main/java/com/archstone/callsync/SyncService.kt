package com.archstone.callsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.CallLog
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps automatic sync alive on phones that freeze background apps to save battery (Xiaomi, Redmi, POCO,
 * Oppo, Vivo, Realme and others). Without it, those phones only sync when the app is opened.
 *
 * It is an ordinary, visible foreground service: Android shows a permanent "Call sync is on" notification
 * for as long as it runs, so the employee always knows. It does not record, does not listen to calls and
 * reads nothing new: it watches the same call list and recording files the app is already allowed to read,
 * and when they change it asks for the normal sync. Signing out stops it.
 */
class SyncService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var observing = false

    private val syncSoon = Runnable { Jobs.runNow(this, "call_end") }
    /** Dialers often save the recording a little after the call ends. One more look catches it. */
    private val syncLater = Runnable { Jobs.runNow(this, "call_end") }

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            // A finished call writes several rows at once: wait for them to settle, then sync once.
            handler.removeCallbacks(syncSoon)
            handler.removeCallbacks(syncLater)
            handler.postDelayed(syncSoon, SETTLE_MS)
            handler.postDelayed(syncLater, SECOND_LOOK_MS)
        }
    }

    private val periodic = object : Runnable {
        override fun run() {
            // A backstop in case a change was missed. The normal 15-minute timer runs as well.
            Jobs.runNow(this@SyncService, "periodic")
            handler.postDelayed(this, PERIODIC_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        goForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val store = Store(this)
        if (!store.signedIn || store.noticeGate) {
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground()
        watch()
        handler.removeCallbacks(periodic)
        handler.postDelayed(periodic, PERIODIC_MS)
        return START_STICKY // If the phone kills it, Android starts it again.
    }

    private fun goForeground() {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, NOTE_ID, notification(), type)
        } catch (e: Exception) {
            // Android refused (for example, started while the app was in the background). Fall back to the normal jobs.
            stopSelf()
        }
    }

    /** Watches only what the employee has allowed: the call list and, if allowed, the audio library. */
    private fun watch() {
        val finder = Finder(this)
        if (observing) contentResolver.unregisterContentObserver(observer)
        observing = false
        try {
            if (finder.canReadCalls()) {
                contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer); observing = true
            }
            if (finder.canReadAudio()) {
                contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer); observing = true
            }
        } catch (e: SecurityException) {
            // A permission was just taken away. The normal jobs report it.
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Call sync running", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown while CRM Call Sync sends calls and recordings to the CRM by itself."
                setShowBadge(false)
            },
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle("Call sync is on")
            .setContentText("Calls and recordings go to the CRM by themselves.")
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (observing) try { contentResolver.unregisterContentObserver(observer) } catch (e: Exception) { }
        observing = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "running"
        private const val NOTE_ID = 100
        private const val SETTLE_MS = 20_000L
        private const val SECOND_LOOK_MS = 90_000L
        private const val PERIODIC_MS = 15 * 60_000L

        /** Starts the service when someone is signed in and has read the notice. Safe to call again and again. */
        fun start(context: Context) {
            val store = Store(context)
            if (!store.signedIn || store.noticeGate) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java))
            } catch (e: Exception) {
                // Android does not allow it right now (app in the background on Android 12+). The jobs still run,
                // and the next app open or phone restart starts it.
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SyncService::class.java))
        }
    }
}

/** Starts automatic sync again after the phone restarts or the app is updated, without opening the app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val store = Store(context)
                if (!store.signedIn || store.noticeGate) return
                Jobs.start(context)
                Jobs.runNow(context, "boot")
            }
        }
    }
}
