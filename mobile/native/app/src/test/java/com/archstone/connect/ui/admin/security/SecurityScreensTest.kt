package com.archstone.connect.ui.admin.security

import com.archstone.connect.waitUntilDrawn
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
import com.archstone.connect.screens.ScreenshotApp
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
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

/** The fake CRM for the admin-security screens: the real response shapes from [SecurityFixtures]. */
class SecurityCrm : Dispatcher() {
    val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    private fun ok(json: String) = MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(json)
    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.path ?: ""
        calls += "${request.method} $path"
        val p = path.substringBefore('?')
        return when {
            p == "/api/settings" -> ok(SecurityFixtures.SETTINGS)
            p == "/api/ai-provider" -> ok("""{"choice":"auto","using":"claude","claude":true,"gemini":true}""")
            p == "/api/claude-connector" -> ok("""{"enabled":true,"address":"https://crm.example/mcp","allowed":true,"can_manage":true,"mine":[],
                "connections":[{"id":3,"user_id":7,"user_name":"Asha Patil","client_name":"Claude","connected_at":"2026-12-10 05:00:00","last_used_at":"2026-12-14 04:00:00"}]}""")
            p == "/api/security/admin-2fa" -> ok("""{"required":true,"demo":false}""")
            p == "/api/security/screen" -> ok("""{"block":true,"watermark":false,"alerts":true}""")
            p == "/api/security/captures" -> ok("""{"rows":[{"id":1,"at":"2026-12-14 05:40:00","user_id":7,"name":"Asha Patil","role":"telecaller","kind":"screenshot","where":"Android app","device":"Samsung SM-A546","screen":"Lead detail","ip":""}]}""")
            p == "/api/security/logins" -> ok(SecurityFixtures.LOGINS)
            p == "/api/security/flags" -> ok(SecurityFixtures.FLAGS)
            p == "/api/security/rules" -> ok(SecurityFixtures.RULES)
            p == "/api/leads-deleted" -> ok("""{"leads":[{"id":42,"name":"Ravi Kumar","source":"Meta Ads","stage":"New","deleted_at":"2026-12-14 05:00:00"},
                {"id":41,"name":"Sneha Joshi","source":"99acres","stage":"Visit","deleted_at":"2026-12-10 05:00:00"}]}""")
            p == "/api/audit" -> ok(SecurityFixtures.AUDIT)
            p == "/api/directory" -> ok("""{"users":[{"id":1,"name":"Priya Shah","role":"admin"},{"id":7,"name":"Asha Patil","role":"telecaller"}]}""")
            else -> MockResponse().setResponseCode(200).setBody("{}")
        }
    }
}

/** Screenshots of the admin-security screens (light and dark), and that each one renders its information. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class SecurityScreensTest(private val dark: Boolean) {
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

    private lateinit var server: MockWebServer
    private lateinit var crm: SecurityCrm
    private lateinit var graph: AppGraph
    private val mode get() = if (dark) "dark" else "light"
    private val clock = Clock.fixed(Instant.parse("2026-12-14T06:30:00Z"), ZoneId.of("Asia/Kolkata"))
    private val admin = Session(Me(User(1, "Priya Shah", "priya@archstone.in", role = "admin", twoFactor = true,
        permissions = listOf("settings.manage", "lead.delete", "audit.view"))))

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        crm = SecurityCrm()
        server = MockWebServer().apply { dispatcher = crm; start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
    }

    @After fun tearDown() {
        graph.live.stop()
        runCatching { server.shutdown() }
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalClock provides clock) {
            ArchstoneTheme(dark = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
        }
    }

    private fun waitFor(text: String) = compose.waitUntilDrawn(20_000) {
        compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun shot(name: String) { compose.waitForIdle(); captureScreenRoboImage("screenshots/${name}_$mode.png") }

    @Test fun integrations() {
        show { SecuritySettingsScreen(graph, admin, onBack = {}, initial = "Integrations") }
        waitFor("WhatsApp Cloud API")
        waitFor("Now using Claude")
        shot("p2_01_integrations")
    }

    @Test fun security() {
        show { SecuritySettingsScreen(graph, admin, onBack = {}, initial = "Security") }
        waitFor("Two-factor login for admins")
        waitFor("Screenshot protection")
        shot("p2_02_security")
    }

    @Test fun deletedLeads() {
        show { SecuritySettingsScreen(graph, admin, onBack = {}, initial = "DeletedLeads") }
        waitFor("Ravi Kumar")
        shot("p2_03_deleted_leads")
    }

    @Test fun auditLog() {
        show { SecuritySettingsScreen(graph, admin, onBack = {}, initial = "AuditLog") }
        waitFor("deleted a lead")
        compose.onAllNodesWithText("deleted a lead", substring = true).onFirst().performClick()
        waitFor("Open lead 42")
        shot("p2_04_audit_log")
    }

    @Test fun securityAlerts() {
        show { SecurityAlertsScreen(graph, admin, onBack = {}) }
        waitFor("Many wrong passwords")
        waitFor("Recent sign-in activity")
        shot("p2_05_security_alerts")
    }

    @Test fun nonAdminSeesTheGate() {
        val telecaller = Session(Me(User(7, "Asha Patil", role = "telecaller")))
        show { SecurityAlertsScreen(graph, telecaller, onBack = {}) }
        waitFor("Only an admin can see security alerts.")
        assert(crm.calls.none { it.contains("/security/") }) { "a non-admin must not ask for alerts" }
    }
}
