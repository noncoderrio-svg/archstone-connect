package com.archstone.connect

import android.app.Application
import android.content.Context
import android.os.Build
import android.webkit.CookieManager
import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.AppPrefs
import com.archstone.connect.data.AuthRepository
import com.archstone.connect.data.KeystoreSealer
import com.archstone.connect.data.PersistentCookieJar
import com.archstone.connect.data.PrefsSecretStorage
import com.archstone.connect.data.call
import com.archstone.connect.data.DeviceToken
import com.archstone.connect.data.Directory
import com.archstone.connect.data.LiveEvents
import com.archstone.connect.push.ArchstoneFirebase
import com.archstone.connect.push.ArchstoneMessagingService
import com.archstone.connect.alerts.AlertChannels
import com.archstone.connect.alerts.FollowUpSync
import com.archstone.connect.perm.FeaturePermissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Whether the app is on screen. */
object AppVisibility {
    @Volatile var visible = false
}

class ArchstoneApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        // Firebase must be ready before a notification wakes the app.
        ArchstoneFirebase.start(this)
        ArchstoneMessagingService.createChannels(this)
        // Strong alerts: the "New lead — urgent" / "Follow-up due" channels, made before any push can arrive.
        runCatching { AlertChannels.ensure(this) }
        // Feature lines on "Allow Archstone to work fully" and App permissions (alerts; recordings and voice use core lines).
        FeaturePermissions.register()
        graph = AppGraph(this)
    }
}

/** The app's few long-lived objects. */
/** [server] is the CRM address; the screenshot tests point it at a local fake server. */
class AppGraph(private val context: Context, server: String = BuildConfig.CRM_SERVER) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val prefs = AppPrefs(context)
    val cookies = PersistentCookieJar(PrefsSecretStorage(context), KeystoreSealer())
    val client = ApiClient(server, cookies, "ArchstoneConnect/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})")
    val auth = AuthRepository(
        client,
        // Signed out: no follow-up alarms ring for someone who has left this phone.
        // Snoozed and settling alerts, and alert notifications with customer names, go too.
        onSignedOut = {
            clearLegacyCookies(); live.stop(); directoryCache = null
            runCatching { com.archstone.connect.callerid.CallerPrefs.clearCache(context) }
            android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { com.archstone.connect.callerid.CallerCard.hide(context) } }
            runCatching { FollowUpSync.stop(context) }
            runCatching { com.archstone.connect.alerts.AlertNotifier.clearAll(context) }
        },
        // Contract: the permission screen comes right after every successful sign-in (it never blocks the app).
        onSignedIn = { prefs.resetOnboarding(); directoryCache = null },
    )
    /** The CRM's change feed: lists refresh themselves when something changes on the server. */
    val live = LiveEvents(client, scope)

    @Volatile private var directoryCache: Directory? = null

    /** Label colours, custom stages and people (GET /api/directory), read once per sign-in. */
    suspend fun directory(): Directory? {
        directoryCache?.let { return it }
        return call { client.api.directory() }.getOrNull()?.also { directoryCache = it }
    }

    /** The company CRM's own address: the only place the app sends the person's sign-in. */
    fun isCrmAddress(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        return u.host.equals(client.serverUrl.host, ignoreCase = true) && u.scheme == client.serverUrl.scheme &&
            (u.isHttps || !BuildConfig.CRM_SERVER.startsWith("https"))
    }

    fun cookieHeader(url: String): String? {
        val u = url.toHttpUrlOrNull() ?: return null
        if (!isCrmAddress(url)) return null
        return cookies.loadForRequest(u).joinToString("; ") { "${it.name}=${it.value}" }.ifEmpty { null }
    }

    /**
     * App 1.5 kept the sign-in in Android's shared browser cookie store. On the first start of 2.0, take that session over so people
     * stay signed in (the server checks it on the next request; a stale one just shows the sign-in screen).
     */
    fun adoptLegacySession() {
        if (client.hasSession) return
        runCatching {
            val raw = CookieManager.getInstance().getCookie(client.serverUrl.toString()) ?: return
            val value = raw.split(';').map { it.trim() }
                .firstOrNull { it.startsWith(PersistentCookieJar.SESSION + "=") }
                ?.substringAfter('=')?.takeIf { it.isNotEmpty() } ?: return
            cookies.put(client.serverUrl, PersistentCookieJar.SESSION, value, 30L * 24 * 3600 * 1000)
        }
        // Now sealed in the encrypted jar: don't leave the plain copy in the legacy cookie file.
        removeLegacySession()
    }

    /** Drops the CRM session cookie from the legacy 1.5 cookie store (it is kept encrypted in the app's own jar). */
    fun removeLegacySession() {
        runCatching {
            val cm = CookieManager.getInstance()
            val secure = if (client.serverUrl.isHttps) "; Secure" else ""
            cm.setCookie(client.serverUrl.toString(), "${PersistentCookieJar.SESSION}=; Max-Age=0; Path=/; HttpOnly$secure")
            cm.flush()
        }
    }

    fun clearLegacyCookies() {
        runCatching { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush() }
    }

    /** After sign-in and each time the app comes back: Firebase from the server's settings, then this phone's token. */
    fun registerForPush() {
        scope.launch {
            call { client.api.appFirebase() }.getOrNull()?.config?.let { ArchstoneFirebase.configure(context, it) }
            val token = ArchstoneFirebase.token(context) ?: return@launch
            if (token.length in 20..4096) call { client.api.addDevice(DeviceToken(token)) }
        }
    }

    fun pushToken(): String? = ArchstoneMessagingService.savedToken(context).ifEmpty { null }
}
