package com.archstone.connect.ui.admin.security

import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Sealer
import com.archstone.connect.data.SecretStorage
import com.archstone.connect.data.PersistentCookieJar
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant

class SecurityLogicTest {
    private val now: Instant = Instant.parse("2026-12-14T06:30:00Z") // 12:00 India time

    @Test fun auditSentencesMatchTheWeb() {
        assertEquals("deleted a lead", SecurityLogic.actionSentence("lead.delete"))
        assertEquals("made a change through the AI assistant", SecurityLogic.actionSentence("ai.action.update_lead"))
        assertEquals("approved an AI change", SecurityLogic.actionSentence("ai.action.approved"))
        assertEquals("made a custom AI command live", SecurityLogic.actionSentence("ai.command.publish"))
        assertEquals("ran a custom AI command", SecurityLogic.actionSentence("ai.job.weird"))
        assertEquals("security screen block on", SecurityLogic.actionSentence("security.screen_block_on"))
        assertEquals("Phones", SecurityLogic.areaLabel("callsync"))
        assertEquals("Security", SecurityLogic.areaLabel("security"))
    }

    @Test fun sensitiveActions() {
        listOf("call.recording_played", "recording.delete", "lead.export", "backup.download", "auth.failed", "callsync.device_unlinked", "ai.audit.export")
            .forEach { assertTrue(it, SecurityLogic.isSensitive(it)) }
        listOf("lead.view", "settings.update", "lead.restore", "ai.audit.purge").forEach { assertFalse(it, SecurityLogic.isSensitive(it)) }
    }

    @Test fun periodsUseIndiaTime() {
        val (from, to) = SecurityLogic.bounds(SecurityLogic.Period.Today, now)
        assertEquals(Instant.parse("2026-12-13T18:30:00Z"), from)
        assertEquals(Instant.parse("2026-12-14T18:30:00Z"), to)
        assertTrue(SecurityLogic.inPeriod("2026-12-13 19:00:00", SecurityLogic.Period.Today, now)) // 00:30 IST today
        assertFalse(SecurityLogic.inPeriod("2026-12-13 18:00:00", SecurityLogic.Period.Today, now)) // 23:30 IST yesterday
        assertTrue(SecurityLogic.inPeriod("2026-12-13 18:00:00", SecurityLogic.Period.Yesterday, now))
        val (m0, m1) = SecurityLogic.bounds(SecurityLogic.Period.LastMonth, now)
        assertEquals(Instant.parse("2026-10-31T18:30:00Z"), m0)
        assertEquals(Instant.parse("2026-11-30T18:30:00Z"), m1)
        assertTrue(SecurityLogic.inPeriod("2020-01-01 00:00:00", SecurityLogic.Period.All, now))
        assertFalse(SecurityLogic.inPeriod(null, SecurityLogic.Period.Last7, now))
    }

    @Test fun agoWords() {
        assertEquals("just now", SecurityLogic.ago("2026-12-14 06:29:50", now))
        assertEquals("5 min ago", SecurityLogic.ago("2026-12-14 06:25:00", now))
        assertEquals("3 h ago", SecurityLogic.ago("2026-12-14 03:30:00", now))
        assertEquals("2 d ago", SecurityLogic.ago("2026-12-12 06:30:00", now))
    }

    @Test fun backupChecksInOrder() {
        assertEquals("Enter your login password.", SecurityLogic.backupProblem("", "x".repeat(12), "x".repeat(12)))
        assertEquals("Your passphrase needs 2 more characters.", SecurityLogic.backupProblem("pw", "x".repeat(10), ""))
        assertEquals("The two passphrases do not match yet.", SecurityLogic.backupProblem("pw", "x".repeat(12), "y".repeat(12)))
        assertNull(SecurityLogic.backupProblem("pw", "long passphrase", "long passphrase"))
        assertEquals("archstone-connect-2026-12-14.archstonebackup", SecurityLogic.backupFileName(now))
    }

    @Test fun keysAndRules() {
        val k = SecurityLogic.randomKey()
        assertEquals(48, k.length)
        assertTrue(k.all { it in "0123456789abcdef" })
        val fixed = SecurityLogic.clampRule("failed_logins", WatchRule(true, limit = 1, minutes = 99999))
        assertEquals(2, fixed.limit); assertEquals(1440, fixed.minutes)
        assertEquals(23, SecurityLogic.clampRule("odd_hours", WatchRule(true, start = 40, end = 5)).start)
        assertEquals("5 wrong passwords within 15 minutes", SecurityLogic.limitText("failed_logins", WatchRule(true, 5, 15)))
        assertEquals("between 22:00 and 6:00 India time", SecurityLogic.limitText("odd_hours", WatchRule(true, start = 22, end = 6)))
        assertEquals(42L, SecurityLogic.leadIdFromLink("/leads/42?tab=calls"))
        assertNull(SecurityLogic.leadIdFromLink("/settings?tab=Security"))
    }

    @Test fun routesForWebPaths() {
        assertEquals("security-alerts", securityRouteFor("/security"))
        assertEquals("settings/security?tab=AuditLog", securityRouteFor("/settings?tab=Audit%20log"))
        assertEquals("settings/security?tab=DeletedLeads", securityRouteFor("/settings?tab=Deleted leads"))
        assertNull(securityRouteFor("/settings?tab=Features"))
        assertNull(securityRouteFor("/leads/4"))
    }

    @Test fun deletedFilter() {
        val all = listOf(DeletedLead(1, "Ravi Kumar", "Meta Ads", "New", "2026-12-14 05:00:00"), DeletedLead(2, "Sneha Joshi", null, "Visit", "2026-11-02 05:00:00"))
        assertEquals(listOf(1L), filterDeleted(all, "ravi", "", now).map { it.id })
        assertEquals(listOf(2L), filterDeleted(all, "visit", "", now).map { it.id })
        assertEquals(listOf(1L), filterDeleted(all, "", "Today", now).map { it.id })
        assertEquals(2, filterDeleted(all, "", "", now).size)
    }
}

/** The repository against the real response shapes (server/routes/admin.ts, services/ files). */
class SecurityRepoTest {
    private lateinit var server: MockWebServer
    private lateinit var repo: SecurityRepo

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        val jar = PersistentCookieJar(Mem(), Plain())
        repo = SecurityRepo(ApiClient(server.url("/").toString(), jar, "test"))
    }

    @After fun tearDown() { server.shutdown() }

    private class Mem : SecretStorage { var v: String? = null; override fun read() = v; override fun write(value: String?) { v = value } }
    private class Plain : Sealer { override fun seal(plain: String) = plain; override fun open(sealed: String) = sealed }

    private fun reply(json: String, code: Int = 200) = server.enqueue(MockResponse().setResponseCode(code).setBody(json).addHeader("Content-Type", "application/json"))

    @Test fun settingsParse() = runBlocking {
        reply(SecurityFixtures.SETTINGS)
        val s = repo.settings()
        assertEquals("/api/settings", server.takeRequest().path)
        assertEquals(2, s.integrations.size)
        val wa = s.integrations.first()
        assertTrue(wa.connected)
        assertEquals("Webhook address", wa.addressLabel)
        assertTrue(wa.fields!!.first { it.key == "wa_token" }.let { it.secret && it.isSet && it.value == null })
        assertEquals("919876543210", wa.fields!!.first { it.key == "wa_display" }.value)
        assertTrue(s.firebase.mismatch)
        assertEquals(1, s.firebase.phones.first().phones)
        assertTrue(s.isAdmin)
        assertEquals("FLAGGED", s.waQuality?.event)
    }

    @Test fun connectionSaveSendsValuesAndClear() = runBlocking {
        reply("""{"ok":true,"changed":["Access token"]}""")
        repo.saveConnection("whatsapp", mapOf("wa_phone_id" to "123"), listOf("wa_token"))
        val r = server.takeRequest()
        assertEquals("PUT", r.method); assertEquals("/api/connections/whatsapp", r.path)
        assertEquals("""{"values":{"wa_phone_id":"123"},"clear":["wa_token"]}""", r.body.readUtf8())
    }

    @Test fun securityShapes() = runBlocking {
        reply(SecurityFixtures.LOGINS)
        val l = repo.logins(7, "failed")
        assertEquals("/api/security/logins?user=7&kind=failed", server.takeRequest().path)
        assertEquals("Unknown (x@y.in)", l.rows[1].who)
        assertEquals(6, l.people.first().failed30d)

        reply(SecurityFixtures.FLAGS)
        val f = repo.flags("all")
        assertEquals(2, f.rows.size); assertEquals(3, f.counts.open)
        assertEquals("Priya Shah", f.rows[1].reviewedByName)

        reply(SecurityFixtures.RULES)
        val r = repo.rules()
        assertEquals(5, r.rules["failed_logins"]!!.limit)
        assertEquals("high", r.labels["failed_logins"]!!.severity)
        assertNull(r.rules["new_device"]!!.limit)
    }

    @Test fun rulesBodyOnlyHasEachRulesFields() = runBlocking {
        reply("""{"rules":{}}""")
        repo.saveRules(mapOf("new_device" to WatchRule(false), "odd_hours" to WatchRule(true, start = 22, end = 6)))
        assertEquals("""{"new_device":{"on":false},"odd_hours":{"on":true,"start":22,"end":6}}""", server.takeRequest().body.readUtf8())
    }

    @Test fun twoFactorBodyAndErrors() = runBlocking {
        reply("""{"error":"Your password is not correct."}""", 400)
        val e = runCatching { repo.setAdminTwoFactor(false, "pw", "", true) }.exceptionOrNull() as ApiError
        assertEquals("Your password is not correct.", e.message)
        assertEquals("""{"required":false,"password":"pw","also_mine":true}""", server.takeRequest().body.readUtf8())
    }

    @Test fun auditQueryAndEntityIds() = runBlocking {
        reply(SecurityFixtures.AUDIT)
        val a = repo.audit("lead del", 3, "lead", "2026-12-13 18:30:00", null)
        // OkHttp versions differ on escaping ':' in a query; compare the decoded query the server will read.
        val path = java.net.URLDecoder.decode(server.takeRequest().path!!, "UTF-8")
        assertTrue(path, path.startsWith("/api/audit?q=lead del&actor=3&group=lead&created_from=2026-12-13 18:30:00"))
        assertEquals("42", a.entries[0].entityKey)
        assertEquals("screen_protection", a.entries[1].entityKey)
        assertNull(a.entries[2].entityKey)
        assertEquals(listOf("lead", "security"), a.groups)
    }

    @Test fun backupStreamsTheFile() = runBlocking {
        server.enqueue(MockResponse().setBody("ENCRYPTED-BYTES").addHeader("Content-Disposition", "attachment; filename=\"x.archstonebackup\""))
        val out = ByteArrayOutputStream()
        repo.downloadBackup("pw", "a long passphrase", out)
        assertEquals("ENCRYPTED-BYTES", out.toString(Charsets.UTF_8.name()))
        assertEquals("""{"password":"pw","passphrase":"a long passphrase"}""", server.takeRequest().body.readUtf8())
    }
}

object SecurityFixtures {
    const val SETTINGS = """{"settings":{},"automations":[],"integrations":[
      {"key":"whatsapp","name":"WhatsApp Cloud API","connected":true,"detail":"Webhook address: https://crm.example/api/webhooks/whatsapp","address":"https://crm.example/api/webhooks/whatsapp","address_label":"Webhook address",
       "fields":[{"key":"wa_token","label":"Access token","secret":true,"generate":false,"hint":"A permanent System User token.","is_set":true,"removable":true,"on_server":false},
                 {"key":"wa_display","label":"Your WhatsApp number","secret":false,"generate":false,"placeholder":"919876543210","value":"919876543210"}]},
      {"key":"gemini","name":"Google Gemini","connected":false,"detail":"","address":"","address_label":"Address","fields":[{"key":"gemini_key","label":"API key","secret":true,"is_set":false,"removable":false,"on_server":false}]}],
     "firebase":{"connected":true,"project":"archstone-a","phones":[{"name":"Asha Patil","phones":1,"web_apps":0},{"name":"Rahul Deshmukh","phones":0,"web_apps":0}],
       "last":{"at":"2026-12-14 05:00:00","sent":4,"failed":1,"error":"One phone is no longer registered."},"quiet":{"now":false,"start":22,"end":7},"app_connected":true,"app_project":"archstone-b"},
     "wa_quality":{"event":"FLAGGED"},"backup_last":"2026-12-14 02:00","backup_download_last":"2026-12-01 10:00:00","is_admin":true,"report_runs":[]}"""

    const val LOGINS = """{"rows":[
      {"id":9,"at":"2026-12-14 06:10:00","user_id":7,"name":"Asha Patil","role":"telecaller","result":"Signed in","kind":"success","where":"Android app","device":"Samsung SM-A546","ip":"49.36.1.2","typed_email":""},
      {"id":8,"at":"2026-12-14 05:10:00","user_id":null,"name":"","role":"","result":"Wrong email or password","kind":"failed","where":"Website or app","device":"Chrome on Windows","ip":"103.2.3.4","typed_email":"x@y.in"}],
     "people":[{"id":7,"name":"Asha Patil","role":"telecaller","status":"active","last_login":"2026-12-14 06:10:00","last_active":"2026-12-14 06:20:00","logins_30d":31,"failed_30d":6},
               {"id":8,"name":"Old Staff","role":"telecaller","status":"inactive","last_login":null,"last_active":null,"logins_30d":0,"failed_30d":0}]}"""

    const val FLAGS = """{"rows":[
      {"id":5,"rule":"failed_logins","severity":"high","user_id":7,"title":"Many wrong passwords","detail":"6 wrong passwords for asha@archstone.in within 15 minutes.","link":"/settings?tab=Security","count":2,"created_at":"2026-12-14 05:00:00","last_at":"2026-12-14 06:20:00","reviewed_at":null,"reviewed_by":null,"review_note":"","user_name":"Asha Patil","user_role":"telecaller","reviewed_by_name":null},
      {"id":4,"rule":"mass_view","severity":"high","user_id":9,"title":"Many leads opened quickly","detail":"52 leads opened within 10 minutes.","link":"/leads/42","count":1,"created_at":"2026-12-13 09:00:00","last_at":"2026-12-13 09:00:00","reviewed_at":"2026-12-13 10:00:00","reviewed_by":1,"review_note":"Checked with her manager.","user_name":"Rahul Deshmukh","user_role":"closing_manager","reviewed_by_name":"Priya Shah"}],
     "counts":{"open":3,"high":1,"medium":2,"low":0,"today":2}}"""

    const val RULES = """{"rules":{
      "failed_logins":{"on":true,"limit":5,"minutes":15},"new_device":{"on":true},"odd_hours":{"on":true,"start":22,"end":6},
      "mass_view":{"on":true,"limit":50,"minutes":10},"bulk_export":{"on":true,"limit":3,"minutes":60},"recordings":{"on":false,"limit":20,"minutes":30},
      "mass_change":{"on":true,"limit":30,"minutes":10},"phone_tamper":{"on":true},"screen_capture":{"on":true}},
     "labels":{"failed_logins":{"title":"Many wrong passwords","severity":"high"},"new_device":{"title":"Sign-in from a new device","severity":"medium"},
      "odd_hours":{"title":"Activity at odd hours","severity":"low"},"mass_view":{"title":"Many leads opened quickly","severity":"high"},
      "bulk_export":{"title":"Bulk export or backup","severity":"high"},"recordings":{"title":"Many recordings played or downloaded","severity":"medium"},
      "mass_change":{"title":"Many leads or calls changed or deleted","severity":"high"},"phone_tamper":{"title":"Company phone tampered with","severity":"medium"},
      "screen_capture":{"title":"Screenshot or screen recording","severity":"medium"}},
     "defaults":{"failed_logins":{"on":true,"limit":5,"minutes":15},"new_device":{"on":true},"odd_hours":{"on":true,"start":22,"end":6},
      "mass_view":{"on":true,"limit":50,"minutes":10},"bulk_export":{"on":true,"limit":3,"minutes":60},"recordings":{"on":true,"limit":20,"minutes":30},
      "mass_change":{"on":true,"limit":30,"minutes":10},"phone_tamper":{"on":true},"screen_capture":{"on":true}}}"""

    const val AUDIT = """{"entries":[
      {"id":30,"actor_id":1,"action":"lead.delete","entity":"lead","entity_id":42,"detail":"Ravi Kumar","ip":"49.36.1.2","created_at":"2026-12-14 06:00:00","actor":"Priya Shah"},
      {"id":29,"actor_id":1,"action":"security.screen_block_on","entity":"setting","entity_id":"screen_protection","detail":null,"ip":"","created_at":"2026-12-14 05:00:00","actor":"Priya Shah"},
      {"id":28,"actor_id":null,"action":"backup.download","entity":"backup","entity_id":"","detail":"","ip":"","created_at":"2026-12-13 05:00:00","actor":null}],
     "groups":["lead","security"]}"""
}
