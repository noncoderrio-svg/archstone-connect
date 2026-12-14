@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.security

import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.FlexBool
import com.archstone.connect.data.errorMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.OutputStream

// ---------------------------------------------------------------------------------------------
// Response shapes, read from server/routes/admin.ts, services/{connections,watch,logins,captures}.ts
// and routes/insights.ts. Unknown keys are ignored (CrmJson), so newer servers keep working.
// ---------------------------------------------------------------------------------------------

/** GET /api/settings: only the parts the Integrations tab shows. */
@Serializable
data class SettingsPayload(
    val integrations: List<Integration> = emptyList(),
    val firebase: FirebaseInfo = FirebaseInfo(),
    @SerialName("wa_quality") val waQuality: WaQuality? = null,
    @SerialName("backup_last") val backupLast: String = "",
    @SerialName("backup_download_last") val backupDownloadLast: String = "",
    @SerialName("is_admin") @Serializable(with = FlexBool::class) val isAdmin: Boolean = false,
)

@Serializable
data class WaQuality(val event: String? = null)

/** One connection (services/connections.ts connectionList). `fields` only for an admin. */
@Serializable
data class Integration(
    val key: String = "",
    val name: String = "",
    @Serializable(with = FlexBool::class) val connected: Boolean = false,
    val detail: String? = null,
    val address: String? = null,
    @SerialName("address_label") val addressLabel: String? = null,
    val fields: List<ConnField>? = null,
)

/** A connection field. Secrets come without a value: only whether one is set. */
@Serializable
data class ConnField(
    val key: String = "",
    val label: String = "",
    @Serializable(with = FlexBool::class) val secret: Boolean = false,
    @Serializable(with = FlexBool::class) val generate: Boolean = false,
    val hint: String? = null,
    val placeholder: String? = null,
    val value: String? = null,
    @SerialName("is_set") @Serializable(with = FlexBool::class) val isSet: Boolean = false,
    @Serializable(with = FlexBool::class) val removable: Boolean = false,
    @SerialName("on_server") @Serializable(with = FlexBool::class) val onServer: Boolean = false,
)

@Serializable
data class FirebaseInfo(
    @Serializable(with = FlexBool::class) val connected: Boolean = false,
    val project: String? = null,
    val phones: List<PushPerson> = emptyList(),
    val last: PushSend? = null,
    val quiet: QuietNow = QuietNow(),
    @SerialName("app_connected") @Serializable(with = FlexBool::class) val appConnected: Boolean = false,
    @SerialName("app_project") val appProject: String = "",
) {
    /** The two files come from different Firebase projects: pushes fail until they match. */
    val mismatch get() = connected && appConnected && (project ?: "") != appProject
}

@Serializable
data class PushPerson(val name: String = "", val phones: Int = 0, @SerialName("web_apps") val webApps: Int = 0)

@Serializable
data class PushSend(val at: String = "", val sent: Int = 0, val failed: Int = 0, val error: String? = null)

@Serializable
data class QuietNow(@Serializable(with = FlexBool::class) val now: Boolean = false)

/** GET /api/ai-provider. */
@Serializable
data class AiProvider(
    val choice: String = "auto",
    val using: String? = null,
    @Serializable(with = FlexBool::class) val claude: Boolean = false,
    @Serializable(with = FlexBool::class) val gemini: Boolean = false,
)

/** GET /api/claude-connector. */
@Serializable
data class ClaudeState(
    @Serializable(with = FlexBool::class) val enabled: Boolean = false,
    val address: String = "",
    @Serializable(with = FlexBool::class) val allowed: Boolean = false,
    @SerialName("can_manage") @Serializable(with = FlexBool::class) val canManage: Boolean = false,
    val mine: List<ClaudeConnection> = emptyList(),
    val connections: List<ClaudeConnection>? = null,
)

@Serializable
data class ClaudeConnection(
    val id: Long = 0,
    @SerialName("user_id") val userId: Long = 0,
    @SerialName("user_name") val userName: String = "",
    @SerialName("client_name") val clientName: String = "",
    @SerialName("connected_at") val connectedAt: String = "",
    @SerialName("last_used_at") val lastUsedAt: String? = null,
)

/** GET/PUT /api/security/screen. */
@Serializable
data class ScreenProtection(
    @Serializable(with = FlexBool::class) val block: Boolean = true,
    @Serializable(with = FlexBool::class) val watermark: Boolean = true,
    @Serializable(with = FlexBool::class) val alerts: Boolean = true,
)

/** GET /api/security/captures rows. */
@Serializable
data class CaptureRow(
    val id: Long = 0,
    val at: String = "",
    val name: String = "",
    val role: String = "",
    val kind: String = "screenshot",
    val where: String = "",
    val device: String = "",
    val screen: String = "",
    val ip: String = "",
)

@Serializable
data class Captures(val rows: List<CaptureRow> = emptyList())

/** GET /api/security/logins. */
@Serializable
data class Logins(val rows: List<LoginRow> = emptyList(), val people: List<LoginPerson> = emptyList())

@Serializable
data class LoginRow(
    val id: Long = 0,
    val at: String = "",
    @SerialName("user_id") val userId: Long? = null,
    val name: String = "",
    val role: String = "",
    val result: String = "",
    val kind: String = "",
    val where: String = "",
    val device: String = "",
    val ip: String = "",
    @SerialName("typed_email") val typedEmail: String = "",
) {
    val who get() = name.ifBlank { if (typedEmail.isNotBlank()) "Unknown ($typedEmail)" else "Unknown" }
}

@Serializable
data class LoginPerson(
    val id: Long = 0,
    val name: String = "",
    val role: String = "",
    val status: String = "active",
    @SerialName("last_login") val lastLogin: String? = null,
    @SerialName("last_active") val lastActive: String? = null,
    @SerialName("logins_30d") val logins30d: Int = 0,
    @SerialName("failed_30d") val failed30d: Int = 0,
)

/** GET /api/security/admin-2fa. */
@Serializable
data class AdminTwoFactor(
    @Serializable(with = FlexBool::class) val required: Boolean = true,
    @Serializable(with = FlexBool::class) val demo: Boolean = false,
)

/** GET /api/leads-deleted. */
@Serializable
data class DeletedLeads(val leads: List<DeletedLead> = emptyList())

@Serializable
data class DeletedLead(
    val id: Long = 0,
    val name: String = "",
    val source: String? = null,
    val stage: String? = null,
    @SerialName("deleted_at") val deletedAt: String = "",
)

/** GET /api/audit. */
@Serializable
data class AuditPage(val entries: List<AuditEntry> = emptyList(), val groups: List<String> = emptyList())

@Serializable
data class AuditEntry(
    val id: Long = 0,
    val action: String = "",
    val entity: String? = null,
    @SerialName("entity_id") val entityId: JsonElement? = null,
    val detail: String? = null,
    val actor: String? = null,
    val ip: String? = null,
    @SerialName("created_at") val createdAt: String = "",
) {
    /** entity_id may be a number or text (e.g. 'screen_protection'); blank = none. */
    val entityKey: String? get() = (entityId as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "null" }
}

/** GET /api/security/flags. */
@Serializable
data class FlagList(val rows: List<SecurityFlag> = emptyList(), val counts: FlagCounts = FlagCounts())

@Serializable
data class FlagCounts(val open: Int = 0, val high: Int = 0, val medium: Int = 0, val low: Int = 0, val today: Int = 0)

@Serializable
data class SecurityFlag(
    val id: Long = 0,
    val rule: String = "",
    val severity: String = "low",
    @SerialName("user_id") val userId: Long? = null,
    @SerialName("user_name") val userName: String? = null,
    @SerialName("user_role") val userRole: String? = null,
    val title: String = "",
    val detail: String = "",
    val link: String = "",
    val count: Int = 1,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("last_at") val lastAt: String = "",
    @SerialName("reviewed_at") val reviewedAt: String? = null,
    @SerialName("reviewed_by_name") val reviewedByName: String? = null,
    @SerialName("review_note") val reviewNote: String = "",
)

/** One unusual-activity rule. Which number fields a rule has depends on the rule (services/watch.ts). */
@Serializable
data class WatchRule(
    val on: Boolean = true,
    val limit: Int? = null,
    val minutes: Int? = null,
    val start: Int? = null,
    val end: Int? = null,
)

@Serializable
data class RuleLabel(val title: String = "", val severity: String = "low")

/** GET /api/security/rules. */
@Serializable
data class WatchRules(
    val rules: Map<String, WatchRule> = emptyMap(),
    val labels: Map<String, RuleLabel> = emptyMap(),
    val defaults: Map<String, WatchRule> = emptyMap(),
)

@Serializable private data class ConnectionSave(val values: Map<String, String>, val clear: List<String>)
@Serializable private data class Choice(val choice: String)
@Serializable private data class Enabled(val enabled: Boolean)
@Serializable private data class TwoFactorChange(val required: Boolean, val password: String, val code: String? = null, @SerialName("also_mine") val alsoMine: Boolean? = null)
@Serializable private data class BackupAsk(val password: String, val passphrase: String)
@Serializable private data class Empty(val note: String = "")

/**
 * The admin-security calls. Plain OkHttp on the app's signed-in client (same cookie jar), JSON through [CrmJson].
 * Every error comes back as [ApiError] with the server's own plain words.
 */
class SecurityRepo(private val client: ApiClient) {
    private val jsonType = "application/json".toMediaType()

    private fun url(path: String) = client.serverUrl.resolve("api/" + path.removePrefix("/"))!!

    private suspend fun raw(method: String, path: String, body: RequestBody? = null): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(path)).method(method, body ?: if (method == "GET" || method == "DELETE") null else "{}".toRequestBody(jsonType)).build()
        try {
            client.http.newCall(req).execute().use { res ->
                val text = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw ApiError(res.code, errorMessage(res.code, text))
                text
            }
        } catch (e: IOException) {
            throw ApiError(0, "No internet connection. Check your network and try again.")
        }
    }

    private suspend fun <T> get(path: String, s: KSerializer<T>): T = CrmJson.decodeFromString(s, raw("GET", path).ifBlank { "{}" })
    private suspend fun <B> send(method: String, path: String, s: KSerializer<B>, body: B): String =
        raw(method, path, CrmJson.encodeToString(s, body).toRequestBody(jsonType))

    // Integrations
    suspend fun settings() = get("settings", SettingsPayload.serializer())
    suspend fun saveConnection(key: String, values: Map<String, String>, clear: List<String>) {
        send("PUT", "connections/$key", ConnectionSave.serializer(), ConnectionSave(values, clear))
    }
    suspend fun aiProvider() = get("ai-provider", AiProvider.serializer())
    suspend fun setAiProvider(choice: String) { send("PUT", "ai-provider", Choice.serializer(), Choice(choice)) }
    suspend fun claude() = get("claude-connector", ClaudeState.serializer())
    suspend fun setClaude(enabled: Boolean) { send("PUT", "claude-connector/settings", Enabled.serializer(), Enabled(enabled)) }
    suspend fun revokeClaude(id: Long) { raw("POST", "claude-connector/grants/$id/revoke") }

    /** Uploads a Firebase JSON file as is (the server checks it). [app] = google-services.json, else the service account. */
    suspend fun uploadFirebase(app: Boolean, json: String) {
        raw("POST", if (app) "settings/firebase-app" else "settings/firebase", json.toRequestBody(jsonType))
    }
    suspend fun removeFirebase(app: Boolean) { raw("DELETE", if (app) "settings/firebase-app" else "settings/firebase") }
    suspend fun testPush() { raw("POST", "settings/firebase/test") }

    /** POST /api/settings/backup; streams the encrypted file into [out]. Returns the bytes written. */
    suspend fun downloadBackup(password: String, passphrase: String, out: OutputStream): Long = withContext(Dispatchers.IO) {
        val body = CrmJson.encodeToString(BackupAsk.serializer(), BackupAsk(password, passphrase)).toRequestBody(jsonType)
        val req = Request.Builder().url(url("settings/backup")).post(body).build()
        val long = client.http.newBuilder().readTimeout(10, java.util.concurrent.TimeUnit.MINUTES).build()
        try {
            long.newCall(req).execute().use { res ->
                if (!res.isSuccessful) { val t = res.body?.string(); throw ApiError(res.code, errorMessage(res.code, t)) }
                res.body!!.byteStream().use { it.copyTo(out) }
            }
        } catch (e: IOException) {
            throw ApiError(0, "The download stopped. Check your network and try again.")
        }
    }

    // Security tab
    suspend fun screen() = get("security/screen", ScreenProtection.serializer())
    suspend fun setScreen(s: ScreenProtection) = CrmJson.decodeFromString(ScreenProtection.serializer(), send("PUT", "security/screen", ScreenProtection.serializer(), s))
    suspend fun captures() = get("security/captures", Captures.serializer())
    suspend fun logins(person: Long? = null, kind: String = ""): Logins {
        val q = buildList { if (person != null) add("user=$person"); if (kind.isNotEmpty()) add("kind=$kind") }.joinToString("&")
        return get("security/logins" + if (q.isEmpty()) "" else "?$q", Logins.serializer())
    }
    suspend fun adminTwoFactor() = get("security/admin-2fa", AdminTwoFactor.serializer())
    suspend fun setAdminTwoFactor(required: Boolean, password: String, code: String?, alsoMine: Boolean?) {
        send("PUT", "security/admin-2fa", TwoFactorChange.serializer(), TwoFactorChange(required, password, code?.takeIf { it.isNotBlank() }, alsoMine))
    }

    // Deleted leads
    suspend fun deletedLeads() = get("leads-deleted", DeletedLeads.serializer())
    suspend fun restore(id: Long) { raw("POST", "leads/$id/restore") }

    // Audit log
    suspend fun audit(q: String, actor: Long?, group: String, from: String?, to: String?): AuditPage {
        val b = url("audit").newBuilder()
        if (q.isNotBlank()) b.addQueryParameter("q", q.trim())
        if (actor != null) b.addQueryParameter("actor", actor.toString())
        if (group.isNotBlank()) b.addQueryParameter("group", group)
        if (from != null) b.addQueryParameter("created_from", from)
        if (to != null) b.addQueryParameter("created_to", to)
        val path = b.build().toString().substringAfter("/api/")
        return get(path, AuditPage.serializer())
    }

    // Security alerts
    suspend fun flags(status: String) = get("security/flags?status=$status", FlagList.serializer())
    suspend fun review(id: Long) { send("POST", "security/flags/$id/review", Empty.serializer(), Empty()) }
    suspend fun reviewAll() { raw("POST", "security/flags/review-all") }
    suspend fun rules() = get("security/rules", WatchRules.serializer())
    suspend fun saveRules(rules: Map<String, WatchRule>) {
        val body = buildJsonObject {
            for ((k, r) in rules) put(k, buildJsonObject {
                put("on", r.on)
                r.limit?.let { put("limit", it) }
                r.minutes?.let { put("minutes", it) }
                r.start?.let { put("start", it) }
                r.end?.let { put("end", it) }
            })
        }
        raw("PUT", "security/rules", body.toString().toRequestBody(jsonType))
    }
}
