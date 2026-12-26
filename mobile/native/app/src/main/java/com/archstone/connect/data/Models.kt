package com.archstone.connect.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Shapes of the CRM's JSON (server/routes/admin.ts, crm.ts, insights.ts; see the 2.0 API map). Only the fields the app
// uses are listed; everything else is ignored, so a newer server never breaks the app.

@Serializable
data class ErrorBody(val error: String? = null)

@Serializable
data class LoginRequest(
    val email: String,
    val password: String,
    val code: String? = null,
    val remember: Boolean = true,
)

/** 200 with `needs_code` = password OK, two-factor on: ask for the code and send the same body again with it. */
@Serializable
data class LoginResponse(
    val ok: Boolean = false,
    @SerialName("needs_code") val needsCode: Boolean = false,
)

@Serializable
data class OkResponse(val ok: Boolean = false)

@Serializable
data class PasswordChange(val current: String, val next: String)

@Serializable
data class User(
    val id: Long = 0,
    val name: String = "",
    val email: String = "",
    val phone: String? = null,
    val role: String = "",
    @SerialName("must_change_password") @Serializable(with = FlexBool::class) val mustChangePassword: Boolean = false,
    @SerialName("data_scope") val dataScope: String = "own",
    @SerialName("two_factor") @Serializable(with = FlexBool::class) val twoFactor: Boolean = false,
    @SerialName("project_ids") val projectIds: List<Long> = emptyList(),
    val permissions: List<String> = emptyList(),
)

@Serializable
data class ScreenRules(
    val block: Boolean = true,
    val watermark: Boolean = true,
    val alerts: Boolean = true,
)

@Serializable
data class Me(
    val user: User,
    val demoMode: Boolean = false,
    val whatsappLive: Boolean = false,
    val telephonyLive: Boolean = false,
    val aiEnabled: Boolean = false,
    val mustSetupTwoFactor: Boolean = false,
    val features: Map<String, Boolean> = emptyMap(),
    val screen: ScreenRules = ScreenRules(),
    /** Whether call sync / recording upload apply to this person (server callSyncFor). Null on an older server. */
    val callSync: com.archstone.connect.ui.recordings.CallSyncFlag? = null,
)

@Serializable
data class MetaInfo(val demoMode: Boolean = false, val whatsappLive: Boolean = false)

@Serializable
data class AndroidRelease(
    val version: String = "",
    val size: Long = 0,
    val updated: String? = null,
    val notes: String? = null,
)

/** GET /public/app-info (not under /api). `android` is null when the app feature is off or no APK is uploaded. */
@Serializable
data class AppInfo(val android: AndroidRelease? = null, @SerialName("ios_url") val iosUrl: String? = null)

@Serializable
data class FollowupsSummary(
    val overdue: Int = 0,
    val today: Int = 0,
    val upcoming: Int = 0,
    val unread: Int = 0,
    @SerialName("security_flags") val securityFlags: Int = 0,
    val approvals: Int = 0,
    @SerialName("visits_today") val visitsToday: Int = 0,
)

@Serializable
data class FirebaseClientConfig(
    @SerialName("project_id") val projectId: String = "",
    @SerialName("sender_id") val senderId: String = "",
    @SerialName("app_id") val appId: String = "",
    @SerialName("api_key") val apiKey: String = "",
)

@Serializable
data class AppFirebase(val config: FirebaseClientConfig? = null)

@Serializable
data class DeviceToken(val token: String)

@Serializable
data class ScreenCapture(val kind: String, val screen: String)

@Serializable
data class CallSyncCode(val code: String = "", val server: String = "", val minutes: Int = 0)

@Serializable
data class Notification(
    val id: Long = 0,
    val title: String = "",
    val body: String? = null,
    val link: String? = null,
    @SerialName("read_at") val readAt: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    val kind: String? = null,
    val sound: String? = null,
)

@Serializable
data class NotificationsResponse(val notifications: List<Notification> = emptyList(), val unread: Int = 0)

@Serializable
data class LiveViewer(val name: String = "", val mode: String = "viewing")

@Serializable
data class Caller(
    val id: Long = 0,
    val name: String = "",
    @SerialName("last_at") val lastAt: String? = null,
    @SerialName("is_owner") @Serializable(with = FlexBool::class) val isOwner: Boolean = false,
    val role: String = "",
    @SerialName("called_at") val calledAt: String? = null,
    @SerialName("commented_at") val commentedAt: String? = null,
)

@Serializable
data class LeadFlags(
    val enquiries: Int = 0,
    @SerialName("duplicate_ids") val duplicateIds: List<Long> = emptyList(),
    val callers: List<Caller> = emptyList(),
)

@Serializable
data class LeadSummary(
    val id: Long,
    val name: String = "",
    val phone: String? = null,
    val email: String? = null,
    val source: String? = null,
    val stage: String = "",
    val configuration: String? = null,
    @SerialName("budget_lakhs") val budgetLakhs: Double? = null,
    val temperature: String? = null,
    val score: Int? = null,
    val labels: List<String> = emptyList(),
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_activity_at") val lastActivityAt: String? = null,
    @SerialName("unread_count") val unreadCount: Int = 0,
    @SerialName("do_not_contact") @Serializable(with = FlexBool::class) val doNotContact: Boolean = false,
    @SerialName("project_name") val projectName: String? = null,
    @SerialName("owner_name") val ownerName: String? = null,
    @SerialName("next_task_at") val nextTaskAt: String? = null,
    @SerialName("phone_masked") @Serializable(with = FlexBool::class) val phoneMasked: Boolean = false,
    val flags: LeadFlags = LeadFlags(),
    val live: List<LiveViewer> = emptyList(),
    @SerialName("last_disposition") val lastDisposition: String? = null,
    @SerialName("last_comment") val lastComment: String? = null,
    @SerialName("last_actor") val lastActor: String? = null,
    @SerialName("wa_opted_out_at") val waOptedOutAt: String? = null,
    /** Shared leads (3.2): the server sends these two to an admin only. For everyone else they stay empty. */
    @Serializable(with = FlexBool::class) val shared: Boolean = false,
    val people: List<LeadPerson> = emptyList(),
)

/** One person working a shared lead, on the admin's list. */
@Serializable
data class LeadPerson(val id: Long = 0, val name: String = "", val stage: String = "", val status: String = "active")

@Serializable
data class LeadsPage(
    val leads: List<LeadSummary> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
    val pageSize: Int = 40,
    @SerialName("stage_counts") val stageCounts: Map<String, Int> = emptyMap(),
    val unassigned: Int = 0,
    @SerialName("several_callers") val severalCallers: Int? = null,
    @SerialName("duplicate_groups") val duplicateGroups: Int? = null,
    @SerialName("campaign_hidden") val campaignHidden: Int? = null,
)

@Serializable
data class DashboardStats(
    val totalLeads: Int = 0,
    val newToday: Int = 0,
    val hot: Int = 0,
    val awaitingResponse: Int = 0,
    val unassigned: Int = 0,
    val unread: Int = 0,
    val callsToday: Int = 0,
    val bookedThisMonth: Int = 0,
    val overdueTasks: Int = 0,
    val pendingApprovals: Int = 0,
    val revenueLakhs: Double? = null,
)

@Serializable
data class DashboardTask(
    val id: Long = 0,
    @SerialName("lead_id") val leadId: Long? = null,
    val type: String = "",
    @SerialName("due_at") val dueAt: String? = null,
    val notes: String? = null,
    @SerialName("lead_name") val leadName: String? = null,
    val temperature: String? = null,
)

@Serializable
data class QueueLead(
    val id: Long = 0,
    val name: String = "",
    val source: String? = null,
    val stage: String = "",
    val temperature: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("project_name") val projectName: String? = null,
)

@Serializable
data class DashboardVisit(
    val id: Long = 0,
    @SerialName("lead_id") val leadId: Long? = null,
    @SerialName("scheduled_at") val scheduledAt: String? = null,
    val status: String? = null,
    @SerialName("lead_name") val leadName: String? = null,
    @SerialName("project_name") val projectName: String? = null,
)

@Serializable
data class Dashboard(
    val stats: DashboardStats = DashboardStats(),
    val myTasks: List<DashboardTask> = emptyList(),
    val queue: List<QueueLead> = emptyList(),
    val visitsToday: List<DashboardVisit> = emptyList(),
)
