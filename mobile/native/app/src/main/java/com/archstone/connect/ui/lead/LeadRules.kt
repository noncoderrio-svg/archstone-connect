package com.archstone.connect.ui.lead

import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.LeadFull
import com.archstone.connect.data.Session
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * The lead page's rules, ported from web LeadDetail.tsx and shared/domain.ts. Pure (no Android), so unit-tested.
 * The server checks every rule again; these only decide what to show.
 */
object LeadRules {
    /** shared/domain.ts DOCUMENT_TYPES. */
    val DOCUMENT_TYPES = listOf("PAN", "Aadhaar", "Address proof", "Photo", "Agreement", "Payment proof", "Other")

    /** Web EditModal "Buying timeline". */
    val TIMELINES = listOf("Immediately", "Within 3 months", "Within 6 months", "Exploring")

    /** shared/domain.ts CLOSING_ROLES: who a lead can be handed to. */
    val CLOSING_ROLES = setOf("site_head", "sourcing_manager", "closing_manager")

    /** shared/domain.ts LEAD_ROLES (isLeadRole): who can own leads. */
    val LEAD_ROLES = setOf("telecaller", "sourcing_manager", "closing_manager", "site_head")

    /** shared/domain.ts BUYER_FIELDS, with the web's choices where it has a picker. */
    data class BuyerField(val key: String, val label: String, val options: List<String> = emptyList(), val date: Boolean = false)

    val BUYER_FIELDS = listOf(
        BuyerField("occupation", "Occupation"),
        BuyerField("address", "Address"),
        BuyerField("date_of_birth", "Date of birth", date = true),
        BuyerField("property_type", "Property type", listOf("Residential", "Commercial")),
        BuyerField("preferred_floor", "Preferred floor"),
        BuyerField("purpose", "Reason for purchase", listOf("Self use", "Investment")),
        BuyerField("funding", "Funding", listOf("Self", "Loan", "Self and loan")),
        BuyerField("best_time", "Best time to contact", listOf("Morning", "Afternoon", "Evening")),
        BuyerField("heard_from", "How they heard about us", listOf("Hoarding", "Online", "SMS or email", "Friends or relatives", "IVR", "Others")),
        BuyerField("broker_name", "Broker name"),
        BuyerField("broker_contact", "Broker contact"),
    )

    // ---------- Who may do what (web LeadDetail) ----------

    /** Web canHandoff: a manager, or a telecaller on their own lead. */
    fun canHandoff(s: Session, lead: LeadFull): Boolean =
        !s.viewOnly && (s.isManager || (s.user.role == "telecaller" && lead.ownerId == s.user.id))

    /** Web canBook: unit.book + Bookings on; anyone but an admin also needs Approvals (their booking goes for approval). */
    fun canBook(s: Session): Boolean =
        !s.viewOnly && s.can("unit.book") && s.on("bookings") && (s.user.role == "admin" || s.on("approvals"))

    fun bookTitle(s: Session) = if (s.user.role == "admin") "Book a flat" else "Request booking"
    fun bookAction(s: Session) = if (s.user.role == "admin") "Book now" else "Send for approval"

    /** Change "Assigned to": lead.reassign (server checks team and protection). */
    fun canAssign(s: Session) = !s.viewOnly && s.can("lead.reassign")

    /** Web Documents: "KYC documents" switch for files, "KYC number checks" + kyc.view for PAN and Aadhaar. */
    fun showFiles(s: Session) = !s.viewOnly && s.on("kyc_docs")
    fun showKycNumbers(s: Session) = !s.viewOnly && s.on("kyc") && s.can("kyc.view")
    fun canOpenDocument(s: Session) = s.can("kyc.view")
    fun canReviewDocument(s: Session, d: LeadDocument) = d.status == "pending" && s.can("booking.manage")
    fun canDeleteDocument(s: Session) = s.user.role == "admin"

    /** Partner card: hidden when Partners is off, or when the person can't manage partners and none is set. */
    fun showPartner(s: Session, partnerName: String?) = s.on("partners") && (s.can("partner.manage") || !partnerName.isNullOrBlank())

    /** Only an admin changes an existing partner (growth.ts). */
    fun canChangePartner(s: Session, partnerId: Long?) = s.can("partner.manage") && (partnerId == null || s.user.role == "admin")

    // ---------- Lists ----------

    /** Web HandoffModal: active closing managers. */
    fun closingManagers(people: List<Person>) = people.filter { it.role in CLOSING_ROLES }

    /** Who a lead can be moved to: lead roles, within the team when the server limits it (web isLeadRole + team_ids). */
    fun assignees(dir: PeopleDirectory): List<Person> =
        dir.users.filter { it.role in LEAD_ROLES && (dir.teamIds == null || it.id in dir.teamIds) }

    /** Web BookingModal: not waiting on a booking, and Available (or held for this very lead). */
    fun bookableUnits(units: List<UnitPick>, leadId: Long) =
        units.filter { !it.pendingBooking && (it.status == "Available" || (it.status == "Hold" && it.leadId == leadId)) }

    /** Web CostSheetModal: priced and not booked or sold. */
    fun costSheetUnits(units: List<UnitPick>) = units.filter { (it.priceLakhs ?: 0.0) > 0 && it.status !in setOf("Booked", "Sold") }

    fun unitLabel(u: UnitPick) = listOfNotNull("Tower ${u.tower}", u.number, u.configuration?.takeIf { it.isNotBlank() }, Domain.lakhs(u.priceLakhs)).joinToString(" · ")

    // ---------- Forms ----------

    /** Web BookingModal amount/discount checks (server: amount > 0, discount 0..50, discounts switched on). */
    fun bookError(amount: String, discount: String, discountsOn: Boolean): String? {
        val a = amount.trim().toDoubleOrNull()
        if (a == null || a < 1) return "Enter the amount in lakhs."
        if (!discountsOn) return null
        val d = discount.trim().ifEmpty { "0" }.toDoubleOrNull() ?: return "Discount must be a number."
        if (d < 0 || d > 50) return "Discount can be 0 to 50%."
        return null
    }

    /** Handoff: a closing manager and a note of at least 5 characters (server message). */
    fun handoffError(salesId: Long?, notes: String): String? = when {
        salesId == null -> "Choose a closing manager."
        notes.trim().length < 5 -> "Add a short note for the closing manager."
        else -> null
    }

    data class EditForm(
        val name: String,
        val email: String,
        val projectId: Long?,
        val configuration: String,
        val budget: String,
        val location: String,
        val timeline: String,
        val notes: String,
        val labels: String,
        val profile: Map<String, String>,
    )

    fun editForm(l: LeadFull, profile: Map<String, String>) = EditForm(
        name = l.name, email = l.email.orEmpty(), projectId = l.projectId, configuration = l.configuration.orEmpty(),
        budget = l.budgetLakhs?.let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() }.orEmpty(),
        location = l.preferredLocation.orEmpty(), timeline = l.timeline.orEmpty(), notes = l.notes.orEmpty(),
        labels = l.labels.joinToString(", "), profile = profile,
    )

    private val EMAIL = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

    /** The server's leadFields limits, in plain words, before anything is sent. */
    fun editError(f: EditForm): String? {
        val b = f.budget.trim()
        return when {
            f.name.trim().length < 2 -> "Please enter a name."
            f.name.trim().length > 100 -> "The name is too long."
            f.email.isNotBlank() && !EMAIL.matches(f.email.trim()) -> "That email doesn't look right."
            b.isNotEmpty() && (b.toDoubleOrNull() == null || b.toDouble() <= 0 || b.toDouble() > 100000) -> "Budget must be a number of lakhs."
            f.configuration.length > 60 -> "Configuration is too long."
            f.location.length > 100 -> "Preferred location is too long."
            f.notes.length > 2000 -> "Notes are too long."
            labelsOf(f.labels).size > 12 -> "12 labels at most."
            labelsOf(f.labels).any { it.length > 30 } -> "A label can be 30 characters at most."
            f.profile.values.any { it.length > 200 } -> "A buyer detail is too long."
            else -> null
        }
    }

    fun labelsOf(text: String) = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * Web EditModal body: every field, the profile, project/budget as numbers or null, labels split on commas.
     * [customerOnly]: an admin on a shared lead corrects only what is the same for everyone. The project, tags, notes and
     * buyer details belong to one person each, so they are left out and nobody's own work is written over.
     */
    fun editBody(f: EditForm, customerOnly: Boolean = false): JsonObject = buildJsonObject {
        put("name", f.name.trim())
        put("email", f.email.trim())
        if (!customerOnly) { if (f.projectId == null) put("project_id", JsonNull) else put("project_id", f.projectId) }
        put("configuration", f.configuration.trim())
        val b = f.budget.trim().toDoubleOrNull()
        if (b == null) put("budget_lakhs", JsonNull) else put("budget_lakhs", b)
        put("preferred_location", f.location.trim())
        put("timeline", f.timeline)
        if (customerOnly) return@buildJsonObject
        put("notes", f.notes)
        put("labels", kotlinx.serialization.json.JsonArray(labelsOf(f.labels).map { JsonPrimitive(it) }))
        put("profile", JsonObject(f.profile.filterKeys { k -> BUYER_FIELDS.any { it.key == k } }.mapValues { JsonPrimitive(it.value.trim()) }))
    }

    /** An admin's edit of a shared lead: only the fields that are not as they were when the form [opened], so what each person noted stays. */
    fun sharedEditBody(f: EditForm, opened: EditForm): JsonObject {
        val before = editBody(opened, customerOnly = true)
        return JsonObject(editBody(f, customerOnly = true).filter { (key, value) -> value != before[key] })
    }

    // ---------- KYC (shared/domain.ts panValid, aadhaarValid) ----------

    fun panValid(raw: String) = Regex("^[A-Z]{3}[ABCFGHLJPTK][A-Z]\\d{4}[A-Z]$").matches(raw.trim().uppercase().replace(" ", ""))

    private val VD = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), intArrayOf(1, 2, 3, 4, 0, 6, 7, 8, 9, 5), intArrayOf(2, 3, 4, 0, 1, 7, 8, 9, 5, 6),
        intArrayOf(3, 4, 0, 1, 2, 8, 9, 5, 6, 7), intArrayOf(4, 0, 1, 2, 3, 9, 5, 6, 7, 8), intArrayOf(5, 9, 8, 7, 6, 0, 4, 3, 2, 1),
        intArrayOf(6, 5, 9, 8, 7, 1, 0, 4, 3, 2), intArrayOf(7, 6, 5, 9, 8, 2, 1, 0, 4, 3), intArrayOf(8, 7, 6, 5, 9, 3, 2, 1, 0, 4),
        intArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 0),
    )
    private val VP = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), intArrayOf(1, 5, 7, 6, 2, 8, 3, 0, 9, 4), intArrayOf(5, 8, 0, 3, 7, 9, 6, 1, 4, 2),
        intArrayOf(8, 9, 1, 6, 0, 4, 3, 5, 2, 7), intArrayOf(9, 4, 5, 3, 1, 2, 6, 8, 7, 0), intArrayOf(4, 2, 8, 6, 5, 7, 3, 9, 0, 1),
        intArrayOf(2, 7, 9, 3, 8, 0, 6, 4, 1, 5), intArrayOf(7, 0, 4, 6, 9, 1, 3, 2, 5, 8),
    )

    fun verhoeffValid(digits: String): Boolean {
        if (digits.isEmpty() || !digits.all { it.isDigit() }) return false
        var c = 0
        digits.reversed().forEachIndexed { i, ch -> c = VD[c][VP[i % 8][ch - '0']] }
        return c == 0
    }

    fun aadhaarValid(raw: String): Boolean {
        val d = raw.replace(Regex("[\\s-]"), "")
        return Regex("^[2-9]\\d{11}$").matches(d) && verhoeffValid(d)
    }

    /** What Save sends: only boxes that were filled in (web KycNumbers: "Leave a box empty to keep what is saved"). */
    fun kycBody(pan: String, aadhaar: String): JsonObject = buildJsonObject {
        if (pan.isNotBlank()) put("pan", pan.trim().uppercase())
        if (aadhaar.isNotBlank()) put("aadhaar", aadhaar.trim())
    }

    fun kycError(pan: String, aadhaar: String): String? = when {
        pan.isBlank() && aadhaar.isBlank() -> "Type a PAN or an Aadhaar number."
        pan.isNotBlank() && !panValid(pan) -> "That PAN does not look right. It should be 5 letters, 4 digits and 1 letter, like ABCPE1234F."
        aadhaar.isNotBlank() && !aadhaarValid(aadhaar) -> "That Aadhaar number is not valid. Please check all 12 digits."
        else -> null
    }

    // ---------- Documents ----------

    /** Server sniffs PDF, JPG, PNG; up to 10 MB (postsales.ts MAX_FILE). */
    const val MAX_DOCUMENT_BYTES = 10L * 1024 * 1024
    val DOCUMENT_MIME = arrayOf("application/pdf", "image/jpeg", "image/png")

    fun documentTone(status: String) = when (status) { "verified" -> Tone.Ok; "rejected" -> Tone.Danger; else -> Tone.Warn }

    fun documentLine(d: LeadDocument) = listOfNotNull(d.filename?.takeIf { it.isNotBlank() }, d.uploadedByName, if (d.inDrive) "In Drive" else null).joinToString(" · ")

    /** A safe cache name for an opened document: from its id and type only. */
    fun documentFileName(id: Long, mime: String?): String {
        val ext = when { mime == "application/pdf" -> "pdf"; mime == "image/png" -> "png"; mime?.startsWith("image/") == true -> "jpg"; else -> "bin" }
        return "Document-$id.$ext"
    }

    // ---------- Visits, requests, matches ----------

    fun visitTone(status: String) = when (status) {
        "Scheduled", "Confirmed" -> Tone.Brand
        "No Show", "Cancelled" -> Tone.Danger
        else -> Tone.Ok
    }

    fun visitUpcoming(status: String) = status == "Scheduled" || status == "Confirmed"

    fun approvalTone(status: String) = when (status) { "approved" -> Tone.Ok; "rejected" -> Tone.Danger; else -> Tone.Warn }

    fun approvalLine(a: LeadApproval) = listOfNotNull(
        a.type.replaceFirstChar { it.uppercase() },
        Domain.lakhs(a.amountLakhs),
        a.discountPercent?.takeIf { it > 0 }?.let { "${trimNumber(it)}% off" },
    ).joinToString(" · ")

    fun matchTone(score: Int) = if (score >= 80) Tone.Ok else Tone.Brand

    fun matchesHint(total: Int) = "$total available ${if (total == 1) "home fits" else "homes fit"} this requirement"

    private fun trimNumber(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    /** Web googleCalendarLink: a one-hour event from the visit time (UTC stamps). */
    fun googleCalendarLink(title: String, location: String, start: Instant): String {
        val f = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return "https://calendar.google.com/calendar/render?action=TEMPLATE&text=${enc(title)}&location=${enc(location)}&dates=${f.format(start)}/${f.format(start.plusSeconds(3600))}"
    }

    // ---------- Contact card ----------

    /** Web downloadVcard: the same lines, CRLF. */
    fun vcard(name: String, phone: String, email: String?): String = listOfNotNull(
        "BEGIN:VCARD", "VERSION:3.0", "FN:${escape(name)}", "TEL;TYPE=CELL:$phone",
        email?.takeIf { it.isNotBlank() }?.let { "EMAIL:$it" }, "ORG:Archstone lead", "END:VCARD",
    ).joinToString("\r\n")

    private fun escape(s: String) = s.replace("\\", "\\\\").replace(",", "\\,").replace(";", "\\;").replace("\n", " ")

    fun vcardFileName(name: String) = name.replace(Regex("[^\\w ]+"), "").trim().ifEmpty { "Contact" } + ".vcf"

    /** Web consent line. */
    fun consentLine(more: LeadMore) = if (more.waOptIn) "WhatsApp consent: ${more.waOptInSource.orEmpty()}".trimEnd(':', ' ') else "No marketing consent recorded"

    /** The question the web's "Ask AI" button opens the assistant with. */
    const val ASK_AI_QUESTION = "What should I say to this customer next?"

    /** Sentiment chip tone (web Badge). */
    fun sentimentTone(s: String) = when (s) { "positive" -> Tone.Ok; "negative" -> Tone.Danger; else -> Tone.Slate }
}
