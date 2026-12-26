package com.archstone.connect.data

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.QueryMap

/** The CRM's existing JSON API (same server and routes as the web app). Paths are relative to <server>/api/. */
interface CrmApi {
    @POST("auth/login") suspend fun login(@Body body: LoginRequest): LoginResponse
    @GET("auth/me") suspend fun me(): Me
    @POST("auth/logout") suspend fun logout(@Body body: Map<String, String> = emptyMap()): OkResponse
    @POST("auth/password") suspend fun changePassword(@Body body: PasswordChange): OkResponse
    @GET("meta") suspend fun meta(): MetaInfo

    @GET("dashboard") suspend fun dashboard(): Dashboard
    @GET("followups/summary") suspend fun followupsSummary(): FollowupsSummary
    @GET("leads") suspend fun leads(@QueryMap query: Map<String, String>): LeadsPage
    @GET("notifications") suspend fun notifications(): NotificationsResponse
    @POST("notifications/read") suspend fun markNotificationsRead(@Body body: Map<String, String> = emptyMap()): OkResponse

    @GET("brief") suspend fun brief(): Brief
    @GET("directory") suspend fun directory(): Directory
    @GET("leads-live") suspend fun leadsLive(@Query("ids") ids: String): LeadsLive

    @GET("leads/{id}") suspend fun lead(@Path("id") id: Long): LeadDetail
    @GET("leads/{id}/next-action") suspend fun nextAction(@Path("id") id: Long): NextAction
    @GET("leads/{id}/recent-callers") suspend fun recentCallers(@Path("id") id: Long, @Query("dialer") dialer: Int? = null): RecentCallers
    @POST("leads/{id}/call-anyway") suspend fun callAnyway(@Path("id") id: Long, @Body body: CallAnywayBody): OkResponse
    @POST("leads/{id}/presence") suspend fun presence(@Path("id") id: Long, @Body body: PresenceBody): PresenceResponse
    @POST("leads/{id}/note") suspend fun addNote(@Path("id") id: Long, @Body body: NoteBody): OkResponse
    @POST("leads/{id}/stage") suspend fun setStage(@Path("id") id: Long, @Body body: StageBody): OkResponse
    @POST("leads/{id}/temperature") suspend fun setTemperature(@Path("id") id: Long, @Body body: TemperatureBody): OkResponse
    @POST("leads/{id}/tasks") suspend fun addTask(@Path("id") id: Long, @Body body: TaskBody): OkResponse
    @POST("leads/{id}/call") suspend fun saveCall(@Path("id") id: Long, @Body body: CallResultBody): OkResponse
    /** The office line (telephony): the CRM rings the person's phone first, then the customer (web officeCall). */
    @POST("leads/{id}/dial") suspend fun officeDial(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): kotlinx.serialization.json.JsonElement
    @POST("leads/{id}/labels") suspend fun setLabels(@Path("id") id: Long, @Body body: LabelsBody): OkResponse
    /** Logs that an SMS or email was opened from the app (channel "sms" | "email"). */
    @POST("leads/{id}/touch") suspend fun touch(@Path("id") id: Long, @Body body: Map<String, String>): OkResponse
    @POST("dialer/start/{id}") suspend fun dialerStart(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): OkResponse

    @GET("followups") suspend fun followups(@QueryMap query: Map<String, String>): FollowupsResponse
    @POST("tasks/{id}/complete") suspend fun completeTask(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): OkResponse
    @POST("tasks/{id}/snooze") suspend fun snoozeTask(@Path("id") id: Long, @Body body: SnoozeBody): SnoozeResponse

    @GET("dialer/lists") suspend fun dialerLists(): DialerLists
    @GET("dialer/next") suspend fun dialerNext(@QueryMap query: Map<String, String>): DialerNext

    @GET("account/app-firebase") suspend fun appFirebase(): AppFirebase
    @POST("account/device") suspend fun addDevice(@Body body: DeviceToken): OkResponse
    @POST("account/device/remove") suspend fun removeDevice(@Body body: DeviceToken): OkResponse
    @POST("security/screen-capture") suspend fun screenCapture(@Body body: ScreenCapture): OkResponse
    @POST("mobile-app/call-sync-code") suspend fun callSyncCode(@Body body: Map<String, String> = emptyMap()): CallSyncCode

    // AI assistant (server/routes/aiExec.ts). The streamed question (ai/converse/stream) is read by AiRepository.
    @GET("ai/voice/config") suspend fun voiceConfig(): VoiceConfig
    @POST("ai/converse") suspend fun converse(@Body body: ConverseRequest): ConverseResult
    @GET("ai/actions/{id}") suspend fun aiAction(@Path("id") id: Long): CardResponse
    @POST("ai/actions/{id}/confirm") suspend fun confirmAction(@Path("id") id: Long, @Body body: DecideBody): CardResponse
    @POST("ai/actions/{id}/cancel") suspend fun cancelAction(@Path("id") id: Long, @Body body: DecideBody): CardResponse
}

/** GET /public/app-info lives outside /api. */
interface PublicApi {
    @GET("public/app-info") suspend fun appInfo(): AppInfo
}
