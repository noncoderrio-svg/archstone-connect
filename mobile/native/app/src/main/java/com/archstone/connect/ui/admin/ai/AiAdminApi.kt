package com.archstone.connect.ui.admin.ai

import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmJson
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
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The AI admin endpoints (server/routes/aiExec.ts and aiAudit.ts) as plain JSON. The settings are kept as the server
 * sends them and sent back whole, so fields this app does not know yet survive a save (the web does the same).
 * Every call returns a [Result]; failures are [ApiError] with the server's own words.
 */
class AiAdminApi(private val client: ApiClient) {
    private val jsonType = "application/json".toMediaType()

    private fun url(path: String) = client.serverUrl.resolve("api/" + path.removePrefix("/"))
        ?: throw ApiError(-1, "Something went wrong. Please try again.")

    suspend fun get(path: String): Result<JsonElement> = call { send(Request.Builder().url(url(path)).get().build()) }
    suspend fun put(path: String, body: JsonElement): Result<JsonElement> = call { send(Request.Builder().url(url(path)).put(body.toString().toRequestBody(jsonType)).build()) }
    suspend fun post(path: String, body: JsonElement = JsonObject(emptyMap())): Result<JsonElement> =
        call { send(Request.Builder().url(url(path)).post(body.toString().toRequestBody(jsonType)).build()) }
    suspend fun delete(path: String): Result<JsonElement> = call { send(Request.Builder().url(url(path)).delete().build()) }

    /** A file download (the CSV export): its text and the server's file name. */
    suspend fun file(path: String): Result<Pair<String, String?>> = call {
        withContext(Dispatchers.IO) {
            client.http.newCall(Request.Builder().url(url(path)).get().build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw ApiError(r.code, if (r.code == 403) ONLY_ADMINS else errorMessage(r.code, text))
                text to fileName(r.header("Content-Disposition"))
            }
        }
    }

    private suspend fun send(req: Request): JsonElement = withContext(Dispatchers.IO) {
        client.http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ApiError(r.code, errorMessage(r.code, text))
            if (text.isBlank()) JsonNull else runCatching { CrmJson.parseToJsonElement(text) }.getOrElse { JsonNull }
        }
    }

    companion object {
        const val ONLY_ADMINS = "Only admins can see this."
        fun fileName(disposition: String?): String? = disposition?.let { Regex("filename=\"(.+?)\"").find(it)?.groupValues?.get(1) }
    }
}

// ---------- Reading loose JSON (SQLite sends booleans as 0/1, numbers sometimes as text) ----------

fun JsonElement?.obj(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())
fun JsonElement?.arr(): List<JsonElement> = (this as? JsonArray)?.toList() ?: emptyList()
fun JsonObject.o(k: String): JsonObject = this[k].obj()
fun JsonObject.a(k: String): List<JsonObject> = this[k].arr().map { it.obj() }
fun JsonObject.has(k: String): Boolean = this[k] != null && this[k] !is JsonNull

fun JsonObject.s(k: String): String? {
    val p = this[k] as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    return p.content
}
fun JsonObject.str(k: String, def: String = ""): String = s(k) ?: def
fun JsonObject.d(k: String): Double? = (this[k] as? JsonPrimitive)?.let { if (it is JsonNull) null else it.doubleOrNull ?: it.content.toDoubleOrNull() }
fun JsonObject.num(k: String, def: Double = 0.0): Double = d(k) ?: def
fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.let { if (it is JsonNull) null else it.longOrNull ?: it.content.toDoubleOrNull()?.toLong() }
fun JsonObject.int(k: String, def: Int = 0): Int = long(k)?.toInt() ?: def
fun JsonObject.bool(k: String, def: Boolean = false): Boolean {
    val p = this[k] as? JsonPrimitive ?: return def
    if (p is JsonNull) return def
    p.booleanOrNull?.let { return it }
    p.doubleOrNull?.let { return it != 0.0 }
    return p.content.equals("true", true) || p.content == "1"
}
fun JsonObject.strings(k: String): List<String> = this[k].arr().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content }

/** A copy with one field changed. */
fun JsonObject.with(k: String, v: JsonElement): JsonObject = JsonObject(this + (k to v))
fun JsonObject.with(k: String, v: String): JsonObject = with(k, JsonPrimitive(v))
fun JsonObject.with(k: String, v: Number): JsonObject = with(k, JsonPrimitive(v))
fun JsonObject.with(k: String, v: Boolean): JsonObject = with(k, JsonPrimitive(v))
fun JsonObject.without(k: String): JsonObject = JsonObject(this - k)
fun jsonStrings(list: List<String>): JsonArray = JsonArray(list.map { JsonPrimitive(it) })
fun jsonOf(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(mapOf(*pairs))

/** A whole number stays a whole number in JSON (the server checks integers with z.number().int()). */
fun jnum(v: Double): JsonPrimitive = if (v == Math.floor(v) && !v.isInfinite() && kotlin.math.abs(v) < 1e15) JsonPrimitive(v.toLong()) else JsonPrimitive(v)
