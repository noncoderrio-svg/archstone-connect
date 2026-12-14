package com.archstone.connect.ui.admin.calls

import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.errorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder

/**
 * The calls admin pages talk to the same JSON routes as the web pages (server/routes/callMonitor.ts, callSync.ts,
 * callDelete.ts, callAi.ts). The answers are read as plain JSON so a field the server adds later never breaks a screen.
 */
class CallsAdminApi(private val client: ApiClient) {
    private val json = "application/json".toMediaType()

    suspend fun get(path: String): JsonObject = send("GET", path, null)
    suspend fun post(path: String, body: JsonElement = JsonObject(emptyMap())): JsonObject = send("POST", path, body.toString().toRequestBody(json))
    suspend fun put(path: String, body: JsonElement): JsonObject = send("PUT", path, body.toString().toRequestBody(json))
    suspend fun patch(path: String, body: JsonElement): JsonObject = send("PATCH", path, body.toString().toRequestBody(json))
    suspend fun delete(path: String): JsonObject = send("DELETE", path, null)

    /** Sends a file as the raw body (web uploadWithProgress: application/octet-stream). */
    suspend fun upload(path: String, body: RequestBody): JsonObject = send("POST", path, body)

    private suspend fun send(method: String, path: String, body: RequestBody?): JsonObject = withContext(Dispatchers.IO) {
        val url = client.absolute("/api/" + path.removePrefix("/")) ?: throw ApiError(-1, "Something went wrong. Please try again.")
        val request = Request.Builder().url(url).method(method, body ?: if (method == "GET" || method == "DELETE") null else ByteArray(0).toRequestBody(json)).build()
        try {
            client.http.newCall(request).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw ApiError(r.code, errorMessage(r.code, text))
                if (text.isBlank()) JsonObject(emptyMap())
                else runCatching { CrmJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            throw e
        } catch (e: IOException) {
            throw ApiError(0, "No internet connection. Check your network and try again.")
        }
    }

    companion object {
        fun q(vararg pairs: Pair<String, String?>): String =
            pairs.filter { !it.second.isNullOrBlank() }.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }
    }
}

/** A failed call in plain words. */
val Throwable.plain: String get() = (this as? ApiError)?.message ?: "Something went wrong. Please try again."

// ---------- Reading JSON without models ----------

fun JsonElement?.o(): JsonObject? = this as? JsonObject
fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject
fun JsonObject?.arr(key: String): List<JsonElement> = (this?.get(key) as? JsonArray).orEmpty()
fun JsonObject?.objs(key: String): List<JsonObject> = arr(key).mapNotNull { it as? JsonObject }
fun JsonObject?.str(key: String): String = (this?.get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull.orEmpty()
fun JsonObject?.strOrNull(key: String): String? = (this?.get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
fun JsonObject?.long(key: String, default: Long = 0): Long = (this?.get(key) as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() } ?: default
fun JsonObject?.longOrNull(key: String): Long? = (this?.get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
fun JsonObject?.int(key: String, default: Int = 0): Int = long(key, default.toLong()).toInt()
fun JsonObject?.has(key: String): Boolean = this?.get(key).let { it != null && it !is JsonNull }

/** SQLite 0/1 or true/false. */
fun JsonObject?.bool(key: String, default: Boolean = false): Boolean {
    val p = this?.get(key) as? JsonPrimitive ?: return default
    if (p is JsonNull) return default
    p.booleanOrNull?.let { return it }
    p.doubleOrNull?.let { return it != 0.0 }
    return p.content == "true" || p.content == "1"
}

fun jsonOf(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to v.toJson() })

fun Any?.toJson(): JsonElement = when (this) {
    null -> JsonNull
    is JsonElement -> this
    is Boolean -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is String -> JsonPrimitive(this)
    is Map<*, *> -> JsonObject(entries.associate { (k, v) -> k.toString() to v.toJson() })
    is Collection<*> -> JsonArray(map { it.toJson() })
    else -> JsonPrimitive(toString())
}

// ---------- Plain rules shared with the web pages (unit-tested) ----------

object CallsAdminRules {
    /** Tabs of the calls admin pages and the permission each needs (web Calls.tsx tab gating). */
    enum class Tab(val label: String) { Queue("Review queue"), Phones("Phones"), Trash("Trash"), Access("Access") }

    fun tabAllowed(tab: Tab, can: (String) -> Boolean): Boolean = when (tab) {
        Tab.Queue -> can("recording.manage")
        Tab.Phones -> can("calls.monitor") || can("recording.manage")
        Tab.Trash -> can("calls.delete")
        Tab.Access -> can("user.manage")
    }

    fun tabs(can: (String) -> Boolean): List<Tab> = Tab.entries.filter { tabAllowed(it, can) }

    /** "12 am", "12 noon", "3 pm", "12 midnight" (web hourLabel). */
    fun hourLabel(h: Int): String = when (h) {
        24 -> "12 midnight"; 0 -> "12 am"; 12 -> "12 noon"
        else -> "${if (h % 12 == 0) 12 else h % 12} ${if (h < 12) "am" else "pm"}"
    }

    fun megabytes(bytes: Long): String =
        if (bytes >= 1073741824L) String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824.0)
        else String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)

    fun fileSize(bytes: Long): String = when {
        bytes >= 1048576L -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024L -> "${bytes / 1024} KB"
        else -> "$bytes bytes"
    }

    fun plural(n: Long, one: String, many: String = "${one}s") = "$n ${if (n == 1L) one else many}"

    /** Number fields of the call settings form with their allowed range (the server checks again). */
    data class Range(val key: String, val label: String, val min: Long, val max: Long)

    fun syncRanges(maxUploadLimit: Long) = listOf(
        Range("max_upload_mb", "Largest recording (MB)", 1, maxUploadLimit.coerceAtLeast(1)),
        Range("sync_interval_minutes", "Check for new calls every (minutes)", 15, 360),
        Range("lookback_days", "Look back for calls (days)", 1, 30),
        Range("min_app_version_code", "Oldest app version allowed (version code)", 0, 100000),
        Range("daily_call_target", "Daily calls target per employee", 0, 500),
        Range("daily_talk_minutes_target", "Daily talk-time target (minutes)", 0, 720),
        Range("retention_days", "Keep call recordings for (days)", 0, 3650),
        Range("offline_minutes", "Show a phone as offline after (minutes)", 30, 1440),
    )

    val aiRanges = listOf(
        Range("max_call_minutes", "Longest call (minutes)", 1, 120),
        Range("max_minutes_per_day", "Most audio a day (minutes)", 1, 100000),
        Range("min_call_seconds", "Shortest call (seconds)", 0, 600),
    )

    /** The first problem with the form, or null. Empty text or a number outside its range is a problem. */
    fun rangeProblem(values: Map<String, String>, ranges: List<Range>): String? {
        for (r in ranges) {
            val n = values[r.key]?.trim()?.toLongOrNull() ?: return "Enter a whole number for \"${r.label}\"."
            if (n < r.min || n > r.max) return "\"${r.label}\" must be from ${r.min} to ${r.max}."
        }
        return null
    }

    /** Sync hours: Until must be later than From on the same day (web: "Must be later than From, on the same day."). */
    fun hoursProblem(limited: Boolean, start: Int, end: Int): String? =
        if (limited && (start !in 0..23 || end !in 1..24 || end <= start)) "\"Until\" must be later than \"From\", on the same day." else null

    /** The lines of the "Please confirm" step before saving the call settings (web CallSyncSettings.ask). */
    fun syncConfirmLines(
        newScope: String, oldScope: String,
        canSwitch: Boolean, recordingsOn: Boolean, wasRecordingsOn: Boolean,
        retentionDays: Long, oldRetentionDays: Long,
    ): List<String> {
        val lines = mutableListOf<String>()
        if (newScope == "all" && oldScope != "all") lines += "Every call on the company phones will be listed in the CRM, and its recording uploaded when the phone makes one. This includes calls that were not started from the CRM. Employees see a notice about this in the phone app."
        if (canSwitch && !recordingsOn && wasRecordingsOn) lines += "Call recordings will no longer be uploaded from the company phones. Calls are still synced and listed. Recordings already in the CRM are kept."
        if (retentionDays > 0 && (oldRetentionDays == 0L || retentionDays < oldRetentionDays)) lines += "Recordings older than $retentionDays ${if (retentionDays == 1L) "day" else "days"} will be deleted in the next nightly clean-up. Deleted recordings cannot be brought back."
        return lines
    }

    /** The confirm step before switching AI analysis to automatic. Empty when no confirm is needed. */
    fun aiConfirmLines(newMode: String, oldMode: String, minutesPerDay: String): List<String> =
        if (newMode == "auto" && oldMode != "auto") listOf(
            "From now on every new call recording filed on a lead is sent to the AI service by itself, up to $minutesPerDay minutes of audio a day.",
            "The AI service charges for this. Check the price pages of Google and Anthropic.",
            "The AI still only suggests. It does not change leads and it sends nothing to customers.",
        ) else emptyList()

    /** "12 recordings, 340 MB" or "3 calls, with 2 recordings, 5.1 MB" (web Delete.tsx wordsFor). */
    fun wordsFor(count: Long, calls: Long, recordings: Long, ai: Long, bytes: Long, sizeText: String, target: String): String {
        val parts = mutableListOf<String>()
        when (target) {
            "recordings" -> parts += plural(count, "recording")
            "calls" -> parts += plural(count, "call")
            else -> parts += "this phone"
        }
        if (target != "recordings" && recordings > 0) parts += (if (target == "phone") "" else "with ") + plural(recordings, "recording")
        if (target == "phone" && calls > 0) parts.add(1, plural(calls, "call"))
        if (ai > 0) parts += plural(ai, "AI result")
        if (bytes > 0) parts += sizeText
        return parts.joinToString(", ")
    }

    /** The phone's name and model, said once (web phoneName). */
    fun phoneName(name: String, manufacturer: String, model: String): String {
        val maker = manufacturer.replaceFirstChar { it.uppercase() }
        val full = listOf(maker, model).filter { it.isNotBlank() }.joinToString(" ")
        val n = name.trim()
        fun same(a: String, b: String) = a.lowercase().replace(Regex("\\s+"), " ") == b.lowercase().replace(Regex("\\s+"), " ")
        if (n.isEmpty() || same(n, full) || same(n, model)) return full.ifEmpty { n.ifEmpty { "Phone" } }
        return if (full.isNotEmpty()) "$n · $full" else n
    }

    /** Phone groups of the "Which phones" filter (web PhonesTab HEALTH). */
    enum class PhoneGroup(val label: String) { InUse("Signed in"), Offline("Offline"), Waiting("Uploads waiting"), Failed("Uploads failed"), Other("Not signed in"), All("All") }

    fun inGroup(g: PhoneGroup, status: String, online: Boolean, pending: Long, failed: Long): Boolean = when (g) {
        PhoneGroup.InUse -> status == "active"
        PhoneGroup.Offline -> status == "active" && !online
        PhoneGroup.Waiting -> status == "active" && pending > 0
        PhoneGroup.Failed -> status == "active" && failed > 0
        PhoneGroup.Other -> status != "active"
        PhoneGroup.All -> true
    }

    /** A version name the server accepts (letters, numbers, dots, dashes, spaces; 1-20). */
    fun versionNameOk(s: String) = s.trim().let { it.length in 1..20 && it.matches(Regex("^[\\w.\\- ]+$")) }
    fun versionCodeOk(s: String, current: Long?) = s.trim().toLongOrNull()?.let { it in 1..100000 && (current == null || it > current) } == true

    /** "Hidden number" for an empty number (web numberText). */
    fun numberText(n: String) = n.ifBlank { "Hidden number" }

    /** web AI_WORDS (pages/calls/shared.tsx): the AI job's status on a call. */
    fun aiWords(status: String) = when (status) {
        "queued" -> "AI waiting"; "transcribing" -> "AI listening"; "analysing" -> "AI reading"; "done" -> "AI summary ready"
        "failed" -> "AI failed"; "skipped" -> "AI skipped"; else -> status
    }

    fun callLabel(type: String, status: String) = when (type) {
        "missed" -> "Missed"; "rejected" -> "Rejected"; "incoming" -> "Incoming"
        "outgoing" -> if (status == "answered") "Outgoing" else "Outgoing, not answered"
        else -> "Call"
    }

    fun callLength(seconds: Long): String = if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${(seconds % 60).toString().padStart(2, '0')}s"

    private val CONTACT = mapOf("partner" to "Channel partner", "staff" to "Staff member", "ignored" to "On the ignore list", "hidden" to "Hidden number")
    fun contactWords(kind: String, label: String) = if (kind.isEmpty()) "" else (CONTACT[kind] ?: kind) + if (label.isNotEmpty()) ": $label" else ""

    val SOURCES = listOf("Website", "Meta Ads", "Google Ads", "WhatsApp", "99acres", "MagicBricks", "Housing.com", "Walk-in", "Referral", "Channel Partner", "Sheet Upload", "Manual")
    val DISMISS_REASONS = listOf("personal" to "Personal call", "vendor" to "Vendor or supplier", "wrong_number" to "Wrong number", "other" to "Other")
    val ROLE_LABELS = mapOf("admin" to "Admin", "site_head" to "Site Head", "sourcing_manager" to "Sourcing Manager", "closing_manager" to "Closing Manager", "payment_followup" to "Payment Follow-up", "telecaller" to "Telecaller")
}
