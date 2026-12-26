package com.archstone.connect.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import kotlin.coroutines.resume

/**
 * The CRM's change feed (GET /api/events, server-sent events): `event: change`, `data: {"topic":"leads"}`.
 * Screens re-read their data when one of their topics arrives, like the web's `useApi(path, topics)`.
 * After a lost connection the feed sends [ANY] once it is back, so screens catch up on anything they missed.
 */
class LiveEvents(private val client: ApiClient, private val scope: CoroutineScope) {
    private val _topics = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val topics: SharedFlow<String> = _topics.asSharedFlow()

    private var job: Job? = null
    @Volatile private var source: EventSource? = null

    /** Called while the app is on screen and signed in. Safe to call twice. */
    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            var first = true
            while (isActive) {
                val signedOut = listenOnce(onOpen = { if (!first) _topics.tryEmit(ANY); first = false })
                if (signedOut) break
                delay(RETRY_MS)
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        source?.cancel()
        source = null
    }

    /** Test hook and in-app nudges: pretend the server said this topic changed. */
    fun emit(topic: String) { _topics.tryEmit(topic) }

    /** One connection; returns true when the server said we are signed out (no point retrying). */
    private suspend fun listenOnce(onOpen: () -> Unit): Boolean = suspendCancellableCoroutine { cont ->
        val request = Request.Builder().url(client.absolute("/api/events")!!).header("Accept", "text/event-stream").build()
        val listener = object : EventSourceListener() {
            override fun onOpen(eventSource: EventSource, response: Response) = onOpen()
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                if (type == null || type == "change" || type == "message") topicOf(data)?.let { _topics.tryEmit(it) }
            }
            override fun onClosed(eventSource: EventSource) { if (cont.isActive) cont.resume(false) }
            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                if (cont.isActive) cont.resume(response?.code == 401)
            }
        }
        val es = EventSources.createFactory(client.streaming).newEventSource(request, listener)
        source = es
        cont.invokeOnCancellation { es.cancel() }
    }

    companion object {
        const val ANY = "*"
        const val RETRY_MS = 5000L

        fun topicOf(data: String): String? = runCatching {
            CrmJson.parseToJsonElement(data).jsonObject["topic"]?.jsonPrimitive?.content
        }.getOrNull()?.takeIf { it.isNotBlank() && it.length <= 40 }
    }
}

/** The changes a screen cares about (plus the catch-up signal after a reconnect). */
fun Flow<String>.about(vararg topics: String): Flow<String> = filter { it == LiveEvents.ANY || it in topics }
