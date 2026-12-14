package com.archstone.connect

import com.archstone.connect.data.AppInfo
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.FollowupsSummary
import com.archstone.connect.data.LeadsPage
import com.archstone.connect.data.LoginRequest
import com.archstone.connect.data.LoginResponse
import com.archstone.connect.data.Me
import com.archstone.connect.data.NotificationsResponse
import com.archstone.connect.data.Session
import com.archstone.connect.data.errorMessage
import com.archstone.connect.data.gateFor
import com.archstone.connect.data.AuthState
import com.archstone.connect.data.TemperatureBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real response shapes from the server code (server/routes/admin.ts, crm.ts, mobileApp.ts). */
class JsonParsingTest {
    private val meJson = """
        {"user":{"id":7,"name":"Priya Shah","email":"priya@example.com","phone":"+919800000000","role":"telecaller",
          "must_change_password":0,"data_scope":"own","two_factor":false,"project_ids":[1,2],
          "permissions":["lead.create","ai.use","payment.followup","whatsapp.send"],"extra_field":"ignored"},
         "demoMode":false,"whatsappLive":true,"telephonyLive":false,"aiEnabled":true,"mustSetupTwoFactor":false,
         "features":{"visits":true,"ai":true,"bookings":false,"payments":true,"calls":true,"marketing":false},
         "screen":{"block":false,"watermark":true,"alerts":true}}
    """.trimIndent()

    @Test fun parsesMe() {
        val me = CrmJson.decodeFromString(Me.serializer(), meJson)
        assertEquals(7L, me.user.id)
        assertEquals("telecaller", me.user.role)
        assertFalse(me.user.mustChangePassword)
        assertEquals(listOf(1L, 2L), me.user.projectIds)
        assertFalse(me.screen.block)
        assertTrue(gateFor(me) is AuthState.SignedIn)
    }

    @Test fun mustChangePasswordAsIntOrBool() {
        val asInt = CrmJson.decodeFromString(Me.serializer(), meJson.replace("\"must_change_password\":0", "\"must_change_password\":1"))
        assertTrue(asInt.user.mustChangePassword)
        assertTrue(gateFor(asInt) is AuthState.MustChangePassword)
        val asBool = CrmJson.decodeFromString(Me.serializer(), meJson.replace("\"must_change_password\":0", "\"must_change_password\":true"))
        assertTrue(asBool.user.mustChangePassword)
        val twoFa = CrmJson.decodeFromString(Me.serializer(), meJson.replace("\"mustSetupTwoFactor\":false", "\"mustSetupTwoFactor\":true"))
        assertTrue(gateFor(twoFa) is AuthState.MustSetupTwoFactor)
    }

    @Test fun featureAndPermissionRules() {
        val s = Session(CrmJson.decodeFromString(Me.serializer(), meJson))
        assertTrue(s.on("visits"))
        assertTrue(s.on("routing")) // not sent = default on
        assertFalse(s.on("duty")) // default off
        assertFalse(s.on("payments")) // needs bookings, which is off
        assertFalse(s.can("payment.followup")) // its feature is off
        assertTrue(s.can("ai.use"))
        assertTrue(s.can("whatsapp.send"))
        assertFalse(s.can("lead.delete"))
        assertTrue(s.aiEnabled)
    }

    @Test fun loginResponses() {
        assertTrue(CrmJson.decodeFromString(LoginResponse.serializer(), """{"needs_code":true}""").needsCode)
        val ok = CrmJson.decodeFromString(LoginResponse.serializer(), """{"ok":true}""")
        assertTrue(ok.ok); assertFalse(ok.needsCode)
        val body = CrmJson.encodeToString(LoginRequest.serializer(), LoginRequest("a@b.c", "pw", null, true))
        assertTrue(body.contains("\"remember\":true"))
        assertFalse("no code key when there is no code", body.contains("code"))
    }

    @Test fun errorBodies() {
        assertEquals("Incorrect email or password.", errorMessage(401, """{"error":"Incorrect email or password."}"""))
        assertEquals("Too many attempts. Try again in 15 minutes.", errorMessage(429, """{"error":"Too many attempts. Try again in 15 minutes."}"""))
        assertEquals("Please sign in.", errorMessage(401, "<html>"))
        assertEquals("Something went wrong. Please try again.", errorMessage(502, null))
    }

    @Test fun leadsPage() {
        val json = """
            {"campaign_hidden":null,"several_callers":3,"duplicate_groups":null,
             "leads":[{"id":42,"name":"Rahul","phone":"98765••••321","stage":"Contacted","budget_lakhs":120.5,"temperature":"Hot",
               "labels":["VIP"],"unread_count":2,"do_not_contact":0,"phone_masked":true,"project_name":"Skyline",
               "flags":{"enquiries":3,"duplicate_ids":[43],"callers":[{"id":1,"name":"Asha","last_at":"2026-12-12 10:00:00","is_owner":1,"role":"owner"}]},
               "live":[{"name":"Asha","mode":"calling"}]}],
             "total":1,"page":1,"pageSize":40,"stage_counts":{"Not Contacted":5,"Contacted":1},"result_counts":{},"unassigned":4,"actions":[]}
        """.trimIndent()
        val p = CrmJson.decodeFromString(LeadsPage.serializer(), json)
        val l = p.leads.single()
        assertEquals(42L, l.id)
        assertTrue(l.phoneMasked)
        assertFalse(l.doNotContact)
        assertEquals(3, l.flags.enquiries)
        assertTrue(l.flags.callers.single().isOwner)
        assertEquals("calling", l.live.single().mode)
        assertEquals(5, p.stageCounts["Not Contacted"])
        assertEquals(3, p.severalCallers)
        assertNull(p.duplicateGroups)
    }

    @Test fun summaryNotificationsAndAppInfo() {
        val s = CrmJson.decodeFromString(FollowupsSummary.serializer(),
            """{"overdue":2,"today":5,"upcoming":9,"unread":1,"security_flags":0,"approvals":0,"visits_today":1}""")
        assertEquals(2, s.overdue); assertEquals(1, s.visitsToday)
        val n = CrmJson.decodeFromString(NotificationsResponse.serializer(),
            """{"notifications":[{"id":1,"user_id":7,"title":"New lead","body":null,"link":"/leads/42","read_at":null,"created_at":"2026-12-13 05:00:00","kind":"new_lead","sound":"new_lead"}],"unread":1,"spoken":{"on":false,"min_priority":"high"}}""")
        assertEquals("/leads/42", n.notifications.single().link)
        val a = CrmJson.decodeFromString(AppInfo.serializer(), """{"android":{"version":"1.5","size":123,"updated":"2026-12-01","notes":""},"ios_url":""}""")
        assertEquals("1.5", a.android?.version)
        assertNull(CrmJson.decodeFromString(AppInfo.serializer(), """{"android":null,"ios_url":""}""").android)
    }

    @Test fun clearingTemperatureSendsTheKey() {
        // The server's zod body is `.nullable()`: a missing key fails, so null must be written out.
        assertEquals("""{"temperature":null}""", CrmJson.encodeToString(TemperatureBody.serializer(), TemperatureBody(null)))
        assertEquals("""{"temperature":"Hot"}""", CrmJson.encodeToString(TemperatureBody.serializer(), TemperatureBody("Hot")))
    }

    @Test fun sameMeKeepsTheSameSession() {
        val me = CrmJson.decodeFromString(Me.serializer(), meJson)
        val first = (gateFor(me) as AuthState.SignedIn).session
        val again = CrmJson.decodeFromString(Me.serializer(), meJson)
        assertTrue((gateFor(again, first) as AuthState.SignedIn).session === first)
        val changed = CrmJson.decodeFromString(Me.serializer(), meJson.replace("\"aiEnabled\":true", "\"aiEnabled\":false"))
        assertFalse((gateFor(changed, first) as AuthState.SignedIn).session === first)
    }
}
