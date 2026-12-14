package com.archstone.connect.ui.leads

import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.DirectoryLabel
import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.OkResponse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.QueryMap

/**
 * The routes the web Leads page (web/src/pages/Leads.tsx) uses that the shared CrmApi does not carry.
 * Shapes are read from server/routes/crm.ts, insights.ts and sales.ts. Paths are relative to <server>/api/.
 */
interface LeadsApi {
    /** GET /leads: the list plus every count beside it (crm.ts). */
    @GET("leads") suspend fun leads(@QueryMap query: Map<String, String>): LeadsListPage
    @GET("directory") suspend fun directory(): LeadsDirectory
    @GET("projects") suspend fun projects(): LeadProjects
    @GET("leads-campaigns") suspend fun campaigns(@QueryMap query: Map<String, String>): LeadCampaigns
    @GET("saved-filters") suspend fun savedFilters(): SavedFilters
    @POST("saved-filters") suspend fun saveFilter(@Body body: SaveFilterBody): OkResponse
    @DELETE("saved-filters/{id}") suspend fun deleteFilter(@Path("id") id: Long): OkResponse

    /** Add lead (lead.create). 201 = new lead, 200 = the phone number was already in the CRM. */
    @POST("leads") suspend fun create(@Body body: NewLeadBody): CreateLeadResult
    /** Import rows (lead.import). */
    @POST("leads/import") suspend fun import(@Body body: ImportBody): ImportResult
    /** An .xlsx file as raw bytes (lead.import) -> its rows, header keys as in the file. */
    @POST("leads/parse-xlsx") suspend fun parseXlsx(@Body file: RequestBody): ParsedRows

    /** Bulk reassign (lead.reassign). 428 = protected leads, send again with override_reason. */
    @POST("leads/assign") suspend fun assign(@Body body: AssignBody): AssignResult
    @POST("leads/auto-distribute") suspend fun autoDistribute(@Body body: Map<String, String> = emptyMap()): DistributeResult
    @POST("leads/{id}/stage") suspend fun setStage(@Path("id") id: Long, @Body body: StageChange): OkResponse
    @POST("leads/{id}/labels") suspend fun setLabels(@Path("id") id: Long, @Body body: LabelsChange): OkResponse
}

/** One [LeadsApi] per API client: it shares the app's OkHttp client, so the signed-in cookie goes with every call. */
object Leads {
    @Volatile private var cached: Pair<ApiClient, LeadsApi>? = null

    fun api(client: ApiClient): LeadsApi {
        cached?.let { (c, a) -> if (c === client) return a }
        val api = Retrofit.Builder()
            .baseUrl(client.serverUrl.resolve("api/")!!)
            .client(client.http)
            .addConverterFactory(CrmJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(LeadsApi::class.java)
        cached = client to api
        return api
    }
}

@Serializable
data class LeadsListPage(
    val leads: List<LeadSummary> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
    val pageSize: Int = 40,
    @SerialName("stage_counts") val stageCounts: Map<String, Int> = emptyMap(),
    @SerialName("result_counts") val resultCounts: Map<String, Int> = emptyMap(),
    val unassigned: Int = 0,
    @SerialName("several_callers") val severalCallers: Int? = null,
    @SerialName("duplicate_groups") val duplicateGroups: Int? = null,
    @SerialName("campaign_hidden") val campaignHidden: Int? = null,
    /** Follow-up types in use, for the Action filter. */
    val actions: List<String> = emptyList(),
)

@Serializable
data class LeadsDirectory(
    val users: List<DirectoryUser> = emptyList(),
    /** Who this person may assign leads to; null = anyone. */
    @SerialName("team_ids") val teamIds: List<Long>? = null,
    val canReassign: Boolean = false,
    val customStages: List<String> = emptyList(),
    val labels: List<DirectoryLabel> = emptyList(),
)

@Serializable data class LeadProject(val id: Long = 0, val name: String = "")
@Serializable data class LeadProjects(val projects: List<LeadProject> = emptyList())
@Serializable data class LeadCampaigns(val campaigns: List<String> = emptyList(), val adsets: List<String> = emptyList(), val ads: List<String> = emptyList())

@Serializable data class SavedFilter(val id: Long = 0, val name: String = "", val query: String = "")
@Serializable data class SavedFilters(val filters: List<SavedFilter> = emptyList())
@Serializable data class SaveFilterBody(val name: String, val query: String)

@Serializable
data class NewLeadBody(
    val name: String,
    val phone: String,
    val email: String = "",
    val source: String = "Manual",
    @SerialName("project_id") val projectId: Long? = null,
    val configuration: String = "",
    @SerialName("budget_lakhs") val budgetLakhs: Double? = null,
    val timeline: String = "",
    val notes: String = "",
    @SerialName("wa_opt_in") val waOptIn: Boolean = false,
)

@Serializable data class CreateLeadResult(val id: Long = 0, val duplicate: Boolean = false, val created: Boolean = false)

@Serializable
data class ImportBody(val rows: List<Map<String, String>>, @SerialName("consent_source") val consentSource: String? = null)

@Serializable data class ImportFailure(val row: Int = 0, val reason: String = "")
@Serializable data class ImportResult(val created: Int = 0, val duplicates: Int = 0, val failed: List<ImportFailure> = emptyList())
@Serializable data class ParsedRows(val rows: List<Map<String, String>> = emptyList())

@Serializable
data class AssignBody(
    @SerialName("lead_ids") val leadIds: List<Long>,
    @SerialName("owner_id") val ownerId: Long,
    @SerialName("override_reason") val overrideReason: String? = null,
)

@Serializable data class AssignResult(val ok: Boolean = false, val overridden: Int = 0)
@Serializable data class DistributeResult(val assigned: Int = 0, val waiting: Int = 0)
@Serializable data class StageChange(val stage: String, @SerialName("lost_reason") val lostReason: String? = null)
@Serializable data class LabelsChange(val labels: List<String>)
