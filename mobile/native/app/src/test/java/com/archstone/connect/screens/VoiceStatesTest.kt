package com.archstone.connect.screens

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.archstone.connect.data.ToolUse
import com.archstone.connect.ui.assistant.AssistantActions
import com.archstone.connect.ui.assistant.AssistantContent
import com.archstone.connect.ui.assistant.AssistantNav
import com.archstone.connect.ui.assistant.AssistantUi
import com.archstone.connect.ui.assistant.ChatLine
import com.archstone.connect.ui.assistant.Phase
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.archstone.connect.voice.VoiceHub
import com.archstone.connect.voice.VoiceLang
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

/**
 * Section E screenshots: the assistant listening (live words, level meter, silence countdown), holding to talk,
 * writing the clip down, thinking, speaking, checking a change before it is sent, and the blocked-mic note.
 * Written to app/screenshots/voice_*_{light,dark}.png by `gradlew recordRoborazziDebug`.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class VoiceStatesTest(private val dark: Boolean) {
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

    private val actions = AssistantActions(
        ask = {}, mic = {}, stop = {}, newChat = {}, mute = {}, read = {}, pickLang = {}, wake = {},
        confirm = { _, _, _ -> }, cancel = {}, refresh = { _, _ -> },
    )

    private val earlier = listOf(
        ChatLine(1, mine = true, text = "My follow-ups due today"),
        ChatLine(
            2, mine = false,
            text = "You have 4 follow-ups due today. Start with Imran Shaikh (Hot, 4 BHK at Skyline) at 11:30 am.",
            tools = listOf(ToolUse("list_followups", "Checked your follow-ups")),
        ),
    )

    private fun shot(name: String, ui: AssistantUi) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock) {
                ArchstoneTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        AssistantContent(
                            ui = ui, config = FakeData.voiceConfig.copy(languages = listOf("en", "hi", "mr")), lang = VoiceLang.En,
                            wakeUi = VoiceHub.WakeUi.Paused, wakeOn = true, wakeAllowed = true, voiceAllowed = true,
                            role = FakeData.me.user.role, nav = AssistantNav(back = {}), actions = actions,
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/voice_${name}_$mode.png")
    }

    @Test fun listening() = shot(
        "1_listening",
        AssistantUi(lines = earlier, phase = Phase.Listening, partial = "show me site visits for this saturday", level = 0.72f, countdownMs = 1_600),
    )

    @Test fun holding() = shot("2_holding", AssistantUi(lines = earlier, phase = Phase.Listening, level = 0.55f, holding = true))

    @Test fun writingDown() = shot(
        "3_writing_down",
        AssistantUi(lines = earlier + ChatLine(3, mine = true, text = "nau aath do saat wale lead ka status batao"), phase = Phase.Thinking,
            step = "Writing down what you said…", transcribing = true),
    )

    @Test fun thinking() = shot(
        "4_thinking",
        AssistantUi(lines = earlier + ChatLine(3, mine = true, text = "Site visits this Saturday"), phase = Phase.Thinking, step = "Checking site visits…"),
    )

    @Test fun speaking() = shot(
        "5_speaking",
        AssistantUi(
            lines = earlier + ChatLine(3, mine = true, text = "Site visits this Saturday") +
                ChatLine(4, mine = false, text = "3 site visits are booked for Saturday: Rohan Mehta at 11 am, Aditya Rao at 1 pm and Sneha Kulkarni at 4 pm."),
            phase = Phase.Speaking, reading = 4,
        ),
    )

    @Test fun review() = shot(
        "6_review_change",
        AssistantUi(lines = earlier, phase = Phase.Review, review = "Move Imran Shaikh to site visit booked and remind me at 6 pm"),
    )

    @Test fun micBlocked() = shot(
        "7_mic_blocked",
        AssistantUi(lines = earlier, status = "Mic blocked — open Settings and allow the microphone for Archstone.", micBlocked = true),
    )

    @Test fun inCall() = shot(
        "8_in_call",
        AssistantUi(lines = earlier, status = "Finish your call first. The assistant can't listen during a call."),
    )
}
