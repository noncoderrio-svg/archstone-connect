package com.archstone.connect

import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.admin.marketing.Fmt
import com.archstone.connect.ui.admin.marketing.Growth
import com.archstone.connect.ui.admin.marketing.GrowthApi
import com.archstone.connect.ui.admin.marketing.jsonOf
import com.archstone.connect.ui.admin.marketing.list
import com.archstone.connect.ui.admin.marketing.long
import com.archstone.connect.ui.admin.marketing.str
import com.archstone.connect.ui.admin.routing.FeedbackForm
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Admin growth pages (P5): Marketing AI, Broadcasts + templates, Lead routing. Pure rules + the JSON client. */
class GrowthTest {
    private fun j(s: String): JsonElement = CrmJson.parseToJsonElement(s)
    private fun rows(s: String): List<JsonElement> = j(s).jsonArray.toList()

    // ---- formats ----
    @Test fun inrUsesIndianGrouping() {
        assertEquals("₹1,23,456", Fmt.inr(123456.4))
        assertEquals("₹999", Fmt.inr(999.0))
        assertEquals("₹1,00,00,000", Fmt.inr(1e7))
        assertEquals("—", Fmt.inr(null))
    }

    @Test fun pctAndLabels() {
        assertEquals("50%", Fmt.pct(5, 10))
        assertEquals("—", Fmt.pct(5, 0))
        assertEquals("In Meta, paused", Fmt.label("in_meta_paused"))
        assertEquals("Pending approval", Fmt.label("pending_approval"))
    }

    // ---- marketing ----
    @Test fun marketingTonesAndPlanRule() {
        assertEquals(Tone.Ok, Growth.statusTone("live"))
        assertEquals(Tone.Danger, Growth.statusTone("blocked"))
        assertEquals(Tone.Warn, Growth.statusTone("in_meta_paused"))
        assertEquals(Tone.Danger, Growth.agentTone("none", 2))
        assertEquals(Tone.Warn, Growth.agentTone("simulated", 0))
        assertEquals(Tone.Violet, Growth.agentTone("claude", 2))
        assertTrue(Growth.canPlan("planned", "draft"))
        assertFalse(Growth.canPlan("planned", "live"))
        assertFalse(Growth.canPlan("planning", null))
        assertEquals("Has not worked yet", Growth.agentRuns(0, null))
        assertEquals("Worked 1 time, last 5 min ago", Growth.agentRuns(1, "5 min ago"))
        assertEquals("Blocked" to Tone.Danger, Growth.issueBadge("blocked"))
    }

    @Test fun briefValidationMatchesTheWebForm() {
        val ok = Growth.BriefDraft("3", "December visits", "", "50000", "14", "")
        assertNull(Growth.briefProblem(ok))
        assertEquals("The budget must be at least ₹1,000.", Growth.briefProblem(ok.copy(budget = "500")))
        assertEquals("Days must be between 3 and 90.", Growth.briefProblem(ok.copy(days = "120")))
        assertEquals("Choose a project.", Growth.briefProblem(ok.copy(projectId = "")))
        val body = Growth.briefBody(ok)
        assertEquals("3", body["project_id"]!!.jsonPrimitive.content)
        assertEquals("14", body["days"]!!.jsonPrimitive.content)
    }

    // ---- broadcasts ----
    private val campaigns = rows(
        """[{"id":1,"name":"Diwali offer","template_name":"diwali","project_name":"44 West","created_by_name":"Asha","status":"sent","total":100,"sent":90,"read":60,"replied":10,"bookings":1,"created_at":"2026-12-13 10:00:00"},
            {"id":2,"name":"Site visit push","template_name":"visit","project_name":null,"created_by_name":"Ravi","status":"pending_approval","total":50,"sent":0,"read":40,"replied":20,"bookings":3,"created_at":"2026-11-01 10:00:00"}]""",
    )

    @Test fun broadcastFiltersAndSorts() {
        val now = Instant.parse("2026-12-14T10:00:00Z")
        assertEquals(listOf(1L), Growth.filterBroadcasts(campaigns, Growth.BroadcastFilter(q = "diwali 44"), now).map { it.long("id") })
        assertEquals(listOf(2L), Growth.filterBroadcasts(campaigns, Growth.BroadcastFilter(status = "pending_approval"), now).map { it.long("id") })
        assertEquals(listOf(1L), Growth.filterBroadcasts(campaigns, Growth.BroadcastFilter(date = "7d"), now).map { it.long("id") })
        assertEquals(listOf(2L, 1L), Growth.filterBroadcasts(campaigns, Growth.BroadcastFilter(sort = "read"), now).map { it.long("id") })
        assertEquals(listOf(1L, 2L), Growth.filterBroadcasts(campaigns, Growth.BroadcastFilter(sort = "sent"), now).map { it.long("id") })
        assertEquals(150L, Growth.sum(campaigns, "total"))
        assertEquals(listOf("44 West"), Growth.options(campaigns, "project_name"))
        assertEquals("Waiting for approval", Growth.broadcastStatus("pending_approval").label)
        assertEquals("Draft", Growth.broadcastStatus("weird").label)
        assertEquals(2, Growth.BroadcastFilter(q = "x", status = "sent", sort = "read").active)
    }

    @Test fun broadcastBodyCarriesTheSegment() {
        val seg = Growth.Segment(projectId = "4", stages = setOf("Contacted"), temperature = setOf("Hot"), budgetMin = "80", inactiveDays = "30")
        val body = Growth.broadcastBody(" Diwali ", "9", seg, "2026-12-20 04:30:00")
        assertEquals("Diwali", body.str("name"))
        assertEquals(9L, body.long("template_id"))
        val s = body["segment"] as JsonObject
        assertEquals(listOf("Contacted"), s["stages"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("80.0", s["budget_min"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, s["budget_max"])
        assertEquals("30", s["inactive_days"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, Growth.broadcastBody("a", "1", Growth.Segment(), null)["scheduled_at"])
    }

    @Test fun audiencePreviewLines() {
        val p = j("""{"eligible":12,"matched":40,"estimated_cost":96,"excluded":{"no consent":20,"do not contact":8}}""")
        assertEquals("12 people will receive this, from 40 matched. Estimated cost ₹96.", Growth.audienceLine(p))
        assertEquals(listOf("20 left out: no consent", "8 left out: do not contact"), Growth.excludedLines(p))
        assertEquals("0 people will receive this, from 0 matched.", Growth.audienceLine(j("""{"eligible":0,"matched":0,"estimated_cost":null}""")))
    }

    // ---- templates ----
    @Test fun templateRulesMatchTheServer() {
        val good = Growth.TemplateDraft(name = "diwali_offer_2", body = "Hello {{name}}, our Diwali offer is here.")
        assertNull(Growth.templateProblem(good))
        assertEquals("Use lowercase letters, numbers and underscores only (3 to 60).", Growth.templateProblem(good.copy(name = "Diwali Offer")))
        assertEquals("The message needs 10 to 1024 characters.", Growth.templateProblem(good.copy(body = "short")))
        assertEquals("Add a link to the media.", Growth.templateProblem(good.copy(headerType = "IMAGE")))
        assertEquals("Media links must start with https://.", Growth.templateProblem(good.copy(headerType = "IMAGE", headerUrl = "http://x")))
        assertEquals("Website buttons need an https:// link.", Growth.templateProblem(good.copy(buttons = listOf(Growth.TemplateButton("URL", "Open", "www.x")))))
        assertEquals("Call buttons need a number like +919876543210.", Growth.templateProblem(good.copy(buttons = listOf(Growth.TemplateButton("PHONE_NUMBER", "Call", "98200")))))
        assertNull(Growth.templateProblem(good.copy(buttons = listOf(Growth.TemplateButton("PHONE_NUMBER", "Call", "+919820012345")))))
        assertEquals("Use at most 3 buttons.", Growth.templateProblem(good.copy(buttons = List(4) { Growth.TemplateButton(text = "Hi") })))
    }

    @Test fun templateButtonsParseFromTextOrArrayAndBodyDropsQuickReplyValue() {
        val t = j("""{"id":3,"name":"x_y","category":"UTILITY","language":"hi","body":"b","header_type":"NONE","buttons":"[{\"type\":\"URL\",\"text\":\"Open\",\"value\":\"https://a\"}]"}""")
        val d = Growth.templateDraft(t)
        assertEquals("UTILITY", d.category)
        assertEquals(listOf(Growth.TemplateButton("URL", "Open", "https://a")), d.buttons)
        assertEquals(1, Growth.parseButtons(j("""[{"type":"QUICK_REPLY","text":"Yes"}]""")).size)
        val body = Growth.templateBody(d.copy(buttons = listOf(Growth.TemplateButton("QUICK_REPLY", " Yes ", "ignored"))))
        val b = body["buttons"]!!.jsonArray.single() as JsonObject
        assertEquals("Yes", b.str("text")); assertNull(b["value"])
        assertEquals("", body.str("header_url"))
        assertEquals("image", Growth.mediaKind("IMAGE"))
    }

    @Test fun templateFilterAndSyncToast() {
        val ts = rows("""[{"id":1,"name":"diwali","body":"Offer","status":"approved","category":"MARKETING","language":"en"},{"id":2,"name":"reminder","body":"Visit","status":"draft","category":"UTILITY","language":"hi"}]""")
        assertEquals(listOf(2L), Growth.filterTemplates(ts, Growth.TemplateFilter(language = "hi")).map { it.long("id") })
        assertEquals(listOf(1L), Growth.filterTemplates(ts, Growth.TemplateFilter(q = "offer")).map { it.long("id") })
        assertTrue(Growth.canSubmitTemplate("rejected")); assertFalse(Growth.canSubmitTemplate("approved"))
        assertEquals("2 templates updated from Meta", Growth.syncMessage(false, 2))
        assertEquals("Demo mode: nothing to check", Growth.syncMessage(true, 0))
        assertEquals("Already up to date with Meta", Growth.syncMessage(false, 0))
    }

    // ---- routing ----
    @Test fun ruleRoundTripAndLines() {
        val r = j("""{"id":7,"name":"44 West","enabled":1,"priority":10,"match_source":"Meta Ads","match_campaign":"44 West","match_adset":"","match_ad":"","match_form":"Form A","project_id":2,"user_ids":"[3,5]","mode":"workload","people":["Asha","Ravi"]}""")
        val d = Growth.ruleDraft(r)
        assertEquals(setOf(3L, 5L), d.userIds)
        assertTrue(d.enabled); assertTrue(d.canSave)
        assertEquals("Meta Ads · Campaign: 44 West · Form: Form A", Growth.ruleMatchLine(r))
        assertEquals("Fewest open leads: Asha, Ravi", Growth.rulePeopleLine(r))
        val off = Growth.ruleBody(d, enabled = false)
        assertEquals("false", off["enabled"]!!.jsonPrimitive.content)
        assertEquals(listOf("3", "5"), off["user_ids"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("2", off["project_id"]!!.jsonPrimitive.content)
        assertFalse(Growth.RuleDraft(name = "ab", userIds = setOf(1)).canSave)
        assertFalse(Growth.RuleDraft(name = "abc").canSave)
        assertEquals(JsonNull, Growth.ruleBody(Growth.RuleDraft(name = "abc"))["project_id"])
    }

    @Test fun campaignFilterAndBookingShare() {
        val cs = rows("""[{"campaign":"44 West Diwali","source":"Meta Ads","rule":"44 West"},{"campaign":"Google brand","source":"Google Ads","rule":null}]""")
        assertEquals(listOf("Google brand"), Growth.filterCampaigns(cs, Growth.CampaignFilter(mapped = "no")).map { it.str("campaign") })
        assertEquals(listOf("44 West Diwali"), Growth.filterCampaigns(cs, Growth.CampaignFilter(source = "Meta Ads")).map { it.str("campaign") })
        assertEquals(listOf("44 West Diwali"), Growth.filterCampaigns(cs, Growth.CampaignFilter(q = "west")).map { it.str("campaign") })
        assertEquals(25, Growth.bookingShare(1, 4)); assertEquals(0, Growth.bookingShare(0, 0))
    }

    @Test fun feedbackHealthAndBody() {
        val h = Growth.feedbackHealth(j("""{"leads_30_days":250,"coverage":45,"target_rate":12.5}"""), "Qualified")
        assertEquals(listOf(true, false, true), h.map { it.ok })
        assertEquals("Leads reaching Qualified", h[2].label)
        assertEquals("12.5% (Meta asks for 1% to 40%)", h[2].value)
        assertEquals(listOf(null, null, null), Growth.feedbackHealth(j("""{"leads_30_days":0}"""), "Qualified").map { it.ok })
        val f = FeedbackForm.from(j("""{"enabled":true,"dataset_id":"123","test_event_code":"","target":"Qualified","mapping":{"Qualified":"QualifiedLead"},"privacy_confirmed":true,"has_token":true}"""))
        assertEquals(mapOf("Qualified" to "QualifiedLead"), f.mapping)
        assertNull(f.body("")["token"])
        assertEquals("abc", f.body(" abc ").str("token"))
    }

    // ---- JSON client ----
    @Test fun clientSendsJsonAndReadsServerErrors() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"campaigns":[{"id":1}]}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"Use at most 3 buttons."}"""))
        server.enqueue(MockResponse().setResponseCode(204))
        server.start()
        val api = GrowthApi(OkHttpClient(), server.url("/"))
        assertEquals(1, api.get("/campaigns").getOrThrow().list("campaigns").size)
        assertEquals("/api/campaigns", server.takeRequest().path)
        val err = api.post("templates", jsonOf("name" to "x")).exceptionOrNull() as ApiError
        assertEquals(400, err.status); assertEquals("Use at most 3 buttons.", err.message)
        val sent = server.takeRequest()
        assertEquals("POST", sent.method); assertEquals("""{"name":"x"}""", sent.body.readUtf8())
        assertEquals(JsonObject(emptyMap()), api.delete("routing/rules/4").getOrThrow())
        assertEquals("DELETE", server.takeRequest().method)
        server.shutdown()
    }
}
