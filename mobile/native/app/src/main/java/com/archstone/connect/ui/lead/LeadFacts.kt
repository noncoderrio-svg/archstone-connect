package com.archstone.connect.ui.lead

import android.net.Uri
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.LeadDetail
import com.archstone.connect.data.LeadTask
import java.time.Duration
import java.time.Instant

/**
 * The lead page's key facts (web LeadDetail Stat tiles) and the stage stepper's stages, all from what the lead page
 * already loaded. Pure, so it is unit-tested.
 */
object LeadFacts {
    /** Web BOARD_STAGES (shared/domain.ts): the stepper's steps, in order. */
    val BOARD_STAGES = listOf("Not Contacted", "Contacted", "Qualified", "Site Visit Scheduled", "Site Visit Done", "Working Deal", "Booked")

    /** The open follow-up due soonest. */
    fun nextTask(tasks: List<LeadTask>): LeadTask? = tasks.filter { it.completedAt == null }.minByOrNull { it.dueAt.orEmpty() }

    fun lastActivity(d: LeadDetail): Instant? = CrmTime.parse(d.lead.lastActivityAt ?: d.timeline.firstOrNull()?.createdAt)

    /** Whole days in the current stage: since the newest stage change on the timeline, else since the lead came in. */
    fun daysInStage(d: LeadDetail, now: Instant): Long? {
        val since = CrmTime.parse(d.timeline.firstOrNull { it.type == "stage" }?.createdAt ?: d.lead.createdAt) ?: return null
        return Duration.between(since, now).toDays().coerceAtLeast(0)
    }

    fun inStageLabel(days: Long?): String = when (days) {
        null -> "—"
        0L -> "Today"
        1L -> "1 day"
        else -> "$days days"
    }

    fun callCount(d: LeadDetail): Int = d.timeline.count { it.type == "call" || it.type == "phone_call" }

    /** The stepper's current index, or -1 when the stage is not on the board (Lost, Future Prospect...). */
    fun stageIndex(stage: String): Int = BOARD_STAGES.indexOf(stage)

    /** A step can be picked when it is not the current one and not Booked (booking goes through its own flow). */
    fun canPick(stage: String, current: String): Boolean = stage != current && stage != "Booked"

    /** Web calling.ts smsLink: `sms:+<digits>?body=Hello <first name>, this is Archstone.` */
    fun smsUri(phone: String, name: String): String =
        "sms:+${Domain.digits(phone)}?body=" + Uri.encode("Hello ${name.trim().split(' ').firstOrNull().orEmpty()}, this is Archstone.")

    /** Web calling.ts emailLink. */
    fun emailUri(email: String): String = "mailto:${email.trim()}?subject=" + Uri.encode("Your enquiry with Archstone")
}
