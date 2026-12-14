package com.archstone.connect.ui.admin

import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.admin.costsheet.CostSheetScreen
import com.archstone.connect.ui.admin.dialer.DialerNav
import com.archstone.connect.ui.admin.dialer.DialerScreen
import com.archstone.connect.ui.admin.monitor.MonitorNav
import com.archstone.connect.ui.admin.monitor.MonitorScreen
import com.archstone.connect.ui.admin.permissions.RolePermissionsScreen
import com.archstone.connect.ui.admin.permissions.UserPermissionsScreen
import com.archstone.connect.ui.admin.workplace.WorkplaceScreen
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Screenshots of the ops pages: Duty & Bulletin, Monitor, Calling lists, Permissions and the Cost sheet, light and dark. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class OpsScreensTest(dark: Boolean) : AdminShots(dark) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }

    @Test fun duty() {
        show { WorkplaceScreen(graph, admin, onBack = {}) }
        waitFor("Neha Deshpande")
        shot("workplace_01_duty")
        tap("Weekly off & shift")
        compose.waitForIdle()
        shot("workplace_02_shift_sheet")
    }

    @Test fun dutyMarkAbsent() {
        show { WorkplaceScreen(graph, admin, onBack = {}) }
        waitFor("Neha Deshpande")
        tap("Mark absent")
        compose.waitForIdle()
        shot("workplace_03_mark_absent_sheet")
    }

    @Test fun bulletin() {
        show { WorkplaceScreen(graph, admin, onBack = {}) }
        waitFor("Neha Deshpande")
        tap("Bulletin")
        waitFor("December target")
        shot("workplace_04_bulletin")
        tap("New message")
        compose.waitForIdle()
        shot("workplace_05_new_message")
    }

    private val monitorNav = MonitorNav(back = {}, openLead = {}, openInbox = {})

    @Test fun monitorChats() {
        show { MonitorScreen(graph, admin, monitorNav) }
        waitFor("Sana Qureshi")
        shot("monitor_01_all_chats")
        tap("Sana Qureshi", substring = true)
        waitFor("Please share the brochure")
        shot("monitor_02_chat")
    }

    @Test fun monitorLive() {
        show { MonitorScreen(graph, admin, monitorNav) }
        waitFor("Sana Qureshi")
        tap("Live")
        waitFor("Vikram Joshi")
        shot("monitor_03_live")
        scrollTo("Lead created from Sheet Upload")
        shot("monitor_03b_live_feed")
    }

    @Test fun monitorNumbers() {
        show { MonitorScreen(graph, admin, monitorNav) }
        waitFor("Sana Qureshi")
        tap("WhatsApp numbers")
        waitFor("+919890090010", substring = true)
        shot("monitor_04_numbers")
    }

    private val dialerNav = DialerNav(back = {}, openLead = {})

    @Test fun dialerLists() {
        show { DialerScreen(graph, admin, dialerNav) }
        waitFor("Skyline expo walk-ins")
        shot("dialer_01_lists")
        tap("Sharing")
        waitFor("Vikram Joshi")
        shot("dialer_02_sharing")
    }

    @Test fun dialerNewList() {
        show { DialerScreen(graph, admin, dialerNav) }
        waitFor("Skyline expo walk-ins")
        tap("New list")
        compose.waitForIdle()
        shot("dialer_03_new_list")
    }

    @Test fun dialerResplitAndDelete() {
        show { DialerScreen(graph, admin, dialerNav) }
        waitFor("Skyline expo walk-ins")
        tap("Re-split")
        compose.waitForIdle()
        shot("dialer_04_resplit")
    }

    @Test fun dialerDelete() {
        show { DialerScreen(graph, admin, dialerNav) }
        waitFor("Skyline expo walk-ins")
        tap("Delete list")
        compose.waitForIdle()
        shot("dialer_05_delete_list")
    }

    @Test fun rolePermissions() {
        show { RolePermissionsScreen(graph, onBack = {}) }
        waitFor("Telecaller")
        shot("permissions_01_roles")
        scrollTo("Payment Follow-up")
        shot("permissions_01b_roles_more")
    }

    @Test fun userPermissions() {
        show { UserPermissionsScreen(graph, 7, "Vikram Joshi", "telecaller", onBack = {}) }
        waitFor("Vikram Joshi")
        compose.waitForIdle()
        shot("permissions_02_person")
    }

    @Test fun costSheet() {
        show { CostSheetScreen(graph, admin, leadId = 1, unitId = 1, discount = 1.5, onBack = {}) }
        waitFor("Stamp duty")
        shot("cost_sheet_01")
    }
}
