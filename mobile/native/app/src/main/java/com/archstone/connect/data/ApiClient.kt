package com.archstone.connect.data

import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A failure in plain words for a snackbar. `status` 0 = no connection. */
class ApiError(val status: Int, override val message: String) : Exception(message) {
    val signedOut get() = status == 401
    val offline get() = status == 0
}

/** The server always answers errors as `{ "error": "plain message" }`; show that as is. */
fun errorMessage(status: Int, body: String?): String {
    val fromServer = body?.let { runCatching { CrmJson.decodeFromString(ErrorBody.serializer(), it).error }.getOrNull() }
    if (!fromServer.isNullOrBlank()) return fromServer
    return when (status) {
        401 -> "Please sign in."
        403 -> "You don't have access to this."
        404 -> "Not found."
        429 -> "Too many requests. Please wait a minute."
        in 500..599 -> "Something went wrong. Please try again."
        else -> "Something went wrong. Please try again."
    }
}

fun Throwable.toApiError(): ApiError = when (this) {
    is ApiError -> this
    is HttpException -> ApiError(code(), errorMessage(code(), runCatching { response()?.errorBody()?.string() }.getOrNull()))
    is IOException -> ApiError(0, "No internet connection. Check your network and try again.")
    else -> ApiError(-1, "Something went wrong. Please try again.")
}

/** Runs one API call; errors come back as [ApiError], cancellation is passed on. */
suspend fun <T> call(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e.toApiError())
}

class ApiClient(server: String, val cookies: PersistentCookieJar, userAgent: String) {
    val serverUrl: HttpUrl = (server.trimEnd('/') + "/").toHttpUrl()

    val http: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookies)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            chain.proceed(
                chain.request().newBuilder()
                    .header("User-Agent", userAgent)
                    .header("X-Requested-With", "com.archstone.connect")
                    .build()
            )
        }
        // No body logging: requests carry passwords and cookies.
        .build()

    /** For the server-sent change events (/api/events), which stay open. */
    val streaming: OkHttpClient = http.newBuilder().readTimeout(0, TimeUnit.SECONDS).build()

    private fun retrofit(base: HttpUrl) = Retrofit.Builder()
        .baseUrl(base)
        .client(http)
        .addConverterFactory(CrmJson.asConverterFactory("application/json".toMediaType()))
        .build()

    val api: CrmApi = retrofit(serverUrl.resolve("api/")!!).create(CrmApi::class.java)
    val public: PublicApi = retrofit(serverUrl).create(PublicApi::class.java)

    /** The full CRM address for a CRM path; null when the path would not resolve (callers fall back to the CRM root). */
    fun absolute(path: String): String? = serverUrl.resolve(path.removePrefix("/"))?.toString()

    val hasSession get() = cookies.value(serverUrl, PersistentCookieJar.SESSION) != null
}
