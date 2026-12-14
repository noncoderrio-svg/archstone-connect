package com.archstone.connect.ui.projects

import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.OkResponse
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * The sales part of the CRM's API, the same routes the web pages use:
 * Visits.tsx (server/routes/sales.ts), Calendar.tsx (insights.ts), Bookings.tsx (postsales.ts), Payments.tsx
 * (payments.ts) and Projects.tsx (sales.ts, crm.ts, insights.ts). Paths are relative to <server>/api/.
 */
interface SalesApi {
    // ---------- Site visits ----------
    @GET("visits") suspend fun visits(): VisitsResponse
    @POST("visits") suspend fun scheduleVisit(@Body body: ScheduleVisitBody): ScheduleVisitResult
    @POST("visits/{id}/checkin") suspend fun checkIn(@Path("id") id: Long, @Body body: CheckInBody): OkResponse
    @POST("visits/{id}/confirm") suspend fun confirmVisit(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): OkResponse
    @POST("visits/{id}/reschedule") suspend fun reschedule(@Path("id") id: Long, @Body body: RescheduleBody): OkResponse
    @POST("visits/{id}/complete") suspend fun closeVisit(@Path("id") id: Long, @Body body: CloseVisitBody): OkResponse
    @DELETE("erase/visits/{id}") suspend fun eraseVisit(@Path("id") id: Long): OkResponse

    // ---------- Calendar ----------
    @GET("calendar") suspend fun calendar(@Query("from") from: String, @Query("to") to: String): CalendarResponse

    // ---------- Projects and inventory ----------
    @GET("projects") suspend fun projects(): ProjectsResponse
    @GET("projects/{id}/units") suspend fun units(@Path("id") id: Long): UnitsResponse
    @GET("projects/{id}/buyers") suspend fun buyers(@Path("id") id: Long): BuyersResponse
    @GET("projects/{id}/qr") suspend fun projectQr(@Path("id") id: Long): ProjectQr
    @POST("units/{id}/hold") suspend fun holdUnit(@Path("id") id: Long, @Body body: LeadIdBody): OkResponse
    @POST("units/{id}/release") suspend fun releaseUnit(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): OkResponse
    @POST("units/{id}/book") suspend fun bookUnit(@Path("id") id: Long, @Body body: BookUnitBody): BookUnitResult
    @POST("units/{id}/customer") suspend fun setUnitCustomer(@Path("id") id: Long, @Body body: LeadIdBody): OkResponse

    // ---------- Bookings ----------
    @GET("bookings") suspend fun bookings(): BookingsResponse
    @GET("bookings/{id}") suspend fun booking(@Path("id") id: Long): BookingDetail
    @PUT("bookings/{id}/schedule") suspend fun saveSchedule(@Path("id") id: Long, @Body body: ScheduleBody): OkResponse
    @POST("bookings/{id}/handover") suspend fun setHandover(@Path("id") id: Long, @Body body: HandoverBody): OkResponse
    @POST("bookings/{id}/cancel") suspend fun cancelBooking(@Path("id") id: Long, @Body body: ReasonBody): OkResponse
    @POST("bookings/{id}/portal") suspend fun makePortal(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): PortalLink
    @DELETE("bookings/{id}/portal") suspend fun stopPortal(@Path("id") id: Long): OkResponse

    // ---------- Payments ----------
    @GET("payments/dashboard") suspend fun paymentsDashboard(@Query("project") project: Long? = null): PaymentsDashboard
    @GET("payments/{id}/followups") suspend fun paymentFollowups(@Path("id") id: Long): PaymentFollowups
    @POST("payments/{id}/followups") suspend fun addPaymentFollowup(@Path("id") id: Long, @Body body: PaymentFollowupBody): IdResponse
    @POST("payments/{id}/paid") suspend fun markPaid(@Path("id") id: Long, @Body body: ReferenceBody): PaidResult
}

/** One [SalesApi] per API client: it shares the app's OkHttp client, so the signed-in cookie goes with every call. */
object Sales {
    @Volatile private var cached: Pair<ApiClient, SalesApi>? = null

    fun api(client: ApiClient): SalesApi {
        cached?.let { (c, a) -> if (c === client) return a }
        val api = Retrofit.Builder()
            .baseUrl(client.serverUrl.resolve("api/")!!)
            .client(client.http)
            .addConverterFactory(CrmJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(SalesApi::class.java)
        cached = client to api
        return api
    }

    fun api(graph: AppGraph): SalesApi = api(graph.client)
}
