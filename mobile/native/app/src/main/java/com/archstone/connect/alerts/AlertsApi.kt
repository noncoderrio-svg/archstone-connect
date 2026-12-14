package com.archstone.connect.alerts

import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.CrmJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PUT

/** The CRM's sound settings (server/routes/sounds.ts), for the Alerts screen. */
interface AlertsApi {
    @GET("sounds") suspend fun sounds(): SoundConfig
    /** Replaces the person's own choices map; send it whole (see [SoundConfig.mine]). */
    @PUT("sounds/mine") suspend fun saveMine(@Body body: SoundsMineBody): SoundConfig

    companion object {
        fun create(client: ApiClient): AlertsApi = Retrofit.Builder()
            .baseUrl(client.serverUrl.resolve("api/")!!)
            .client(client.http)
            .addConverterFactory(CrmJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AlertsApi::class.java)
    }
}

@Serializable
data class SoundUpload(val id: Long = 0, val name: String = "")

@Serializable
data class SoundCompany(
    val choices: Map<String, String> = emptyMap(),
    val volume: Int = 70,
    @SerialName("respect_quiet") val respectQuiet: Boolean = true,
    @SerialName("staff_can_change") val staffCanChange: Boolean = true,
)

@Serializable
data class SoundMine(val enabled: Boolean = true, val volume: Int? = null, val choices: Map<String, String> = emptyMap())

@Serializable
data class SoundEffective(val enabled: Boolean = true, val volume: Int = 70, val choices: Map<String, String> = emptyMap())

@Serializable
data class SoundQuiet(val active: Boolean = false, val start: Int = 0, val end: Int = 0)

@Serializable
data class SoundConfig(
    val uploads: List<SoundUpload> = emptyList(),
    val company: SoundCompany = SoundCompany(),
    val mine: SoundMine = SoundMine(),
    val effective: SoundEffective = SoundEffective(),
    val quiet: SoundQuiet = SoundQuiet(),
    @SerialName("can_manage") val canManage: Boolean = false,
) {
    /** The CRM sound types the two strong alerts use (shared/sounds.ts SOUND_TYPES). */
    val leadChoice get() = effective.choices["new_lead"]
    val followUpChoice get() = effective.choices["reminder"]
}

@Serializable
data class SoundsMineBody(val choices: Map<String, String>)
