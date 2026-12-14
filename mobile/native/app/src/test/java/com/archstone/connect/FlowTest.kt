package com.archstone.connect

import android.content.Context
import android.content.Intent
import com.archstone.connect.data.AndroidRelease
import com.archstone.connect.data.AppInfo
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
import com.archstone.connect.perm.CorePermissions
import com.archstone.connect.perm.PermContext
import com.archstone.connect.perm.PermRequest
import com.archstone.connect.perm.PermissionItem
import com.archstone.connect.perm.PermissionRegistry
import com.archstone.connect.ui.quick.QuickAction
import com.archstone.connect.ui.quick.addLeadProblem
import com.archstone.connect.ui.search.ScreenIndex
import com.archstone.connect.ui.search.SearchTerms
import com.archstone.connect.ui.shell.Destination
import com.archstone.connect.ui.shell.HomeKind
import com.archstone.connect.ui.shell.NativeRoutes
import com.archstone.connect.ui.shell.RoleFlows
import com.archstone.connect.ui.shell.TabDest
import com.archstone.connect.ui.shell.scaledFont
import com.archstone.connect.ui.shell.update.AppUpdater
import com.archstone.connect.ui.shell.update.InstallResult
import com.archstone.connect.ui.shell.update.Progress
import com.archstone.connect.ui.shell.update.UpdateState
import com.archstone.connect.ui.shell.update.UpdateViewModel
import com.archstone.connect.ui.shell.update.Updater
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

private val SALES_PERMS = listOf("lead.create", "ai.use", "payment.followup", "visit.checkin")

private fun session(role: String, features: Map<String, Boolean> = emptyMap(), perms: List<String> = SALES_PERMS) =
    Session(Me(User(id = 7, name = "Asha Patil", role = role, permissions = perms), aiEnabled = true, features = features))

@OptIn(ExperimentalCoroutinesApi::class)
class FlowTest {
    @Before fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun reset() { Dispatchers.resetMain(); PermissionRegistry.reset() }

    private val all = RoleFlows.BUILT_IN + setOf("team", "visits", "bookings", "payments")

    // ---------- Role flow (contract C.3) ----------

    @Test fun telecallerGetsMyDay() {
        val f = RoleFlows.forSession(session("telecaller"))
        assertEquals(HomeKind.MyDay, f.home)
        assertEquals(listOf(TabDest.Home, TabDest.Leads, TabDest.Calls, TabDest.FollowUps, TabDest.More), f.tabs)
        assertEquals(TabDest.Home, f.start)
    }

    @Test fun managersGetTeamWhenTheScreenExists() {
        val f = RoleFlows.forSession(session("sourcing_manager"), all)
        assertEquals(HomeKind.Manager, f.home)
        assertEquals(listOf(TabDest.Home, TabDest.Leads, TabDest.Team, TabDest.FollowUps, TabDest.More), f.tabs)
        // Before the Team screen is built in, Calls keeps the slot.
        assertEquals(TabDest.Calls, RoleFlows.forSession(session("site_head")).tabs[2])
        assertEquals(HomeKind.Manager, RoleFlows.homeFor(session("admin")))
    }

    @Test fun closingRolesGetVisitsAndBookings() {
        val f = RoleFlows.forSession(session("closing_manager"), all)
        assertEquals(HomeKind.Site, f.home)
        assertEquals(listOf(TabDest.Home, TabDest.Leads, TabDest.Visits, TabDest.Bookings, TabDest.More), f.tabs)
        // Visits switched off by the admin and no Bookings screen yet: Calls and Follow-ups fill in.
        val off = RoleFlows.forSession(session("closing_manager", mapOf("visits" to false)), RoleFlows.BUILT_IN)
        assertEquals(listOf(TabDest.Home, TabDest.Leads, TabDest.Calls, TabDest.FollowUps, TabDest.More), off.tabs)
    }

    @Test fun paymentFollowUpOpensOnPayments() {
        val f = RoleFlows.forSession(session("payment_followup"), all)
        assertEquals(HomeKind.Payments, f.home)
        assertEquals(TabDest.Payments, f.start)
        assertFalse(TabDest.Calls in f.tabs)
        assertFalse(TabDest.FollowUps in f.tabs)
        // No Payments screen yet: Home first.
        assertEquals(TabDest.Home, RoleFlows.forSession(session("payment_followup")).start)
    }

    @Test fun featuresOffHideTabs() {
        val f = RoleFlows.forSession(session("telecaller", mapOf("dialer" to false)), RoleFlows.BUILT_IN)
        assertFalse(TabDest.Calls in f.tabs)
        assertEquals(TabDest.More, f.tabs.last())
        assertTrue(f.tabs.size <= 5)
        assertEquals(f.tabs.size, f.tabs.distinct().size)
    }

    // ---------- Paths open native screens only ----------

    @Test fun phaseOnePathsResolveNatively() {
        assertEquals(Destination.Native("leads"), NativeRoutes.resolve("/leads?stage=New"))
        assertEquals(Destination.Native("followups"), NativeRoutes.resolve("/followups/"))
        assertEquals(Destination.Unknown("/settingsx"), NativeRoutes.resolve("/settingsx"))
        NativeRoutes.register("/visits", "visits")
        assertEquals(Destination.Native("visits"), NativeRoutes.resolve("/visits#today"))
    }

    // ---------- Search ----------

    @Test fun leadSearchTerms() {
        assertEquals("123", SearchTerms.leadQuery("#123"))
        assertEquals("919820012345", SearchTerms.leadQuery("+91 98200-12345"))
        assertEquals("7", SearchTerms.leadQuery("7"))
        assertEquals("Ravi Kumar", SearchTerms.leadQuery("  Ravi Kumar "))
        assertNull(SearchTerms.leadQuery("R"))
        assertNull(SearchTerms.leadQuery("   "))
        assertNull(SearchTerms.leadQuery("+-"))
    }

    @Test fun screenSearch() {
        val s = session("telecaller")
        val idx = ScreenIndex.forSession(s)
        assertEquals("Follow-ups", ScreenIndex.match(idx, "follow").first().title)
        assertEquals("Calling session", ScreenIndex.match(idx, "dialer").first().title)
        assertEquals("Display & text size", ScreenIndex.match(idx, "large text").first().title)
        assertTrue(ScreenIndex.match(idx, "").isEmpty())
        // Admin pages a telecaller can't open are not offered.
        assertTrue(ScreenIndex.match(idx, "settings").none { it.title == "Settings" })
    }

    // ---------- Quick actions ----------

    @Test fun quickActionsFollowRules() {
        assertEquals(QuickAction.entries.toList(), QuickAction.forSession(session("telecaller")))
        val viewer = QuickAction.forSession(session("payment_followup", perms = listOf("payment.followup")))
        assertEquals(emptyList<QuickAction>(), viewer)
        val noVisits = QuickAction.forSession(session("telecaller", mapOf("visits" to false)))
        assertFalse(QuickAction.BookVisit in noVisits)
        assertEquals("Please enter a name.", addLeadProblem(" R ", "9820012345"))
        assertEquals("Enter a phone number with at least 8 digits.", addLeadProblem("Ravi", "98-20"))
        assertNull(addLeadProblem("Ravi Kumar", "+91 98200 12345"))
    }

    // ---------- Permission registry ----------

    @Test fun permissionListPerRole() {
        val device = PermissionRegistry.items(PermContext(34)).map { it.id }
        assertEquals(listOf("notifications", "calls", "microphone", "location", "battery"), device)
        val admin = PermissionRegistry.items(PermContext.of(session("admin"), 34)).map { it.id }
        assertFalse("calls" in admin) // admins are never tracked
        val employee = PermissionRegistry.items(PermContext.of(session("telecaller"), 34)).map { it.id }
        assertTrue("calls" in employee)
        val noCalls = PermissionRegistry.items(PermContext.of(session("telecaller", mapOf("calls" to false)), 34)).map { it.id }
        assertFalse("calls" in noCalls)
    }

    @Test fun featuresPlugInTheirItems() {
        val alarm = object : PermissionItem {
            override val id = "alerts.exact_alarm"
            override val title = "Exact alarms"
            override val why = "Follow-up alarms ring on time."
            override val icon = Icons.Outlined.Alarm
            override val order = 15
            override fun appliesTo(ctx: PermContext) = ctx.sdk >= 31
            override fun isGranted(context: Context) = false
            override fun request(context: Context): PermRequest = PermRequest.Screen { Intent("x") }
        }
        PermissionRegistry.register(alarm)
        assertEquals(listOf("notifications", "alerts.exact_alarm", "calls"), PermissionRegistry.items(PermContext(34)).map { it.id }.take(3))
        assertFalse(PermissionRegistry.items(PermContext(30)).any { it.id == alarm.id })
        // Same id again replaces it; a feature can also replace a core line.
        PermissionRegistry.register(alarm)
        assertEquals(1, PermissionRegistry.all().count { it.id == alarm.id })
        PermissionRegistry.unregister(alarm.id)
        assertEquals(CorePermissions.ALL.size, PermissionRegistry.all().size)
    }

    // ---------- Large text, update ----------

    @Test fun largeText() {
        assertEquals(1.0f, scaledFont(1.0f, false), 0.0001f)
        assertEquals(1.18f * 1.3f, scaledFont(1.3f, true), 0.0001f)
        assertEquals("12.4 MB", AppUpdater.sizeText((12.4 * 1024 * 1024).toLong()))
        assertEquals("", AppUpdater.sizeText(0))
        assertEquals(0.5f, Progress(50, 100).fraction!!, 0.0001f)
        assertNull(Progress(50, 0).fraction)
    }

    private class FakeUpdater(var allowed: Boolean = true) : Updater {
        val installed = mutableListOf<File>()
        override fun canInstall() = allowed
        override fun allowInstallsIntent() = Intent("settings")
        override suspend fun download(version: String, onProgress: (Progress) -> Unit): File {
            onProgress(Progress(5, 10)); onProgress(Progress(10, 10))
            return File("Archstone-Connect-$version.apk")
        }
        override suspend fun install(file: File): InstallResult { installed += file; return InstallResult.Done }
    }

    @Test fun updateFlow() {
        val up = FakeUpdater()
        val vm = UpdateViewModel("2.0", { AppInfo(AndroidRelease("2.1", 12_000_000)) }, up)
        assertEquals(UpdateState.Available("2.1", 12_000_000, null), vm.state.value)
        vm.download()
        val s = vm.state.value
        assertTrue(s is UpdateState.Ready && !s.needsPermission)
        assertEquals(listOf(File("Archstone-Connect-2.1.apk")), up.installed)

        // "Install unknown apps" not allowed yet: wait for it, then install when the person comes back.
        val blocked = FakeUpdater(allowed = false)
        val vm2 = UpdateViewModel("2.0", { AppInfo(AndroidRelease("2.1")) }, blocked)
        vm2.download()
        assertTrue((vm2.state.value as UpdateState.Ready).needsPermission)
        assertTrue(blocked.installed.isEmpty())
        blocked.allowed = true
        vm2.recheckPermission()
        assertEquals(1, blocked.installed.size)

        assertEquals(UpdateState.UpToDate("2.0"), UpdateViewModel("2.0", { AppInfo(AndroidRelease("2.0")) }, up).state.value)
        assertEquals(UpdateState.UpToDate("2.0"), UpdateViewModel("2.0", { AppInfo(null) }, up).state.value)
    }
}
