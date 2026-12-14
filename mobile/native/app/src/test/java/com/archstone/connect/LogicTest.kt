package com.archstone.connect

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.CrmSections
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
import com.archstone.connect.perm.PermKey
import com.archstone.connect.perm.PermissionCatalog
import com.archstone.connect.push.AlertSound
import com.archstone.connect.push.ArchstoneMessagingService
import com.archstone.connect.push.LinkTarget
import com.archstone.connect.push.Links
import com.archstone.connect.ui.signin.passwordProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class LogicTest {
    @Test fun links() {
        assertEquals(LinkTarget.Lead(42), Links.target("/leads/42"))
        assertEquals(LinkTarget.Lead(42), Links.target("/leads/42?tab=calls"))
        assertEquals(LinkTarget.FollowUps, Links.target("/followups?owner=3"))
        assertEquals(LinkTarget.Calls, Links.target("/dial"))
        assertEquals(LinkTarget.Leads(hot = true), Links.target("/hot"))
        assertEquals(LinkTarget.Home, Links.target("/"))
        assertEquals(LinkTarget.Web("/inbox/9"), Links.target("/inbox/9"))
        assertEquals(LinkTarget.Web("/leads/duplicates"), Links.target("/leads/duplicates"))
        assertNull(Links.target("//evil.com/x"))
        // A scheme hidden after the first slash would resolve to another site, or crash the address builder.
        assertNull(Links.safe("/https://x.com"))
        assertNull(Links.safe("/https://evil.example/login"))
        assertNull(Links.safe("/javascript:1"))
        assertNull(Links.safe("/mailto:a"))
        assertEquals("/leads?q=a:b", Links.safe("/leads?q=a:b"))
        assertNull(Links.target("https://evil.com"))
        assertNull(Links.target("javascript:alert(1)"))
        assertNull(Links.target(null))
    }

    @Test fun notificationLookFallsBackToLinkAndTitle() {
        val k = { s: String?, kind: String?, link: String?, title: String -> com.archstone.connect.ui.shell.notificationKind(s, kind, link, title) }
        assertEquals("new_lead", k(null, "", "/leads/42", "New lead assigned"))
        assertEquals("reminder", k(null, "", "/followups", "Follow-up overdue"))
        assertEquals("message", k(null, null, "/leads/7", "Rohan replied on WhatsApp"))
        assertEquals("new_lead", k(null, "lead", null, "x"))
        assertEquals("reminder", k(null, "task", null, "x"))
        assertEquals("message", k(null, "whatsapp", null, "x"))
        assertEquals("visit", k("visit", "lead", null, "x"))
        assertEquals("", k(null, "", "/reports", "Weekly report ready"))
    }

    @Test fun permissionList() {
        val a14 = PermissionCatalog.items(34)
        assertEquals(listOf(PermKey.Notifications, PermKey.Calls, PermKey.Microphone, PermKey.Location, PermKey.Battery), a14.map { it.key })
        assertEquals(listOf("android.permission.POST_NOTIFICATIONS"), a14[0].permissions)
        assertEquals(listOf("android.permission.READ_CALL_LOG", "android.permission.READ_MEDIA_AUDIO"), a14[1].permissions)
        assertTrue(a14[1].why.contains("never records"))
        assertTrue(a14[1].why.contains("recordings are uploaded"))
        val a10 = PermissionCatalog.items(29)
        assertTrue("no runtime notification permission before Android 13", a10[0].permissions.isEmpty())
        assertEquals("android.permission.READ_EXTERNAL_STORAGE", a10[1].permissions[1])
        assertTrue(PermissionCatalog.items(34).none { "READ_PHONE_STATE" in it.permissions.joinToString() || "CONTACTS" in it.permissions.joinToString() })
    }

    @Test fun updateCheck() {
        assertTrue(UpdateCheck.isNewer("2.1", "2.0"))
        assertTrue(UpdateCheck.isNewer("2.0.1", "2.0"))
        assertFalse(UpdateCheck.isNewer("1.5", "2.0"))
        assertFalse(UpdateCheck.isNewer("2.0", "2.0"))
        assertFalse(UpdateCheck.isNewer(null, "2.0"))
        assertTrue(UpdateCheck.isNewer("10.0", "9.9"))
    }

    @Test fun alertSoundAndChannels() {
        assertEquals("builtin:chime", AlertSound.fallbackFor("new_lead"))
        assertEquals("builtin:pop", AlertSound.fallbackFor("message"))
        assertEquals("builtin:bell", AlertSound.fallbackFor("overdue"))
        assertEquals("builtin:ping", AlertSound.fallbackFor(null))
        assertEquals(0.7f, AlertSound.volumeOf(null))
        assertEquals(1f, AlertSound.volumeOf("150"))
        assertEquals(0.7f, AlertSound.volumeOf("loud"))
        assertEquals("new_leads_v2", ArchstoneMessagingService.channelFor("new_lead"))
        assertEquals("follow_ups_v2", ArchstoneMessagingService.channelFor("team"))
        assertEquals("alerts_v2", ArchstoneMessagingService.channelFor("approval"))
    }

    private fun session(role: String, perms: List<String>, features: Map<String, Boolean> = emptyMap()) =
        Session(Me(user = User(id = 1, name = "A", role = role, permissions = perms), features = features))

    @Test fun moreSectionsFollowWebMenuRules() {
        val tele = CrmSections.forSession(session("telecaller", listOf("ai.use"))).map { it.path }
        assertTrue("/queue" in tele)
        assertTrue("/assistant" in tele)
        assertFalse("/settings" in tele)
        assertFalse("/bookings" in tele)
        assertFalse("/security" in tele)
        assertTrue("/account" in tele)
        val admin = CrmSections.forSession(session("admin", listOf("settings.manage", "reports.view", "user.manage"), mapOf("reports" to false))).map { it.path }
        assertTrue("/settings" in admin)
        assertTrue("/security" in admin)
        assertFalse("reports switched off", "/reports" in admin)
        assertFalse("marketing is off by default", "/marketing" in admin)
    }

    @Test fun times() {
        val t = CrmTime.parse("2026-12-13 05:30:00")!!
        assertEquals("2026-12-13 05:30:00", CrmTime.toDb(t))
        assertEquals("13 Dec, 11:00 am", CrmTime.friendly("2026-12-13 05:30:00", ZoneId.of("Asia/Kolkata")))
        assertNull(CrmTime.parse("nope"))
    }

    @Test fun passwordChecks() {
        assertEquals("Use at least 10 characters.", passwordProblem("old", "short", "short"))
        assertEquals("The two new passwords don't match.", passwordProblem("old", "longenough1", "longenough2"))
        assertEquals("Choose a different password.", passwordProblem("longenough1", "longenough1", "longenough1"))
        assertNull(passwordProblem("old", "longenough1", "longenough1"))
    }

    @Test fun jsonIgnoresUnknown() {
        val me = CrmJson.decodeFromString(Me.serializer(), """{"user":{"id":1,"new_thing":{"a":1}},"brand_new":[1,2]}""")
        assertEquals(1L, me.user.id)
    }
}
