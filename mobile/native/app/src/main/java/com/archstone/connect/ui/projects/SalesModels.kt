package com.archstone.connect.ui.projects

import com.archstone.connect.data.FlexBool
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Shapes of the CRM's sales JSON. Only fields the screens use are listed; unknown keys are ignored (CrmJson).
// SQLite sends booleans as 0/1, read with FlexBool.

// ---------- Site visits (GET /api/visits) ----------

@Serializable
data class VisitsResponse(val visits: List<Visit> = emptyList())

@Serializable
data class Visit(
    val id: Long,
    @SerialName("lead_id") val leadId: Long = 0,
    @SerialName("project_id") val projectId: Long? = null,
    @SerialName("scheduled_at") val scheduledAt: String = "",
    val status: String = "Scheduled",
    @Serializable(FlexBool::class) val pickup: Boolean = false,
    val rating: Int? = null,
    val feedback: String? = null,
    @SerialName("checked_in_at") val checkedInAt: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    @SerialName("confirmed_at") val confirmedAt: String? = null,
    val reschedules: Int = 0,
    @SerialName("next_step") val nextStep: String? = null,
    @SerialName("closed_at") val closedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("booked_by") val bookedBy: String? = null,
    @SerialName("lead_stage") val leadStage: String? = null,
    @SerialName("lead_source") val leadSource: String? = null,
    @SerialName("previous_visits") val previousVisits: Int = 0,
    @SerialName("lead_name") val leadName: String = "",
    @SerialName("project_name") val projectName: String? = null,
    @SerialName("host_name") val hostName: String? = null,
)

@Serializable
data class ScheduleVisitBody(
    @SerialName("lead_id") val leadId: Long,
    @SerialName("project_id") val projectId: Long,
    @SerialName("scheduled_at") val scheduledAt: String,
    val pickup: Boolean = false,
    /** Whose part of a shared lead the visit is for (an admin chooses). Null is not sent. */
    @SerialName("person_id") val personId: Long? = null,
)

@Serializable
data class ScheduleVisitResult(
    val id: Long = 0,
    @SerialName("whatsapp_sent") val whatsappSent: Boolean = false,
    @SerialName("calendar_added") val calendarAdded: Boolean = false,
)

@Serializable
data class CheckInBody(
    val otp: String? = null,
    @SerialName("override_reason") val overrideReason: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
)

@Serializable
data class RescheduleBody(@SerialName("scheduled_at") val scheduledAt: String, val reason: String = "")

@Serializable
data class CloseVisitBody(
    val status: String,
    val rating: Int? = null,
    val feedback: String = "",
    @SerialName("next_step") val nextStep: String = "",
    @SerialName("next_at") val nextAt: String? = null,
    @SerialName("next_type") val nextType: String = "Call back",
)

// ---------- Calendar (GET /api/calendar?from&to) ----------

@Serializable
data class CalendarResponse(val events: List<CalendarEvent> = emptyList())

@Serializable
data class CalendarEvent(
    val id: Long,
    @SerialName("lead_id") val leadId: Long = 0,
    val title: String = "",
    val at: String = "",
    @SerialName("lead_name") val leadName: String = "",
    /** The person a follow-up is assigned to; for a site visit, the project's name. */
    val owner: String? = null,
    /** `visit` or `task`. */
    val kind: String = "task",
)

// ---------- Projects and inventory ----------

@Serializable
data class ProjectsResponse(val projects: List<Project> = emptyList())

@Serializable
data class Project(
    val id: Long,
    val name: String = "",
    val location: String = "",
    val configuration: String = "",
    val type: String = "Residential",
    @SerialName("price_from_lakhs") val priceFromLakhs: Double? = null,
    @SerialName("rera_number") val reraNumber: String = "",
    @SerialName("brochure_url") val brochureUrl: String = "",
    val status: String = "ongoing",
    @SerialName("verify_note") val verifyNote: String = "",
    @SerialName("total_units") val totalUnits: Int = 0,
    @SerialName("available_units") val availableUnits: Int = 0,
    @SerialName("held_units") val heldUnits: Int = 0,
    @SerialName("sold_units") val soldUnits: Int = 0,
    // Cost sheet rates and the telecaller notes (GET /projects sends p.*; used by the project editor).
    @SerialName("gst_percent") val gstPercent: Double? = null,
    @SerialName("stamp_duty_percent") val stampDutyPercent: Double? = null,
    @SerialName("registration_lakhs") val registrationLakhs: Double? = null,
    @SerialName("other_charges_lakhs") val otherChargesLakhs: Double? = null,
    @SerialName("call_script") val callScript: String? = null,
    val objections: String? = null,
)

@Serializable
data class UnitsResponse(val units: List<Flat> = emptyList())

/** One flat (a `units` row). Called Flat here so it never clashes with Kotlin's Unit. */
@Serializable
data class Flat(
    val id: Long,
    val tower: String = "",
    val floor: Int = 0,
    val number: String = "",
    val configuration: String? = null,
    @SerialName("carpet_sqft") val carpetSqft: Double? = null,
    @SerialName("saleable_sqft") val saleableSqft: Double? = null,
    val facing: String? = null,
    val note: String? = null,
    @SerialName("price_lakhs") val priceLakhs: Double? = null,
    @SerialName("rate_psf") val ratePsf: Double? = null,
    val status: String = "Available",
    @SerialName("hold_until") val holdUntil: String? = null,
    @SerialName("held_by") val heldBy: Long? = null,
    @SerialName("lead_id") val leadId: Long? = null,
    @SerialName("held_by_name") val heldByName: String? = null,
    @SerialName("lead_name") val leadName: String? = null,
    @Serializable(FlexBool::class) @SerialName("has_booking") val hasBooking: Boolean = false,
    @SerialName("booking_id") val bookingId: Long? = null,
    @Serializable(FlexBool::class) @SerialName("pending_booking") val pendingBooking: Boolean = false,
)

@Serializable
data class BuyersResponse(val buyers: List<Buyer> = emptyList())

@Serializable
data class Buyer(
    val id: Long,
    val name: String = "",
    val stage: String = "",
    @SerialName("owner_name") val ownerName: String? = null,
    val match: Int = 0,
    val reasons: List<String> = emptyList(),
)

@Serializable
data class ProjectQr(val link: String = "", val qr: String = "")

@Serializable
data class LeadIdBody(@SerialName("lead_id") val leadId: Long)

@Serializable
data class BookUnitBody(@SerialName("lead_id") val leadId: Long, @SerialName("amount_lakhs") val amountLakhs: Double)

@Serializable
data class BookUnitResult(
    /** `booked` (an admin, at once) or `pending` (sent for approval). */
    val status: String = "",
    @SerialName("booking_id") val bookingId: Long? = null,
    @SerialName("approval_id") val approvalId: Long? = null,
)

// ---------- Bookings ----------

@Serializable
data class BookingsResponse(val bookings: List<BookingRow> = emptyList())

@Serializable
data class BookingRow(
    val id: Long,
    @SerialName("lead_id") val leadId: Long = 0,
    @SerialName("amount_lakhs") val amountLakhs: Double = 0.0,
    @SerialName("discount_percent") val discountPercent: Double = 0.0,
    @SerialName("handover_status") val handoverStatus: String = "Booking",
    val status: String = "active",
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("lead_name") val leadName: String = "",
    val tower: String? = null,
    @SerialName("unit_number") val unitNumber: String? = null,
    @SerialName("project_name") val projectName: String? = null,
    @SerialName("collected_lakhs") val collectedLakhs: Double = 0.0,
    val milestones: Int = 0,
    val overdue: Int = 0,
)

@Serializable
data class BookingDetail(
    val booking: BookingInfo,
    val payments: List<Payment> = emptyList(),
    @SerialName("default_plan") val defaultPlan: List<PlanStep> = emptyList(),
)

@Serializable
data class BookingInfo(
    val id: Long,
    @SerialName("lead_id") val leadId: Long = 0,
    @SerialName("unit_id") val unitId: Long? = null,
    @SerialName("amount_lakhs") val amountLakhs: Double = 0.0,
    @SerialName("discount_percent") val discountPercent: Double = 0.0,
    @SerialName("handover_status") val handoverStatus: String = "Booking",
    val status: String = "active",
    @SerialName("portal_hash") val portalHash: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("lead_name") val leadName: String = "",
    val tower: String? = null,
    @SerialName("unit_number") val unitNumber: String? = null,
    @SerialName("project_name") val projectName: String? = null,
)

@Serializable
data class Payment(
    val id: Long,
    @SerialName("booking_id") val bookingId: Long = 0,
    val label: String = "",
    @SerialName("due_date") val dueDate: String = "",
    @SerialName("amount_lakhs") val amountLakhs: Double = 0.0,
    @SerialName("paid_at") val paidAt: String? = null,
    val reference: String? = null,
    @SerialName("receipt_number") val receiptNumber: String? = null,
)

@Serializable
data class PlanStep(val label: String = "", val percent: Double = 0.0)

@Serializable
data class ScheduleItem(
    val label: String,
    @SerialName("due_date") val dueDate: String,
    @SerialName("amount_lakhs") val amountLakhs: Double,
)

@Serializable
data class ScheduleBody(val items: List<ScheduleItem>)

@Serializable
data class HandoverBody(val status: String)

@Serializable
data class ReasonBody(val reason: String)

@Serializable
data class PortalLink(val url: String = "")

// ---------- Payments (GET /api/payments/dashboard) ----------

@Serializable
data class PaymentsDashboard(
    val projects: List<ProjectRef> = emptyList(),
    @SerialName("project_id") val projectId: Long = 0,
    val today: String = "",
    val summary: PaymentSummary = PaymentSummary(),
    val stages: List<StageStrip> = emptyList(),
    val bookings: List<PaymentBooking> = emptyList(),
    val outcomes: List<String> = emptyList(),
)

@Serializable
data class ProjectRef(val id: Long, val name: String = "")

@Serializable
data class PaymentSummary(
    @SerialName("overdue_lakhs") val overdueLakhs: Double = 0.0,
    @SerialName("due_week_lakhs") val dueWeekLakhs: Double = 0.0,
    @SerialName("collected_month_lakhs") val collectedMonthLakhs: Double = 0.0,
    @SerialName("without_schedule") val withoutSchedule: Int = 0,
)

@Serializable
data class StageStrip(
    val label: String = "",
    val received: Int = 0,
    val overdue: Int = 0,
    @SerialName("pending_lakhs") val pendingLakhs: Double = 0.0,
    @SerialName("first_due") val firstDue: String = "",
)

@Serializable
data class PaymentBooking(
    val id: Long,
    @SerialName("lead_id") val leadId: Long = 0,
    @SerialName("amount_lakhs") val amountLakhs: Double = 0.0,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("handover_status") val handoverStatus: String? = null,
    @SerialName("lead_name") val leadName: String = "",
    val phone: String = "",
    val tower: String? = null,
    @SerialName("unit_number") val unitNumber: String? = null,
    val stages: List<PaymentStage> = emptyList(),
    @SerialName("current_stage") val currentStage: String? = null,
    @SerialName("collected_lakhs") val collectedLakhs: Double = 0.0,
)

@Serializable
data class PaymentStage(
    val id: Long,
    @SerialName("booking_id") val bookingId: Long = 0,
    val label: String = "",
    @SerialName("due_date") val dueDate: String = "",
    @SerialName("amount_lakhs") val amountLakhs: Double = 0.0,
    @SerialName("paid_at") val paidAt: String? = null,
    @SerialName("receipt_number") val receiptNumber: String? = null,
    @SerialName("last_outcome") val lastOutcome: String? = null,
    @SerialName("promised_on") val promisedOn: String? = null,
    @SerialName("last_followup_at") val lastFollowupAt: String? = null,
    /** Received | Overdue | Due in 7 days | Upcoming (server paymentState). */
    val state: String = "Upcoming",
)

@Serializable
data class PaymentFollowups(val followups: List<PaymentFollowup> = emptyList())

@Serializable
data class PaymentFollowup(
    val id: Long,
    val outcome: String = "",
    val notes: String? = null,
    @SerialName("promised_on") val promisedOn: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("user_name") val userName: String? = null,
)

@Serializable
data class PaymentFollowupBody(
    val outcome: String,
    val notes: String = "",
    @SerialName("promised_on") val promisedOn: String = "",
)

@Serializable
data class ReferenceBody(val reference: String)

@Serializable
data class PaidResult(@SerialName("receipt_number") val receiptNumber: String = "")

@Serializable
data class IdResponse(val id: Long = 0)
