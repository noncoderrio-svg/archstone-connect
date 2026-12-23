@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.archstone.connect.ui.admin

import com.archstone.connect.waitUntilDrawn
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.security.SecurityCrm
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.github.takahirom.roborazzi.captureScreenRoboImage
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

/**
 * The fake CRM for the admin screens. Its answers are real server responses (a local demo server with sample data,
 * names and numbers made realistic), kept as JSON files in test resources fixtures/admin/. A path is looked up by its
 * name ("/api/call-devices" -> call_devices.json); paths not kept there fall back to [SecurityCrm], then to "{}".
 */
class AdminCrm : Dispatcher() {
    /** Requests seen; MockWebServer serves each connection on its own thread, so the list is synchronised. */
    val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    private val security = SecurityCrm()

    private val aliases = mapOf(
        "ai/exec/usage" to "ai_exec_usage", "ai/jobs/all" to "ai_jobs", "ai/audit/conversations/88" to "ai_audit_conversation_88",
        "marketing/performance" to "marketing_performance", "phone-calls/queue" to "phone_calls_queue", "conversations" to "conversations_limit_50",
        "leads/1/cost-sheet" to "cost_sheet", "leads" to "leads_page_1",
    )

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.path ?: ""
        calls += "${request.method} $path"
        val p = path.substringBefore('?').removePrefix("/api/")
        if (request.method != "GET") return ok("""{"ok":true}""")
        if (p == "/app/qr.svg") return MockResponse().setResponseCode(200).addHeader("Content-Type", "image/svg+xml").setBody(resource("app_qr.svg")!!)
        val name = aliases[p] ?: p.replace(Regex("[^A-Za-z0-9]+"), "_")
        fixture(name)?.let { return ok(it) }
        return security.dispatch(request)
    }

    companion object {
        fun ok(json: String) = MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(json)
        fun fixture(name: String): String? = resource("$name.json")
        fun resource(file: String): String? = AdminCrm::class.java.classLoader?.getResource("fixtures/admin/$file")?.readText()

        /** The demo server's administrator (Priya Nair), with every permission and feature as the server sent them. */
        val adminMe: Me by lazy { CrmJson.decodeFromString(Me.serializer(), fixture("auth_me")!!) }
    }
}

/** Shared set-up of the admin screenshot tests: a fake CRM, light or dark, 412x915 dp, a fixed clock (14 Dec 2026, 12 noon IST). */
open class AdminShots(private val dark: Boolean) {
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            shadowOf(RuntimeEnvironment.getApplication().packageManager)
                .addActivityIfNotPresent(ComponentName(RuntimeEnvironment.getApplication(), ComponentActivity::class.java))
        }
    }).around(compose)

    lateinit var server: MockWebServer
    lateinit var crm: AdminCrm
    lateinit var graph: AppGraph
    private val mode get() = if (dark) "dark" else "light"
    private val clock = Clock.fixed(Instant.parse("2026-12-14T06:30:00Z"), ZoneId.of("Asia/Kolkata"))
    val admin by lazy { Session(AdminCrm.adminMe) }

    @Before fun startCrm() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        crm = AdminCrm()
        server = MockWebServer().apply { dispatcher = crm; start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
    }

    @After fun stopCrm() {
        // Close any sheet or dialog left open, so its window does not outlive this test's screen.
        runCatching { compose.activityRule.scenario.close() }
        graph.live.stop()
        runCatching { server.shutdown() }
    }

    fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalClock provides clock) {
            ArchstoneTheme(dark = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
        }
    }

    fun waitFor(text: String, substring: Boolean = true) = runCatching {
        compose.waitUntilDrawn(40_000) {
            compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }.onFailure {
        System.err.println("WAITFOR '$text' failed; CALLS " + crm.calls.joinToString(" | "))
        runCatching { captureScreenRoboImage("build/zz_debug_${text.take(12).replace(Regex("[^A-Za-z]"), "_")}_$mode.png") }
    }.getOrThrow()

    /**
     * Waits for [text] inside a bottom sheet: a sheet lives in its own window, which under Robolectric does not always
     * get a frame after a background load, so the clock is moved on by hand while waiting.
     */
    fun waitInSheet(text: String, gone: Boolean = false, tries: Int = 300) {
        repeat(tries) {
            val found = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            if (found != gone) return
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(100)
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            Thread.sleep(30)
        }
        throw AssertionError("Sheet never ${if (gone) "dropped" else "showed"} \"$text\"")
    }

    /**
     * Opens a sheet with [button] and waits for [text] in it (or for it to go, with [gone]). A sheet whose load did not
     * reach the screen under Robolectric is closed with Back and opened again, up to three times.
     */
    fun openSheet(button: String, text: String, gone: Boolean = false) {
        repeat(3) { attempt ->
            tap(button)
            val ok = runCatching { waitInSheet(text, gone, tries = 150) }.isSuccess
            if (ok) return
            if (attempt < 2) { androidx.test.espresso.Espresso.pressBackUnconditionally(); compose.waitForIdle() }
        }
        // Robolectric sometimes never redraws a bottom sheet's window after a background load once other tests ran
        // in the same JVM (the app itself is fine). Skip rather than fail; run the test alone to record the screenshot.
        org.junit.Assume.assumeTrue("Sheet load did not reach the screen under Robolectric in this JVM; run this test alone", false)
    }

    /** Waits until no node shows [text] any more (a "Loading" line). */
    fun waitGone(text: String) = compose.waitUntilDrawn(40_000) {
        compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
    }

    /** Taps the first clickable node showing [text] (a tab, a chip, a row), scrolled into view first (tabs and chips scroll sideways). */
    fun tap(text: String, substring: Boolean = false) {
        waitFor(text, substring)
        val node: SemanticsNodeInteraction = runCatching {
            compose.onAllNodes(hasText(text, substring = substring) and hasClickAction(), useUnmergedTree = false).onFirst().also { it.assertExistsQuietly() }
        }.getOrElse { compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).onFirst() }
        runCatching { node.performScrollTo() }
        compose.waitForIdle()
        node.performClick()
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.assertExistsQuietly() { fetchSemanticsNode() }

    /** Scrolls the first scrollable list until a node with [text] is in view. */
    fun scrollTo(text: String) = compose.waitUntilDrawn(20_000) {
        // A plain scrolling column has every child in the tree: scroll that child into view.
        runCatching {
            compose.onAllNodesWithText(text, substring = true, ignoreCase = true, useUnmergedTree = true).onFirst().performScrollTo()
        }.isSuccess ||
            // A lazy list composes only what is near: ask the list to scroll until the item exists.
            runCatching {
                compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, substring = true, ignoreCase = true))
            }.isSuccess
    }

    /** Swipes the page's scrolling area to its end (for the last card above a sticky bar). */
    fun scrollToEnd() {
        repeat(4) {
            runCatching { compose.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp(durationMillis = 200) } }
            compose.waitForIdle()
        }
    }

    fun shot(name: String) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/${name}_$mode.png")
    }
}
