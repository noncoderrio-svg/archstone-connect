package com.archstone.connect.ui.lead

import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.Session
import com.archstone.connect.data.profileFields
import com.archstone.connect.ui.admin.calls.bool
import com.archstone.connect.ui.admin.calls.has
import com.archstone.connect.ui.admin.calls.long
import com.archstone.connect.ui.admin.calls.obj
import com.archstone.connect.ui.admin.calls.str
import com.archstone.connect.ui.callsdash.CallRules
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import java.time.Instant

/**
 * Shared leads (3.2, docs/SHARED-LEADS-SPEC.md section 9): one customer, several callers, one admin view.
 *
 * Only an admin gets these answers for everyone on a lead. A manager gets the people under them, read only. For anyone
 * else the server answers a plain 404, and this app never asks: a caller must not learn that anyone else works a lead,
 * so nothing here may put a word, a count or an error on a caller's screen.
 */
interface SharedLeadsApi {
    @GET("shared-leads/settings") suspend fun settings(): SharedSettingsBox
    @PUT("shared-leads/settings") suspend fun saveSettings(@Body body: SharedSettings): SharedSettingsBox
    @GET("shared-leads/people-options") suspend fun options(@Query("lead_id") leadId: Long? = null): PeopleOptions
    @POST("leads/share") suspend fun share(@Body body: ShareBody): ShareResult

    @GET("leads/{id}/people") suspend fun people(@Path("id") id: Long): PeoplePage
    @POST("leads/{id}/people") suspend fun add(@Path("id") id: Long, @Body body: AddPeopleBody): PeoplePage
    /** One of project_id, main, status ("closed", "active") or work_from (whose open visits and follow-ups they get). */
    @PATCH("leads/{id}/people/{user}") suspend fun change(@Path("id") id: Long, @Path("user") user: Long, @Body body: JsonObject): PeoplePage
    @DELETE("leads/{id}/people/{user}") suspend fun remove(@Path("id") id: Long, @Path("user") user: Long): PeoplePage
    /** Stop everyone: the customer-wide do not contact, or its undo. */
    @POST("leads/{id}/stop") suspend fun stop(@Path("id") id: Long, @Body body: StopBody): PeoplePage
    @GET("leads/{id}/work") suspend fun work(
        @Path("id") id: Long, @Query("person") person: Long? = null, @Query("before") before: Long? = null, @Query("limit") limit: Int = SharedRules.PAGE,
    ): WorkPage
}

/** One [SharedLeadsApi] per API client, sharing the app's signed-in HTTP client. */
object SharedLeads {
    @Volatile private var cached: Pair<ApiClient, SharedLeadsApi>? = null

    fun api(client: ApiClient): SharedLeadsApi {
        cached?.let { (c, a) -> if (c === client) return a }
        val api = Retrofit.Builder()
            .baseUrl(client.serverUrl.resolve("api/")!!)
            .client(client.http)
            .addConverterFactory(CrmJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(SharedLeadsApi::class.java)
        cached = client to api
        return api
    }
}

// ---------- Shapes ----------

@Serializable
data class SharedSettings(
    val enabled: Boolean = false,
    @SerialName("max_people") val maxPeople: Int = 5,
    @SerialName("gap_minutes") val gapMinutes: Int = 60,
    @SerialName("daily_limit") val dailyLimit: Int = 3,
)

@Serializable data class SharedSettingsBox(val settings: SharedSettings = SharedSettings())

@Serializable
data class PeopleOptions(
    @SerialName("max_people") val maxPeople: Int = 5,
    @SerialName("on_duty_count") val onDutyCount: Int = 0,
    val people: List<PersonOption> = emptyList(),
)

@Serializable
data class PersonOption(
    val id: Long = 0,
    val name: String = "",
    val role: String = "",
    @SerialName("on_duty") val onDuty: Boolean = false,
    @SerialName("open_leads") val openLeads: Int = 0,
    val projects: List<ProjectPick> = emptyList(),
    @SerialName("default_project_id") val defaultProjectId: Long? = null,
    @SerialName("on_lead") val onLead: Boolean = false,
)

/** A null project is not sent: the server then picks the person's own project for each lead. */
@Serializable data class PersonPick(@SerialName("user_id") val userId: Long, @SerialName("project_id") val projectId: Long? = null)
@Serializable data class AddPeopleBody(val people: List<PersonPick>)
@Serializable data class StopBody(val on: Boolean, val reason: String = "")

@Serializable
data class ShareBody(
    @SerialName("lead_ids") val leadIds: List<Long>,
    /** "selected" or "on_duty". */
    val to: String,
    val people: List<PersonPick>? = null,
    @SerialName("main_user_id") val mainUserId: Long? = null,
)

@Serializable
data class SkippedLead(@SerialName("lead_id") val leadId: Long = 0, val name: String = "", val reason: String = "")

@Serializable
data class ShareResult(val shared: List<Long> = emptyList(), val people: List<Long> = emptyList(), val skipped: List<SkippedLead> = emptyList())

@Serializable
data class PeoplePage(
    val lead: SharedHead = SharedHead(),
    /** Sent to admins only; false = one owner, made into one card. */
    val shared: Boolean? = null,
    @SerialName("can_edit") val canEdit: Boolean = false,
    @SerialName("sharing_on") val sharingOn: Boolean = false,
    @SerialName("max_people") val maxPeople: Int = 5,
    val safety: SharedSafety? = null,
    val people: List<PersonCard> = emptyList(),
    val earlier: List<EarlierPerson> = emptyList(),
)

@Serializable
data class SharedHead(
    val id: Long = 0,
    val name: String = "",
    val stage: String = "",
    val stopped: Boolean = false,
    @SerialName("main_user_id") val mainUserId: Long? = null,
)

@Serializable
data class SharedSafety(
    @SerialName("gap_minutes") val gapMinutes: Int = 0,
    @SerialName("daily_limit") val dailyLimit: Int = 0,
    @SerialName("calls_today") val callsToday: Int = 0,
    @SerialName("last_call_at") val lastCallAt: String? = null,
    @SerialName("last_caller") val lastCaller: String? = null,
    @SerialName("next_free_at") val nextFreeAt: String? = null,
)

@Serializable
data class NextFollowUp(val id: Long = 0, val type: String = "", @SerialName("due_at") val dueAt: String? = null)

/** What one person wrote down about the customer on their own part. */
@Serializable
data class PersonDetails(
    val notes: String? = null,
    val email: String? = null,
    val configuration: String? = null,
    @SerialName("budget_lakhs") val budgetLakhs: Double? = null,
    @SerialName("preferred_location") val preferredLocation: String? = null,
    val timeline: String? = null,
    val profile: JsonElement? = null,
)

@Serializable
data class PersonCard(
    @SerialName("user_id") val userId: Long = 0,
    val name: String = "",
    val role: String = "",
    val main: Boolean = false,
    /** active | closed */
    val status: String = "active",
    @SerialName("closed_reason") val closedReason: String = "",
    @SerialName("closed_at") val closedAt: String? = null,
    @SerialName("added_at") val addedAt: String? = null,
    val project: ProjectPick? = null,
    val stage: String = "",
    @SerialName("lost_reason") val lostReason: String = "",
    val temperature: String? = null,
    val score: Int? = null,
    val labels: List<String> = emptyList(),
    @SerialName("last_result") val lastResult: String = "",
    @SerialName("first_response_minutes") val firstResponseMinutes: Long? = null,
    val calls: Int = 0,
    val connected: Int = 0,
    @SerialName("talk_seconds") val talkSeconds: Long = 0,
    @SerialName("last_call_at") val lastCallAt: String? = null,
    val recordings: Int = 0,
    val visits: Int = 0,
    @SerialName("next_visit_at") val nextVisitAt: String? = null,
    @SerialName("next_follow_up") val nextFollowUp: NextFollowUp? = null,
    @SerialName("held_until") val heldUntil: String? = null,
    /** Null from an older server. */
    val details: PersonDetails? = null,
) {
    val active get() = status == "active"
}

@Serializable
data class EarlierPerson(
    @SerialName("user_id") val userId: Long = 0,
    val name: String = "",
    val calls: Int = 0,
    @SerialName("talk_seconds") val talkSeconds: Long = 0,
    @SerialName("last_at") val lastAt: String? = null,
)

@Serializable
data class WorkRow(
    val id: Long = 0,
    val type: String = "",
    val title: String = "",
    val body: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("actor_id") val actorId: Long? = null,
    val actor: String? = null,
    @SerialName("for_user_id") val forUserId: Long? = null,
    @SerialName("for") val forName: String? = null,
)

@Serializable data class WorkPage(val rows: List<WorkRow> = emptyList(), val more: Boolean = false)

// ---------- Rules (pure, tested) ----------

object SharedRules {
    const val PAGE = 100
    /** The server takes at most this many leads in one share. */
    const val MAX_LEADS = 200

    /** PART_CLOSED_LABELS of shared/domain.ts. Admin and manager screens only. */
    private val CLOSED = mapOf(
        "do_not_contact" to "Marked do not contact", "wrong_number" to "Wrong number", "booked" to "Closed by a booking",
        "stopped" to "Stopped by an admin", "handed_over" to "Handed over", "admin" to "Closed by an admin",
    )

    fun isAdmin(s: Session) = s.user.role == "admin"

    /** The lead page's admin view of a shared lead: an admin, on a lead the server says is shared (it says so to admins only). */
    fun adminOn(s: Session, x: LeadExtras) = isAdmin(s) && x.lead.shared

    /**
     * Whether to ask for the people page at all. Admins on a shared lead; managers always, because only the server knows
     * whether someone under them is on it (it answers "Not found" when not, and the screen then stays as it is).
     * A telecaller's app never asks.
     */
    fun mayAsk(s: Session, x: LeadExtras) = when {
        s.viewOnly -> false
        isAdmin(s) -> x.lead.shared
        else -> s.isManager
    }

    /** The People tab: shown only with cards from the server. A manager with one card gets none, as on a lead with one owner: the tab itself would be a hint. */
    fun showPeople(s: Session, page: PeoplePage?): Boolean =
        page != null && page.people.isNotEmpty() && (if (isAdmin(s)) page.shared != false else s.isManager && page.people.size > 1)

    /** The leads list as this person may read it: who else is on a lead is kept for an admin and dropped for everyone else. */
    fun listFor(admin: Boolean, leads: List<LeadSummary>): List<LeadSummary> =
        if (admin || leads.none { it.shared || it.people.isNotEmpty() }) leads else leads.map { it.copy(shared = false, people = emptyList()) }

    fun sharedChip(l: LeadSummary): String? = when {
        !l.shared || l.people.isEmpty() -> null
        l.people.size == 1 -> "Shared, 1 person"
        else -> "Shared, ${l.people.size} people"
    }

    // ---------- Cards ----------

    private val TONES = listOf(Tone.Brand, Tone.Violet, Tone.Ok, Tone.Gold, Tone.Accent)
    /** The same colour for a person on their card, their chip and their rows. */
    fun toneOf(people: List<PersonCard>, userId: Long?): Tone =
        people.indexOfFirst { it.userId == userId }.let { if (it < 0) Tone.Slate else TONES[it % TONES.size] }

    fun closedText(p: PersonCard): String? = if (p.active) null else CLOSED[p.closedReason] ?: "Closed"

    fun roleName(role: String) = when (role) {
        "telecaller" -> "Telecaller"; "closing_manager" -> "Closing manager"; "sourcing_manager" -> "Sourcing manager"
        "site_head" -> "Site head"; "admin" -> "Admin"; else -> role.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    /** Talk time as words: "45s", "8m", "1h 5m". */
    fun talk(seconds: Long): String = if (seconds in 1..59) "${seconds}s" else CallRules.talk(seconds.coerceAtLeast(0))

    fun minutes(m: Long): String = when {
        m < 1 -> "under a minute"
        m < 60 -> "$m min"
        m < 1440 -> "${m / 60} h" + if (m % 60 > 0) " ${m % 60} min" else ""
        else -> "${m / 1440} ${if (m / 1440 == 1L) "day" else "days"}"
    }

    fun lastCallLine(p: PersonCard, now: Instant): String =
        CrmTime.parse(p.lastCallAt)?.let { "Last call ${Domain.ago(it, now, Domain.IST)}" + if (p.connected < p.calls) ", ${p.connected} of ${p.calls} connected" else "" } ?: "No calls yet"

    fun followUpLine(p: PersonCard, now: Instant): String =
        p.nextFollowUp?.let { "${it.type}: ${Domain.dueLabel(CrmTime.parse(it.dueAt), now, Domain.IST)}" } ?: "No follow-up set"

    fun followUpLate(p: PersonCard, now: Instant): Boolean = CrmTime.parse(p.nextFollowUp?.dueAt)?.isBefore(now) == true

    /** What they noted, as label and value: only what has a value, so an empty list shows nothing. */
    fun notedRows(d: PersonDetails?): List<Pair<String, String>> {
        if (d == null) return emptyList()
        val buyer = profileFields(d.profile)
        val rows = listOf("Notes" to d.notes, "Email" to d.email, "Configuration" to d.configuration, "Budget" to Domain.lakhs(d.budgetLakhs),
            "Location" to d.preferredLocation, "Timeline" to d.timeline) + LeadRules.BUYER_FIELDS.map { it.label to buyer[it.key] }
        return rows.mapNotNull { (label, value) -> value?.trim()?.takeIf { it.isNotEmpty() }?.let { label to it } }
    }

    /** What the silent limits are doing. For the admin only: a caller is never told. */
    fun safetyLines(s: SharedSafety, now: Instant): List<String> = buildList {
        add("${s.callsToday} ${if (s.callsToday == 1) "call" else "calls"} to this customer today" + if (s.dailyLimit > 0) ", limit ${s.dailyLimit}." else ".")
        val last = CrmTime.parse(s.lastCallAt)
        if (last != null) add("Last call ${Domain.ago(last, now, Domain.IST)}" + (s.lastCaller?.takeIf { it.isNotBlank() }?.let { " by $it" } ?: "") + ".")
        val free = CrmTime.parse(s.nextFreeAt)
        if (free != null && free.isAfter(now)) add("The queue holds this lead back until ${CrmTime.friendly(s.nextFreeAt, Domain.IST)}. Callers are not told.")
    }

    // ---------- Choosing people ----------

    fun search(people: List<PersonOption>, q: String): List<PersonOption> {
        val words = q.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return people.filter { p -> words.all { w -> w in "${p.name} ${roleName(p.role)}".lowercase() } }
    }

    /** What stops the share, in plain words, or null when it can be sent. [free] = places left on the lead. */
    fun pickProblem(count: Int, adding: Boolean, free: Int): String? = when {
        adding && count == 0 -> "Choose at least one person."
        !adding && count < 2 -> "Choose at least two people, or use Assign for one."
        count > free -> if (adding) "Only $free more ${if (free == 1) "person" else "people"} can join this lead." else "At most $free people can work one lead."
        else -> null
    }

    fun shareBody(leadIds: List<Long>, onDuty: Boolean, picks: Map<Long, Long?>, main: Long?): ShareBody =
        if (onDuty) ShareBody(leadIds, "on_duty")
        else ShareBody(leadIds, "selected", pickList(picks), main?.takeIf { it in picks })

    fun pickList(picks: Map<Long, Long?>): List<PersonPick> = picks.map { (user, project) -> PersonPick(user, project) }

    /** After a share: "3 leads shared with 2 people." */
    fun shareSummary(r: ShareResult): String {
        val n = r.shared.size
        val who = "${r.people.size} ${if (r.people.size == 1) "person" else "people"}"
        return if (n == 0) "Nothing was shared." else "$n ${if (n == 1) "lead" else "leads"} shared with $who."
    }

    fun skippedLine(s: SkippedLead) = "${s.name.ifBlank { "Lead ${s.leadId}" }}: ${s.reason}"

    // ---------- One timeline from two lists ----------

    /** A row of the combined timeline: an activity, or a call (with its recording). */
    data class Entry(val key: String, val at: Instant, val work: WorkRow? = null, val call: JsonObject? = null)

    /**
     * Activities and calls come in separate pages. A row is shown only down to the oldest point both lists have reached,
     * so "Show older" never drops a row into the middle of what was already read.
     */
    fun merge(work: List<WorkRow>, workMore: Boolean, calls: List<JsonObject>, callsMore: Boolean): List<Entry> {
        val w = work.mapNotNull { r -> CrmTime.parse(r.createdAt)?.let { Entry("w${r.id}", it, work = r) } }
        val c = calls.mapNotNull { r -> CrmTime.parse(r.str("started_at"))?.let { Entry("c${r.str("key")}", it, call = r) } }
        val floor = listOfNotNull(w.minOfOrNull { it.at }.takeIf { workMore }, c.minOfOrNull { it.at }.takeIf { callsMore }).maxOrNull()
        return (w + c).filter { floor == null || !it.at.isBefore(floor) }.distinctBy { it.key }.sortedByDescending { it.at }
    }

    /** A person's calls only, whatever the server sent (their own rows are matched by the employee on the call). */
    fun callsOf(rows: List<JsonObject>, person: Long?): List<JsonObject> =
        if (person == null) rows else rows.filter { it.obj("employee").long("id") == person }

    /** A quiet refresh re-reads the newest page; rows opened with "Show older" stay below it. */
    fun keepOlderWork(fresh: WorkPage, old: List<WorkRow>): List<WorkRow> {
        val oldest = fresh.rows.minOfOrNull { it.id } ?: return fresh.rows
        return if (!fresh.more) fresh.rows else fresh.rows + old.filter { it.id < oldest }
    }

    fun keepOlderCalls(fresh: List<JsonObject>, more: Boolean, old: List<JsonObject>): List<JsonObject> {
        val oldest = fresh.minOfOrNull { it.str("started_at") } ?: return fresh
        return if (!more) fresh else (fresh + old.filter { it.str("started_at") < oldest }).distinctBy { it.str("key") }
    }

    /** "by Asha", or "by Office admin, for Asha" when someone worked on another person's part. */
    fun byLine(r: WorkRow): String? {
        val actor = r.actor?.takeIf { it.isNotBlank() }
        val forWhom = r.forName?.takeIf { it.isNotBlank() && r.forUserId != null && r.forUserId != r.actorId }
        return when {
            actor != null && forWhom != null -> "by $actor, for $forWhom"
            actor != null -> "by $actor"
            forWhom != null -> "for $forWhom"
            else -> null
        }
    }

    // ---------- Recordings ----------

    /** May this recording be played? The server says so per recording; an older server only says so for the whole list. */
    fun canPlay(recording: JsonObject?, can: JsonObject?): Boolean =
        recording != null && (if (recording.has("can_play")) recording.bool("can_play") else can.bool("listen"))

    // ---------- Changes ----------

    /** Someone whose open work can go to another person. */
    data class WorkOwner(val id: Long, val name: String)

    /** Whose open work can go to [userId]. People who no longer work the lead come first: their visits are the ones that need someone. */
    fun workOwners(page: PeoplePage, userId: Long): List<WorkOwner> {
        val (active, closed) = page.people.partition { it.active }
        return (closed.map { WorkOwner(it.userId, it.name) } + page.earlier.map { WorkOwner(it.userId, it.name) } + active.map { WorkOwner(it.userId, it.name) })
            .distinctBy { it.id }.filter { it.id != userId }
    }

    fun workChange(fromId: Long) = JsonObject(mapOf("work_from" to JsonPrimitive(fromId)))

    fun projectChange(projectId: Long) = JsonObject(mapOf("project_id" to JsonPrimitive(projectId)))
    fun mainChange() = JsonObject(mapOf("main" to JsonPrimitive(true)))
    fun statusChange(open: Boolean) = JsonObject(mapOf("status" to JsonPrimitive(if (open) "active" else "closed")))
}
