package com.archstone.connect.ui.team

import com.archstone.connect.data.FlexBool
import com.archstone.connect.ui.account.Goal
import com.archstone.connect.ui.account.Roles
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path

/** server/routes/admin.ts (users), account.ts (reset-2fa), insights.ts (targets). */
interface TeamApi {
    @GET("users") suspend fun users(): UsersData
    @POST("users") suspend fun create(@Body body: UserBody): CreatedUser
    @PUT("users/{id}") suspend fun update(@Path("id") id: Long, @Body body: UserBody): Ok
    @POST("users/{id}/status") suspend fun status(@Path("id") id: Long, @Body body: StatusBody): Ok
    @POST("users/{id}/move-team") suspend fun moveTeam(@Path("id") id: Long, @Body body: ManagerBody): Moved
    @POST("users/{id}/reset-password") suspend fun resetPassword(@Path("id") id: Long, @Body body: ResetBody): ResetResult
    @POST("users/{id}/reset-2fa") suspend fun reset2fa(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): Ok
    @GET("targets") suspend fun targets(): Targets
    @PUT("users/{id}/target") suspend fun setTarget(@Path("id") id: Long, @Body body: TargetBody): Ok
}

@Serializable data class Ok(val ok: Boolean = false)
@Serializable data class Moved(val moved: Int = 0)

@Serializable
data class TeamUser(
    val id: Long = 0,
    val name: String = "",
    val email: String = "",
    val phone: String? = null,
    val role: String = "",
    val status: String = "active",
    val languages: List<String> = emptyList(),
    val team: String? = null,
    @SerialName("last_login_at") val lastLoginAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("manager_id") val managerId: Long? = null,
    @SerialName("manager_name") val managerName: String? = null,
    @SerialName("project_ids") val projectIds: List<Long> = emptyList(),
)

@Serializable data class UsersData(val users: List<TeamUser> = emptyList())

/**
 * Add / edit a person. `manager_id` is always written, null included: PUT /users/:id only changes the manager when the
 * key is present, so dropping a null would keep the old manager while the app said "Saved".
 */
@Serializable(with = UserBodySerializer::class)
data class UserBody(
    val name: String,
    val email: String,
    val phone: String = "",
    val role: String,
    val projectIds: List<Long> = emptyList(),
    val languages: List<String> = emptyList(),
    val team: String = "",
    val managerId: Long? = null,
)

object UserBodySerializer : com.archstone.connect.data.ExplicitNullWriter<UserBody>({ b ->
    kotlinx.serialization.json.JsonObject(mapOf(
        "name" to kotlinx.serialization.json.JsonPrimitive(b.name),
        "email" to kotlinx.serialization.json.JsonPrimitive(b.email),
        "phone" to kotlinx.serialization.json.JsonPrimitive(b.phone),
        "role" to kotlinx.serialization.json.JsonPrimitive(b.role),
        "project_ids" to kotlinx.serialization.json.JsonArray(b.projectIds.map { kotlinx.serialization.json.JsonPrimitive(it) }),
        "languages" to kotlinx.serialization.json.JsonArray(b.languages.map { kotlinx.serialization.json.JsonPrimitive(it) }),
        "team" to kotlinx.serialization.json.JsonPrimitive(b.team),
        "manager_id" to com.archstone.connect.data.idOrNull(b.managerId),
    ))
})

@Serializable data class CreatedUser(val id: Long = 0, val temporaryPassword: String? = null)
@Serializable data class StatusBody(val status: String)
/** `manager_id` is always written, null included ("No manager" / "Not assigned"; the server requires the key). */
@Serializable(with = ManagerBodySerializer::class) data class ManagerBody(val managerId: Long?)

object ManagerBodySerializer : com.archstone.connect.data.ExplicitNullWriter<ManagerBody>({
    kotlinx.serialization.json.JsonObject(mapOf("manager_id" to com.archstone.connect.data.idOrNull(it.managerId)))
})

/** Empty = the server generates a strong password (always temporary). */
@Serializable
data class ResetBody(val password: String? = null, @SerialName("must_change") val mustChange: Boolean? = null)

@Serializable
data class ResetResult(
    val temporaryPassword: String = "",
    @SerialName("must_change") @Serializable(with = FlexBool::class) val mustChange: Boolean = true,
    @Serializable(with = FlexBool::class) val generated: Boolean = true,
)

@Serializable
data class TargetRow(
    val id: Long = 0,
    val name: String = "",
    val role: String = "",
    val goals: List<Goal> = emptyList(),
    val score: Int? = null,
)

@Serializable
data class Targets(@SerialName("can_edit") val canEdit: Boolean = false, val month: String = "", val people: List<TargetRow> = emptyList())

@Serializable data class TargetBody(val goals: Map<String, Double>)

/** Rules of the web Team page, kept pure so they are tested. */
object TeamRules {
    val LANGUAGES = listOf("en" to "English", "hi" to "Hindi", "mr" to "Marathi")
    val MANAGER_ROLES = setOf("admin", "site_head", "sourcing_manager", "closing_manager")

    fun active(users: List<TeamUser>) = users.count { it.status == "active" }
    fun paused(users: List<TeamUser>) = users.count { it.status == "paused" }
    fun neverSignedIn(users: List<TeamUser>) = users.count { it.lastLoginAt.isNullOrBlank() }
    fun noManager(users: List<TeamUser>) = users.count { it.role != "admin" && it.managerId == null }

    fun filter(users: List<TeamUser>, q: String, status: String, role: String, team: String): List<TeamUser> {
        val words = q.trim().lowercase()
        return users.filter { u ->
            (status.isEmpty() || u.status == status) && (role.isEmpty() || u.role == role) && (team.isEmpty() || u.team == team) &&
                (words.isEmpty() || listOf(u.name, u.email, u.phone.orEmpty()).any { it.lowercase().contains(words) })
        }
    }

    /** Everyone below a person, at any depth (web teamIds). */
    fun below(users: List<TeamUser>, id: Long): List<Long> =
        users.filter { it.managerId == id }.flatMap { listOf(it.id) + below(users, it.id) }

    /** Active managers someone may report to: not themselves, and (when moving a team) nobody inside that team. */
    fun managers(users: List<TeamUser>, except: Long?, excludeTeamOf: Long? = null): List<TeamUser> {
        val inside = excludeTeamOf?.let { below(users, it).toSet() } ?: emptySet()
        return users.filter { it.role in MANAGER_ROLES && it.status == "active" && it.id != except && it.id !in inside }
    }

    /** The reporting tree, flattened with depth, roots first (people whose manager is not in the list are roots). */
    fun tree(users: List<TeamUser>): List<Pair<TeamUser, Int>> {
        val known = users.map { it.id }.toSet()
        val out = mutableListOf<Pair<TeamUser, Int>>()
        fun walk(u: TeamUser, depth: Int, seen: Set<Long>) {
            out += u to depth
            users.filter { it.managerId == u.id && it.id !in seen }.forEach { walk(it, depth + 1, seen + it.id) }
        }
        users.filter { it.managerId == null || it.managerId !in known }.forEach { walk(it, 0, setOf(it.id)) }
        return out
    }

    /** The ready-to-send sign-in message (web PasswordModal). */
    fun signInMessage(address: String, name: String?, email: String?, password: String, mustChange: Boolean): String = listOfNotNull(
        name?.takeIf { it.isNotBlank() }?.let { "Hi ${it.split(' ').first()}," } ?: "Hi,",
        "your Archstone Connect sign-in:",
        "Address: $address",
        email?.takeIf { it.isNotBlank() }?.let { "Email: $it" },
        "Password: $password",
        if (mustChange) "You will be asked to set your own password when you sign in." else null,
    ).joinToString("\n")

    /** wa.me link for a phone (10 digits get +91), or null when the number is too short. */
    fun whatsappLink(phone: String?, message: String): String? {
        val d = phone.orEmpty().filter { it.isDigit() }
        if (d.length < 10) return null
        val to = if (d.length == 10) "91$d" else d
        return "https://wa.me/$to?text=" + java.net.URLEncoder.encode(message, "UTF-8").replace("+", "%20")
    }

    fun roleChoices() = Roles.ALL
}
