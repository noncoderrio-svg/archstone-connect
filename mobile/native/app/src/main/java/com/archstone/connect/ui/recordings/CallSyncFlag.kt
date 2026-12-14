package com.archstone.connect.ui.recordings

import com.archstone.callsync.CallSyncAudience
import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.FlexBool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Request

/**
 * The server's `callSync` block in GET /api/auth/me (server/routes/admin.ts callSyncFor): whether call sync and
 * recording upload apply to the signed-in person. Admins (and any owner / super-admin role) get applies = false.
 */
@Serializable
data class CallSyncFlag(
    @Serializable(with = FlexBool::class) val applies: Boolean = true,
    val reason: String = "",
    val scope: String = "",
    @SerialName("recordings_enabled") @Serializable(with = FlexBool::class) val recordingsEnabled: Boolean = true,
    @SerialName("recordings_for_me") @Serializable(with = FlexBool::class) val recordingsForMe: Boolean = true,
    @SerialName("recordings_reason") val recordingsReason: String = "",
    val notice: String = "",
    @SerialName("policy_version") val policyVersion: Int = 0,
)

/** Who sees call-recording set-up. The server flag decides; an older server without it falls back to the role. */
object RecordingsGate {
    /** True when the Call recordings screen, its More entry and its onboarding step are shown. */
    fun visible(role: String?, flag: CallSyncFlag?): Boolean {
        // The role rule holds even if a server ever said otherwise: admins are never tracked.
        if (!CallSyncAudience.appliesTo(role)) return false
        return flag?.applies ?: true
    }

    /** Whether recordings are uploaded for this person (calls may still sync when this is false). */
    fun recordingsOn(flag: CallSyncFlag?, localPolicyOn: Boolean): Boolean = flag?.recordingsForMe ?: localPolicyOn

    /** Reads the `callSync` block out of a GET /api/auth/me body; null when the server does not send it. */
    fun parseMe(body: String): CallSyncFlag? = try {
        CrmJson.parseToJsonElement(body).jsonObject["callSync"]
            ?.takeIf { it is JsonObject }
            ?.let { CrmJson.decodeFromJsonElement(CallSyncFlag.serializer(), it) }
    } catch (_: Exception) {
        null
    }

    /**
     * Asks the CRM for the flag (GET /api/auth/me with the session cookie). Null when offline or signed out: the screen
     * then uses the role rule and the policy call sync kept from its last sync.
     */
    suspend fun load(client: ApiClient): CallSyncFlag? = withContext(Dispatchers.IO) {
        try {
            val url = client.serverUrl.resolve("api/auth/me") ?: return@withContext null
            client.http.newCall(Request.Builder().url(url).get().build()).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.string()?.let(::parseMe)
            }
        } catch (_: Exception) {
            null
        }
    }
}
