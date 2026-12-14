package com.archstone.connect.ui.callsdash

import com.archstone.connect.data.FlexBool
import com.archstone.connect.data.Domain.Tone
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.QueryMap

// server/routes/callMonitor.ts (overview, employees, call list, recordings list), callSync.ts (devices, play, flag)
interface CallsApi {
    @GET("call-monitor/overview") suspend fun overview(@QueryMap q: Map<String, String>): Overview
    @GET("call-monitor/employees") suspend fun employees(@QueryMap q: Map<String, String>): JsonElement
    @GET("phone-calls") suspend fun calls(@QueryMap q: Map<String, String>): JsonElement
    @GET("call-recordings") suspend fun recordings(@QueryMap q: Map<String, String>): Recordings
    @GET("call-devices") suspend fun devices(): Devices
    @POST("call-devices/{id}/disable") suspend fun disable(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): Ok
    @POST("call-devices/{id}/enable") suspend fun enable(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): Ok
    @POST("call-devices/{id}/unlink") suspend fun unlink(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): Ok
    @POST("call-recordings/{id}/flag") suspend fun flag(@Path("id") id: Long, @Body body: FlagBody): Ok
    @DELETE("call-recordings/{id}/flag") suspend fun unflag(@Path("id") id: Long): Ok
}

@Serializable data class Ok(val ok: Boolean = false)
@Serializable data class FlagBody(val reason: String)

@Serializable
data class Cards(
    val total: Int = 0, val incoming: Int = 0, val outgoing: Int = 0, val missed: Int = 0, val rejected: Int = 0, val answered: Int = 0,
    @SerialName("not_answered") val notAnswered: Int = 0, @SerialName("talk_seconds") val talkSeconds: Long = 0,
    @SerialName("recordings_captured") val recordingsCaptured: Int = 0, @SerialName("recordings_uploaded") val recordingsUploaded: Int = 0,
    @SerialName("uploads_pending") val uploadsPending: Int = 0, @SerialName("uploads_failed") val uploadsFailed: Int = 0,
    val unmatched: Int = 0, val ambiguous: Int = 0, @SerialName("employees_no_calls") val employeesNoCalls: Int = 0,
    @SerialName("devices_offline") val devicesOffline: Int = 0, @SerialName("devices_total") val devicesTotal: Int = 0, val flagged: Int = 0,
)

@Serializable data class HourRow(val hour: Int = 0, val incoming: Int = 0, val outgoing: Int = 0, val missed: Int = 0)
@Serializable data class NamedId(val id: Long = 0, val name: String = "")
@Serializable data class OfflinePhone(val id: Long = 0, val name: String = "", @SerialName("user_name") val userName: String = "", @SerialName("last_seen_at") val lastSeenAt: String? = null)
@Serializable data class Conversions(@SerialName("leads_called") val leadsCalled: Int = 0, @SerialName("leads_visited") val leadsVisited: Int = 0, @SerialName("leads_booked") val leadsBooked: Int = 0)
@Serializable data class DailyTargets(val calls: Int? = null, @SerialName("talk_minutes") val talkMinutes: Int? = null)

@Serializable
data class Storage(
    val recordings: Int = 0, val bytes: Long = 0, val parked: Int = 0, @SerialName("parked_bytes") val parkedBytes: Long = 0,
    @SerialName("limit_mb") val limitMb: Long = 0, @SerialName("disk_free_bytes") val diskFreeBytes: Long = 0, @SerialName("retention_days") val retentionDays: Int = 0,
)

@Serializable
data class Overview(
    val cards: Cards = Cards(),
    @SerialName("to_call_back") val toCallBack: Int = 0,
    @SerialName("ai_temperatures") val aiTemperatures: Map<String, Int> = emptyMap(),
    val conversions: Conversions = Conversions(),
    @SerialName("daily_targets") val dailyTargets: DailyTargets = DailyTargets(),
    @SerialName("employees_no_calls") val employeesNoCalls: List<NamedId> = emptyList(),
    @SerialName("devices_offline") val devicesOffline: List<OfflinePhone> = emptyList(),
    @SerialName("by_hour") val byHour: List<HourRow> = emptyList(),
    /** crm_only: only calls started from the CRM are synced (web shows a notice). */
    val scope: String = "",
    @SerialName("unmatched_listed") val unmatchedListed: Int = 0,
    val storage: Storage = Storage(),
)

@Serializable data class Who(val id: Long = 0, val name: String = "")
@Serializable data class Ai(val status: String = "", val summary: String? = null, val qualification: String? = null)

@Serializable
data class RecordingRow(
    val ref: String = "",
    val id: Long = 0,
    val parked: Boolean = false,
    @SerialName("play_url") val playUrl: String = "",
    val lead: Who? = null,
    val employee: Who? = null,
    val device: Who? = null,
    val number: String = "",
    @SerialName("number_masked") val numberMasked: Boolean = false,
    @SerialName("recorded_at") val recordedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Int? = null,
    val size: Long = 0,
    val mime: String? = null,
    val source: String? = null,
    @SerialName("phone_call_id") val phoneCallId: Long? = null,
    val type: String? = null,
    @SerialName("match_status") val matchStatus: String? = null,
    val flagged: Boolean = false,
    @SerialName("flag_reason") val flagReason: String? = null,
    @SerialName("flagged_by_name") val flaggedByName: String? = null,
    val ai: Ai? = null,
    @Serializable(with = FlexBool::class) val simulated: Boolean = false,
)

@Serializable data class Can(val listen: Boolean = false, val download: Boolean = false, val manage: Boolean = false)
@Serializable data class Recordings(val rows: List<RecordingRow> = emptyList(), val total: Int = 0, val page: Int = 1, @SerialName("page_size") val pageSize: Int = 50, val can: Can = Can())

@Serializable
data class Device(
    val id: Long = 0,
    val name: String? = null,
    val manufacturer: String? = null,
    val model: String? = null,
    @SerialName("android_version") val androidVersion: String? = null,
    @SerialName("app_version") val appVersion: String? = null,
    val status: String = "",
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("last_upload_at") val lastUploadAt: String? = null,
    @SerialName("user_name") val userName: String = "",
    @SerialName("user_id") val userId: Long = 0,
    val uploads: Int = 0,
    @Serializable(with = FlexBool::class) val online: Boolean = false,
    @SerialName("battery_percent") val batteryPercent: Int? = null,
    @Serializable(with = FlexBool::class) val charging: Boolean = false,
    val network: String? = null,
    @SerialName("recording_folder") val recordingFolder: String? = null,
    @SerialName("queue_pending") val queuePending: Int = 0,
    @SerialName("queue_failed") val queueFailed: Int = 0,
    @SerialName("last_error") val lastError: String? = null,
    @SerialName("calls_today") val callsToday: Int = 0,
    @SerialName("uploads_today") val uploadsToday: JsonElement? = null,
    @SerialName("health_status") val healthStatus: String = "",
    val troubleshooting: List<String> = emptyList(),
)

@Serializable data class Devices(val devices: List<Device> = emptyList(), @SerialName("storage_bytes") val storageBytes: Long = 0, val recordings: Int = 0)

/** Rules of the web Calls and Recordings section (pages/Calls.tsx and pages/calls). */
object CallRules {
    /** Tabs this person may open, in the web's order: Overview, Calls (the full call list) and Recordings need calls.monitor. */
    fun tabs(monitor: Boolean, manage: Boolean): List<CallTab> = buildList {
        if (monitor) { add(CallTab.Overview); add(CallTab.Calls); add(CallTab.Recordings) }
        if (monitor || manage) add(CallTab.Phones)
    }

    /** The filters of the web Calls tab (pages/calls/CallList.tsx) and their choices. */
    val CALL_FILTERS: List<Triple<String, String, List<Pair<String, String>>>> = listOf(
        Triple("type", "Type", listOf("incoming" to "Incoming", "outgoing" to "Outgoing", "missed" to "Missed", "rejected" to "Rejected")),
        Triple("status", "Answered", listOf("answered" to "Answered", "not_answered" to "Not answered")),
        Triple("recording", "Recording", listOf("with" to "Has a recording", "captured" to "Recorded (incl. still on the phone)", "without" to "No recording", "parked" to "Recording not linked yet", "flagged" to "Flagged")),
        Triple("match", "Lead", listOf("matched" to "On a lead", "unmatched" to "No lead found", "ambiguous" to "More than one lead")),
        Triple("min_duration", "Length", listOf("30" to "30 seconds+", "60" to "1 minute+", "180" to "3 minutes+", "300" to "5 minutes+", "600" to "10 minutes+")),
    )
    const val CALLS_PAGE_SIZE = 25

    /** GET /phone-calls query (web apiQuery with todayDefault, paged). All time sends from=2000-01-01 like the web. */
    fun callsQuery(from: String?, to: String?, filters: Map<String, String>, q: String, page: Int): Map<String, String> = buildMap {
        put("from", from ?: "2000-01-01")
        if (!to.isNullOrBlank()) put("to", to)
        for (k in listOf("employee", "type", "status", "recording", "match", "device", "to_call_back", "min_duration", "dismissed")) filters[k]?.takeIf { it.isNotBlank() }?.let { put(k, it) }
        if (q.isNotBlank()) put("q", q.trim())
        put("page", page.coerceAtLeast(1).toString())
        put("page_size", CALLS_PAGE_SIZE.toString())
    }

    /** web callLabel. */
    fun callLabel(type: String, status: String) = when (type) {
        "missed" -> "Missed"; "rejected" -> "Rejected"; "incoming" -> "Incoming"
        "outgoing" -> if (status == "answered") "Outgoing" else "Outgoing, not answered"
        else -> "Call"
    }

    val MATCH_WORDS = mapOf(
        "crm_call" to "Started from the Call button in the CRM", "exact" to "The number is the lead's main number",
        "merged_number" to "The number belonged to a lead that was merged into this one", "alternate" to "The number is saved on the lead as another number",
        "late" to "Matched later, when the lead was added", "manual" to "Linked by a person",
    )
    val AUDIT_WORDS = mapOf(
        "call.link" to "Linked to a lead", "call.unlink" to "Taken off the lead", "call.dismiss" to "Set aside", "call.restore" to "Brought back", "call.note" to "Note or tags changed",
    )
    val DISMISS_WORDS = mapOf("personal" to "Personal call", "vendor" to "Vendor or supplier", "wrong_number" to "Wrong number", "other" to "Other")

    /** Sorting the calls on this page (web SortHead): who, when, length or employee; tapping again flips, a third tap clears. */
    enum class Sort(val label: String) { Who("Call"), When("When"), Length("Length"), Employee("Employee") }
    fun nextSort(cur: Pair<Sort, Int>?, k: Sort): Pair<Sort, Int>? = when {
        cur?.first != k -> k to 1
        cur.second == 1 -> k to -1
        else -> null
    }

    /** web "Phones health" filters the Overview tiles open: waiting / failed uploads, offline. */
    fun phonesWithHealth(devices: List<Device>, health: String): List<Device> = when (health) {
        "waiting" -> devices.filter { it.queuePending > 0 }
        "failed" -> devices.filter { it.queueFailed > 0 }
        "offline" -> devices.filter { !it.online }
        else -> devices
    }

    /** Listening needs recording.listen; a recording not yet on a lead also needs recording.manage (server rule). */
    fun canPlay(r: RecordingRow, can: Can) = can.listen && (!r.parked || can.manage)

    fun talk(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    /** "1:05" / "12:30" / "1:02:03": a call length or player position. */
    fun clock(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val r = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
    }

    fun typeLabel(type: String?) = when (type) {
        "incoming" -> "Incoming"; "outgoing" -> "Outgoing"; "missed" -> "Missed"; "rejected" -> "Rejected"; else -> ""
    }

    fun healthTone(h: String): Tone = when (h) {
        "FULLY SUPPORTED" -> Tone.Ok
        "PARTIALLY SUPPORTED" -> Tone.Warn
        "DEVICE OFFLINE", "UPLOAD FAILURE", "PERMISSION REQUIRED", "RECORDING UNAVAILABLE" -> Tone.Danger
        else -> Tone.Slate
    }

    fun healthLabel(h: String) = h.lowercase().replaceFirstChar { it.uppercase() }

    fun title(r: RecordingRow) = r.lead?.name ?: if (r.number.isNotBlank()) r.number else "Recording not linked to a lead"

    fun subtitle(r: RecordingRow, when_: String) = listOf(typeLabel(r.type), r.employee?.name.orEmpty(), when_).filter { it.isNotBlank() }.joinToString(" · ")

    fun recordingsQuery(from: String?, to: String?, q: String, flagged: Boolean, page: Int): Map<String, String> = buildMap {
        if (!from.isNullOrBlank()) put("from", from)
        if (!to.isNullOrBlank()) put("to", to)
        if (q.isNotBlank()) put("q", q.trim())
        if (flagged) put("flagged", "1")
        if (page > 1) put("page", page.toString())
        put("page_size", "30")
    }

    val AI_WORDS = linkedMapOf("hot" to "Hot", "warm" to "Warm", "cold" to "Cold", "follow_up_required" to "Follow-up needed", "not_interested" to "Not interested")
}

enum class CallTab(val label: String) { Overview("Overview"), Calls("Calls"), Recordings("Recordings"), Phones("Phones") }
