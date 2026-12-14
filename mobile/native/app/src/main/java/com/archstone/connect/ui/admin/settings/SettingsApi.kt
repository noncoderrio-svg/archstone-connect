package com.archstone.connect.ui.admin.settings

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
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import java.io.IOException
import java.io.InputStream

/**
 * The Settings screens talk to the same JSON routes as the web Settings page (server/routes/admin.ts, workplace.ts,
 * mobileApp.ts, scoring.ts, sounds.ts, crm.ts /labels, account.ts /account/pins/reset-all). The settings shapes change
 * often and are edited as whole objects, so they are kept as [JsonObject]s and sent back with only the edited keys
 * changed: a field this app does not know yet is never dropped.
 */
class SettingsApi(private val client: ApiClient) {
    private val json = "application/json".toMediaType()

    private fun apiUrl(path: String) = client.serverUrl.resolve("api/" + path.removePrefix("/"))
        ?: throw ApiError(-1, "Something went wrong. Please try again.")

    /** A page outside /api, e.g. /app/download, as a full address. */
    fun absolute(path: String): String = client.absolute(path) ?: client.serverUrl.toString()

    private suspend fun send(request: Request): String = withContext(Dispatchers.IO) {
        try {
            client.http.newCall(request).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw ApiError(r.code, errorMessage(r.code, body))
                body
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            throw e
        } catch (e: IOException) {
            throw ApiError(0, "No internet connection. Check your network and try again.")
        }
    }

    private fun parse(text: String): JsonObject =
        if (text.isBlank()) JsonObject(emptyMap()) else runCatching { CrmJson.parseToJsonElement(text).jsonObject }.getOrElse { JsonObject(emptyMap()) }

    suspend fun get(path: String): JsonObject = parse(send(Request.Builder().url(apiUrl(path)).get().build()))

    suspend fun put(path: String, body: JsonElement): JsonObject =
        parse(send(Request.Builder().url(apiUrl(path)).put(body.toString().toRequestBody(json)).build()))

    suspend fun post(path: String, body: JsonElement = JsonObject(emptyMap())): JsonObject =
        parse(send(Request.Builder().url(apiUrl(path)).post(body.toString().toRequestBody(json)).build()))

    suspend fun delete(path: String): JsonObject = parse(send(Request.Builder().url(apiUrl(path)).delete().build()))

    /** Raw bytes of a signed-in file, e.g. /sounds/files/3, or of a public page when [public] (e.g. /app/qr.svg). */
    suspend fun bytes(path: String, public: Boolean = false): ByteArray = withContext(Dispatchers.IO) {
        val url = if (public) absolute(path) else apiUrl(path).toString()
        try {
            client.http.newCall(Request.Builder().url(url).get().build()).execute().use { r ->
                if (!r.isSuccessful) throw ApiError(r.code, errorMessage(r.code, r.body?.string()))
                r.body?.bytes() ?: ByteArray(0)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            throw e
        } catch (e: IOException) {
            throw ApiError(0, "No internet connection. Check your network and try again.")
        }
    }

    /**
     * Sends a file as the raw request body (as the web's uploadWithProgress does: application/octet-stream), reporting
     * 0..100. The server checks the file again; its answer is returned only when it accepted it.
     */
    suspend fun upload(path: String, length: Long, open: () -> InputStream, onProgress: (Int) -> Unit): JsonObject {
        val body = object : RequestBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = length
            override fun writeTo(sink: BufferedSink) {
                open().source().use { src ->
                    var sent = 0L
                    val buf = okio.Buffer()
                    while (true) {
                        val n = src.read(buf, 64 * 1024)
                        if (n == -1L) break
                        sink.write(buf, n)
                        sent += n
                        if (length > 0) onProgress(((sent * 100) / length).toInt().coerceIn(0, 100))
                    }
                }
            }
        }
        return parse(send(Request.Builder().url(apiUrl(path)).post(body).build()))
    }
}

// ---------- Small JSON helpers for the settings objects ----------

internal fun JsonObject.with(key: String, value: JsonElement): JsonObject = JsonObject(this + (key to value))
internal fun JsonObject.with(key: String, value: Number?): JsonObject = with(key, if (value == null) JsonNull else JsonPrimitive(value))
internal fun JsonObject.with(key: String, value: Boolean): JsonObject = with(key, JsonPrimitive(value))
internal fun JsonObject.with(key: String, value: String?): JsonObject = with(key, if (value == null) JsonNull else JsonPrimitive(value))
internal fun JsonObject.without(key: String): JsonObject = JsonObject(this - key)

internal fun JsonElement?.prim(): JsonPrimitive? = this as? JsonPrimitive
internal fun JsonObject.str(key: String): String = this[key].prim()?.takeIf { it !is JsonNull }?.content.orEmpty()
internal fun JsonObject.long(key: String): Long? = this[key].prim()?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
internal fun JsonObject.int(key: String, default: Int = 0): Int = long(key)?.toInt() ?: default
internal fun JsonObject.double(key: String): Double? = this[key].prim()?.doubleOrNull
/** SQLite sends 0/1, newer code true/false. */
internal fun JsonObject.flag(key: String): Boolean {
    val p = this[key].prim() ?: return false
    if (p is JsonNull) return false
    p.booleanOrNull?.let { return it }
    p.doubleOrNull?.let { return it != 0.0 }
    return p.content == "true" || p.content == "1"
}
internal fun JsonObject.obj(key: String): JsonObject = this[key] as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.arr(key: String): JsonArray = this[key] as? JsonArray ?: JsonArray(emptyList())
internal fun JsonObject.objects(key: String): List<JsonObject> = arr(key).mapNotNull { it as? JsonObject }
internal fun JsonObject.strings(key: String): List<String> = arr(key).mapNotNull { it.prim()?.takeIf { p -> p !is JsonNull }?.content }
internal fun JsonObject.longs(key: String): List<Long> = arr(key).mapNotNull { it.prim()?.longOrNull }
internal fun strArray(list: List<String>) = JsonArray(list.map { JsonPrimitive(it) })
internal fun longArray(list: List<Long>) = JsonArray(list.map { JsonPrimitive(it) })
