package com.archstone.connect.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// Shapes for the native work screens (lead detail, follow-ups, calling session, presence). See the 2.0 API map §3.

@Serializable
data class Brief(val items: List<String> = emptyList(), val links: List<String?> = emptyList())

@Serializable
data class LeadFull(
    val id: Long = 0,
    val name: String = "",
    val phone: String? = null,
    val email: String? = null,
    val source: String? = null,
    val stage: String = "",
    @SerialName("project_id") val projectId: Long? = null,
    val configuration: String? = null,
    @SerialName("budget_lakhs") val budgetLakhs: Double? = null,
    @SerialName("preferred_location") val preferredLocation: String? = null,
    val timeline: String? = null,
    @SerialName("owner_id") val ownerId: Long? = null,
    val score: Int? = null,
    val temperature: String? = null,
    @SerialName("score_reason") val scoreReason: String? = null,
    val labels: List<String> = emptyList(),
    val notes: String? = null,
    @SerialName("lost_reason") val lostReason: String? = null,
    @SerialName("utm_campaign") val utmCampaign: String? = null,
    @SerialName("do_not_contact") @Serializable(with = FlexBool::class) val doNotContact: Boolean = false,
    @SerialName("wa_opted_out_at") val waOptedOutAt: String? = null,
    @SerialName("unread_count") val unreadCount: Int = 0,
    @SerialName("last_activity_at") val lastActivityAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_disposition") val lastDisposition: String? = null,
    @SerialName("form_name") val formName: String? = null,
    val adset: String? = null,
    val ad: String? = null,
    val language: String? = null,
    /** A JSON string of buyer details (occupation, purpose, funding...), or already an object on newer servers. */
    val profile: JsonElement? = null,
    @SerialName("owner_name") val ownerName: String? = null,
    @SerialName("presales_name") val presalesName: String? = null,
    @SerialName("partner_name") val partnerName: String? = null,
    @SerialName("phone_masked") @Serializable(with = FlexBool::class) val phoneMasked: Boolean = false,
)

@Serializable
data class ProjectInfo(
    val id: Long = 0,
    val name: String = "",
    val location: String? = null,
    @SerialName("call_script") val callScript: String? = null,
    val objections: String? = null,
)

@Serializable
data class LeadCall(
    val id: Long = 0,
    val status: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Int? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val caller: String? = null,
    @SerialName("has_recording") @Serializable(with = FlexBool::class) val hasRecording: Boolean = false,
)

@Serializable
data class TimelineItem(
    val id: Long = 0,
    val type: String = "",
    val title: String = "",
    val body: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val actor: String? = null,
)

@Serializable
data class LeadTask(
    val id: Long = 0,
    val type: String = "",
    @SerialName("due_at") val dueAt: String? = null,
    val notes: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
    @SerialName("owner_name") val ownerName: String? = null,
)

@Serializable
data class LeadVisit(
    val id: Long = 0,
    @SerialName("scheduled_at") val scheduledAt: String? = null,
    val status: String? = null,
    @SerialName("project_name") val projectName: String? = null,
)

@Serializable
data class DuplicateLead(
    val id: Long = 0,
    val name: String = "",
    val phone: String? = null,
    val stage: String? = null,
    @SerialName("owner_name") val ownerName: String? = null,
)

@Serializable
data class LeadDetail(
    val lead: LeadFull = LeadFull(),
    val flags: LeadFlags = LeadFlags(),
    val duplicates: List<DuplicateLead> = emptyList(),
    val live: List<LiveViewer> = emptyList(),
    val project: ProjectInfo? = null,
    val calls: List<LeadCall> = emptyList(),
    val protection: String? = null,
    val timeline: List<TimelineItem> = emptyList(),
    val tasks: List<LeadTask> = emptyList(),
    val visits: List<LeadVisit> = emptyList(),
)

@Serializable
data class LabelsBody(
    val labels: List<String>,
    /** Whose part of a shared lead this changes (an admin chooses). Null is not sent, so other leads get today's body. */
    @SerialName("person_id") val personId: Long? = null,
)

@Serializable
data class NextAction(val action: String = "", val reason: String = "")

@Serializable
data class RecentCaller(val id: Long = 0, val name: String = "", val role: String? = null, val at: String? = null, val ago: String? = null)

@Serializable
data class RecentCallers(
    val warning: String? = null,
    val recent: List<RecentCaller> = emptyList(),
    val live: List<LiveViewer> = emptyList(),
    @SerialName("owner_name") val ownerName: String? = null,
)

@Serializable
data class PresenceBody(val mode: String)

@Serializable
data class PresenceResponse(val live: List<LiveViewer> = emptyList())

@Serializable
data class LeadsLive(val live: Map<String, List<LiveViewer>> = emptyMap())

@Serializable
data class CallAnywayBody(val dialer: Boolean)

@Serializable
data class NoteBody(val body: String, @SerialName("person_id") val personId: Long? = null)

@Serializable
data class StageBody(
    val stage: String,
    @SerialName("lost_reason") val lostReason: String? = null,
    @SerialName("person_id") val personId: Long? = null,
)

/**
 * The server wants the key even to clear it (`temperature: z.enum(...).nullable()` rejects a missing key), and
 * CrmJson drops nulls, so this body always writes `"temperature": null` itself.
 */
@Serializable(with = TemperatureBodySerializer::class)
data class TemperatureBody(val temperature: String?, val personId: Long? = null)

object TemperatureBodySerializer : kotlinx.serialization.KSerializer<TemperatureBody> {
    override val descriptor = kotlinx.serialization.json.JsonObject.serializer().descriptor
    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: TemperatureBody) {
        val obj = kotlinx.serialization.json.buildJsonObject {
            put("temperature", value.temperature?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
            value.personId?.let { put("person_id", kotlinx.serialization.json.JsonPrimitive(it)) }
        }
        (encoder as kotlinx.serialization.json.JsonEncoder).encodeJsonElement(obj)
    }
    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): TemperatureBody {
        val obj = (decoder as kotlinx.serialization.json.JsonDecoder).decodeJsonElement() as kotlinx.serialization.json.JsonObject
        val t = obj["temperature"]
        return TemperatureBody(if (t is kotlinx.serialization.json.JsonPrimitive && t !is kotlinx.serialization.json.JsonNull) t.content else null)
    }
}

@Serializable
data class TaskBody(
    val type: String,
    @SerialName("due_at") val dueAt: String,
    val notes: String? = null,
    @SerialName("person_id") val personId: Long? = null,
)

@Serializable
data class CallResultBody(
    val disposition: String,
    val notes: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Int? = null,
)

@Serializable
data class SnoozeBody(val minutes: Int? = null, @SerialName("due_at") val dueAt: String? = null)

@Serializable
data class SnoozeResponse(val ok: Boolean = false, @SerialName("due_at") val dueAt: String? = null)

@Serializable
data class FollowupTask(
    val id: Long = 0,
    @SerialName("lead_id") val leadId: Long? = null,
    val type: String = "",
    @SerialName("due_at") val dueAt: String? = null,
    val notes: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
    @SerialName("lead_name") val leadName: String? = null,
    val phone: String? = null,
    val temperature: String? = null,
    @SerialName("project_name") val projectName: String? = null,
    @SerialName("owner_name") val ownerName: String? = null,
    @Serializable(with = FlexBool::class) val masked: Boolean = false,
)

@Serializable
data class FollowupCounts(val overdue: Int = 0, val today: Int = 0, val upcoming: Int = 0)

@Serializable
data class FollowupsResponse(
    val tasks: List<FollowupTask> = emptyList(),
    val counts: FollowupCounts = FollowupCounts(),
    val types: List<String> = emptyList(),
)

@Serializable
data class DialerList(
    val id: Long = 0,
    val name: String = "",
    val kind: String? = null,
    @Serializable(with = FlexBool::class) val paused: Boolean = false,
    @SerialName("project_name") val projectName: String? = null,
    val waiting: Int = 0,
    val total: Int = 0,
)

@Serializable
data class DialerLists(val lists: List<DialerList> = emptyList())

@Serializable
data class LastTouch(val title: String = "", val body: String? = null, @SerialName("created_at") val createdAt: String? = null)

@Serializable
data class DialerNext(
    val lead: LeadFull? = null,
    val project: ProjectInfo? = null,
    val last: LastTouch? = null,
    @Serializable(with = FlexBool::class) val pending: Boolean = false,
    val remaining: Int = 0,
    @SerialName("calls_today") val callsToday: Int = 0,
    val why: String? = null,
)

@Serializable
data class DirectoryLabel(val name: String = "", val color: String = "slate")

@Serializable
data class DirectoryUser(val id: Long = 0, val name: String = "", val role: String = "")

@Serializable
data class Directory(
    val users: List<DirectoryUser> = emptyList(),
    val customStages: List<String> = emptyList(),
    val labels: List<DirectoryLabel> = emptyList(),
)

/** `lead.profile` is stored as a JSON string; newer servers may send an object. Returns the filled-in fields. */
fun profileFields(profile: JsonElement?): Map<String, String> {
    val obj = when (profile) {
        null, is kotlinx.serialization.json.JsonNull -> return emptyMap()
        is kotlinx.serialization.json.JsonObject -> profile
        is kotlinx.serialization.json.JsonPrimitive ->
            runCatching { CrmJson.parseToJsonElement(profile.content) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return emptyMap()
        else -> return emptyMap()
    }
    return obj.mapNotNull { (k, v) ->
        val text = when (v) {
            is kotlinx.serialization.json.JsonPrimitive -> v.content.takeIf { !v.isString || it.isNotBlank() }?.takeIf { it != "null" }
            is kotlinx.serialization.json.JsonArray -> v.joinToString(", ") { (it as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty() }.ifBlank { null }
            else -> null
        }
        text?.let { k to it }
    }.toMap()
}
