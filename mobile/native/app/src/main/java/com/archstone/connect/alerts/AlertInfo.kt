package com.archstone.connect.alerts

import android.content.Context
import android.content.Intent

/** The three strong alerts. [FollowUpSoon] is the early reminder (rings once, no full screen). */
enum class AlertKind { NewLead, FollowUp, FollowUpSoon }

/**
 * One strong alert. [title] and [leadName] are customer details: they stay off the lock screen unless the person
 * allowed names there (never the phone number, which an alert never carries).
 */
data class AlertInfo(
    val kind: AlertKind,
    val leadId: Long = 0,
    val taskId: Long = 0,
    val title: String = "",
    val leadName: String? = null,
    val source: String? = null,
    val project: String? = null,
    val taskType: String? = null,
    val temperature: String? = null,
    /** Due time (CRM UTC text) for follow-ups. */
    val dueAt: String? = null,
    /** From the settings screen's test buttons: nothing is sent to the CRM. */
    val test: Boolean = false,
) {
    val hot get() = temperature.equals("hot", ignoreCase = true)

    /**
     * Same lead (or task) = same notification, so a repeat replaces it instead of stacking. The ranges never overlap:
     * new leads 410M+, follow-ups by task 420M+, follow-ups known only by their lead 430M+ (so task 42 and lead 42 are
     * two notifications), and the rest share 440M.
     */
    val notificationId: Int
        get() = when {
            kind == AlertKind.NewLead -> NEW_LEAD_BASE + (leadId % ID_SPAN).toInt()
            taskId > 0 -> TASK_BASE + (taskId % ID_SPAN).toInt()
            leadId > 0 -> LEAD_FOLLOW_BASE + (leadId % ID_SPAN).toInt()
            else -> OTHER_FOLLOW_ID
        }

    /** The key used so a push and a local alarm for the same thing don't ring twice. */
    val ringKey get() = when {
        kind == AlertKind.NewLead -> "lead_$leadId"
        taskId > 0 -> "task_$taskId"
        else -> "task_lead$leadId"
    }

    /** "Meta Ads · Project A" — never the phone number. */
    val line: String get() = listOfNotNull(source?.takeIf { it.isNotBlank() }, project?.takeIf { it.isNotBlank() }).joinToString(" · ")

    /** What the full screen and the notification say, with or without the customer's name. */
    fun heading(withName: Boolean): String {
        val name = leadName?.takeIf { withName && it.isNotBlank() }
        return when (kind) {
            AlertKind.NewLead -> if (name != null) "New lead: $name" else "New lead"
            AlertKind.FollowUp -> if (name != null) "Follow-up due: $name" else "Follow-up due"
            AlertKind.FollowUpSoon -> if (name != null) "Follow-up soon: $name" else "Follow-up soon"
        }
    }

    val link get() = if (leadId > 0) "/leads/$leadId" else if (kind == AlertKind.NewLead) "/leads" else "/followups"

    fun putInto(i: Intent): Intent = i
        .putExtra(X_KIND, kind.name).putExtra(X_LEAD, leadId).putExtra(X_TASK, taskId).putExtra(X_TITLE, title)
        .putExtra(X_NAME, leadName).putExtra(X_SOURCE, source).putExtra(X_PROJECT, project).putExtra(X_TYPE, taskType)
        .putExtra(X_TEMP, temperature).putExtra(X_DUE, dueAt).putExtra(X_TEST, test)

    companion object {
        const val NEW_LEAD_BASE = 410_000_000
        const val TASK_BASE = 420_000_000
        const val LEAD_FOLLOW_BASE = 430_000_000
        const val OTHER_FOLLOW_ID = 440_000_000
        private const val ID_SPAN = 10_000_000L

        /** Every id an alert notification can have (sign-out clears them all). */
        fun isAlertId(id: Int) = id in NEW_LEAD_BASE..OTHER_FOLLOW_ID

        private const val P = "com.archstone.connect.alerts."
        private const val X_KIND = P + "kind"
        private const val X_LEAD = P + "lead"
        private const val X_TASK = P + "task"
        private const val X_TITLE = P + "title"
        private const val X_NAME = P + "name"
        private const val X_SOURCE = P + "source"
        private const val X_PROJECT = P + "project"
        private const val X_TYPE = P + "type"
        private const val X_TEMP = P + "temp"
        private const val X_DUE = P + "due"
        private const val X_TEST = P + "test"

        fun from(i: Intent?): AlertInfo? {
            val kind = i?.getStringExtra(X_KIND)?.let { k -> AlertKind.entries.firstOrNull { it.name == k } } ?: return null
            return AlertInfo(
                kind = kind, leadId = i.getLongExtra(X_LEAD, 0), taskId = i.getLongExtra(X_TASK, 0),
                title = i.getStringExtra(X_TITLE).orEmpty(), leadName = i.getStringExtra(X_NAME),
                source = i.getStringExtra(X_SOURCE), project = i.getStringExtra(X_PROJECT), taskType = i.getStringExtra(X_TYPE),
                temperature = i.getStringExtra(X_TEMP), dueAt = i.getStringExtra(X_DUE), test = i.getBooleanExtra(X_TEST, false),
            )
        }
    }
}

/** What the app should do with one CRM push. */
data class PushDecision(val alert: AlertInfo, val ring: Boolean, val why: String)

/**
 * The hook for the app's Firebase service (push/ArchstoneMessagingService): new-lead and follow-up pushes become
 * strong alerts. The server (services/fcm.ts) sends `alert` = new_lead | follow_up | other, `lead_id` (or ''),
 * `task_id` (or '', older servers leave it out), `sent_ms`, plus the old `title`, `body` (always generic), `link`,
 * `kind`, `sound`, `volume`. All strings.
 *
 * A follow-up push is matched to this phone's own alarm for the same task (by `task_id`, else the lead's open task
 * kept for alarms), so both use one notification and one ring key and the person hears it once. While the phone's
 * own alarm for that task is still to come, the server's early push is only the quiet "soon" reminder (no full screen).
 */
object AlertPush {
    /** A push older than this arrived late (phone was off): it is shown, but doesn't ring. */
    const val STALE_MS = 15 * 60 * 1000L

    fun decide(data: Map<String, String>, nowMs: Long, kept: List<AlarmTask> = emptyList()): PushDecision? {
        var kind = when (data["alert"]) {
            "new_lead" -> AlertKind.NewLead
            "follow_up" -> AlertKind.FollowUp
            else -> return null
        }
        val leadId = data["lead_id"]?.toLongOrNull()?.takeIf { it > 0 } ?: 0L
        var taskId = data["task_id"]?.toLongOrNull()?.takeIf { it > 0 } ?: 0L
        var task: AlarmTask? = null
        if (kind != AlertKind.NewLead) {
            task = if (taskId > 0) kept.firstOrNull { it.id == taskId }
            else if (leadId > 0) kept.filter { it.leadId == leadId }.minByOrNull { it.dueAt } else null
            if (taskId <= 0) taskId = task?.id ?: 0L
            // The phone's own alarm for this task is still ahead: the early push only reminds, it doesn't take over.
            val due = task?.let { com.archstone.connect.data.CrmTime.parse(it.dueAt) }
            if (kind == AlertKind.FollowUp && data["kind"] != "overdue" && due != null && due.toEpochMilli() > nowMs) kind = AlertKind.FollowUpSoon
        }
        val alert = AlertInfo(
            kind = kind, leadId = leadId.takeIf { it > 0 } ?: task?.leadId ?: 0L, taskId = taskId, title = data["title"].orEmpty().take(200),
            taskType = task?.type, project = task?.projectName, temperature = task?.temperature, dueAt = task?.dueAt,
        )
        val sent = data["sent_ms"]?.toLongOrNull()
        return when {
            sent != null && nowMs - sent > STALE_MS -> PushDecision(alert, false, "late")
            // The CRM says no sound (the person switched sounds off, or company quiet hours).
            data["sound"] == "none" -> PushDecision(alert, false, "sound off in the CRM")
            else -> PushDecision(alert, true, "ok")
        }
    }

    /**
     * Call first thing in onMessageReceived: `if (AlertPush.handle(this, message.data)) return`.
     * Returns false for other pushes, which the service shows as before.
     */
    fun handle(context: Context, data: Map<String, String>): Boolean {
        val d = decide(data, System.currentTimeMillis(), runCatching { FollowUpAlarms.cached(context) }.getOrDefault(emptyList())) ?: return false
        return runCatching {
            if (d.alert.kind != AlertKind.NewLead) FollowUpSync.requestNow(context)
            AlertNotifier.show(context, d.alert, crmAllowsRing = d.ring)
            true
        }.getOrDefault(false)
    }
}
