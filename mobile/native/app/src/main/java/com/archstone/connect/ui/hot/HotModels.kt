package com.archstone.connect.ui.hot

import com.archstone.connect.data.FlexBool
import com.archstone.connect.ui.queue.WorkTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

/** One hot lead on the board (server presentLead + owner, project, next follow-up and why it is in its column). */
@Serializable
data class HotLead(
    val id: Long,
    val name: String = "",
    val phone: String? = null,
    val stage: String = "",
    val score: Int? = null,
    val why: String = "",
    @SerialName("owner_name") val ownerName: String? = null,
    @SerialName("project_name") val projectName: String? = null,
    @SerialName("next_due") val nextDue: String? = null,
    @SerialName("last_activity_at") val lastActivityAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("set_by_person") @Serializable(with = FlexBool::class) val setByPerson: Boolean = false,
    @SerialName("kept_from_earlier") @Serializable(with = FlexBool::class) val keptFromEarlier: Boolean = false,
    @SerialName("phone_masked") @Serializable(with = FlexBool::class) val phoneMasked: Boolean = false,
    @SerialName("do_not_contact") @Serializable(with = FlexBool::class) val doNotContact: Boolean = false,
)

@Serializable
data class HotColumn(val key: String = "", val leads: List<HotLead> = emptyList())

/** GET /api/hot-board?owner=&project= */
@Serializable
data class HotBoard(
    val columns: List<HotColumn> = emptyList(),
    val total: Int = 0,
    @Serializable(with = FlexBool::class) val capped: Boolean = false,
)

/** The board's rules from web HotLeads.tsx, kept apart from the screen so they can be tested. */
object HotRules {
    /** Columns that need someone to act now are marked, so they stand out. */
    val URGENT = setOf("Not called", "At risk")

    /** Column order and colour bar (web TONE: border-t-*). */
    val COLUMNS = listOf("New", "Not called", "Awaiting follow-up", "Visits", "Negotiation", "At risk", "Converted", "Lost")

    fun urgent(key: String) = key in URGENT

    /**
     * Which column opens first on a phone (the web shows them all side by side): the first urgent column with
     * leads, else the first column with leads, else the first column.
     */
    fun firstColumn(board: HotBoard): String? =
        board.columns.firstOrNull { urgent(it.key) && it.leads.isNotEmpty() }?.key
            ?: board.columns.firstOrNull { it.leads.isNotEmpty() }?.key
            ?: board.columns.firstOrNull()?.key

    /** Web: "Follow-up <time>", else "Last activity <ago>", else "Came in <ago>". */
    fun whenLine(l: HotLead, now: Instant): String = when {
        !l.nextDue.isNullOrBlank() -> "Follow-up ${WorkTime.dateTime(l.nextDue)}"
        !l.lastActivityAt.isNullOrBlank() -> "Last activity ${WorkTime.ago(l.lastActivityAt, now)}"
        else -> "Came in ${WorkTime.ago(l.createdAt, now)}"
    }

    /** "12 leads", "1 lead", plus "(the 600 highest scores)" when the server capped the list. */
    fun countLine(board: HotBoard): String =
        "${board.total} lead${if (board.total == 1) "" else "s"}${if (board.capped) " (the 600 highest scores)" else ""}"

    /** Owner and project query, blank values left out like the web's `owner=&project=`. */
    fun query(owner: String, project: String): Map<String, String> = buildMap {
        put("owner", owner)
        put("project", project)
    }
}
