package com.archstone.connect.lead

import com.archstone.connect.data.Me
import com.archstone.connect.data.User
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest

/** Response shapes copied from server/routes/crm.ts, workplace.ts, sales.ts, partners.ts (demo data only). */
object LeadJson {
    /** GET /leads/:id/calls (web CallHistory). */
    val calls = """{"rows":[
      {"key":"p7","phone_call_id":7,"call_id":null,"source":"phone","direction":"outgoing","type":"outgoing","status":"answered","started_at":"2026-12-14 05:10:00","duration_seconds":312,"duration_exact":true,
       "employee":{"id":9,"name":"Vikram Joshi"},"device":{"id":1,"name":"Galaxy A15"},"number":"+919820012345","number_masked":false,"sim_id":"","match_method":"exact","simulated":false,
       "recording_status":"uploaded","recording":{"id":31,"play_url":"/api/call-recordings/31/play","duration_seconds":310,"size":1900000,"mime":"audio/mp4","simulated":false,"flagged":false,"flag_reason":""},
       "ai":{"status":"done","summary":"Wants a 2 BHK in Baner under 85 L; site visit on Sunday with his wife.","qualification":"warm","interest_level":"high","objections":[],"has_transcript":true,"open_suggestions":1,"simulated":false,"error":""},
       "note":"Send the Diwali price after the visit","tags":["loan","weekend"],"editable":true},
      {"key":"p6","phone_call_id":6,"call_id":null,"source":"phone","direction":"incoming","type":"missed","status":"missed","started_at":"2026-12-13 12:40:00","duration_seconds":0,"duration_exact":true,
       "employee":{"id":9,"name":"Vikram Joshi"},"device":{"id":1,"name":"Galaxy A15"},"number":"+919820012345","number_masked":false,"sim_id":"","match_method":"exact","simulated":false,
       "recording_status":"none","recording":null,"ai":null,"note":"","tags":[],"editable":true}
    ],"total":2,"page":1,"page_size":100,"next_follow_up":{"id":3,"type":"Call back","due_at":"2026-12-15 05:30:00"},
    "counts":{"total":2,"incoming":1,"outgoing":1,"missed":1,"answered":1,"recorded":1,"talk_seconds":312},
    "other_numbers":[{"id":2,"phone":"+919876500011","label":"Wife","source":"manual"}],"can":{"listen":true,"download":true,"manage":true,"edit":true}}"""

    /** GET /leads/:id/score (web ScoreCard). */
    val score = """{"score":72,"temperature":"Warm","lines":{"hot":80,"warm":50},"can_decide":true,
      "factors":[{"key":"budget","label":"Budget given (₹85 L)","points":15},{"key":"project","label":"Interested in Archstone Riverside","points":10},
                 {"key":"calls","label":"Answered 3 calls","points":30},{"key":"stale","label":"No reply for 5 days","points":-5}],
      "suggestions":[{"id":41,"kind":"temperature","value":"Hot","source":"Call AI","reason":"Asked for the booking amount on the last call","created_at":"2026-12-14 05:20:00"}],
      "set_by":null,"events":[{"id":1,"points":30,"reason":"Answered 3 calls","source":"Calls","actor":null,"created_at":"2026-12-14 05:15:00","score_after":72,"temperature_after":"Warm"}]}"""

    /** Site head with every lead-page right (manager notes, handoff, reassign, booking, KYC, partners, erase). */
    val manager = Me(
        user = User(
            id = 7, name = "Asha Patil", role = "site_head",
            permissions = listOf("lead.reassign", "unit.book", "booking.manage", "kyc.view", "partner.manage", "lead.delete", "ai.use", "call.office"),
        ),
        aiEnabled = true,
        features = mapOf("projects" to true, "bookings" to true, "approvals" to true, "kyc" to true, "kyc_docs" to true, "partners" to true, "visits" to true, "ai" to true, "discounts" to true),
    )

    /** A telecaller: no KYC view, no manager note, no reassign. */
    val agent = Me(
        user = User(id = 9, name = "Vikram Joshi", role = "telecaller", permissions = listOf("unit.book")),
        features = mapOf("projects" to true, "bookings" to true, "approvals" to true, "kyc" to true, "kyc_docs" to true, "visits" to true, "ai" to false),
    )

    val detail = """
    {
      "flags": {"enquiries": 2, "duplicate_ids": [], "callers": []},
      "duplicates": [],
      "live": [{"name": "Neha Deshpande", "mode": "viewing"}],
      "lead": {
        "id": 101, "name": "Rahul Deshmukh", "phone": "+919820012345", "email": "rahul.d@example.com", "source": "Meta",
        "stage": "Qualified", "project_id": 1, "configuration": "2 BHK", "budget_lakhs": 85, "preferred_location": "Baner",
        "timeline": "Within 3 months", "owner_id": 9, "presales_id": 9, "partner_id": null, "score": 72, "temperature": "Warm",
        "score_reason": "Asked for price twice", "labels": ["NRI"], "notes": "Prefers east facing", "lost_reason": null,
        "utm_campaign": "Riverside Diwali", "adset": "Pune 30-45", "ad": "Video 2", "form_name": "Riverside enquiry",
        "do_not_contact": 0, "wa_opted_out_at": null, "wa_opt_in": 1, "wa_opt_in_source": "Website form", "unread_count": 0,
        "last_activity_at": "2026-12-14 06:10:00", "created_at": "2026-12-01 09:00:00", "language": "en",
        "profile": "{\"funding\":\"Loan\",\"purpose\":\"Self use\"}", "sentiment": "positive", "intent": "price",
        "owner_name": "Vikram Joshi", "presales_name": "Vikram Joshi", "partner_name": null, "phone_masked": false
      },
      "project": {"id": 1, "name": "Archstone Riverside", "location": "Baner", "rera_number": "", "call_script": "Greet by name. Ask about the visit day.\nOffer the Diwali price.", "objections": "Price high: explain the clubhouse and the payment plan."},
      "calls": [{"id": 5, "status": "completed", "duration_seconds": 184, "created_at": "2026-12-13 11:00:00", "caller": "Vikram Joshi", "has_recording": 1}],
      "protection": null,
      "documents": [
        {"id": 31, "type": "PAN", "filename": "pan-rahul.pdf", "size": 120000, "status": "pending", "in_drive": 0, "created_at": "2026-12-12 10:00:00", "uploaded_by_name": "Vikram Joshi"},
        {"id": 32, "type": "Address proof", "filename": "light-bill.jpg", "size": 340000, "status": "verified", "in_drive": 1, "created_at": "2026-12-12 10:05:00", "uploaded_by_name": "Asha Patil"}
      ],
      "booking": {"id": 41, "status": "active"},
      "timeline": [
        {"id": 3, "type": "call", "title": "Call: Interested", "body": "Wants a Sunday visit", "created_at": "2026-12-14 06:10:00", "actor": "Vikram Joshi"},
        {"id": 2, "type": "manager_note", "title": "Manager note", "body": "Push for the Diwali offer", "created_at": "2026-12-13 12:00:00", "actor": "Asha Patil"},
        {"id": 1, "type": "stage", "title": "Stage: Qualified", "body": "", "created_at": "2026-12-10 09:00:00", "actor": "Vikram Joshi"}
      ],
      "tasks": [{"id": 8, "type": "Call back", "due_at": "2026-12-14 12:30:00", "notes": "After 6 pm", "completed_at": null, "owner_name": "Vikram Joshi"}],
      "visits": [
        {"id": 61, "scheduled_at": "2026-12-20 05:30:00", "status": "Scheduled", "rating": null, "feedback": null, "pickup": 1, "project_name": "Archstone Riverside"},
        {"id": 60, "scheduled_at": "2026-12-06 06:00:00", "status": "Completed", "rating": 4, "feedback": "Liked the clubhouse", "pickup": 0, "project_name": "Archstone Heights"}
      ],
      "approvals": [{"id": 9, "type": "booking", "amount_lakhs": 84, "discount_percent": 1.5, "status": "pending", "created_at": "2026-12-13 15:00:00"}]
    }
    """.trimIndent()

    const val kyc = """{"pan":"ABCPE1234F","aadhaar":"XXXX XXXX 0124","aadhaar_also_on":[204]}"""
    const val matches = """{"homes":[{"id":11,"project_id":1,"project_name":"Archstone Riverside","tower":"A","number":"1203","configuration":"2 BHK","price_lakhs":84,"score":92,"reasons":["Fits the budget","2 BHK","Baner"]},{"id":14,"project_id":2,"project_name":"Archstone Heights","tower":"C","number":"804","configuration":"2 BHK","price_lakhs":79,"score":74,"reasons":["Under budget","2 BHK"]}],"total":9}"""
    const val directory = """{"users":[{"id":7,"name":"Asha Patil","role":"site_head"},{"id":9,"name":"Vikram Joshi","role":"telecaller"},{"id":12,"name":"Neha Deshpande","role":"telecaller"},{"id":15,"name":"Kiran More","role":"closing_manager"},{"id":1,"name":"Owner","role":"admin"}],"team_ids":null,"canReassign":true,"customStages":[],"labels":[{"name":"NRI","color":"violet"},{"name":"Investor","color":"gold"}]}"""
    const val projects = """{"projects":[{"id":1,"name":"Archstone Riverside"},{"id":2,"name":"Archstone Heights"}]}"""
    const val units = """{"units":[{"id":11,"tower":"A","floor":12,"number":"1203","configuration":"2 BHK","price_lakhs":84,"status":"Available","lead_id":null,"pending_booking":0},{"id":12,"tower":"A","floor":12,"number":"1204","configuration":"2 BHK","price_lakhs":86.5,"status":"Hold","lead_id":101,"pending_booking":0},{"id":13,"tower":"B","floor":3,"number":"304","configuration":"3 BHK","price_lakhs":120,"status":"Booked","lead_id":55,"pending_booking":0}]}"""
    const val partners = """{"partners":[{"id":3,"name":"Sai Realty","status":"active"},{"id":4,"name":"Prime Homes","status":"active"}]}"""
}

/** Answers the lead page's routes; every change is recorded and answers `{ ok: true }` (or 428 once for a protected move). */
class LeadFake(private val protectedMove: Boolean = false) : Dispatcher() {
    val posts = java.util.Collections.synchronizedList(mutableListOf<Triple<String, String, String>>())
    @Volatile private var askedReason = false

    private fun ok(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.path.orEmpty().substringBefore('?')
        if (request.method != "GET") {
            val body = request.body.readUtf8()
            posts += Triple(request.method.orEmpty(), path, body)
            return when {
                path.endsWith("/presence") -> ok("""{"live":[{"name":"Neha Deshpande","mode":"viewing"}]}""")
                path == "/api/leads/assign" && protectedMove && !askedReason && !body.contains("override_reason") -> {
                    askedReason = true
                    MockResponse().setResponseCode(428).setBody("""{"error":"Protected: Rahul Deshmukh (follow-up due). Type a reason to move it."}""")
                }
                path.endsWith("/book") -> ok("""{"status":"pending","approval_id":10}""")
                path.endsWith("/ai/summary") -> ok("""{"text":"Warm 2 BHK buyer in Baner, budget ₹85 L, loan. Visited Heights, liked the clubhouse. Next: confirm Sunday's Riverside visit and share the Diwali price."}""")
                else -> ok("""{"ok":true}""")
            }
        }
        return when {
            path == "/api/leads/101" -> ok(LeadJson.detail)
            path == "/api/leads/101/next-action" -> ok("""{"action":"Confirm Sunday's site visit","reason":"Asked for a weekend visit on the last call."}""")
            path == "/api/leads/101/kyc" -> ok(LeadJson.kyc)
            path == "/api/leads/101/matches" -> ok(LeadJson.matches)
            path == "/api/directory" -> ok(LeadJson.directory)
            path == "/api/projects" -> ok(LeadJson.projects)
            path == "/api/projects/1/units" -> ok(LeadJson.units)
            path == "/api/partners" -> ok(LeadJson.partners)
            path == "/api/leads-live" -> ok("""{"live":{}}""")
            path == "/api/leads/101/calls" -> ok(LeadJson.calls)
            path == "/api/leads/101/score" -> ok(LeadJson.score)
            else -> MockResponse().setResponseCode(404).setBody("""{"error":"Not found."}""")
        }
    }
}
