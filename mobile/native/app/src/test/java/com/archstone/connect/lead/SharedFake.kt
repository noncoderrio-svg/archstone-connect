package com.archstone.connect.lead

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Me
import com.archstone.connect.data.User
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest

/** Answers of the shared-lead routes (docs/SHARED-LEADS-SPEC.md section 9). Demo data only. */
object SharedJson {
    val admin = Me(
        user = User(id = 1, name = "Owner", role = "admin", permissions = listOf("lead.reassign", "unit.book", "booking.manage", "recording.listen", "recording.manage")),
        features = mapOf("projects" to true, "bookings" to true, "approvals" to true, "visits" to true, "calls" to true, "ai" to false, "kyc" to false, "kyc_docs" to false),
    )

    const val page = """{"lead":{"id":101,"name":"Rahul Deshmukh","stage":"Site Visit Scheduled","stopped":false,"main_user_id":9},"shared":true,"can_edit":true,"sharing_on":true,"max_people":5,
      "safety":{"gap_minutes":60,"daily_limit":3,"calls_today":2,"last_call_at":"2026-12-14 05:10:00","last_caller":"Vikram Joshi","next_free_at":null},
      "people":[
        {"user_id":9,"name":"Vikram Joshi","role":"telecaller","main":true,"status":"active","closed_reason":"","closed_at":null,"added_at":"2026-12-10 05:00:00","added_via":"rule","project":{"id":1,"name":"Archstone Riverside"},
         "stage":"Site Visit Scheduled","lost_reason":"","temperature":"Hot","score":78,"labels":["Investor"],"last_result":"Interested","first_response_minutes":6,"calls":4,"connected":3,"talk_seconds":512,
         "last_call_at":"2026-12-14 05:10:00","recordings":1,"visits":1,"next_visit_at":"2026-12-20 05:30:00","next_follow_up":{"id":91,"type":"Call back","due_at":"2026-12-15 04:30:00"},"held_until":null,
         "details":{"notes":"Prefers the east wing","email":"","configuration":"","budget_lakhs":175,"preferred_location":"","timeline":"","profile":{"funding":"Loan"}}},
        {"user_id":12,"name":"Neha Deshpande","role":"telecaller","main":false,"status":"active","closed_reason":"","added_at":"2026-12-12 05:00:00","added_via":"admin","project":{"id":2,"name":"Archstone Heights"},
         "stage":"Contacted","temperature":"Cold","score":20,"labels":["NRI"],"last_result":"Call Back","first_response_minutes":40,"calls":1,"connected":0,"talk_seconds":0,
         "last_call_at":"2026-12-13 12:40:00","recordings":0,"visits":0,"next_visit_at":null,"next_follow_up":null,"held_until":null,
         "details":{"notes":"","email":"","configuration":"","budget_lakhs":null,"preferred_location":"","timeline":"","profile":{}}},
        {"user_id":15,"name":"Kiran More","role":"closing_manager","main":false,"status":"closed","closed_reason":"do_not_contact","closed_at":"2026-12-13 10:00:00","added_at":"2026-12-12 05:00:00","added_via":"admin","project":null,
         "stage":"Contacted","temperature":"Warm","score":45,"labels":[],"last_result":"Not Interested","calls":1,"connected":1,"talk_seconds":45,"last_call_at":"2026-12-13 09:50:00","recordings":0,"visits":0,"next_follow_up":null}
      ],
      "earlier":[{"user_id":22,"name":"Meera","calls":1,"talk_seconds":40,"last_at":"2026-12-09 08:00:00"}]}"""

    /** What a manager with one person here gets: only that person, and nothing that says there are others. */
    val oneCardPage = managerPage(false)
    /** The same with two of their own people on the lead. */
    val managerPage = managerPage(true)
    private fun managerPage(two: Boolean) = """{"lead":{"id":101,"name":"Rahul Deshmukh","stage":"Contacted","stopped":false},"can_edit":false,
      "people":[{"user_id":12,"name":"Neha Deshpande","role":"telecaller","status":"active","closed_reason":"","added_at":"2026-12-12 05:00:00","project":{"id":2,"name":"Archstone Heights"},
        "stage":"Contacted","temperature":"Cold","score":20,"labels":[],"last_result":"Call Back","calls":1,"connected":0,"talk_seconds":0,"last_call_at":"2026-12-13 12:40:00","recordings":0,"visits":0,"next_follow_up":null}${if (two) TEAMMATE else ""}],"earlier":[]}"""
    private const val TEAMMATE = """,{"user_id":16,"name":"Farhan Ali","role":"telecaller","status":"active","closed_reason":"","added_at":"2026-12-12 05:00:00","project":{"id":1,"name":"Archstone Riverside"},
        "stage":"Not Contacted","temperature":"Cold","score":10,"labels":[],"last_result":"","calls":0,"connected":0,"talk_seconds":0,"recordings":0,"visits":0,"next_follow_up":null}"""

    private const val vikram = """{"id":303,"type":"note","title":"Note added","body":"Wants a high floor","created_at":"2026-12-14 06:12:00","actor_id":9,"actor":"Vikram Joshi","for_user_id":9,"for":"Vikram Joshi"}"""
    private const val neha = """{"id":302,"type":"stage","title":"Stage: Contacted","body":"","created_at":"2026-12-13 12:45:00","actor_id":12,"actor":"Neha Deshpande","for_user_id":12,"for":"Neha Deshpande"}"""
    fun work(person: String?) = """{"rows":[${when (person) { null -> "$vikram,$neha"; "9" -> vikram; "12" -> neha; else -> "" }}],"more":false}"""

    const val options = """{"max_people":5,"on_duty_count":2,"people":[
      {"id":9,"name":"Vikram Joshi","role":"telecaller","on_duty":true,"open_leads":41,"projects":[{"id":1,"name":"Archstone Riverside"}],"default_project_id":1,"on_lead":false},
      {"id":12,"name":"Neha Deshpande","role":"telecaller","on_duty":true,"open_leads":12,"projects":[{"id":2,"name":"Archstone Heights"}],"default_project_id":2,"on_lead":false},
      {"id":15,"name":"Kiran More","role":"closing_manager","on_duty":false,"open_leads":3,"projects":[],"default_project_id":1,"on_lead":false}]}"""

    /** The lead page's answer with (admin) or without (everyone else) the shared-lead fields, and nobody else named live. */
    fun detail(shared: Boolean, canShare: Boolean, admin: Boolean): String {
        val o = CrmJson.parseToJsonElement(LeadJson.detail).jsonObject
        val lead = JsonObject(o.getValue("lead").jsonObject + if (admin) mapOf("shared" to JsonPrimitive(if (shared) 1 else 0)) else emptyMap())
        val live = CrmJson.parseToJsonElement("[]")
        return JsonObject(o + mapOf("lead" to lead, "live" to live) + if (admin) mapOf("can_share" to JsonPrimitive(canShare)) else emptyMap()).toString()
    }
}

/** The CRM as one role sees it: an admin gets the people page, a manager their own person, a caller a plain 404. */
class SharedFake(private val role: String, private val shared: Boolean = true) : Dispatcher() {
    val gets: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
    val posts: MutableList<Triple<String, String, String>> = java.util.concurrent.CopyOnWriteArrayList()

    private fun ok(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private val missing get() = MockResponse().setResponseCode(404).setBody("""{"error":"Not found."}""")

    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        val path = url.encodedPath
        val admin = role == "admin"
        if (request.method != "GET") {
            posts += Triple(request.method.orEmpty(), path, request.body.readUtf8())
            return when {
                path.endsWith("/presence") -> ok("""{"live":[]}""")
                path == "/api/leads/share" -> if (admin) ok("""{"ok":true,"shared":[101],"people":[9,12],"skipped":[]}""") else missing
                path.startsWith("/api/leads/101/people") || path == "/api/leads/101/stop" -> if (admin) ok(SharedJson.page) else missing
                else -> ok("""{"ok":true}""")
            }
        }
        gets += url.toString()
        return when (path) {
            "/api/leads/101" -> ok(SharedJson.detail(shared, canShare = !shared, admin = admin))
            "/api/leads/101/people" -> when (role) { "admin" -> ok(SharedJson.page); "sourcing_manager" -> ok(SharedJson.managerPage); "closing_manager" -> ok(SharedJson.oneCardPage); else -> missing }
            "/api/leads/101/work" -> if (role == "telecaller") missing else ok(SharedJson.work(if (admin) url.queryParameter("person") else "12"))
            "/api/leads/101/calls" -> ok(LeadJson.calls)
            "/api/leads/101/next-action" -> ok("""{"action":"Confirm Sunday's site visit","reason":"Asked for a weekend visit."}""")
            "/api/leads/101/matches" -> ok(LeadJson.matches)
            "/api/leads/101/score" -> ok(LeadJson.score)
            "/api/shared-leads/people-options" -> if (admin) ok(SharedJson.options) else missing
            "/api/directory" -> ok(LeadJson.directory)
            "/api/projects" -> ok(LeadJson.projects)
            "/api/leads-live" -> ok("""{"live":{}}""")
            else -> missing
        }
    }
}
