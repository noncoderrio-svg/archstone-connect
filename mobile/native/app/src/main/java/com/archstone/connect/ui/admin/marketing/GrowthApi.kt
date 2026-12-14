package com.archstone.connect.ui.admin.marketing

import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.call
import com.archstone.connect.data.errorMessage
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
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * A small JSON client for the admin growth pages (Marketing AI, Broadcasts, Lead routing). It uses the app's signed-in
 * OkHttp client (same cookies, same user agent) and reads answers as plain JSON trees, because these admin pages show
 * many server fields that change often. Errors come back as [ApiError] with the server's own words.
 */
class GrowthApi(private val http: OkHttpClient, private val server: HttpUrl) {
    suspend fun get(path: String): Result<JsonObject> = send("GET", path, null)
    suspend fun post(path: String, body: JsonElement? = null): Result<JsonObject> = send("POST", path, body ?: JsonObject(emptyMap()))
    suspend fun put(path: String, body: JsonElement): Result<JsonObject> = send("PUT", path, body)
    suspend fun delete(path: String): Result<JsonObject> = send("DELETE", path, null)

    fun url(path: String): HttpUrl = server.resolve("api/" + path.removePrefix("/")) ?: throw ApiError(-1, "Bad address.")

    private suspend fun send(method: String, path: String, body: JsonElement?): Result<JsonObject> = call {
        withContext(Dispatchers.IO) {
            val rb = body?.let { CrmJson.encodeToString(JsonElement.serializer(), it).toRequestBody(JSON) }
            val req = Request.Builder().url(url(path)).method(method, rb).header("Accept", "application/json").build()
            http.newCall(req).execute().use { r ->
                val text = r.body?.string()
                if (!r.isSuccessful) throw ApiError(r.code, errorMessage(r.code, text))
                if (text.isNullOrBlank()) JsonObject(emptyMap())
                else when (val el = CrmJson.parseToJsonElement(text)) {
                    is JsonObject -> el
                    else -> JsonObject(mapOf("data" to el))
                }
            }
        }
    }

    companion object { private val JSON = "application/json".toMediaType() }
}

// ---------- Reading JSON trees ----------

fun JsonElement?.field(k: String): JsonElement? = (this as? JsonObject)?.get(k)?.takeUnless { it is JsonNull }
fun JsonElement?.str(k: String): String = strOrNull(k) ?: ""
fun JsonElement?.strOrNull(k: String): String? = (field(k) as? JsonPrimitive)?.contentOrNull
fun JsonElement?.num(k: String): Double? = (field(k) as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
fun JsonElement?.long(k: String): Long = num(k)?.toLong() ?: 0L
fun JsonElement?.int(k: String): Int = num(k)?.toInt() ?: 0
fun JsonElement?.flag(k: String): Boolean = (field(k) as? JsonPrimitive)?.let { p ->
    p.booleanOrNull ?: p.doubleOrNull?.let { it != 0.0 } ?: (p.contentOrNull == "true" || p.contentOrNull == "1")
} ?: false
fun JsonElement?.list(k: String): List<JsonElement> = (field(k) as? JsonArray)?.toList() ?: emptyList()
fun JsonElement?.strings(k: String): List<String> = list(k).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

fun jsonOf(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to toJson(v) })
fun toJson(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to toJson(x) })
    is Iterable<*> -> JsonArray(v.map { toJson(it) })
    else -> JsonPrimitive(v.toString())
}

// ---------- Formats (web lib/format.ts) ----------

object Fmt {
    /** Web `inr()`: whole rupees with Indian grouping ("₹1,23,456"); "—" when there is no value. */
    fun inr(v: Double?): String {
        if (v == null || v.isNaN()) return "—"
        val n = v.roundToLong()
        return (if (n < 0) "-₹" else "₹") + indian(abs(n))
    }

    fun indian(n: Long): String {
        val s = n.toString()
        if (s.length <= 3) return s
        val last3 = s.takeLast(3)
        val rest = s.dropLast(3).reversed().chunked(2).joinToString(",").reversed()
        return "$rest,$last3"
    }

    /** "45%" of a total, "—" when the total is 0 (web Campaigns `pct`). */
    fun pct(part: Number, total: Number): String = if (total.toDouble() == 0.0) "—" else "${Math.round(part.toDouble() / total.toDouble() * 100)}%"

    fun ago(db: String?, now: Instant = Instant.now()): String = Domain.ago(CrmTime.parse(db), now)

    private val DT = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH)
    fun dateTime(db: String?, zone: ZoneId = ZoneId.systemDefault()): String =
        CrmTime.parse(db)?.let { DT.format(it.atZone(zone)).replace("AM", "am").replace("PM", "pm") } ?: "—"

    /** Web Marketing `label()`: "in_meta_paused" → "In Meta, paused", "pending" → "Pending". */
    fun label(s: String): String = when {
        s == "in_meta_paused" -> "In Meta, paused"
        s.isEmpty() -> s
        else -> s.replaceFirstChar { it.uppercase() }.replace('_', ' ')
    }
}
