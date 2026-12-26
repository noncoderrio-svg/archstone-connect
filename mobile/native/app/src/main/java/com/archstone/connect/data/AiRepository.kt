package com.archstone.connect.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** One server-sent event. */
data class SseEvent(val event: String, val data: String)

/** Splits what has arrived so far into whole events; `rest` is an unfinished event to keep (web assistantLogic.ts parseSse). */
object Sse {
    fun parse(buffer: String): Pair<List<SseEvent>, String> {
        val events = mutableListOf<SseEvent>()
        val text = buffer.replace("\r\n", "\n").replace('\r', '\n')
        val blocks = text.split("\n\n")
        val rest = blocks.last()
        for (block in blocks.dropLast(1)) {
            var event = "message"
            val data = mutableListOf<String>()
            for (line in block.split("\n")) {
                if (line.isEmpty() || line.startsWith(":")) continue
                val colon = line.indexOf(':')
                val field = if (colon < 0) line else line.substring(0, colon)
                val value = if (colon < 0) "" else line.substring(colon + 1).removePrefix(" ")
                if (field == "event") event = value else if (field == "data") data.add(value)
            }
            if (data.isNotEmpty() || event != "message") events.add(SseEvent(event, data.joinToString("\n")))
        }
        return events to rest
    }
}

/**
 * The AI assistant's server calls. A question goes to POST /api/ai/converse/stream (Release G), so the screen can show
 * each look-up as it starts; the final `done` event carries exactly what POST /api/ai/converse returns. When the stream
 * cannot be used (an older server, a proxy that breaks it) the plain JSON route answers instead. Once the server has
 * started an event stream it is already answering, so a dropped stream is an error and the question is NEVER asked twice
 * (port of web/src/lib/aiStream.ts).
 */
class AiRepository(private val client: ApiClient) {
    /** Server pings every 15 s; a long answer may take a while between steps. */
    private val streamClient: OkHttpClient = client.http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()

    suspend fun voiceConfig(): VoiceConfig = client.api.voiceConfig()

    suspend fun converse(body: ConverseRequest, onStep: (String) -> Unit): ConverseResult = try {
        readStream(body, onStep)
    } catch (e: NoStream) {
        coroutineContext.ensureActive()
        try { client.api.converse(body) } catch (t: Throwable) { throw t.toApiError() }
    }

    suspend fun confirm(card: CardView, body: DecideBody): CardResponse = client.api.confirmAction(card.id, body)
    suspend fun cancel(card: CardView, via: String): CardResponse = client.api.cancelAction(card.id, DecideBody(key = card.key, via = via))
    suspend fun card(id: Long): CardResponse = client.api.aiAction(id)

    private class NoStream : Exception()

    private suspend fun readStream(body: ConverseRequest, onStep: (String) -> Unit): ConverseResult = withContext(Dispatchers.IO) {
        val json = CrmJson.encodeToString(ConverseRequest.serializer(), body)
        val request = Request.Builder()
            .url(client.absolute("/api/ai/converse/stream")!!)
            .header("Accept", "text/event-stream")
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()
        val call = streamClient.newCall(request)
        // Leaving the screen (or Stop) cancels the coroutine, which closes the connection; the server then stops too.
        val handle = coroutineContext.job.invokeOnCompletion { call.cancel() }
        try {
            val response = try { call.execute() } catch (e: IOException) {
                ensureActive()
                throw NoStream()
            }
            response.use { res ->
                val type = res.header("Content-Type").orEmpty()
                if (!res.isSuccessful) {
                    if (res.code in NO_STREAM && !type.contains("json")) throw NoStream()
                    val text = runCatching { res.body?.string() }.getOrNull()
                    ensureActive()
                    val error = text?.let { runCatching { CrmJson.decodeFromString(ErrorBody.serializer(), it).error }.getOrNull() }
                    if (error == null && res.code in NO_STREAM) throw NoStream()
                    throw ApiError(res.code, error?.takeIf { it.isNotBlank() } ?: errorMessage(res.code, null))
                }
                val source = res.body?.source()
                if (!type.contains("text/event-stream") || source == null) {
                    // Not a stream (e.g. a proxy answered): use the JSON answer if it is one, else ask the JSON route.
                    if (type.contains("json")) {
                        val text = runCatching { res.body?.string() }.getOrNull()
                        val parsed = text?.let { runCatching { CrmJson.decodeFromString(ConverseResult.serializer(), it) }.getOrNull() }
                        if (parsed?.conversationId != null) return@withContext parsed
                    }
                    throw NoStream()
                }
                var buffer = ""
                while (true) {
                    val line = try { source.readUtf8Line() } catch (e: IOException) {
                        ensureActive()
                        throw ApiError(503, DROPPED)
                    }
                    ensureActive()
                    buffer += if (line == null) "\n\n" else line + "\n"
                    val (events, rest) = Sse.parse(buffer)
                    buffer = rest
                    for (ev in events) handle(ev, onStep)?.let { return@withContext it }
                    if (line == null) break
                }
                throw ApiError(503, DROPPED)
            }
        } finally {
            handle.dispose()
        }
    }

    companion object {
        /** Statuses that mean "no stream here", not "your question was refused". */
        val NO_STREAM = setOf(404, 405, 501, 502, 503, 504)
        const val DROPPED = "The connection dropped before the answer came. Please ask again."
        private const val DEFAULT_ERROR = "Something went wrong. Please try again."

        /** One event: a step label goes to [onStep]; `done` is the answer; `error` throws the server's own words. */
        fun handle(ev: SseEvent, onStep: (String) -> Unit): ConverseResult? {
            val data = if (ev.data.isEmpty()) null else runCatching { CrmJson.parseToJsonElement(ev.data) as? JsonObject }.getOrNull()
            when (ev.event) {
                "step" -> data?.get("label")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(onStep)
                "done" -> {
                    if (data == null) throw ApiError(500, "The answer could not be read. Please ask again.")
                    return runCatching { CrmJson.decodeFromJsonElement(ConverseResult.serializer(), data) }
                        .getOrElse { throw ApiError(500, "The answer could not be read. Please ask again.") }
                }
                "error" -> {
                    val status = runCatching { data?.get("status")?.jsonPrimitive?.intOrNull }.getOrNull()?.takeIf { it != 0 } ?: 500
                    val message = runCatching { data?.get("error")?.jsonPrimitive?.contentOrNull }.getOrNull()?.takeIf { it.isNotBlank() } ?: DEFAULT_ERROR
                    throw ApiError(status, message)
                }
            }
            return null
        }
    }
}
