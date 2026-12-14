@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.workplace

import com.archstone.connect.data.Domain.Tone

/** Pure rules of the Duty & Bulletin page (web pages/Workplace.tsx), kept apart so they are unit-tested. */
object WorkplaceLogic {
    data class Bulletin(
        val id: Long, val text: String, val kind: String, val startsOn: String, val endsOn: String,
        val roles: List<String>, val active: Boolean, val author: String?,
    )

    /** web status(b): Paused / Ended / Scheduled / Showing now. Dates are yyyy-mm-dd, so text order is date order. */
    fun bulletinStatus(b: Bulletin, today: String): Pair<String, Tone> = when {
        !b.active -> "Paused" to Tone.Slate
        b.endsOn < today -> "Ended" to Tone.Slate
        b.startsOn > today -> "Scheduled" to Tone.Brand
        else -> "Showing now" to Tone.Ok
    }

    val BULLETIN_STATUSES = listOf("Showing now", "Scheduled", "Ended", "Paused")

    fun filterBulletins(list: List<Bulletin>, today: String, q: String, status: String, kind: String, role: String): List<Bulletin> {
        val needle = q.trim().lowercase()
        return list.filter { b ->
            (needle.isEmpty() || b.text.lowercase().contains(needle) || b.author.orEmpty().lowercase().contains(needle)) &&
                (status.isEmpty() || bulletinStatus(b, today).first == status) &&
                (kind.isEmpty() || b.kind == kind) &&
                (role.isEmpty() || if (role == "everyone") b.roles.isEmpty() else role in b.roles)
        }
    }

    fun whoSees(roles: List<String>) = if (roles.isEmpty()) "Everyone" else roles.joinToString(", ") { OpsDomain.roleLabel(it) }

    data class Person(
        val id: Long, val name: String, val role: String, val team: String?, val state: String,
        val weeklyOff: List<Int>, val shiftStart: String?, val shiftEnd: String?, val absentReason: String?,
    )

    /** web STATE */
    val STATE = linkedMapOf(
        "on" to ("On duty" to Tone.Ok), "weekly_off" to ("Weekly off" to Tone.Slate),
        "absent" to ("Absent" to Tone.Danger), "off_shift" to ("Outside shift" to Tone.Warn),
    )

    fun filterPeople(list: List<Person>, q: String, state: String, role: String, team: String, off: String): List<Person> {
        val needle = q.trim().lowercase()
        return list.filter { p ->
            (needle.isEmpty() || p.name.lowercase().contains(needle) || p.team.orEmpty().lowercase().contains(needle)) &&
                (state.isEmpty() || p.state == state) && (role.isEmpty() || p.role == role) && (team.isEmpty() || p.team == team) &&
                (off.isEmpty() || if (off == "none") p.weeklyOff.isEmpty() else off.toIntOrNull() in p.weeklyOff)
        }
    }

    fun dutyLine(p: Person): String = buildString {
        append(OpsDomain.roleLabel(p.role))
        append(" · Off: ")
        append(if (p.weeklyOff.isEmpty()) "none" else p.weeklyOff.sorted().joinToString(", ") { OpsDomain.WEEKDAYS[it].take(3) })
        append(" · Shift: ")
        append(if (!p.shiftStart.isNullOrEmpty()) "${p.shiftStart}–${p.shiftEnd.orEmpty()}" else "not fixed")
        if (!p.absentReason.isNullOrEmpty()) append(" · ${p.absentReason}")
    }

    /** web AbsentForm result line. */
    fun absentResult(name: String, toName: String?, followups: Int, leads: Int): String =
        if (toName == null) "$name is absent today. Nothing was handed over."
        else "$name is absent today. $followups follow-up${if (followups == 1) "" else "s"}" +
            (if (leads > 0) " and $leads lead${if (leads == 1) "" else "s"}" else "") + " moved to $toName."
}
