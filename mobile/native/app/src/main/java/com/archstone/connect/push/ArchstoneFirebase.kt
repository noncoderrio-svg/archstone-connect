package com.archstone.connect.push

import android.content.Context
import com.archstone.connect.data.FirebaseClientConfig
import com.archstone.connect.data.CrmJson
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Starts Firebase from the settings an admin uploaded in the CRM (Settings → Integrations), so the Firebase project can
 * be replaced without rebuilding the app. Same saved settings as app 1.5 (prefs "archstone-firebase", key "config").
 */
object ArchstoneFirebase {
    private const val PREFS = "archstone-firebase"
    private const val CONFIG = "config"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun optionsFrom(json: String): FirebaseOptions? = runCatching {
        val c = CrmJson.decodeFromString(FirebaseClientConfig.serializer(), json)
        if (c.projectId.isEmpty() || c.appId.isEmpty() || c.apiKey.isEmpty()) return null
        FirebaseOptions.Builder()
            .setProjectId(c.projectId)
            .setGcmSenderId(c.senderId)
            .setApplicationId(c.appId)
            .setApiKey(c.apiKey)
            .build()
    }.getOrNull()

    /** Called when the app process starts, before any notification arrives. */
    @Synchronized
    fun start(context: Context) {
        if (FirebaseApp.getApps(context).isNotEmpty()) return
        val options = optionsFrom(prefs(context).getString(CONFIG, "").orEmpty()) ?: return
        runCatching { FirebaseApp.initializeApp(context, options) }
    }

    /** The server's current settings. A change replaces the running Firebase project. */
    @Synchronized
    fun configure(context: Context, config: FirebaseClientConfig) {
        val json = CrmJson.encodeToString(FirebaseClientConfig.serializer(), config)
        val saved = prefs(context).getString(CONFIG, "")
        val options = optionsFrom(json)
        if (options == null || (json == saved && FirebaseApp.getApps(context).isNotEmpty())) return
        prefs(context).edit().putString(CONFIG, json).apply()
        if (FirebaseApp.getApps(context).isNotEmpty()) {
            val current = FirebaseApp.getInstance()
            if (options.projectId == current.options.projectId && options.applicationId == current.options.applicationId) return
            current.delete()
        }
        ArchstoneMessagingService.saveToken(context, "")
        runCatching { FirebaseApp.initializeApp(context, options) }
    }

    /** This phone's push token, waiting up to [timeoutMs] for Firebase (the web waited up to 60 s). */
    suspend fun token(context: Context, timeoutMs: Long = 60_000): String? {
        if (FirebaseApp.getApps(context).isEmpty()) return null
        val token = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<String?> { cont ->
                FirebaseMessaging.getInstance().token
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(null) }
            }
        }
        if (!token.isNullOrEmpty()) ArchstoneMessagingService.saveToken(context, token)
        return token ?: ArchstoneMessagingService.savedToken(context).ifEmpty { null }
    }
}
