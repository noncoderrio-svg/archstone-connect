package com.archstone.connect.ui.queue

import com.archstone.connect.data.Me
import com.archstone.connect.data.User
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * Response bodies exactly as the CRM server writes them (server/routes/dialer.ts /queue, scoring.ts /hot-board,
 * crm.ts /leads?kind=campaign, dialer.ts /dialer/lists, messaging.ts /inbox and /inbox/:id, control.ts
 * /wa-numbers/mine, /templates, /media): SQLite 0/1 booleans, "yyyy-MM-dd HH:mm:ss" UTC times, extra fields.
 * "Now" is Monday 14 Dec 2026, 1:00 pm in Pune.
 */
object WorkFakes {
    val now: Instant = Instant.parse("2026-12-14T07:30:00Z")
    val clock: Clock = Clock.fixed(now, ZoneId.of("Asia/Kolkata"))

    fun me(
        role: String = "telecaller",
        permissions: List<String> = listOf("whatsapp.send", "ai.use"),
        features: Map<String, Boolean> = mapOf("dialer" to true, "ai" to true, "files" to true),
        demo: Boolean = false,
        whatsappLive: Boolean = true,
    ) = Me(
        user = User(id = 9, name = "Vikram Joshi", email = "vikram@archstone.in", role = role, permissions = permissions),
        demoMode = demo, whatsappLive = whatsappLive, aiEnabled = true, features = features,
    )

    val queue = """
        {"tabs":[{"key":"fresh","label":"Fresh leads","count":2},{"key":"followups","label":"Today's follow-ups","count":3},
          {"key":"hot","label":"Hot leads","count":4},{"key":"campaign","label":"Campaign calling","count":12},
          {"key":"warm","label":"Warm leads","count":5},{"key":"recycled","label":"Recycled","count":1},
          {"key":"visits","label":"Site visits","count":2},{"key":"converted","label":"My converted","count":1}],
         "tab":"fresh",
         "rows":[
          {"id":201,"name":"Ravi Kumar","phone":"+919820012345","email":null,"source":"Meta Ads","stage":"Not Contacted",
           "temperature":"Hot","score":82,"labels":[],"created_at":"2026-12-14 07:12:00","owner_id":9,"do_not_contact":0,
           "phone_masked":false,"project_name":"Archstone Heights","next_task_at":null,"first_response_at":null},
          {"id":202,"name":"Sneha Patil","phone":"+91 98•••• 4521","source":"Website","stage":"Contacted","temperature":"Warm",
           "created_at":"2026-12-14 04:00:00","do_not_contact":0,"phone_masked":true,"project_name":"Skyline Residency",
           "next_task_at":"2026-12-14 10:30:00"}
         ],
         "today":{"calls":14,"target":40,"followups_due":3,"overdue":1,"hot":4,"fresh":2}}
    """.trimIndent()

    private fun hot(id: Int, name: String, score: Int, why: String, owner: String?, project: String?, nextDue: String?, last: String?, person: Int = 0, kept: Int = 0) =
        """{"id":$id,"name":"$name","phone":"+9198200${id}11","stage":"Contacted","temperature":"Hot","score":$score,"why":"$why",
            "owner_name":${owner?.let { "\"$it\"" } ?: "null"},"project_name":${project?.let { "\"$it\"" } ?: "null"},
            "next_due":${nextDue?.let { "\"$it\"" } ?: "null"},"last_activity_at":${last?.let { "\"$it\"" } ?: "null"},
            "created_at":"2026-12-10 05:00:00","set_by_person":${person == 1},"kept_from_earlier":${kept == 1},
            "phone_masked":false,"do_not_contact":0,"hot_at":"2026-12-13 05:00:00"}"""

    val hotBoard = """
        {"columns":[
          {"key":"New","leads":[${hot(301, "Meera Kulkarni", 91, "Turned hot recently", "Vikram Joshi", "Archstone Heights", null, "2026-12-14 06:00:00")}]},
          {"key":"Not called","leads":[${hot(302, "Arjun Mehta", 88, "Nobody has called yet", null, "Skyline Residency", null, null)},
                                     ${hot(303, "Farah Shaikh", 76, "Nobody has called yet", "Neha Deshpande", null, null, null, person = 1)}]},
          {"key":"Awaiting follow-up","leads":[${hot(304, "Rohit Deshmukh", 84, "Follow-up planned", "Vikram Joshi", "Archstone Heights", "2026-12-15 05:30:00", "2026-12-13 09:00:00")}]},
          {"key":"Visits","leads":[]},
          {"key":"Negotiation","leads":[${hot(305, "Kavita Rao", 95, "In negotiation", "Neha Deshpande", "Archstone Heights", null, "2026-12-14 05:00:00")}]},
          {"key":"At risk","leads":[${hot(306, "Sameer Joshi", 70, "Follow-up overdue", "Vikram Joshi", "Skyline Residency", "2026-12-13 05:00:00", "2026-12-12 05:00:00", kept = 1)}]},
          {"key":"Converted","leads":[]},
          {"key":"Lost","leads":[]}],
         "total":6,"capped":false}
    """.trimIndent()

    val projects = """{"projects":[{"id":1,"name":"Archstone Heights","status":"Active","total_units":120},{"id":2,"name":"Skyline Residency","status":"Active"}]}"""

    val directory = """
        {"users":[{"id":7,"name":"Asha Patil","role":"sourcing_manager"},{"id":9,"name":"Vikram Joshi","role":"telecaller"},
                  {"id":11,"name":"Neha Deshpande","role":"closing_manager"},{"id":1,"name":"Owner","role":"admin"},
                  {"id":14,"name":"Rahul (other team)","role":"telecaller"}],
         "team_ids":[7,9,11],"canReassign":true,"customStages":[],
         "labels":[{"name":"NRI","color":"violet"},{"name":"Investor","color":"gold"},{"name":"Loan approved","color":"green"}]}
    """.trimIndent()

    val campaign = """
        {"leads":[
          {"id":401,"name":"Prakash Gupta","phone":"+919811122233","email":null,"source":"Channel Partner","stage":"Not Contacted",
           "configuration":"2 BHK","budget_lakhs":95,"temperature":null,"labels":[],"created_at":"2026-12-01 05:00:00",
           "last_activity_at":"2026-12-14 05:30:00","unread_count":0,"do_not_contact":0,"project_name":"Archstone Heights",
           "owner_name":"Vikram Joshi","phone_masked":false,"last_disposition":"Busy","call_list_name":"CP list - December",
           "call_list_kind":"CP","utm_campaign":null,"flags":{"enquiries":1,"duplicate_ids":[],"callers":[]},"live":[]},
          {"id":402,"name":"Lata Iyer","phone":"+919822233344","source":"Sheet Upload","stage":"Qualified","temperature":"Warm",
           "labels":["Investor"],"last_activity_at":"2026-12-13 08:00:00","do_not_contact":0,"project_name":null,
           "owner_name":"Vikram Joshi","last_disposition":"Interested","call_list_name":"Old database 2023",
           "call_list_kind":"Database","utm_campaign":"diwali_retarget"}
         ],
         "total":57,"page":1,"pageSize":40,
         "stage_counts":{"Not Contacted":40,"Contacted":12,"Qualified":5},
         "result_counts":{"Busy":8,"Not Reachable":11,"Interested":4},
         "unassigned":0,"campaign_hidden":null,"several_callers":null,"duplicate_groups":null}
    """.trimIndent()

    val lists = """
        {"lists":[
          {"id":7,"name":"CP list - December","created_at":"2026-12-01 05:00:00","kind":"CP","rolling":1,"paused":0,
           "project_name":"Archstone Heights","waiting":120,"total":42,"untouched":30,"interested":4},
          {"id":5,"name":"Old database 2023","created_at":"2026-11-02 05:00:00","kind":"Database","rolling":0,"paused":1,
           "project_name":null,"waiting":0,"total":15,"untouched":10,"interested":1}]}
    """.trimIndent()

    val inbox = """
        {"conversations":[
          {"id":101,"name":"Ravi Kumar","phone":"+919820012345","stage":"Contacted","temperature":"Hot","sentiment":"positive",
           "labels":["NRI","Investor"],"unread_count":2,"last_message_at":"2026-12-14 07:20:00","last_inbound_at":"2026-12-14 07:20:00",
           "owner_name":"Vikram Joshi","number_label":"Sales 1","last_body":"Can I visit on Saturday?","last_direction":"in","window_open":true},
          {"id":102,"name":"Sneha Patil","phone":"+919811100000","stage":"Qualified","temperature":"Warm","sentiment":null,
           "labels":[],"unread_count":0,"last_message_at":"2026-12-13 12:00:00","last_inbound_at":"2026-12-12 12:00:00",
           "owner_name":"Vikram Joshi","number_label":"Sales 1","last_body":"Sharing the brochure here.","last_direction":"out","window_open":false}]}
    """.trimIndent()

    val numbersStaff = """{"monitor":false,"numbers":[{"id":3,"label":"Sales 1","display_number":"+91 98200 55555","user_id":9,"user_name":"Vikram Joshi"}]}"""
    val numbersMonitor = """{"monitor":true,"numbers":[{"id":3,"label":"Sales 1","display_number":"+91 98200 55555","user_id":9,"user_name":"Vikram Joshi"},
        {"id":4,"label":"Office","display_number":"+91 20 4000 1000","user_id":null,"user_name":null}]}"""

    val thread = """
        {"lead":{"id":101,"name":"Ravi Kumar","phone":"+919820012345","stage":"Contacted","wa_opt_in":1,"wa_opted_out_at":null,
                 "do_not_contact":0,"owner_id":9,"labels":["NRI"],"sentiment":"positive","intent":"site_visit"},
         "brochure_url":"","window_open":true,"blockers":[],
         "notes":[{"id":55,"body":"Prefers calls after 6 pm.","created_at":"2026-12-14 06:00:00","sender":"Vikram Joshi"}],
         "messages":[
          {"id":1,"direction":"out","body":"Hello Ravi, thank you for your enquiry about Archstone Heights.","status":"read","error":null,
           "simulated":0,"created_at":"2026-12-13 10:00:00","media_url":null,"media_type":null,"source":null,
           "buttons":"[{\"type\":\"QUICK_REPLY\",\"text\":\"Book a site visit\"},{\"type\":\"QUICK_REPLY\",\"text\":\"Call me\"}]","sender":null},
          {"id":2,"direction":"in","body":"Please share the 2 BHK price.","status":"received","simulated":0,"created_at":"2026-12-13 10:05:00",
           "media_url":null,"media_type":null,"source":null,"buttons":null,"sender":null},
          {"id":3,"direction":"out","body":"2 BHK starts at 95 lakh all inclusive.","status":"delivered","simulated":0,
           "created_at":"2026-12-14 05:00:00","media_url":"/public/media/abc/price.pdf","media_type":"document","source":"phone",
           "buttons":null,"sender":"Vikram Joshi"},
          {"id":4,"direction":"in","body":"Can I visit on Saturday?","status":"received","simulated":0,"created_at":"2026-12-14 07:20:00",
           "media_url":null,"media_type":null,"source":null,"buttons":null,"sender":null},
          {"id":5,"direction":"out","body":"Sure, 11 am works?","status":"failed","error":"Number not on WhatsApp","simulated":0,
           "created_at":"2026-12-14 07:25:00","media_url":null,"media_type":null,"source":"crm","buttons":null,"sender":"Vikram Joshi"}]}
    """.trimIndent()

    val threadClosed = thread.replace("\"window_open\":true", "\"window_open\":false")
    val threadBlocked = thread.replace("\"blockers\":[]", "\"blockers\":[\"This customer opted out of WhatsApp messages.\"]")

    val templates = """
        {"templates":[
          {"id":1,"name":"site_visit_invite","category":"MARKETING","language":"en","status":"approved","body":"Hi {{name}}, would you like to visit {{project}} this weekend?","buttons":"[]"},
          {"id":2,"name":"price_update","category":"UTILITY","language":"en","status":"pending","body":"New prices for {{project}}."},
          {"id":3,"name":"thank_you_call","category":"UTILITY","language":"en","status":"approved","body":"Thank you for speaking with us today."}],
         "variables":["name","project"]}
    """.trimIndent()

    val media = """
        {"media":[
          {"id":21,"project_id":1,"title":"Archstone Heights brochure","kind":"document","filename":"brochure.pdf","mime":"application/pdf",
           "size":2048000,"token":"t1","project_name":"Archstone Heights","url":"https://x/public/media/t1/brochure.pdf","preview":"/public/media/t1/brochure.pdf"},
          {"id":22,"project_id":1,"title":"Sample flat walkthrough","kind":"video","filename":"walk.mp4","project_name":"Archstone Heights","preview":"/public/media/t2/walk.mp4"}],
         "storage":{"used":1,"max":10,"max_file":10}}
    """.trimIndent()
}
