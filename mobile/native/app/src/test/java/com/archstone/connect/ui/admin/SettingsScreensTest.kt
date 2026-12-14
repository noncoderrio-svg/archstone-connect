package com.archstone.connect.ui.admin

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.admin.settings.SettingsScreen
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Screenshots of Settings: the hub and every tab it opens natively (light and dark, realistic sample data). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class SettingsScreensTest(dark: Boolean) : AdminShots(dark) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }

    private fun settings(tab: String? = null) = show { SettingsScreen(graph, admin, onBack = {}, initialTab = tab) }

    @Test fun hub() {
        settings()
        waitFor("Mobile app")
        shot("settings_01_hub")
        scrollTo("Last automatic backup")
        shot("settings_01b_hub_bottom")
    }

    @Test fun hubSearch() {
        settings()
        waitFor("Mobile app")
        compose.onNode(hasSetTextAction()).performTextInput("quiet")
        waitFor("Has: Quiet lead")
        shot("settings_01c_hub_search")
    }

    @Test fun features() {
        settings("Features")
        waitFor("Site visits")
        shot("settings_02_features")
        scrollTo("Reset everyone")
        scrollToEnd()
        shot("settings_02b_features_bottom")
    }

    @Test fun mobileApp() {
        settings("Mobile app")
        waitFor("Version 2.0")
        shot("settings_03_mobile_app")
        scrollTo("Copy link")
        scrollToEnd()
        shot("settings_03b_mobile_app_qr")
    }

    @Test fun rules() {
        settings("Rules")
        waitFor("Office opens")
        shot("settings_04_rules")
        scrollTo("Default payment plan")
        waitFor("Booking amount")
        shot("settings_04b_rules_payment_plan")
        scrollTo("Lead scoring")
        waitFor("Budget shared")
        shot("settings_04c_rules_scoring")
    }

    @Test fun labels() {
        settings("Labels")
        waitFor("Hot Buyer")
        shot("settings_05_labels")
    }

    @Test fun callsAndAi() {
        settings("Calls and AI")
        waitFor("Which calls are synced")
        shot("settings_06_calls_ai")
        tap("AI analysis")
        waitFor("When the AI runs")
        shot("settings_06b_calls_ai_analysis")
    }

    @Test fun alerts() {
        settings("Alerts")
        waitFor("Follow-up reminders")
        shot("settings_07_alerts")
        scrollTo("Spoken alerts")
        shot("settings_07b_alerts_spoken")
    }

    @Test fun sounds() {
        settings("Sounds")
        waitFor("Office bell")
        shot("settings_08_sounds")
        scrollTo("Use company default")
        shot("settings_08b_sounds_mine")
    }

    @Test fun workflows() {
        settings("Workflows")
        waitFor("Call new Meta leads in 5 minutes")
        shot("settings_09_workflows")
        tap("New rule")
        waitFor("Rule name")
        shot("settings_09b_workflow_new_rule")
    }

    @Test fun automations() {
        settings("Automations")
        waitFor("Instant welcome")
        waitFor("Change template")
        shot("settings_10_automations")
    }

    @Test fun reports() {
        settings("Reports")
        waitFor("Send a daily report")
        waitFor("Rohan Kulkarni")
        shot("settings_11_reports")
    }
}
