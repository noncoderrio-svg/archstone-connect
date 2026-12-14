package com.archstone.connect.lead

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.LeadFull
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
import com.archstone.connect.ui.lead.LeadDocument
import com.archstone.connect.ui.lead.LeadMore
import com.archstone.connect.ui.lead.LeadRules
import com.archstone.connect.ui.lead.Leads
import com.archstone.connect.ui.lead.PeopleDirectory
import com.archstone.connect.ui.lead.Person
import com.archstone.connect.ui.lead.UnitPick
import com.archstone.connect.ui.lead.leadActions
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The lead page's rules (web LeadDetail.tsx, shared/domain.ts), without Android. */
class LeadRulesTest {
    private fun session(role: String, vararg perms: String, features: Map<String, Boolean> = emptyMap(), id: Long = 7) =
        Session(Me(user = User(id = id, name = "Asha", role = role, permissions = perms.toList()), features = features))

    private val lead = LeadFull(id = 101, name = "Rahul Deshmukh", phone = "+919820012345", email = "rahul@example.com", stage = "Qualified", projectId = 1, ownerId = 9, ownerName = "Vikram")

    // ---------- Gates ----------

    @Test fun handoffIsForManagersOrTheOwningTelecaller() {
        assertTrue(LeadRules.canHandoff(session("site_head"), lead))
        assertTrue(LeadRules.canHandoff(session("telecaller", id = 9), lead))
        assertFalse(LeadRules.canHandoff(session("telecaller", id = 8), lead))
        assertFalse(LeadRules.canHandoff(session("payment_followup"), lead))
    }

    @Test fun bookingNeedsPermissionBookingsAndApprovalsForNonAdmins() {
        assertTrue(LeadRules.canBook(session("site_head", "unit.book")))
        assertFalse(LeadRules.canBook(session("site_head")))
        assertFalse(LeadRules.canBook(session("site_head", "unit.book", features = mapOf("approvals" to false))))
        assertTrue(LeadRules.canBook(session("admin", "unit.book", features = mapOf("approvals" to false))))
        assertFalse(LeadRules.canBook(session("admin", "unit.book", features = mapOf("bookings" to false))))
        assertEquals("Request booking", LeadRules.bookTitle(session("site_head")))
        assertEquals("Book now", LeadRules.bookAction(session("admin")))
    }

    @Test fun kycGates() {
        val viewer = session("site_head", "kyc.view", "booking.manage")
        val agent = session("telecaller")
        assertTrue(LeadRules.showKycNumbers(viewer))
        assertFalse(LeadRules.showKycNumbers(agent)) // no kyc.view
        assertFalse(LeadRules.showKycNumbers(session("site_head", "kyc.view", features = mapOf("kyc" to false))))
        assertTrue(LeadRules.showFiles(agent))
        assertFalse(LeadRules.showFiles(session("telecaller", features = mapOf("kyc_docs" to false))))
        assertFalse(LeadRules.showFiles(session("payment_followup")))
        assertFalse(LeadRules.canOpenDocument(agent))
        assertTrue(LeadRules.canOpenDocument(viewer))
        val pending = LeadDocument(1, "PAN", status = "pending")
        assertTrue(LeadRules.canReviewDocument(viewer, pending))
        assertFalse(LeadRules.canReviewDocument(viewer, pending.copy(status = "verified")))
        assertFalse(LeadRules.canReviewDocument(agent, pending))
        assertTrue(LeadRules.canDeleteDocument(session("admin")))
        assertFalse(LeadRules.canDeleteDocument(viewer))
    }

    @Test fun partnerCardRules() {
        val manager = session("site_head", "partner.manage")
        assertTrue(LeadRules.showPartner(manager, null))
        assertFalse(LeadRules.showPartner(session("telecaller"), null))
        assertTrue(LeadRules.showPartner(session("telecaller"), "Sai Realty"))
        assertFalse(LeadRules.showPartner(session("site_head", "partner.manage", features = mapOf("partners" to false)), "Sai Realty"))
        assertTrue(LeadRules.canChangePartner(manager, null))
        assertFalse(LeadRules.canChangePartner(manager, 4))
        assertTrue(LeadRules.canChangePartner(session("admin", "partner.manage"), 4))
    }

    @Test fun actionsFollowPermissionsAndCallbacks() {
        val s = session("site_head", "lead.reassign", "unit.book", features = mapOf("ai" to true))
        val keys = leadActions(s, lead, null, hasBooking = false, canSms = true, onAskAi = true, onCostSheet = true, onBookVisit = true, onBooking = true).map { it.key }
        assertTrue(keys.containsAll(listOf("edit", "log", "followup", "sms", "email", "ask", "visit", "handoff", "assign", "cost", "book", "contact", "dnc")))
        assertFalse("no project, no script", "script" in keys)
        assertFalse("no booking yet", "booking" in keys)
        // No callbacks from the shell: those rows are hidden, never a web page.
        val bare = leadActions(s, lead, null, false, true, onAskAi = false, onCostSheet = false, onBookVisit = false, onBooking = false).map { it.key }
        assertFalse(bare.any { it in setOf("ask", "cost", "visit", "booking") })
        // Do not contact: no SMS, email or office line.
        val dnc = leadActions(s, lead.copy(doNotContact = true), null, false, true, true, true, true, true).map { it.key }
        assertFalse(dnc.any { it in setOf("sms", "email", "office") })
        // Booked: no new booking. View-only: nothing.
        assertFalse("book" in leadActions(s, lead.copy(stage = "Booked"), null, true, true, true, true, true, true).map { it.key })
        assertTrue(leadActions(session("payment_followup"), lead, null, false, true, true, true, true, true).isEmpty())
        // Masked number: no "save contact".
        assertFalse("contact" in leadActions(s, lead.copy(phoneMasked = true), null, false, false, true, true, true, true).map { it.key })
    }

    // ---------- Lists ----------

    @Test fun peopleLists() {
        val dir = PeopleDirectory(
            users = listOf(Person(1, "Admin", "admin"), Person(2, "Neha", "telecaller"), Person(3, "Asha", "site_head"), Person(4, "Rohit", "payment_followup"), Person(5, "Kiran", "closing_manager")),
            teamIds = listOf(2, 3),
        )
        assertEquals(listOf("Neha", "Asha"), LeadRules.assignees(dir).map { it.name })
        assertEquals(listOf("Neha", "Asha", "Kiran"), LeadRules.assignees(dir.copy(teamIds = null)).map { it.name })
        assertEquals(listOf("Asha", "Kiran"), LeadRules.closingManagers(dir.users).map { it.name })
    }

    @Test fun unitsForBookingAndCostSheet() {
        val units = listOf(
            UnitPick(1, "A", "101", "2 BHK", 85.0, "Available"),
            UnitPick(2, "A", "102", "2 BHK", 86.0, "Hold", leadId = 101),
            UnitPick(3, "A", "103", "2 BHK", 86.0, "Hold", leadId = 55),
            UnitPick(4, "A", "104", "2 BHK", 88.0, "Available", pendingBooking = true),
            UnitPick(5, "B", "201", "3 BHK", null, "Available"),
            UnitPick(6, "B", "202", "3 BHK", 120.0, "Booked"),
        )
        assertEquals(listOf(1L, 2L, 5L), LeadRules.bookableUnits(units, 101).map { it.id })
        assertEquals(listOf(1L, 2L, 3L, 4L), LeadRules.costSheetUnits(units).map { it.id })
        assertEquals("Tower A · 101 · 2 BHK · ₹85 L", LeadRules.unitLabel(units[0]))
    }

    // ---------- Forms ----------

    @Test fun bookingChecks() {
        assertEquals("Enter the amount in lakhs.", LeadRules.bookError("", "0", true))
        assertEquals("Enter the amount in lakhs.", LeadRules.bookError("0.5", "0", true))
        assertEquals("Discount can be 0 to 50%.", LeadRules.bookError("80", "60", true))
        assertNull(LeadRules.bookError("80", "60", false)) // discounts off: never sent
        assertNull(LeadRules.bookError("80", "", true))
    }

    @Test fun handoffNeedsAManagerAndANote() {
        assertEquals("Choose a closing manager.", LeadRules.handoffError(null, "Wants 2 BHK"))
        assertEquals("Add a short note for the closing manager.", LeadRules.handoffError(5, "ok"))
        assertNull(LeadRules.handoffError(5, "Wants 2 BHK, call after 6"))
    }

    @Test fun editBodyMatchesTheWebModal() {
        val f = LeadRules.editForm(lead.copy(budgetLakhs = 85.0, labels = listOf("NRI", "Loan")), mapOf("funding" to "Loan"))
            .copy(labels = "NRI, Loan , ,VIP", budget = "", projectId = null, profile = mapOf("funding" to "Loan", "bogus" to "x"))
        assertNull(LeadRules.editError(f))
        val body = LeadRules.editBody(f)
        assertEquals(JsonNull, body["project_id"])
        assertEquals(JsonNull, body["budget_lakhs"])
        assertEquals(listOf("NRI", "Loan", "VIP"), body["labels"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(setOf("funding"), body["profile"]!!.jsonObject.keys)
        assertEquals("Rahul Deshmukh", body["name"]!!.jsonPrimitive.content)
        assertEquals("85", LeadRules.editForm(lead.copy(budgetLakhs = 85.0), emptyMap()).budget)
        assertEquals("Please enter a name.", LeadRules.editError(f.copy(name = "R")))
        assertEquals("That email doesn't look right.", LeadRules.editError(f.copy(email = "rahul@")))
        assertEquals("Budget must be a number of lakhs.", LeadRules.editError(f.copy(budget = "abc")))
        assertEquals("12 labels at most.", LeadRules.editError(f.copy(labels = (1..13).joinToString(",") { "L$it" })))
    }

    @Test fun kycChecksMatchSharedDomain() {
        assertTrue(LeadRules.panValid("abcpe1234f"))
        assertFalse(LeadRules.panValid("ABCDE1234F")) // 4th letter must be a holder type
        assertTrue(LeadRules.aadhaarValid("2345 6789 0124"))
        assertFalse(LeadRules.aadhaarValid("2345 6789 0123")) // bad check digit
        assertFalse(LeadRules.aadhaarValid("1234 5678 9012")) // starts with 1
        assertEquals("Type a PAN or an Aadhaar number.", LeadRules.kycError("", ""))
        assertNull(LeadRules.kycError("ABCPE1234F", ""))
        val body = LeadRules.kycBody("abcpe1234f", "")
        assertEquals(setOf("pan"), body.keys) // an empty box keeps what is saved
        assertEquals("ABCPE1234F", body["pan"]!!.jsonPrimitive.content)
    }

    // ---------- Small text helpers ----------

    @Test fun textHelpers() {
        assertEquals("BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Rahul Deshmukh\r\nTEL;TYPE=CELL:+919820012345\r\nEMAIL:r@x.in\r\nORG:Archstone lead\r\nEND:VCARD",
            LeadRules.vcard("Rahul Deshmukh", "+919820012345", "r@x.in"))
        assertEquals("Sandeep  Kavita.vcf", LeadRules.vcardFileName("Sandeep & Kavita"))
        assertEquals("WhatsApp consent: Website form", LeadRules.consentLine(LeadMore(waOptIn = true, waOptInSource = "Website form")))
        assertEquals("No marketing consent recorded", LeadRules.consentLine(LeadMore()))
        assertEquals("Document-7.pdf", LeadRules.documentFileName(7, "application/pdf"))
        assertEquals("1 available home fits this requirement", LeadRules.matchesHint(1))
        assertEquals(
            "https://calendar.google.com/calendar/render?action=TEMPLATE&text=Site+visit%3A+Rahul&location=Archstone+Riverside&dates=20261215T043000Z/20261215T053000Z",
            LeadRules.googleCalendarLink("Site visit: Rahul", "Archstone Riverside", Instant.parse("2026-12-15T04:30:00Z")),
        )
    }

    // ---------- One read of GET /leads/:id ----------

    @Test fun parsesTheLeadPageInOneRead() {
        val (d, x) = Leads.parse(CrmJson.parseToJsonElement(LeadJson.detail))
        assertEquals("Rahul Deshmukh", d.lead.name)
        assertEquals(2, x.documents.size)
        assertTrue(x.documents[1].inDrive)
        assertEquals("booking", x.approvals.single().type)
        assertEquals(41L, x.booking?.id)
        assertEquals(true, x.lead.waOptIn)
        assertEquals("", x.project?.reraNumber)
        assertNotNull(x.visits.firstOrNull { it.pickup })
    }
}
