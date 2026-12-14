package com.archstone.connect.ui.queue

import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.FlexBool
import com.archstone.connect.data.OkResponse
import com.archstone.connect.ui.campaign.CallListsResponse
import com.archstone.connect.ui.hot.HotBoard
import com.archstone.connect.ui.inbox.AssignBody
import com.archstone.connect.ui.inbox.ConversationsResponse
import com.archstone.connect.ui.inbox.DraftBody
import com.archstone.connect.ui.inbox.DraftResponse
import com.archstone.connect.ui.inbox.InboxThread
import com.archstone.connect.ui.inbox.LabelsBody
import com.archstone.connect.ui.inbox.MediaBody
import com.archstone.connect.ui.inbox.MediaResponse
import com.archstone.connect.ui.inbox.TemplateBody
import com.archstone.connect.ui.inbox.TemplatesResponse
import com.archstone.connect.ui.inbox.TextBody
import com.archstone.connect.ui.inbox.WaNumbers
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.QueryMap
import java.util.WeakHashMap

/**
 * The CRM routes behind Hot leads, My work queue, Campaign leads and the WhatsApp inbox (same server, same API as
 * the web pages HotLeads.tsx, WorkQueue.tsx, Leads.tsx campaign view and Inbox.tsx). Paths are relative to /api/.
 */
interface WorkApi {
    // Hot leads (server/routes/scoring.ts /hot-board)
    @GET("hot-board") suspend fun hotBoard(@QueryMap query: Map<String, String>): HotBoard
    @GET("projects") suspend fun projects(): ProjectsResponse
    @GET("directory") suspend fun directory(): TeamDirectory

    // My work queue (server/routes/dialer.ts /queue)
    @GET("queue") suspend fun queue(@QueryMap query: Map<String, String>): QueueResponse

    // Campaign leads: the leads list with kind=campaign, plus the calling lists (server/routes/crm.ts, dialer.ts)
    @GET("leads") suspend fun leads(@QueryMap query: Map<String, String>): JsonObject
    @GET("dialer/lists") suspend fun callLists(): CallListsResponse

    // WhatsApp inbox (server/routes/messaging.ts, control.ts)
    @GET("inbox") suspend fun inbox(@QueryMap query: Map<String, String>): ConversationsResponse
    @GET("inbox/{id}") suspend fun thread(@Path("id") leadId: Long): InboxThread
    @GET("wa-numbers/mine") suspend fun waNumbers(): WaNumbers
    @GET("templates") suspend fun templates(): TemplatesResponse
    @GET("media") suspend fun media(): MediaResponse
    @POST("inbox/{id}/text") suspend fun sendText(@Path("id") leadId: Long, @Body body: TextBody): JsonObject
    @POST("inbox/{id}/template") suspend fun sendTemplate(@Path("id") leadId: Long, @Body body: TemplateBody): JsonObject
    @POST("inbox/{id}/media") suspend fun sendMedia(@Path("id") leadId: Long, @Body body: MediaBody): JsonObject
    @POST("inbox/{id}/simulate") suspend fun simulate(@Path("id") leadId: Long, @Body body: TextBody): OkResponse
    @POST("leads/{id}/note") suspend fun note(@Path("id") leadId: Long, @Body body: TextBody): OkResponse
    @POST("leads/{id}/labels") suspend fun labels(@Path("id") leadId: Long, @Body body: LabelsBody): OkResponse
    @POST("leads/{id}/ai/draft") suspend fun draft(@Path("id") leadId: Long, @Body body: DraftBody): DraftResponse
    @POST("leads/assign") suspend fun assign(@Body body: AssignBody): OkResponse
    @POST("inbox-simulate-new") suspend fun simulateNew(@Body body: Map<String, String> = emptyMap()): NewContact
}

/** Demo only: the id of the sample contact that just wrote in. */
@Serializable
data class NewContact(val id: Long? = null)

private val apis = WeakHashMap<ApiClient, WorkApi>()

/** One [WorkApi] per signed-in client, on the same OkHttp client (cookies, user agent) as the rest of the app. */
fun ApiClient.work(): WorkApi = synchronized(apis) {
    apis.getOrPut(this) {
        Retrofit.Builder()
            .baseUrl(serverUrl.resolve("api/")!!)
            .client(http)
            .addConverterFactory(CrmJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(WorkApi::class.java)
    }
}

// ---------- Shared small shapes ----------

@Serializable
data class ProjectRef(val id: Long = 0, val name: String = "")

@Serializable
data class ProjectsResponse(val projects: List<ProjectRef> = emptyList())

/** GET /directory with the team list a manager may pick from (`team_ids` null = everyone). */
@Serializable
data class TeamDirectory(
    val users: List<DirectoryUser> = emptyList(),
    @SerialName("team_ids") val teamIds: List<Long>? = null,
    val labels: List<com.archstone.connect.data.DirectoryLabel> = emptyList(),
) {
    /** People who work leads (web isLeadRole), limited to the manager's team. */
    fun callers(): List<DirectoryUser> = users.filter { it.role in LEAD_ROLES && (teamIds == null || it.id in teamIds) }

    companion object {
        val LEAD_ROLES = setOf("site_head", "sourcing_manager", "closing_manager", "telecaller")
    }
}

// ---------- My work queue ----------

@Serializable
data class QueueTab(val key: String = "", val label: String = "", val count: Int = 0)

@Serializable
data class QueueToday(
    val calls: Int = 0,
    val target: Int = 0,
    @SerialName("followups_due") val followupsDue: Int = 0,
    val overdue: Int = 0,
    val hot: Int = 0,
    val fresh: Int = 0,
)

@Serializable
data class WorkRow(
    val id: Long,
    val name: String = "",
    val phone: String? = null,
    val source: String? = null,
    val stage: String = "",
    val temperature: String? = null,
    @SerialName("project_name") val projectName: String? = null,
    @SerialName("next_task_at") val nextTaskAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("phone_masked") @Serializable(with = FlexBool::class) val phoneMasked: Boolean = false,
    @SerialName("do_not_contact") @Serializable(with = FlexBool::class) val doNotContact: Boolean = false,
)

@Serializable
data class QueueResponse(
    val tabs: List<QueueTab> = emptyList(),
    val tab: String = "fresh",
    val rows: List<WorkRow> = emptyList(),
    val today: QueueToday? = null,
)
