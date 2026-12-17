package com.archstone.connect.ui.admin

import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.admin.broadcasts.BroadcastsScreen
import com.archstone.connect.ui.admin.marketing.MarketingScreen
import com.archstone.connect.ui.admin.routing.LeadRoutingScreen
import androidx.compose.ui.test.performScrollToNode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Screenshots of Marketing AI (every tab and a brief), Broadcasts (lists and both editors) and Lead routing (every tab, the mapping form). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class GrowthScreensTest(dark: Boolean) : AdminShots(dark) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }

    private fun marketing(tab: String) = show { MarketingScreen(graph, admin, onBack = {}, initialTab = tab) }

    @Test fun marketingTeam() {
        marketing("team")
        waitFor("Marketing Director")
        shot("marketing_01_team")
        scrollTo("Performance Analyst")
        shot("marketing_01b_team_more")
    }

    @Test fun marketingBriefs() {
        marketing("briefs")
        waitFor("Skyline Tower B pre-launch")
        shot("marketing_02_briefs")
        tap("Skyline Tower B pre-launch", substring = true)
        waitFor("Pune")
        shot("marketing_03_brief_plan")
    }

    @Test fun marketingApprovals() {
        marketing("approvals")
        waitFor("Create the approved plan in Meta")
        shot("marketing_04_approvals")
    }

    @Test fun marketingResults() {
        marketing("results")
        waitFor("Skyline Tower B · Leads")
        shot("marketing_05_results")
        scrollTo("Harbour Square · Ready to move")
        shot("marketing_05b_results_campaigns")
    }

    @Test fun marketingReports() {
        marketing("reports")
        waitFor("Marketing AI")
        compose.waitForIdle()
        shot("marketing_06_reports")
    }

    @Test fun marketingKnowledge() {
        marketing("knowledge")
        waitFor("Marketing AI")
        compose.waitForIdle()
        shot("marketing_07_knowledge")
    }

    @Test fun broadcasts() {
        show { BroadcastsScreen(graph, admin, onBack = {}) }
        waitFor("Harbour Square offer")
        // 3.0 type is taller, so the second broadcast sits below the fold of the lazy list: scroll it in.
        compose.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).performScrollToNode(androidx.compose.ui.test.hasText("Year-end site visit invite"))
        waitFor("Year-end site visit invite")
        shot("broadcasts_01_list")
        tap("New broadcast")
        compose.waitForIdle()
        shot("broadcasts_02_new_broadcast")
    }

    @Test fun templates() {
        show { BroadcastsScreen(graph, admin, onBack = {}, initialTab = "templates") }
        waitFor("payment_reminder")
        shot("broadcasts_03_templates")
        tap("New template")
        compose.waitForIdle()
        shot("broadcasts_04_new_template")
    }

    private fun routing(tab: String) = show { LeadRoutingScreen(graph, admin, onBack = {}, initialTab = tab) }

    @Test fun routingCampaigns() {
        routing("campaigns")
        waitFor("Skyline Tower B · Leads")
        shot("routing_01_campaigns")
    }

    @Test fun routingRules() {
        routing("rules")
        waitFor("Meta Skyline form to closing team")
        shot("routing_02_mappings")
        tap("New mapping")
        compose.waitForIdle()
        shot("routing_03_new_mapping")
    }

    @Test fun routingMeta() {
        routing("meta")
        waitFor("Archstone Homes Pune")
        shot("routing_04_meta_pages")
    }

    @Test fun routingFeedback() {
        routing("feedback")
        waitFor("Qualified")
        shot("routing_05_meta_feedback")
    }
}
