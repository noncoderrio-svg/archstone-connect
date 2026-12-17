package com.archstone.connect.ui.shell

import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.CrmJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST

/**
 * The few CRM calls the app flow (Home by role, the + sheet) needs beyond phase 1's CrmApi. Same client, cookie and
 * JSON rules; the integrator may move these into CrmApi.
 */
interface FlowApi {
    /** POST /api/leads (server/routes/crm.ts leadFields): 201 created, or 200 with the existing lead when the phone is known. */
    @POST("leads") suspend fun createLead(@Body body: NewLead): NewLeadResult

    /** GET /api/dashboard, the parts Home's team strip reads (leaderboard is managers only). */
    @GET("dashboard") suspend fun dashboardTeam(): TeamDashboard

    /** GET /api/leaderboard/today: top callers today (names and counts only), for every role. */
    @GET("leaderboard/today") suspend fun leaderboardToday(): TodayBoard

    /** GET /api/brief, the month's target progress (server/services/reports.ts targetProgress). */
    @GET("brief") suspend fun briefProgress(): BriefProgress

    companion object {
        fun create(client: ApiClient): FlowApi = Retrofit.Builder()
            .baseUrl(client.serverUrl.resolve("api/")!!)
            .client(client.http)
            .addConverterFactory(CrmJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(FlowApi::class.java)
    }
}

@Serializable
data class NewLead(
    val name: String,
    val phone: String,
    val source: String = "Manual",
    val notes: String? = null,
)

@Serializable
data class NewLeadResult(val id: Long = 0, val duplicate: Boolean = false, val created: Boolean = false)

@Serializable
data class LeaderRow(
    val id: Long = 0,
    val name: String = "",
    val role: String = "",
    val leads: Int = 0,
    @SerialName("calls_today") val callsToday: Int = 0,
    @SerialName("visits_month") val visitsMonth: Int = 0,
    @SerialName("booked_month") val bookedMonth: Int = 0,
)

@Serializable
data class TeamDashboard(val leaderboard: List<LeaderRow>? = null)

@Serializable
data class Targets(val calls: Int = 0, val visits: Int = 0, val bookings: Int = 0)

@Serializable
data class TargetProgress(
    val month: String = "",
    val target: Targets = Targets(),
    val calls: Int = 0,
    val visits: Int = 0,
    val bookings: Int = 0,
    val streak: Int = 0,
    @SerialName("connect_rate") val connectRate: Int = 0,
    @SerialName("talk_minutes") val talkMinutes: Int = 0,
)

@Serializable
data class BriefProgress(val progress: TargetProgress? = null)

@Serializable
data class TodayRow(val id: Long = 0, val name: String = "", @SerialName("calls_today") val callsToday: Int = 0)

@Serializable
data class TodayBoard(val rows: List<TodayRow> = emptyList())
