package com.archstone.connect.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/** Where the encrypted cookie text is kept (SharedPreferences on the phone, a map in tests). */
interface SecretStorage {
    fun read(): String?
    fun write(value: String?)
}

/** Turns cookie text into ciphertext and back (Android Keystore AES-GCM on the phone). Never logs anything. */
interface Sealer {
    fun seal(plain: String): String
    fun open(sealed: String): String?
}

@Serializable
data class StoredCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String = "/",
    val expiresAt: Long,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
    val hostOnly: Boolean = true,
) {
    fun toOkHttp(): Cookie = Cookie.Builder()
        .name(name).value(value).path(path).expiresAt(expiresAt)
        .apply { if (hostOnly) hostOnlyDomain(domain) else domain(domain) }
        .apply { if (secure) secure() }
        .apply { if (httpOnly) httpOnly() }
        .build()

    companion object {
        fun of(c: Cookie) = StoredCookie(c.name, c.value, c.domain, c.path, c.expiresAt, c.secure, c.httpOnly, c.hostOnly)
    }
}

/**
 * The sign-in cookie (`archstone_session`) and any other cookie the CRM sets, kept encrypted on the phone so the person
 * stays signed in. The server renews the cookie on ordinary requests (a new Set-Cookie at most once a day), so every
 * response's cookies are saved, not only the login's. Expired cookies are dropped. The password is never stored.
 */
class PersistentCookieJar(
    private val storage: SecretStorage,
    private val sealer: Sealer,
    private val now: () -> Long = System::currentTimeMillis,
) : CookieJar {
    private val lock = Any()
    private var cookies: MutableList<StoredCookie>? = null

    private fun all(): MutableList<StoredCookie> {
        cookies?.let { return it }
        val loaded = runCatching {
            val sealed = storage.read() ?: return@runCatching emptyList()
            val plain = sealer.open(sealed) ?: return@runCatching emptyList()
            CrmJson.decodeFromString(ListSerializer(StoredCookie.serializer()), plain)
        }.getOrDefault(emptyList())
        return loaded.toMutableList().also { cookies = it }
    }

    private fun persist(list: List<StoredCookie>) {
        val keep = list.filter { it.expiresAt > now() }
        if (keep.isEmpty()) storage.write(null)
        else storage.write(sealer.seal(CrmJson.encodeToString(ListSerializer(StoredCookie.serializer()), keep)))
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        synchronized(lock) {
            val list = all()
            for (c in cookies) {
                list.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
                // A cookie set already expired is the server's way of deleting it (logout).
                if (c.expiresAt > now()) list.add(StoredCookie.of(c))
            }
            persist(list)
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(lock) {
        val list = all()
        val t = now()
        if (list.removeAll { it.expiresAt <= t }) persist(list)
        list.map { it.toOkHttp() }.filter { it.matches(url) }
    }

    /** The value of one cookie for this address, e.g. the session for the in-app web pages. */
    fun value(url: HttpUrl, name: String): String? = loadForRequest(url).firstOrNull { it.name == name }?.value

    /** Adds a cookie that came from somewhere else (the 1.5 app's shared cookie store). */
    fun put(url: HttpUrl, name: String, value: String, maxAgeMs: Long) {
        val cookie = Cookie.Builder().name(name).value(value).hostOnlyDomain(url.host).path("/")
            .expiresAt(now() + maxAgeMs).httpOnly()
            .apply { if (url.isHttps) secure() }
            .build()
        saveFromResponse(url, listOf(cookie))
    }

    fun clear() = synchronized(lock) {
        cookies = mutableListOf()
        storage.write(null)
    }

    companion object {
        const val SESSION = "archstone_session"
    }
}
