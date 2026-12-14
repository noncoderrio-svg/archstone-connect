package com.archstone.connect

import com.archstone.connect.data.PersistentCookieJar
import com.archstone.connect.data.Sealer
import com.archstone.connect.data.SecretStorage
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CookieStoreTest {
    private class MemStorage : SecretStorage {
        var value: String? = null
        override fun read() = value
        override fun write(value: String?) { this.value = value }
    }

    /** A reversible stand-in for the Keystore cipher, so the test can see nothing is stored in plain text. */
    private class FakeSealer : Sealer {
        override fun seal(plain: String) = "sealed:" + plain.reversed()
        override fun open(sealed: String) = if (sealed.startsWith("sealed:")) sealed.removePrefix("sealed:").reversed() else null
    }

    private val crm = "https://crm.example.com/api/auth/login".toHttpUrl()
    private var clock = 1_000_000_000_000L

    private fun session(value: String, maxAgeMs: Long, host: String = "crm.example.com") = Cookie.Builder()
        .name("archstone_session").value(value).hostOnlyDomain(host).path("/")
        .expiresAt(clock + maxAgeMs).httpOnly().secure().build()

    @Test fun savesEncryptedAndReloads() {
        val storage = MemStorage()
        val jar = PersistentCookieJar(storage, FakeSealer()) { clock }
        jar.saveFromResponse(crm, listOf(session("abc123", 3_600_000)))
        assertNotNull(storage.value)
        assertFalse("never stored in plain text", storage.value!!.contains("abc123"))

        val again = PersistentCookieJar(storage, FakeSealer()) { clock }
        val sent = again.loadForRequest("https://crm.example.com/api/auth/me".toHttpUrl())
        assertEquals("abc123", sent.single().value)
        assertTrue(sent.single().httpOnly)
    }

    @Test fun renewedCookieReplacesOld() {
        val jar = PersistentCookieJar(MemStorage(), FakeSealer()) { clock }
        jar.saveFromResponse(crm, listOf(session("old", 3_600_000)))
        jar.saveFromResponse("https://crm.example.com/api/leads".toHttpUrl(), listOf(session("new", 30L * 86_400_000)))
        assertEquals(listOf("new"), jar.loadForRequest(crm).map { it.value })
    }

    @Test fun expiredCookiesAreDroppedAndLogoutDeletes() {
        val storage = MemStorage()
        val jar = PersistentCookieJar(storage, FakeSealer()) { clock }
        jar.saveFromResponse(crm, listOf(session("abc", 1000)))
        clock += 2000
        assertTrue(jar.loadForRequest(crm).isEmpty())
        assertNull(storage.value)

        jar.saveFromResponse(crm, listOf(session("abc", 60_000)))
        // The server clears the cookie with an expiry in the past.
        jar.saveFromResponse(crm, listOf(session("", -1000)))
        assertTrue(jar.loadForRequest(crm).isEmpty())
    }

    @Test fun onlySentToTheCrmHost() {
        val jar = PersistentCookieJar(MemStorage(), FakeSealer()) { clock }
        jar.saveFromResponse(crm, listOf(session("abc", 60_000)))
        assertTrue(jar.loadForRequest("https://evil.example.org/".toHttpUrl()).isEmpty())
        assertTrue(jar.loadForRequest("https://sub.crm.example.com/".toHttpUrl()).isEmpty())
        // Secure cookie: not over plain http.
        assertTrue(jar.loadForRequest("http://crm.example.com/api/auth/me".toHttpUrl()).isEmpty())
    }

    @Test fun brokenStorageMeansSignedOutNotCrash() {
        val storage = MemStorage().apply { value = "garbage" }
        val jar = PersistentCookieJar(storage, FakeSealer()) { clock }
        assertTrue(jar.loadForRequest(crm).isEmpty())
        assertNull(jar.value(crm, PersistentCookieJar.SESSION))
    }

    @Test fun putAndClear() {
        val storage = MemStorage()
        val jar = PersistentCookieJar(storage, FakeSealer()) { clock }
        jar.put("https://crm.example.com/".toHttpUrl(), PersistentCookieJar.SESSION, "from15app", 60_000)
        assertEquals("from15app", jar.value(crm, PersistentCookieJar.SESSION))
        jar.clear()
        assertNull(storage.value)
        assertNull(jar.value(crm, PersistentCookieJar.SESSION))
    }
}
