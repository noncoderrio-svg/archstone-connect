package com.archstone.connect.lead

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.LabelsBody
import com.archstone.connect.data.LeadFull
import com.archstone.connect.data.LeadPerson
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.Me
import com.archstone.connect.data.NoteBody
import com.archstone.connect.data.Session
import com.archstone.connect.data.StageBody
import com.archstone.connect.data.TaskBody
import com.archstone.connect.data.TemperatureBody
import com.archstone.connect.data.User
import com.archstone.connect.ui.admin.marketing.Growth
import com.archstone.connect.ui.lead.LeadExtras
import com.archstone.connect.ui.lead.LeadMore
import com.archstone.connect.ui.lead.LeadRules
import com.archstone.connect.ui.lead.Leads
import com.archstone.connect.ui.lead.PeoplePage
import com.archstone.connect.ui.lead.EarlierPerson
import com.archstone.connect.ui.lead.PersonCard
import com.archstone.connect.ui.lead.PersonDetails
import com.archstone.connect.ui.lead.PersonOption
import com.archstone.connect.ui.lead.ShareBody
import com.archstone.connect.ui.lead.ShareResult
import com.archstone.connect.ui.lead.SharedRules
import com.archstone.connect.ui.lead.SharedSafety
import com.archstone.connect.ui.lead.SkippedLead
import com.archstone.connect.ui.lead.WorkPage
import com.archstone.connect.ui.lead.WorkRow
import com.archstone.connect.ui.lead.leadActions
import com.archstone.connect.ui.leads.LeadsGates
import com.archstone.connect.ui.leads.Quick
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Shared leads (docs/SHARED-LEADS-SPEC.md): what an admin and a manager see, and that a caller sees nothing at all. */
class SharedLeadRulesTest {
    private fun session(role: String, vararg perms: String, id: Long = 7) = Session(Me(user = User(id = id, name = "Me", role = role, permissions = perms.toList())))
    private fun json(s: String) = CrmJson.parseToJsonElement(s).jsonObject
    private val now = Instant.parse("2026-12-26T08:30:00Z")
    private val shared = LeadExtras(lead = LeadMore(shared = true), canShare = true)
    private val asha = PersonCard(userId = 7, name = "Asha", role = "telecaller", main = true, stage = "Qualified")
    private val ravi = PersonCard(userId = 8, name = "Ravi", role = "telecaller", status = "closed", closedReason = "do_not_contact")

    // ---------- Nobody but an admin (or a manager, for their own people) ----------

    @Test fun aCallersAppNeverAsksAndNeverShows() {
        val caller = session("telecaller")
        // Even if a server wrongly sent the fields, a caller's screen would not use them.
        assertFalse(SharedRules.mayAsk(caller, shared))
        assertFalse(SharedRules.adminOn(caller, shared))
        assertFalse(SharedRules.showPeople(caller, PeoplePage(people = listOf(asha, ravi))))
        assertFalse(LeadsGates.of(caller).admin)
        assertFalse(SharedRules.mayAsk(session("payment_followup"), shared))
    }

    @Test fun aManagerSeesOnlyWhatTheServerSends() {
        val manager = session("closing_manager")
        assertFalse(SharedRules.adminOn(manager, shared))
        assertTrue(SharedRules.mayAsk(manager, LeadExtras()))
        assertFalse("not found: nothing shows", SharedRules.showPeople(manager, null))
        assertFalse(SharedRules.showPeople(manager, PeoplePage()))
        assertFalse("one card looks like any other lead", SharedRules.showPeople(manager, PeoplePage(people = listOf(ravi))))
        assertTrue(SharedRules.showPeople(manager, PeoplePage(people = listOf(asha, ravi))))
    }

    @Test fun anAdminOnALeadWithOneOwnerKeepsTodaysPage() {
        val admin = session("admin")
        assertFalse(SharedRules.mayAsk(admin, LeadExtras(canShare = true)))
        assertFalse(SharedRules.showPeople(admin, PeoplePage(shared = false, people = listOf(asha))))
        assertTrue(SharedRules.showPeople(admin, PeoplePage(shared = true, people = listOf(asha))))
    }

    @Test fun whoIsOnALeadIsDroppedFromACallersList() {
        val lead = LeadSummary(id = 5, name = "Rahul", shared = true, people = listOf(LeadPerson(7, "Asha"), LeadPerson(8, "Ravi"), LeadPerson(9, "Neha")))
        assertEquals("Shared, 3 people", SharedRules.sharedChip(SharedRules.listFor(true, listOf(lead)).single()))
        val seen = SharedRules.listFor(false, listOf(lead)).single()
        assertFalse(seen.shared); assertTrue(seen.people.isEmpty())
        assertNull(SharedRules.sharedChip(seen))
        assertNull(SharedRules.sharedChip(LeadSummary(id = 6)))
        // "Shared" is not one of the quick chips everyone's list is built from.
        assertTrue(Quick.entries.none { it.label.contains("shared", ignoreCase = true) })
    }

    // ---------- Reading the answers ----------

    @Test fun leadAnswerWithAndWithoutTheAdminFields() {
        val (_, admin) = Leads.parse(json("""{"can_share":true,"lead":{"id":5,"shared":1}}"""))
        assertTrue(admin.lead.shared); assertTrue(admin.canShare)
        val (_, caller) = Leads.parse(json("""{"lead":{"id":5}}"""))
        assertFalse(caller.lead.shared); assertFalse(caller.canShare)
    }

    @Test fun peoplePageOfAnAdminAndOfAManager() {
        val page = CrmJson.decodeFromString(PeoplePage.serializer(), SharedJson.page)
        assertEquals(3, page.people.size)
        assertTrue(page.people[0].main); assertEquals("Archstone Riverside", page.people[0].project?.name)
        assertEquals(512L, page.people[0].talkSeconds); assertEquals("Call back", page.people[0].nextFollowUp?.type)
        assertEquals(2, page.safety?.callsToday); assertEquals("Meera", page.earlier.single().name)
        val manager = CrmJson.decodeFromString(PeoplePage.serializer(), """{"lead":{"id":5,"name":"R","stage":"Lost","stopped":false},"can_edit":false,"people":[{"user_id":8,"name":"Ravi","stage":"Lost","project":null}],"earlier":[]}""")
        assertNull(manager.shared); assertNull(manager.safety); assertFalse(manager.people[0].main)
    }

    // ---------- Cards ----------

    @Test fun cardLines() {
        assertEquals("Marked do not contact", SharedRules.closedText(ravi))
        assertNull(SharedRules.closedText(asha))
        assertEquals("45s", SharedRules.talk(45)); assertEquals("8m", SharedRules.talk(512)); assertEquals("0m", SharedRules.talk(0))
        assertEquals("No calls yet", SharedRules.lastCallLine(asha, now))
        assertEquals("Last call 2 h ago, 3 of 4 connected", SharedRules.lastCallLine(asha.copy(calls = 4, connected = 3, lastCallAt = "2026-12-26 06:10:00"), now))
        assertEquals("No follow-up set", SharedRules.followUpLine(asha, now))
        assertEquals("6 min", SharedRules.minutes(6)); assertEquals("1 h 30 min", SharedRules.minutes(90)); assertEquals("2 days", SharedRules.minutes(2880))
        assertEquals(SharedRules.toneOf(listOf(asha, ravi), 8), SharedRules.toneOf(listOf(asha, ravi), 8))
        assertTrue(SharedRules.toneOf(listOf(asha, ravi), 7) != SharedRules.toneOf(listOf(asha, ravi), 8))
    }

    @Test fun safetyLinesSayWhatTheQueueDoes() {
        val lines = SharedRules.safetyLines(SharedSafety(60, 3, 2, "2026-12-26 08:10:00", "Asha", "2026-12-26 09:10:00"), now)
        assertEquals("2 calls to this customer today, limit 3.", lines[0])
        assertEquals("Last call 20 min ago by Asha.", lines[1])
        assertTrue(lines[2], lines[2].startsWith("The queue holds this lead back until") && lines[2].endsWith("Callers are not told."))
        assertEquals(listOf("1 call to this customer today."), SharedRules.safetyLines(SharedSafety(callsToday = 1), now))
    }

    // ---------- Choosing people ----------

    @Test fun pickLimits() {
        assertEquals("Choose at least two people, or use Assign for one.", SharedRules.pickProblem(1, adding = false, free = 5))
        assertNull(SharedRules.pickProblem(2, adding = false, free = 5))
        assertEquals("At most 5 people can work one lead.", SharedRules.pickProblem(6, adding = false, free = 5))
        assertEquals("Choose at least one person.", SharedRules.pickProblem(0, adding = true, free = 2))
        assertNull(SharedRules.pickProblem(1, adding = true, free = 2))
        assertEquals("Only 1 more person can join this lead.", SharedRules.pickProblem(2, adding = true, free = 1))
    }

    @Test fun shareBodies() {
        fun text(b: ShareBody) = CrmJson.encodeToString(ShareBody.serializer(), b)
        assertEquals("""{"lead_ids":[5,9],"to":"selected","people":[{"user_id":7,"project_id":2},{"user_id":8}],"main_user_id":7}""",
            text(SharedRules.shareBody(listOf(5, 9), false, linkedMapOf(7L to 2L, 8L to null), 7)))
        assertEquals("""{"lead_ids":[5],"to":"on_duty"}""", text(SharedRules.shareBody(listOf(5), true, mapOf(7L to 2L), 7)))
        assertNull("a main person who was taken off again", SharedRules.shareBody(listOf(5), false, mapOf(8L to null, 9L to null), 7).mainUserId)
    }

    @Test fun searchAndSummary() {
        val people = listOf(PersonOption(7, "Asha Patil", "telecaller"), PersonOption(8, "Ravi More", "closing_manager"))
        assertEquals(listOf(8L), SharedRules.search(people, "closing").map { it.id })
        assertEquals(2, SharedRules.search(people, " ").size)
        assertEquals("1 lead shared with 2 people.", SharedRules.shareSummary(ShareResult(listOf(5), listOf(7, 8))))
        assertEquals("Nothing was shared.", SharedRules.shareSummary(ShareResult(people = listOf(7, 8))))
        assertEquals("Rahul Shah: This lead is booked.", SharedRules.skippedLine(SkippedLead(9, "Rahul Shah", "This lead is booked.")))
    }

    // ---------- One timeline ----------

    private fun work(id: Long, at: String, actor: Long = 7) = WorkRow(id, "note", "Note added", "", "2026-12-26 $at", actor, "Asha", actor, "Asha")
    private fun callRow(key: String, at: String, employee: Long = 7) = json("""{"key":"$key","started_at":"2026-12-26 $at","employee":{"id":$employee,"name":"A"}}""")

    @Test fun callsAndWorkAreMixedByTime() {
        val rows = SharedRules.merge(listOf(work(3, "07:00:00"), work(1, "05:00:00")), false, listOf(callRow("p1", "06:00:00")), false)
        assertEquals(listOf("w3", "cp1", "w1"), rows.map { it.key })
    }

    @Test fun nothingIsShownBelowWhatBothListsHaveReached() {
        // Activities go back to 05:00 and end there. Calls have more pages and were read down to 06:00 only.
        val w = listOf(work(3, "07:00:00"), work(1, "05:00:00"))
        val c = listOf(callRow("p2", "06:30:00"), callRow("p1", "06:00:00"))
        assertEquals(listOf("w3", "cp2", "cp1"), SharedRules.merge(w, false, c, true).map { it.key })
        assertEquals(listOf("w3", "cp2", "cp1", "w1"), SharedRules.merge(w, false, c, false).map { it.key })
    }

    @Test fun onePersonsCallsOnlyWhateverTheServerSent() {
        val rows = listOf(callRow("a", "06:00:00", 7), callRow("b", "06:10:00", 8))
        assertEquals(listOf("b"), SharedRules.callsOf(rows, 8).map { (it["key"] as kotlinx.serialization.json.JsonPrimitive).content })
        assertEquals(2, SharedRules.callsOf(rows, null).size)
    }

    @Test fun aRefreshKeepsTheOlderRows() {
        val old = listOf(work(5, "07:00:00"), work(4, "06:00:00"), work(2, "05:00:00"))
        assertEquals(listOf(6L, 5L, 4L, 2L), SharedRules.keepOlderWork(WorkPage(listOf(work(6, "08:00:00"), work(5, "07:00:00"), work(4, "06:00:00")), more = true), old).map { it.id })
        assertEquals("the whole list came: a removed row goes", listOf(6L), SharedRules.keepOlderWork(WorkPage(listOf(work(6, "08:00:00")), more = false), old).map { it.id })
        assertEquals(2, SharedRules.keepOlderCalls(listOf(callRow("b", "07:00:00")), true, listOf(callRow("b", "07:00:00"), callRow("a", "06:00:00"))).size)
    }

    @Test fun whoDidIt() {
        assertEquals("by Asha", SharedRules.byLine(work(1, "05:00:00")))
        assertEquals("by Owner, for Asha", SharedRules.byLine(work(1, "05:00:00").copy(actorId = 1, actor = "Owner")))
        assertEquals("by Office, for Asha", SharedRules.byLine(work(1, "05:00:00").copy(actorId = null, actor = "Office")))
        assertNull(SharedRules.byLine(WorkRow(1, title = "Lead created")))
    }

    // ---------- Recordings ----------

    @Test fun playFollowsTheRecordingFirst() {
        val listen = json("""{"listen":true}"""); val none = json("""{"listen":false}""")
        assertTrue(SharedRules.canPlay(json("""{"id":1,"can_play":true}"""), none))
        assertFalse(SharedRules.canPlay(json("""{"id":1,"can_play":false}"""), listen))
        assertTrue("an older server", SharedRules.canPlay(json("""{"id":1}"""), listen))
        assertFalse(SharedRules.canPlay(json("""{"id":1}"""), none))
        assertFalse(SharedRules.canPlay(null, listen))
    }

    // ---------- Writes ----------

    @Test fun ordinaryLeadsSendTheBodiesTheyAlwaysDid() {
        assertEquals("""{"stage":"Contacted"}""", CrmJson.encodeToString(StageBody.serializer(), StageBody("Contacted")))
        assertEquals("""{"body":"Hi"}""", CrmJson.encodeToString(NoteBody.serializer(), NoteBody("Hi")))
        assertEquals("""{"labels":["NRI"]}""", CrmJson.encodeToString(LabelsBody.serializer(), LabelsBody(listOf("NRI"))))
        assertEquals("""{"temperature":null}""", CrmJson.encodeToString(TemperatureBody.serializer(), TemperatureBody(null)))
        assertEquals("""{"type":"Call back","due_at":"2026-12-26 09:00:00"}""", CrmJson.encodeToString(TaskBody.serializer(), TaskBody("Call back", "2026-12-26 09:00:00")))
    }

    @Test fun anAdminsChangeNamesThePerson() {
        assertEquals("""{"stage":"Lost","lost_reason":"Other","person_id":8}""", CrmJson.encodeToString(StageBody.serializer(), StageBody("Lost", "Other", 8)))
        assertEquals("""{"temperature":"Hot","person_id":8}""", CrmJson.encodeToString(TemperatureBody.serializer(), TemperatureBody("Hot", 8)))
    }

    @Test fun anAdminsEditLeavesEachPersonsOwnWorkAlone() {
        val form = LeadRules.editForm(LeadFull(id = 5, name = "Rahul", projectId = 1, labels = listOf("NRI"), notes = "x"), mapOf("funding" to "Loan"))
        val all = LeadRules.editBody(form).keys
        val customer = LeadRules.editBody(form, customerOnly = true).keys
        assertEquals(setOf("project_id", "notes", "labels", "profile"), all - customer)
        assertTrue(customer.containsAll(listOf("name", "email", "configuration", "timeline")))
    }

    @Test fun anAdminsEditSendsOnlyWhatChanged() {
        val opened = LeadRules.editForm(LeadFull(id = 5, name = "Rahull", budgetLakhs = 90.0), emptyMap())
        assertEquals("""{"name":"Rahul"}""", LeadRules.sharedEditBody(opened.copy(name = "Rahul"), opened).toString())
        assertEquals("""{"budget_lakhs":null}""", LeadRules.sharedEditBody(opened.copy(budget = ""), opened).toString())
        assertTrue(LeadRules.sharedEditBody(opened.copy(name = "Rahull "), opened).isEmpty())
    }

    // ---------- What each person noted, and their open work ----------

    @Test fun onlyWhatAPersonNotedIsShown() {
        val sent = CrmJson.decodeFromString(PersonCard.serializer(), """{"user_id":8,"details":{"notes":"Wants sea view","email":"","configuration":null,"budget_lakhs":150,"preferred_location":" ","timeline":"","profile":{"funding":"Loan","address":""}}}""")
        assertEquals(listOf("Notes" to "Wants sea view", "Budget" to "₹1.5 Cr", "Funding" to "Loan"), SharedRules.notedRows(sent.details))
        val asText = CrmJson.decodeFromString(PersonDetails.serializer(), """{"profile":"{\"occupation\":\"Doctor\"}"}""")
        assertEquals(listOf("Occupation" to "Doctor"), SharedRules.notedRows(asText))
        assertTrue(SharedRules.notedRows(PersonDetails(notes = "", profile = json("{}"))).isEmpty())
        assertTrue("an older server sends nothing", SharedRules.notedRows(asha.details).isEmpty())
    }

    @Test fun openWorkComesFirstFromPeopleWhoLeft() {
        val page = PeoplePage(people = listOf(asha, ravi, PersonCard(userId = 9, name = "Neha")), earlier = listOf(EarlierPerson(userId = 3, name = "Meera")))
        assertEquals(listOf("Ravi", "Meera", "Asha"), SharedRules.workOwners(page, 9).map { it.name })
        assertTrue(SharedRules.workOwners(PeoplePage(people = listOf(asha)), 7).isEmpty())
        assertEquals("""{"work_from":8}""", SharedRules.workChange(8).toString())
    }

    @Test fun actionsOnASharedLead() {
        val lead = LeadFull(id = 5, name = "Rahul", stage = "Qualified", ownerId = 7)
        fun keys(s: Session, l: LeadFull = lead, canShare: Boolean = false, sharedAdmin: Boolean = false) =
            leadActions(s, l, null, false, true, true, true, true, true, canShare = canShare, sharedAdmin = sharedAdmin).map { it.key }
        val admin = session("admin", "lead.reassign", "unit.book")
        assertTrue("share" in keys(admin, canShare = true))
        val on = keys(admin, canShare = true, sharedAdmin = true)
        assertTrue("stop" in on)
        assertTrue(listOf("share", "assign", "handoff", "dnc").none { it in on })
        assertEquals("Undo stop everyone", leadActions(admin, lead.copy(doNotContact = true), null, false, true, true, true, true, true, sharedAdmin = true).last().label)
        // A caller's list is the one they always had.
        val caller = keys(session("telecaller"))
        assertTrue("dnc" in caller); assertTrue("share" !in caller && "stop" !in caller)
    }

    // ---------- Routing rules ----------

    @Test fun aSharingRuleKeepsEachPersonsProject() {
        val r = json("""{"id":7,"name":"Skyline","enabled":1,"priority":10,"match_campaign":"Sky","user_ids":[7,8],"mode":"selected","people":["Asha","Ravi"],
            "people_projects":[{"user_id":7,"project_id":2,"is_main":true},{"user_id":8,"project_id":null,"is_main":false}]}""")
        val d = Growth.ruleDraft(r)
        assertEquals("Shared with: Asha, Ravi", Growth.rulePeopleLine(r))
        val sent = Growth.ruleBody(d, enabled = false)["people_projects"].toString()
        assertEquals("""[{"user_id":7,"project_id":2,"is_main":true},{"user_id":8,"project_id":null,"is_main":false}]""", sent)
        val moved = d.withMain(8, true)
        assertEquals(listOf(8L), moved.people.filterValues { it.main }.keys.toList())
        assertEquals(2L, moved.people[7]?.projectId)
        assertFalse("people taken off are not sent", Growth.ruleBody(d.copy(userIds = setOf(8)))["people_projects"].toString().contains("\"user_id\":7"))
    }

    @Test fun theOldRuleModesAreUntouched() {
        assertFalse(Growth.ruleBody(Growth.RuleDraft(name = "abc", userIds = setOf(1))).containsKey("people_projects"))
        assertEquals(Growth.MODES, Growth.modes("round_robin", sharing = false))
        assertEquals(4, Growth.modes("round_robin", sharing = true).size)
        assertEquals(4, Growth.modes("on_duty", sharing = false).size)
        assertTrue(Growth.RuleDraft(name = "abc", mode = "on_duty").canSave)
        assertFalse(Growth.RuleDraft(name = "abc", mode = "selected").canSave)
        assertEquals("All callers on duty get the lead", Growth.rulePeopleLine(JsonObject(json("""{"mode":"on_duty"}"""))))
    }
}
