package com.archstone.connect.voice

import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.VoiceConfig
import com.archstone.connect.data.errorMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The parts of GET /api/ai/voice/config the phase-1 [VoiceConfig] does not read (section E). */
@Serializable
data class VoiceExtras(
    /** "auto" | "gemini" | "browser" (server voiceSettingsSchema). */
    @SerialName("stt_engine") val sttEngine: String = "auto",
    @SerialName("max_clip_seconds") val maxClipSeconds: Int = 30,
    /** The server has a Gemini key, so it can write clips down. */
    @SerialName("gemini_ready") val geminiReady: Boolean = false,
) {
    val setting get() = SttSetting.of(sttEngine)
    val maxClip get() = maxClipSeconds.coerceIn(5, 60)
}

/** What POST /api/ai/voice/transcribe answers. */
@Serializable
data class Transcript(val text: String = "", val language: String = "")

/**
 * The assistant's voice calls that go straight to the server: the voice settings (read once, both views decoded from
 * the same answer) and speech to text. The clip is sent as the raw request body, as the web does; the words come back
 * and are not stored on the phone. Nothing here is logged.
 */
class VoiceServer(private val client: ApiClient) {
    /** Speech to text can take a while (the server allows 45 s). */
    private val http = client.http.newBuilder().readTimeout(60, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS).build()

    suspend fun config(): Pair<VoiceConfig, VoiceExtras> {
        val body = send(Request.Builder().url(url("/api/ai/voice/config")).get().build())
        return CrmJson.decodeFromString(VoiceConfig.serializer(), body) to CrmJson.decodeFromString(VoiceExtras.serializer(), body)
    }

    /** One WAV clip in the person's language; the server may answer in another of the three. Throws [ApiError]. */
    suspend fun transcribe(wav: ByteArray, lang: VoiceLang): Transcript {
        val request = Request.Builder()
            .url(url("/api/ai/voice/transcribe?lang=${VoiceLanguages.serverCode(lang)}"))
            .post(wav.toRequestBody(Wav.MIME.toMediaType()))
            .build()
        return CrmJson.decodeFromString(Transcript.serializer(), send(request))
    }

    private fun url(path: String) = client.absolute(path) ?: throw ApiError(-1, "The CRM address is not set.")

    private suspend fun send(request: Request): String = withContext(Dispatchers.IO) {
        val call = http.newCall(request)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(ApiError(0, "No internet connection. Check your network and try again."))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        val text = runCatching { it.body?.string() }.getOrNull()
                        if (!cont.isActive) return
                        if (it.isSuccessful && text != null) cont.resume(text)
                        else cont.resumeWithException(ApiError(it.code, errorMessage(it.code, text)))
                    }
                }
            })
        }
    }

    companion object {
        /** Plain words for a failed transcription; [fallback] = the phone's own words will be used instead. */
        fun problem(e: ApiError): String = when (e.status) {
            0 -> "No internet — trying on-phone recognition."
            413 -> e.message
            429 -> "Too many voice questions just now. Wait a moment."
            else -> e.message
        }
    }
}
