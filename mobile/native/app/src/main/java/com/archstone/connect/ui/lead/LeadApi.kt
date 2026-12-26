package com.archstone.connect.ui.lead

import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.FlexBool
import com.archstone.connect.data.LeadDetail
import com.archstone.connect.data.OkResponse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path

/**
 * The rest of the lead page's API (web LeadDetail.tsx): the same routes the web page uses, read from
 * server/routes/crm.ts, postsales.ts, workplace.ts, erase.ts, account.ts, growth.ts and sales.ts. Paths are relative
 * to <server>/api/. No new server routes.
 */
interface LeadApi {
    /** GET /leads/:id, raw: read once into [LeadDetail] and [LeadExtras] (documents, approvals, booking...). */
    @GET("leads/{id}") suspend fun leadRaw(@Path("id") id: Long): JsonElement

    /** Edit requirement and "do not contact" (crm.ts PATCH /leads/:id). Only the fields sent change. */
    @PATCH("leads/{id}") suspend fun patchLead(@Path("id") id: Long, @Body body: JsonObject): OkResponse

    /** Managers only; hidden from agents (crm.ts). */
    @POST("leads/{id}/manager-note") suspend fun managerNote(@Path("id") id: Long, @Body body: TextBody): OkResponse

    @POST("leads/{id}/handoff") suspend fun handoff(@Path("id") id: Long, @Body body: HandoffBody): OkResponse

    /** lead.reassign; 428 = protected lead, send again with override_reason (web lib/assign.ts). */
    @POST("leads/assign") suspend fun assign(@Body body: AssignBody): OkResponse

    @GET("directory") suspend fun directory(): PeopleDirectory

    @GET("leads/{id}/matches") suspend fun matches(@Path("id") id: Long): MatchesResponse

    @GET("leads/{id}/kyc") suspend fun kyc(@Path("id") id: Long): KycNumbers
    @PUT("leads/{id}/kyc") suspend fun saveKyc(@Path("id") id: Long, @Body body: JsonObject): OkResponse

    @POST("documents/{id}/review") suspend fun reviewDocument(@Path("id") id: Long, @Body body: ReviewBody): OkResponse
    @POST("documents/{id}/drive") suspend fun documentToDrive(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): OkResponse
    @DELETE("erase/documents/{id}") suspend fun deleteDocument(@Path("id") id: Long): OkResponse

    @POST("leads/{id}/google-contact") suspend fun googleContact(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): OkResponse

    @GET("partners") suspend fun partners(): PartnersResponse
    @POST("leads/{id}/partner") suspend fun setPartner(@Path("id") id: Long, @Body body: PartnerBody): OkResponse

    @POST("leads/{id}/ai/summary") suspend fun aiSummary(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): AiText

    @POST("leads/{id}/erase") suspend fun erase(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): OkResponse

    @GET("projects") suspend fun projects(): ProjectList
    @GET("projects/{id}/units") suspend fun units(@Path("id") id: Long): UnitList

    /** sales.ts: an admin books at once (201 "booked"); anyone else's goes for approval (202 "pending"). */
    @POST("units/{id}/book") suspend fun book(@Path("id") id: Long, @Body body: BookBody): BookResult
}

/** One [LeadApi] per API client: it shares the app's OkHttp client, so the signed-in cookie goes with every call. */
object Leads {
    @Volatile private var cached: Pair<ApiClient, LeadApi>? = null

    fun api(client: ApiClient): LeadApi {
        cached?.let { (c, a) -> if (c === client) return a }
        val api = Retrofit.Builder()
            .baseUrl(client.serverUrl.resolve("api/")!!)
            .client(client.http)
            .addConverterFactory(CrmJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(LeadApi::class.java)
        cached = client to api
        return api
    }

    fun api(graph: AppGraph): LeadApi = api(graph.client)

    /** The lead page in one read: the shared [LeadDetail] plus what only this page shows. */
    fun parse(json: JsonElement): Pair<LeadDetail, LeadExtras> =
        CrmJson.decodeFromJsonElement(LeadDetail.serializer(), json) to CrmJson.decodeFromJsonElement(LeadExtras.serializer(), json)
}

// ---------- Shapes (server/routes/crm.ts GET /leads/:id and friends) ----------

@Serializable
data class LeadExtras(
    val lead: LeadMore = LeadMore(),
    val project: ProjectMore? = null,
    val documents: List<LeadDocument> = emptyList(),
    val approvals: List<LeadApproval> = emptyList(),
    val booking: BookingRef? = null,
    val visits: List<VisitRow> = emptyList(),
    /** Sent to admins only: this lead can be shared with several people now. */
    @SerialName("can_share") val canShare: Boolean = false,
)

@Serializable
data class LeadMore(
    @SerialName("presales_id") val presalesId: Long? = null,
    @SerialName("partner_id") val partnerId: Long? = null,
    @SerialName("wa_opt_in") @Serializable(with = FlexBool::class) val waOptIn: Boolean = false,
    @SerialName("wa_opt_in_source") val waOptInSource: String? = null,
    val sentiment: String? = null,
    val intent: String? = null,
    /** Sent to admins only: several people work this lead. For everyone else the field does not exist. */
    @Serializable(with = FlexBool::class) val shared: Boolean = false,
)

@Serializable
data class ProjectMore(
    val id: Long = 0,
    val name: String = "",
    @SerialName("rera_number") val reraNumber: String? = null,
)

@Serializable
data class LeadDocument(
    val id: Long,
    val type: String = "",
    val filename: String? = null,
    val size: Long = 0,
    val status: String = "pending",
    @SerialName("in_drive") @Serializable(with = FlexBool::class) val inDrive: Boolean = false,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("uploaded_by_name") val uploadedByName: String? = null,
)

@Serializable
data class LeadApproval(
    val id: Long,
    val type: String = "",
    @SerialName("amount_lakhs") val amountLakhs: Double? = null,
    @SerialName("discount_percent") val discountPercent: Double? = null,
    val status: String = "pending",
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class BookingRef(val id: Long, val status: String = "active")

@Serializable
data class VisitRow(
    val id: Long,
    @SerialName("scheduled_at") val scheduledAt: String? = null,
    val status: String = "",
    val rating: Int? = null,
    val feedback: String? = null,
    @Serializable(with = FlexBool::class) val pickup: Boolean = false,
    @SerialName("project_name") val projectName: String = "",
)

@Serializable
data class TextBody(val body: String)

@Serializable
data class HandoffBody(@SerialName("sales_id") val salesId: Long, val notes: String)

@Serializable
data class AssignBody(
    @SerialName("lead_ids") val leadIds: List<Long>,
    @SerialName("owner_id") val ownerId: Long,
    @SerialName("override_reason") val overrideReason: String? = null,
)

@Serializable
data class Person(val id: Long = 0, val name: String = "", val role: String = "")

/** GET /directory: active people, and (for a team leader) the people they may assign to; null = anyone. */
@Serializable
data class PeopleDirectory(
    val users: List<Person> = emptyList(),
    @SerialName("team_ids") val teamIds: List<Long>? = null,
    val canReassign: Boolean = false,
)

@Serializable
data class MatchesResponse(val homes: List<MatchHome> = emptyList(), val total: Int = 0)

@Serializable
data class MatchHome(
    val id: Long,
    @SerialName("project_id") val projectId: Long = 0,
    @SerialName("project_name") val projectName: String = "",
    val tower: String? = null,
    val number: String? = null,
    val configuration: String? = null,
    @SerialName("price_lakhs") val priceLakhs: Double? = null,
    val score: Int = 0,
    val reasons: List<String> = emptyList(),
)

@Serializable
data class KycNumbers(
    val pan: String = "",
    val aadhaar: String = "",
    @SerialName("aadhaar_also_on") val aadhaarAlsoOn: List<Long> = emptyList(),
)

@Serializable
data class ReviewBody(val status: String)

@Serializable
data class PartnersResponse(val partners: List<PartnerRow> = emptyList())

@Serializable
data class PartnerRow(val id: Long, val name: String = "", val status: String? = null)

/** `partner_id` is always written, null included ("None" clears the partner; the server requires the key). */
@Serializable(with = PartnerBodySerializer::class)
data class PartnerBody(val partnerId: Long?)

object PartnerBodySerializer : com.archstone.connect.data.ExplicitNullWriter<PartnerBody>({
    kotlinx.serialization.json.JsonObject(mapOf("partner_id" to com.archstone.connect.data.idOrNull(it.partnerId)))
})

@Serializable
data class AiText(val text: String = "")

@Serializable
data class ProjectList(val projects: List<ProjectPick> = emptyList())

@Serializable
data class ProjectPick(val id: Long, val name: String = "")

@Serializable
data class UnitList(val units: List<UnitPick> = emptyList())

@Serializable
data class UnitPick(
    val id: Long,
    val tower: String = "",
    val number: String = "",
    val configuration: String? = null,
    @SerialName("price_lakhs") val priceLakhs: Double? = null,
    val status: String = "Available",
    @SerialName("lead_id") val leadId: Long? = null,
    @SerialName("pending_booking") @Serializable(with = FlexBool::class) val pendingBooking: Boolean = false,
)

@Serializable
data class BookBody(
    @SerialName("lead_id") val leadId: Long,
    @SerialName("amount_lakhs") val amountLakhs: Double,
    @SerialName("discount_percent") val discountPercent: Double = 0.0,
    val note: String = "",
    /** Whose part of a shared lead the booking is for (an admin chooses). Null is not sent. */
    @SerialName("person_id") val personId: Long? = null,
)

@Serializable
data class BookResult(val status: String = "", @SerialName("booking_id") val bookingId: Long? = null, @SerialName("approval_id") val approvalId: Long? = null)
