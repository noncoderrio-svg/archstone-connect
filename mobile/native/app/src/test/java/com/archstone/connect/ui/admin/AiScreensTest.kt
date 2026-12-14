package com.archstone.connect.ui.admin

import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToIndex
import com.archstone.connect.data.Session
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.admin.ai.AiAuditScreen
import com.archstone.connect.ui.admin.ai.AiCenterScreen
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Screenshots of the AI Command Center (every section, the command editor) and AI Audit (every tab, an opened chat). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class AiScreensTest(dark: Boolean) : AdminShots(dark) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }

    private val aiAdmin by lazy { Session(AdminCrm.adminMe.copy(aiEnabled = true)) }

    /** Brings a section (list item [index]: band, chips, then the sections in order) to the top, as its jump chip does. */
    private fun section(index: Int, name: String, wait: String) {
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(index)
        compose.waitForIdle()
        waitFor(wait)
        shot(name)
    }

    @Test fun commandCenter() {
        show { AiCenterScreen(graph, onBack = {}, session = aiAdmin, onOpenAudit = {}, onOpenIntegrations = {}) }
        waitFor("AI connections")
        shot("ai_center_01_top")
        section(3, "ai_center_02_brain", "The brain")
        section(4, "ai_center_03_budgets", "Budgets")
        section(5, "ai_center_04_instructions", "Company instructions")
        section(6, "ai_center_05_limits", "Limits")
        section(7, "ai_center_06_changes", "Changes by the AI")
        section(8, "ai_center_07_lookups", "What the AI may look up")
        section(9, "ai_center_08_write_tools", "What the AI may change")
        section(10, "ai_center_09_commands", "Good morning CRM")
        section(11, "ai_center_10_approvals", "Move 3 Skyline leads")
        section(12, "ai_center_11_voice", "Voice")
        section(13, "ai_center_12_prices", "Prices")
        section(14, "ai_center_13_usage", "Usage, last 30 days")
        scrollTo("Tools used")
        shot("ai_center_13b_usage_more")
    }

    @Test fun commandEditor() {
        show { AiCenterScreen(graph, onBack = {}, session = aiAdmin) }
        waitFor("AI connections")
        section(10, "ai_center_09_commands", "Good morning CRM")
        tap("New command")
        waitFor("Start from an example")
        shot("ai_center_14_new_command_sheet")
    }

    @Test fun commandEdit() {
        show { AiCenterScreen(graph, onBack = {}, session = aiAdmin) }
        waitFor("AI connections")
        section(10, "ai_center_09_commands", "Good morning CRM")
        tap("Edit")
        waitFor("Custom command")
        shot("ai_center_15_edit_command")
        scrollTo("Steps")
        shot("ai_center_15b_edit_command_steps")
    }

    @Test fun audit() {
        show { AiAuditScreen(graph, onBack = {}, session = aiAdmin, onOpenCenter = {}) }
        waitFor("Who should I call first today?")
        shot("ai_audit_01_chats")
        tap("Tool calls")
        waitFor("search_leads")
        shot("ai_audit_02_tool_calls")
        tap("Failures")
        waitFor("Gemini answer")
        shot("ai_audit_03_failures")
        tap("Approvals")
        waitFor("reassign_leads")
        shot("ai_audit_04_approvals")
        tap("Admin changes")
        waitFor("command #1")
        shot("ai_audit_05_admin_changes")
        tap("Cost")
        waitFor("Speech to text")
        shot("ai_audit_06_cost")
        scrollTo("Per person per day")
        shot("ai_audit_06b_cost_people")
        tap("Keep data")
        waitFor("What is stored now")
        shot("ai_audit_07_keep_data")
    }

    @Test fun auditChat() {
        show { AiAuditScreen(graph, onBack = {}, session = aiAdmin) }
        waitFor("Who should I call first today?")
        tap("Open chat")
        waitFor("Start with Kabir Malhotra")
        shot("ai_audit_08_chat_opened")
    }
}
