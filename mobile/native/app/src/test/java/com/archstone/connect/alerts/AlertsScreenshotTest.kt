package com.archstone.connect.alerts

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.archstone.connect.screens.FakeData
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.alerts.AlertsSettingsScreen
import com.archstone.connect.ui.alerts.AlertsUi
import com.archstone.connect.ui.alerts.FullScreenAlert
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Strong alerts for the owner's review: the ring screens and the Alerts settings, light and dark. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class AlertsScreenshotTest(private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }

    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            shadowOf(RuntimeEnvironment.getApplication().packageManager)
                .addActivityIfNotPresent(ComponentName(RuntimeEnvironment.getApplication(), ComponentActivity::class.java))
        }
    }).around(compose)

    private val mode get() = if (dark) "dark" else "light"

    private fun shot(name: String, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock) { ArchstoneTheme(dark = dark) { content() } }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/alerts_${name}_$mode.png")
    }

    private val lead = AlertInfo(
        AlertKind.NewLead, leadId = 42, title = "New lead", leadName = "Ravi Kumar", source = "Meta Ads", project = "Archstone Skyline", temperature = "hot",
    )

    @Test fun newLeadFullScreen() = shot("new_lead") {
        FullScreenAlert(lead, withName = true, secondsLeft = 52, onCall = {}, onSnooze = {}, onOpen = {}, onSilence = {})
    }

    @Test fun newLeadOnLockScreen() = shot("new_lead_locked") {
        FullScreenAlert(lead, withName = false, secondsLeft = 52, onCall = {}, onSnooze = {}, onOpen = {}, onSilence = {})
    }

    @Test fun followUpAlarm() = shot("follow_up") {
        FullScreenAlert(
            AlertInfo(AlertKind.FollowUp, leadId = 17, taskId = 301, leadName = "Sneha Joshi", taskType = "call", project = "Archstone Greens", dueAt = FakeData.at(0)),
            withName = true, secondsLeft = 60, onCall = {}, onSnooze = {}, onOpen = {}, onSilence = {},
        )
    }

    private val checker = AlertPermissionCatalog.items(sdk = 34, manufacturer = "Xiaomi")

    @Test fun settingsSomeMissing() = shot("settings") {
        val perms = checker.map { item ->
            when (item.key) {
                AlertPermKey.FullScreen -> AlertPermStatus(item, false, "Alerts show as a banner only.")
                AlertPermKey.Autostart -> AlertPermStatus(item, false)
                AlertPermKey.DoNotDisturb -> AlertPermStatus(item, false)
                AlertPermKey.AlarmVolume -> AlertPermStatus(item, true, "Alarm volume 9 of 15.")
                else -> AlertPermStatus(item, true)
            }
        }
        AlertsSettingsScreen(AlertsUi(settings = AlertSettings(quietEnabled = true), perms = perms, soundsLoading = false), onBack = {})
    }

    @Test fun settingsAllReady() = shot("settings_ready") {
        val perms = AlertPermissionCatalog.items(sdk = 34, manufacturer = "samsung").map {
            AlertPermStatus(it, true, if (it.key == AlertPermKey.AlarmVolume) "Alarm volume 9 of 15." else null)
        }
        AlertsSettingsScreen(AlertsUi(settings = AlertSettings(loudness = Loudness.Normal, minutesBefore = 10), perms = perms, soundsLoading = false), onBack = {})
    }
}
