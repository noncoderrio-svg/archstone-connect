package com.archstone.connect.ui.admin

import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.admin.calls.AdminCallsScreen
import com.archstone.connect.ui.admin.calls.CallsAdminRules.Tab
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Screenshots of the calls admin tabs (Review queue, Phones, Trash, Access) and their sheets, light and dark. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class CallsAdminScreensTest(dark: Boolean) : AdminShots(dark) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }

    private fun calls(tab: Tab) = show { AdminCallsScreen(graph, admin, onBack = {}, start = tab) }

    @Test fun reviewQueue() {
        calls(Tab.Queue)
        waitFor("+91 98765 43210")
        shot("calls_admin_01_review_queue")
        scrollTo("+91 99230 11880")
        shot("calls_admin_01b_review_queue_more")
    }

    @Test fun reviewQueueSheets() {
        calls(Tab.Queue)
        waitFor("+91 98765 43210")
        tap("Create lead")
        waitFor("Create lead and link call")
        shot("calls_admin_02_create_lead_sheet")
    }

    @Test fun reviewQueueLink() {
        calls(Tab.Queue)
        waitFor("+91 98765 43210")
        tap("Link to a lead")
        compose.waitForIdle()
        shot("calls_admin_03_link_sheet")
    }

    @Test fun reviewQueueSetAside() {
        calls(Tab.Queue)
        waitFor("+91 98765 43210")
        tap("Not a customer")
        waitFor("Set aside")
        shot("calls_admin_04_set_aside_sheet")
    }

    @Test fun ignoredNumbers() {
        calls(Tab.Queue)
        waitFor("+91 98765 43210")
        tap("Ignored numbers")
        waitFor("Courier (Blue Dart)")
        shot("calls_admin_05_ignored_numbers")
    }

    @Test fun phones() {
        calls(Tab.Phones)
        waitFor("Vikram work phone")
        shot("calls_admin_06_phones")
        scrollTo("Rahul work phone")
        shot("calls_admin_06b_phones_more")
    }

    @Test fun phoneDetails() {
        calls(Tab.Phones)
        waitFor("Vikram work phone")
        openSheet("Details and tests", "Maker and model")
        shot("calls_admin_07_phone_details")
    }

    @Test fun phoneReassign() {
        calls(Tab.Phones)
        waitFor("Vikram work phone")
        openSheet("Give to someone else", "Loading", gone = true)
        shot("calls_admin_08_phone_reassign")
    }

    @Test fun trash() {
        calls(Tab.Trash)
        waitFor("Recording: Meera Iyer")
        shot("calls_admin_09_trash")
    }

    @Test fun access() {
        calls(Tab.Access)
        waitFor("Who can listen and download")
        shot("calls_admin_10_access")
        scrollTo("People set differently from their role")
        shot("calls_admin_10b_access_delete_people")
    }
}
