package com.archstone.connect.ui.partners

import com.archstone.connect.data.FlexBool
import com.archstone.connect.ui.account.Choice
import com.archstone.connect.ui.account.Fmt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import java.time.LocalDate

// server/routes/partners.ts, growth.ts (commission status), erase.ts (delete a partner)
interface PartnersApi {
    @GET("partners") suspend fun page(): PartnersPage
    @POST("partners") suspend fun create(@Body body: PartnerBody): Created
    @PUT("partners/{id}") suspend fun update(@Path("id") id: Long, @Body body: PartnerBody): Ok
    @PUT("partners/{id}/manager") suspend fun move(@Path("id") id: Long, @Body body: ManagerBody): Ok
    @GET("partners/{id}/contacts") suspend fun contacts(@Path("id") id: Long): Contacts
    @POST("partners/{id}/contacts") suspend fun logContact(@Path("id") id: Long, @Body body: ContactBody): Created
    @POST("partners/{id}/leads") suspend fun addLead(@Path("id") id: Long, @Body body: PartnerLeadBody): PartnerLeadResult
    @POST("commissions/{id}/status") suspend fun commission(@Path("id") id: Long, @Body body: StatusBody): Ok
    @GET("erase/partners/{id}") suspend fun eraseImpact(@Path("id") id: Long): EraseImpact
    @POST("erase/partners/{id}") suspend fun erase(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): Ok
}

@Serializable data class Ok(val ok: Boolean = false)
@Serializable data class Created(val id: Long = 0)
/** `manager_id` is always written, null included ("No manager" / "Not assigned"; the server requires the key). */
@Serializable(with = ManagerBodySerializer::class) data class ManagerBody(val managerId: Long?)

object ManagerBodySerializer : com.archstone.connect.data.ExplicitNullWriter<ManagerBody>({
    kotlinx.serialization.json.JsonObject(mapOf("manager_id" to com.archstone.connect.data.idOrNull(it.managerId)))
})
@Serializable data class StatusBody(val status: String)

@Serializable
data class Partner(
    val id: Long = 0,
    val name: String = "",
    val firm: String? = null,
    val area: String? = null,
    val phone: String? = null,
    val email: String? = null,
    @SerialName("rera_agent_number") val reraAgentNumber: String? = null,
    @SerialName("commission_percent") val commissionPercent: Double = 0.0,
    val status: String = "active",
    @SerialName("manager_id") val managerId: Long? = null,
    @SerialName("manager_name") val managerName: String? = null,
    @Serializable(with = FlexBool::class) val due: Boolean = false,
    @SerialName("last_contact_at") val lastContactAt: String? = null,
    @SerialName("next_contact_on") val nextContactOn: String? = null,
    val leads: Int = 0,
    @SerialName("leads_7d") val leads7d: Int = 0,
    val bookings: Int = 0,
    @SerialName("booking_lakhs") val bookingLakhs: Double = 0.0,
    @SerialName("due_lakhs") val dueLakhs: Double = 0.0,
    @SerialName("paid_lakhs") val paidLakhs: Double = 0.0,
)

@Serializable
data class RecentLead(
    val id: Long = 0, val name: String = "", val stage: String = "", @SerialName("created_at") val createdAt: String? = null,
    @SerialName("partner_name") val partnerName: String? = null, @SerialName("project_name") val projectName: String? = null,
)

@Serializable
data class RecentVisit(
    val id: Long = 0, @SerialName("lead_id") val leadId: Long = 0, @SerialName("scheduled_at") val scheduledAt: String? = null, val status: String = "",
    @SerialName("lead_name") val leadName: String = "", @SerialName("partner_name") val partnerName: String? = null, @SerialName("project_name") val projectName: String? = null,
)

@Serializable
data class MonthBooking(
    val id: Long = 0, @SerialName("amount_lakhs") val amountLakhs: Double = 0.0, @SerialName("lead_id") val leadId: Long = 0, @SerialName("lead_name") val leadName: String = "",
    @SerialName("partner_name") val partnerName: String? = null, @SerialName("project_name") val projectName: String? = null, val tower: String? = null,
    @SerialName("unit_number") val unitNumber: String? = null,
)

@Serializable data class TopPartner(val id: Long = 0, val name: String = "", val firm: String? = null, val bookings: Int = 0, @SerialName("booking_lakhs") val bookingLakhs: Double = 0.0)

@Serializable
data class Commission(
    val id: Long = 0, val status: String = "pending", val percent: Double = 0.0, @SerialName("amount_lakhs") val amountLakhs: Double = 0.0,
    @SerialName("partner_name") val partnerName: String = "", @SerialName("lead_name") val leadName: String = "", @SerialName("booking_lakhs") val bookingLakhs: Double = 0.0,
)

@Serializable data class PartnerCounts(@SerialName("leads_7d") val leads7d: Int = 0, @SerialName("visits_7d") val visits7d: Int = 0)
@Serializable data class Manager(val id: Long = 0, val name: String = "")

@Serializable
data class PartnersPage(
    val today: String = "",
    val partners: List<Partner> = emptyList(),
    @SerialName("recent_leads") val recentLeads: List<RecentLead> = emptyList(),
    @SerialName("recent_visits") val recentVisits: List<RecentVisit> = emptyList(),
    @SerialName("month_bookings") val monthBookings: List<MonthBooking> = emptyList(),
    val counts: PartnerCounts = PartnerCounts(),
    @SerialName("top_partners") val topPartners: List<TopPartner> = emptyList(),
    val commissions: List<Commission> = emptyList(),
    @SerialName("can_move") val canMove: Boolean = false,
    val managers: List<Manager> = emptyList(),
    val kinds: List<String> = listOf("Call", "WhatsApp", "Meeting", "Site visit"),
)

@Serializable
data class PartnerBody(
    val name: String, val firm: String = "", val area: String = "", val phone: String = "", val email: String = "",
    @SerialName("rera_agent_number") val reraAgentNumber: String = "", @SerialName("commission_percent") val commissionPercent: Double,
    val status: String = "active", @SerialName("manager_id") val managerId: Long? = null,
)

@Serializable
data class ContactRow(
    val id: Long = 0, val kind: String = "", val notes: String? = null, @SerialName("created_at") val createdAt: String? = null,
    @SerialName("user_name") val userName: String? = null, @SerialName("next_contact_on") val nextContactOn: String? = null,
)

@Serializable data class Contacts(val contacts: List<ContactRow> = emptyList())
@Serializable data class ContactBody(val kind: String, val notes: String = "", @SerialName("next_contact_on") val nextContactOn: String = "")

@Serializable
data class PartnerLeadBody(
    val name: String, val phone: String, val notes: String = "", @SerialName("project_id") val projectId: Long? = null, @SerialName("owner_id") val ownerId: Long? = null,
)

@Serializable data class PartnerLeadResult(val id: Long = 0, @Serializable(with = FlexBool::class) val attributed: Boolean = true)

@Serializable data class EraseImpact(val partner: Manager = Manager(), val contacts: Int = 0, val customers: Int = 0, val commissions: Int = 0)

data class PartnerFilters(
    val q: String = "", val status: String = "", val firm: String = "", val area: String = "", val manager: String = "",
    val commission: String = "", val sort: String = "", val due: Boolean = false,
)

/** Rules of the web Partners page. */
object PartnerRules {
    val SORTS = listOf(Choice("", "Default"), Choice("leads", "Most leads"), Choice("bookings", "Most bookings"), Choice("due", "Most commission due"))

    fun filter(list: List<Partner>, f: PartnerFilters): List<Partner> {
        val w = f.q.trim().lowercase()
        val out = list.filter { p ->
            (f.status.isEmpty() || p.status == f.status) && (f.firm.isEmpty() || p.firm == f.firm) && (f.area.isEmpty() || p.area == f.area) &&
                (f.manager.isEmpty() || (p.managerName ?: "Not assigned") == f.manager) && (!f.due || p.due) &&
                (w.isEmpty() || listOf(p.name, p.firm, p.area, p.phone, p.reraAgentNumber).any { it.orEmpty().lowercase().contains(w) })
        }
        return when (f.sort) {
            "leads" -> out.sortedByDescending { it.leads }
            "bookings" -> out.sortedByDescending { it.bookings }
            "due" -> out.sortedByDescending { it.dueLakhs }
            else -> out
        }
    }

    fun commissionDue(c: List<Commission>) = c.filter { it.status == "pending" }.sumOf { it.amountLakhs }

    fun options(values: List<String?>) = values.filterNotNull().filter { it.isNotBlank() }.distinct().sorted().map { Choice(it, it) }

    fun line(p: Partner) = listOfNotNull(p.firm?.takeIf { it.isNotBlank() } ?: "Independent", p.area?.takeIf { it.isNotBlank() }, p.phone?.takeIf { it.isNotBlank() }).joinToString(" · ")

    fun contactLine(p: Partner, now: java.time.Instant) = buildString {
        append(p.managerName?.let { "Sourcing: $it" } ?: "Not assigned")
        append(if (p.lastContactAt != null) " · last contact ${Fmt.ago(p.lastContactAt, now)}" else " · never contacted")
        p.nextContactOn?.let { append(" · next ${Fmt.day(it)}") }
    }

    /** Commission actions: anyone with booking.manage approves a pending one; only an admin marks an approved one paid. */
    fun canApprove(c: Commission, bookingManage: Boolean) = c.status == "pending" && bookingManage
    fun canPay(c: Commission, admin: Boolean) = c.status == "approved" && admin

    fun commissionTone(s: String) = when (s) { "paid" -> com.archstone.connect.data.Domain.Tone.Ok; "approved" -> com.archstone.connect.data.Domain.Tone.Brand; else -> com.archstone.connect.data.Domain.Tone.Warn }

    /** "Contact again on" choices from the India day [today]: none, tomorrow, in 3 days, next week. */
    fun nextChoices(today: LocalDate) = listOf(
        Choice("", "No date"), Choice(today.plusDays(1).toString(), "Tomorrow"), Choice(today.plusDays(3).toString(), "In 3 days"), Choice(today.plusDays(7).toString(), "Next week"),
    )

    fun attributedText(r: PartnerLeadResult) = if (r.attributed) "Lead added and credited to this partner."
    else "This buyer already exists and stays credited to the original source. An admin can review it on the lead page."
}
