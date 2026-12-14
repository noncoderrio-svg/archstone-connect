package com.archstone.connect.alerts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.archstone.connect.ArchstoneApplication
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmApi
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.call
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Brings the person's follow-ups to the phone and sets their alarms: on app start, on a follow-up push, every 15
 * minutes (WorkManager) and after a restart. Uses the endpoints the web uses (no new server API):
 * GET /api/followups?view=today&owner=<me> and ?view=upcoming&owner=<me>&due_to=<UTC>.
 */
object FollowUpSync {
    private const val PERIODIC = "archstone-followup-alarms"
    private const val NOW = "archstone-followup-alarms-now"

    sealed interface Outcome {
        data class Synced(val count: Int) : Outcome
        data object SignedOut : Outcome
        data class Failed(val message: String) : Outcome
    }

    /** Fetches and schedules. Signed out = alarms cleared; offline = the kept alarms stay. */
    suspend fun run(context: Context, api: CrmApi, now: Instant = Instant.now()): Outcome {
        val me = call { api.me() }
        me.exceptionOrNull()?.let { e ->
            if ((e as? ApiError)?.signedOut == true) { FollowUpAlarms.clear(context); return Outcome.SignedOut }
            return Outcome.Failed(e.message ?: "Couldn't reach the CRM.")
        }
        val owner = me.getOrThrow().user.id.toString()
        val until = CrmTime.toDb(now.plus(AlarmPlanner.HORIZON))
        val today = call { api.followups(mapOf("view" to "today", "owner" to owner)) }
        val upcoming = call { api.followups(mapOf("view" to "upcoming", "owner" to owner, "due_to" to until)) }
        val failure = today.exceptionOrNull() ?: upcoming.exceptionOrNull()
        if (failure != null) return Outcome.Failed(failure.message ?: "Couldn't load follow-ups.")
        val tasks = (today.getOrThrow().tasks + upcoming.getOrThrow().tasks).mapNotNull(AlarmTask::of).distinctBy { it.id }
        FollowUpAlarms.update(context, tasks)
        return Outcome.Synced(tasks.size)
    }

    /** Every 15 minutes (Android's shortest), only with a network. Call on app start and after sign-in. */
    fun start(context: Context) {
        val req = PeriodicWorkRequestBuilder<FollowUpSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        runCatching { WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req) }
        requestNow(context)
    }

    /** Minimum time between syncs asked for by a system broadcast (see [AlertBootReceiver]). */
    const val BROADCAST_GAP_MS = 60_000L
    private const val KEY_LAST_BROADCAST = "followup_sync_broadcast_at"

    /**
     * For broadcasts: true (and remembered) when no broadcast-triggered sync ran in the last [BROADCAST_GAP_MS], so
     * a flood of spoofed broadcasts can't hammer the CRM or the battery.
     */
    @Synchronized
    fun allowBroadcast(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val p = context.applicationContext.getSharedPreferences(AlertSettingsStore.PREFS, Context.MODE_PRIVATE)
        val last = p.getLong(KEY_LAST_BROADCAST, 0L)
        if (last in (nowMs - BROADCAST_GAP_MS + 1)..nowMs) return false
        p.edit().putLong(KEY_LAST_BROADCAST, nowMs).apply()
        return true
    }

    /** A sync as soon as there is a network (follow-up push, snooze, restart). */
    fun requestNow(context: Context) {
        val req = OneTimeWorkRequestBuilder<FollowUpSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        runCatching { WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, req) }
    }

    /** Signed out: stop syncing and drop every alarm. */
    fun stop(context: Context) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
            WorkManager.getInstance(context).cancelUniqueWork(NOW)
        }
        FollowUpAlarms.clear(context)
    }
}

class FollowUpSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? ArchstoneApplication ?: return Result.success()
        if (!app.graph.client.hasSession) { FollowUpAlarms.clear(applicationContext); return Result.success() }
        return when (FollowUpSync.run(applicationContext, app.graph.client.api)) {
            is FollowUpSync.Outcome.Failed -> if (runAttemptCount < 3) Result.retry() else Result.success()
            else -> Result.success()
        }
    }
}

/**
 * Alarms are lost when the phone restarts, the app is updated or the clock/time zone changes: set them again from the
 * kept list at once (works offline), then refresh from the CRM.
 */
class AlertBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Only Android's own (protected) broadcasts: no other app can send these.
        if (intent.action in SYSTEM_ACTIONS) restore(context)
    }

    companion object {
        val SYSTEM_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
        )

        /** Alarms back from the kept list, then one CRM sync (at most once a minute, whatever asks). */
        fun restore(context: Context) {
            if (!FollowUpSync.allowBroadcast(context)) return
            runCatching { AlertChannels.ensure(context) }
            runCatching { FollowUpAlarms.reschedule(context) }
            FollowUpSync.start(context)
        }
    }
}

/**
 * Some phones (HTC, older Xiaomi) send QUICKBOOT_POWERON instead of BOOT_COMPLETED after a fast restart. It is not a
 * protected broadcast (any app could send it), so it has its own receiver that acts only in the first minutes after
 * the phone started, and shares the once-a-minute limit.
 */
class AlertQuickBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != QUICKBOOT) return
        if (android.os.SystemClock.elapsedRealtime() > JUST_STARTED_MS) return
        AlertBootReceiver.restore(context)
    }

    companion object {
        const val QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON"
        const val JUST_STARTED_MS = 10 * 60_000L
    }
}
