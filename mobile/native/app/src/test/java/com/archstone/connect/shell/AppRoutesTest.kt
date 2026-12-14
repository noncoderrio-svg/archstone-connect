package com.archstone.connect.shell

import com.archstone.connect.data.CrmSections
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
import com.archstone.connect.ui.shell.AppRoutes
import com.archstone.connect.ui.shell.assistantRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val ADMIN_PERMS = listOf(
    "ai.use", "settings.manage", "marketing.use", "campaign.create", "partner.manage", "redevelopment.manage",
    "reports.view", "whatsapp.monitor", "calls.monitor", "recording.manage", "calls.delete", "user.manage",
    "duty.manage", "bulletin.manage", "payment.followup", "lead.create", "lead.reassign",
)

private fun session(role: String, perms: List<String>, features: Map<String, Boolean> = mapOf("marketing" to true, "duty" to true)) =
    Session(Me(User(id = 3, name = "Test", role = role, permissions = perms), aiEnabled = true, features = features))

/** Every CRM path opens a native screen for the people the web shows it to, and nothing for anyone else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppRoutesTest {
    private val admin = session("admin", ADMIN_PERMS)
    private val telecaller = session("telecaller", listOf("ai.use", "lead.create"))

    @Test fun adminDeepLinksOpenNativeAdminScreens() {
        assertEquals("settings?tab=Rules", AppRoutes.forPath("/settings?tab=Rules", admin))
        assertEquals("settings?tab=", AppRoutes.forPath("/settings", admin))
        assertEquals("settings/security?tab=AuditLog", AppRoutes.forPath("/settings?tab=Audit%20log", admin))
        assertEquals("security-alerts", AppRoutes.forPath("/security", admin))
        assertEquals("ai-center", AppRoutes.forPath("/ai-center", admin))
        assertEquals("ai-center", AppRoutes.forPath("/ai-center#approvals", admin))
        assertEquals("ai-audit", AppRoutes.forPath("/ai-audit", admin))
        assertEquals("ops/monitor", AppRoutes.forPath("/monitor", admin))
        assertEquals("ops/permissions", AppRoutes.forPath("/permissions", admin))
        assertEquals("ops/workplace", AppRoutes.forPath("/workplace", admin))
        assertEquals("marketing?tab=", AppRoutes.forPath("/marketing", admin))
        assertEquals("broadcasts?tab=templates", AppRoutes.forPath("/campaigns?tab=templates", admin))
        assertEquals("routing?tab=", AppRoutes.forPath("/routing", admin))
        assertEquals("admin-calls?tab=trash", AppRoutes.forPath("/calls?tab=trash", admin))
        assertEquals("admin-calls?tab=queue", AppRoutes.forPath(CrmSections.CALLS_ADMIN, admin))
        assertEquals("ops/costsheet/12?unit=4&discount=0.0", AppRoutes.forPath("/leads/12/cost-sheet?unit=4", admin))
    }

    @Test fun employeePathsAndLeadLinks() {
        assertEquals("lead/42", AppRoutes.forPath("/leads/42", telecaller))
        assertEquals("lead/42?open=call", AppRoutes.forPath("/leads/42?open=call", telecaller))
        assertEquals("leads", AppRoutes.forPath("/leads?stage=New", telecaller))
        assertEquals("work/inbox/7", AppRoutes.forPath("/inbox/7", telecaller))
        assertEquals("work/hot", AppRoutes.forPath("/hot", telecaller))
        assertEquals("duplicates?lead=9", AppRoutes.forPath("/leads/duplicates?lead=9", telecaller))
        assertEquals("assistant?listen=false", AppRoutes.forPath("/assistant", telecaller))
        assertEquals("account/2fa", AppRoutes.forPath("/account/2fa", telecaller))
        assertEquals("home", AppRoutes.forPath("/", telecaller))
    }

    @Test fun adminPagesStayClosedToEmployees() {
        listOf("/settings", "/settings?tab=Rules", "/settings?tab=Security", "/security", "/ai-center", "/ai-audit",
            "/monitor", "/permissions", "/routing", "/campaigns", "/workplace", "/calls?tab=trash", CrmSections.CALLS_ADMIN,
        ).forEach { assertNull(it, AppRoutes.forPath(it, telecaller)) }
        // No AI for this person: no assistant.
        assertNull(AppRoutes.forPath("/assistant", session("telecaller", emptyList())))
        // Unknown paths open nothing (never a web page).
        assertNull(AppRoutes.forPath("/nowhere", admin))
    }

    @Test fun everyMoreEntryOpensANativeScreen() {
        listOf(admin, telecaller, session("sourcing_manager", listOf("ai.use", "reports.view", "lead.reassign")),
            session("closing_manager", listOf("ai.use", "reports.view")), session("payment_followup", listOf("payment.followup")),
        ).forEach { s ->
            val sections = CrmSections.forSession(s)
            assertTrue(sections.isNotEmpty())
            sections.forEach { sec -> assertNotNull("${s.user.role} ${sec.path}", AppRoutes.forPath(sec.path, s)) }
        }
        // Admin pages are listed for admins only.
        val adminPaths = setOf("/settings", "/security", "/ai-center", "/ai-audit", "/permissions", CrmSections.CALLS_ADMIN)
        assertTrue(CrmSections.forSession(admin).map { it.path }.containsAll(adminPaths))
        assertFalse(CrmSections.forSession(telecaller).any { it.path in adminPaths })
    }

    @Test fun assistantRouteCarriesTheQuestionAndLead() {
        assertEquals("assistant?listen=false", assistantRoute())
        assertEquals("assistant?listen=false&q=What%20next%3F&lead=5", assistantRoute(question = "What next?", lead = 5))
    }
}
