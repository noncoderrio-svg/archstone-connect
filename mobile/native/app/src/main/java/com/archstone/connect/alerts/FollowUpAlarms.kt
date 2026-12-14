package com.archstone.connect.alerts

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.FollowupTask
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.Duration
import java.time.Instant

/** A follow-up as kept on the phone for its alarms (so they come back after a restart, even offline). */
@Serializable
data class AlarmTask(
    val id: Long,
    @SerialName("lead_id") val leadId: Long = 0,
    /** CRM UTC text, `YYYY-MM-DD HH:MM:SS`. */
    @SerialName("due_at") val dueAt: String,
    val type: String = "",
    @SerialName("lead_name") val leadName: String? = null,
    @SerialName("project_name") val projectName: String? = null,
    val temperature: String? = null,
) {
    companion object {
        fun of(t: FollowupTask): AlarmTask? {
            val due = t.dueAt?.takeIf { CrmTime.parse(it) != null } ?: return null
            if (t.completedAt != null || t.id <= 0) return null
            return AlarmTask(t.id, t.leadId ?: 0, due, t.type, t.leadName, t.projectName, t.temperature)
        }
    }
}

/** One alarm to set: the early reminder ([soon]) or the one at the due time. */
data class PlannedAlarm(val task: AlarmTask, val at: Instant, val soon: Boolean) {
    /** Stable per task and kind, so setting it again replaces it and cancelling finds it. */
    val requestCode: Int get() = ((task.id % 100_000_000L).toInt() * 2) + (if (soon) 0 else 1)
}

/** The alarm maths (pure, unit-tested). Instants throughout, so time zones can't shift an alarm. */
object AlarmPlanner {
    /** How far ahead alarms are set; the 15-minute sync keeps extending it. */
    val HORIZON: Duration = Duration.ofDays(7)
    /** Android limits how many alarms an app may hold; the soonest win. */
    const val MAX_ALARMS = 60

    fun plan(tasks: List<AlarmTask>, now: Instant, s: AlertSettings): List<PlannedAlarm> {
        val until = now.plus(HORIZON)
        return tasks.distinctBy { it.id }.flatMap { t ->
            val due = CrmTime.parse(t.dueAt) ?: return@flatMap emptyList()
            buildList {
                if (s.minutesBefore > 0) add(PlannedAlarm(t, due.minus(Duration.ofMinutes(s.minutesBefore.toLong())), soon = true))
                if (s.atDueTime) add(PlannedAlarm(t, due, soon = false))
            }
        }.filter { it.at.isAfter(now) && !it.at.isAfter(until) }
            .sortedWith(compareBy<PlannedAlarm> { it.at }.thenBy { it.task.id })
            .take(MAX_ALARMS)
    }

    /** Request codes that were set before and aren't in the new plan: cancel these. */
    fun toCancel(previous: Set<Int>, plan: List<PlannedAlarm>): Set<Int> = previous - plan.map { it.requestCode }.toSet()
}

/** Sets and cancels the follow-up alarms with AlarmManager. */
object FollowUpAlarms {
    private const val ACTION = "com.archstone.connect.alerts.FOLLOW_UP_ALARM"
    private const val X_TASK = "com.archstone.connect.alerts.task_id"
    private const val X_SOON = "com.archstone.connect.alerts.soon"
    private const val KEY_TASKS = "alarm_tasks"
    private const val KEY_CODES = "alarm_codes"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(AlertSettingsStore.PREFS, Context.MODE_PRIVATE)

    fun cached(context: Context): List<AlarmTask> = runCatching {
        prefs(context).getString(KEY_TASKS, null)?.let { CrmJson.decodeFromString(ListSerializer(AlarmTask.serializer()), it) }
    }.getOrNull().orEmpty()

    /** Keeps [tasks] and sets their alarms (called after each sync). */
    fun update(context: Context, tasks: List<AlarmTask>) {
        prefs(context).edit().putString(KEY_TASKS, CrmJson.encodeToString(ListSerializer(AlarmTask.serializer()), tasks)).apply()
        reschedule(context)
    }

    /** Sets the alarms again from the kept list (after a restart, a time change, or a settings change). */
    fun reschedule(context: Context, now: Instant = Instant.now()) {
        val plan = AlarmPlanner.plan(cached(context), now, AlertSettingsStore(context).load())
        val previous = prefs(context).getStringSet(KEY_CODES, emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.toSet()
        val am = context.getSystemService(AlarmManager::class.java)
        AlarmPlanner.toCancel(previous, plan).forEach { am?.cancel(pending(context, it, null)) }
        plan.forEachIndexed { i, p ->
            // The most urgent one is a real alarm clock (shown in the status bar, never delayed by Doze).
            val show = if (i == 0) AlertActions.openIntent(context, alertFor(p.task, p.soon)) else null
            AlertNotifier.schedule(context, pending(context, p.requestCode, p), p.at.toEpochMilli(), exact = true, alarmClock = show)
        }
        prefs(context).edit().putStringSet(KEY_CODES, plan.map { it.requestCode.toString() }.toSet()).apply()
    }

    /** Signed out: no alarms, nothing kept. */
    fun clear(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        prefs(context).getStringSet(KEY_CODES, emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.forEach { am?.cancel(pending(context, it, null)) }
        prefs(context).edit().remove(KEY_CODES).remove(KEY_TASKS).apply()
    }

    private fun pending(context: Context, code: Int, p: PlannedAlarm?): PendingIntent {
        val i = Intent(context, FollowUpAlarmReceiver::class.java).setAction(ACTION).setData(Uri.parse("archstone-alarm://$code"))
        if (p != null) i.putExtra(X_TASK, p.task.id).putExtra(X_SOON, p.soon)
        return PendingIntent.getBroadcast(context, code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun alertFor(t: AlarmTask, soon: Boolean) = AlertInfo(
        kind = if (soon) AlertKind.FollowUpSoon else AlertKind.FollowUp,
        leadId = t.leadId, taskId = t.id, leadName = t.leadName, project = t.projectName, taskType = t.type,
        temperature = t.temperature, dueAt = t.dueAt,
    )

    internal fun fire(context: Context, intent: Intent) {
        val id = intent.getLongExtra(X_TASK, 0)
        // Done or moved since: the kept list no longer has it at this time, so stay quiet.
        val task = cached(context).firstOrNull { it.id == id } ?: return
        AlertNotifier.show(context, alertFor(task, intent.getBooleanExtra(X_SOON, false)))
    }
}

/** A follow-up alarm went off. */
class FollowUpAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = FollowUpAlarms.fire(context, intent)
}
