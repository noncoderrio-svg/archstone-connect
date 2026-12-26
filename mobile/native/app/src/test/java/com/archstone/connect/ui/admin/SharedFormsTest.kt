package com.archstone.connect.ui.admin

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.admin.routing.LeadRoutingScreen
import com.archstone.connect.ui.admin.settings.SettingsScreen
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Shared leads in the admin's forms: a routing rule that sends each new lead to several people, and the switch with its limits. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi", application = ScreenshotApp::class)
class SharedFormsTest(dark: Boolean) : AdminShots(dark) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }

    private val puts: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    /** The usual fake CRM, with sharing switched on and the first mapping sent to everyone chosen. */
    private fun sharing() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                if (path == "/api/shared-leads/settings") {
                    if (request.method != "GET") puts += request.body.readUtf8()
                    return AdminCrm.ok("""{"settings":{"enabled":true,"max_people":5,"gap_minutes":60,"daily_limit":3}}""")
                }
                if (path == "/api/routing" && request.method == "GET") return AdminCrm.ok(AdminCrm.fixture("routing")!!.replaceFirst("\"mode\": \"round_robin\"",
                    "\"mode\": \"selected\", \"people_projects\": [{\"user_id\": 5, \"project_id\": 1, \"is_main\": 1}, {\"user_id\": 6, \"project_id\": null, \"is_main\": 0}]"))
                return crm.dispatch(request)
            }
        }
    }

    @Test fun aRuleForEveryoneChosen() {
        sharing()
        show { LeadRoutingScreen(graph, admin, onBack = {}, initialTab = "rules") }
        waitFor("Shared with: ")
        shot("shared_12_rules")
        tap("Edit")
        waitInSheet("How to share")
        waitInSheet("Always the main person")
        scrollTo("How to share")
        shot("shared_13_rule_form")
        scrollTo("Project for ")
        shot("shared_14_rule_people")
    }

    @Test fun theSwitchAndItsLimits() {
        sharing()
        show { SettingsScreen(graph, admin, onBack = {}, initialTab = "Features") }
        waitFor("Site visits")
        waitFor("Let several people work one lead")
        scrollTo("Save shared leads")
        compose.onAllNodesWithText("Save shared leads", substring = true).onFirst().assertIsDisplayed()
        shot("shared_15_settings")
        assertTrue("nothing is saved by looking", puts.isEmpty())
    }
}
