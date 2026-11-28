package com.archstone.callsync

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A refusal from the CRM, with its HTTP status, or 0 when the CRM could not be reached. */
class ApiError(val status: Int, message: String) : Exception(message) {
    /** Worth trying again later: no connection, a timeout, or a busy server. */
    val temporary get() = status == 0 || status == 408 || status == 429 || status >= 500
    val signedOut get() = status == 401
}

/** Talks to the CRM's call sync routes. HTTPS only. */
class Api(private val server: String, private val token: String? = null) {
    init {
        if (!server.startsWith("https://")) throw ApiError(-1, "The CRM address must start with https://")
    }

    fun login(email: String, password: String, code: String?, deviceKey: String): JSONObject {
        val device = JSONObject()
            .put("key", deviceKey)
            .put("name", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("manufacturer", Build.MANUFACTURER)
            .put("model", Build.MODEL)
            .put("android_version", Build.VERSION.RELEASE)
            .put("app_version", BuildConfig.VERSION_NAME)
        val body = JSONObject().put("email", email).put("password", password).put("device", device)
        if (!code.isNullOrBlank()) body.put("code", code)
        return request("POST", "/api/call-sync/login", body)
    }

    fun status() = request("GET", "/api/call-sync/status", null)

    fun logout() = request("POST", "/api/call-sync/logout", JSONObject())

    fun sendCalls(calls: JSONArray) = request("POST", "/api/call-sync/calls", JSONObject().put("calls", calls))

    /** Asks first, so personal calls and files already uploaded never leave the phone. */
    fun check(sha256: String, startedAt: String, number: String?): String {
        val body = JSONObject().put("sha256", sha256).put("started_at", startedAt)
        if (!number.isNullOrBlank()) body.put("number", number)
        return request("POST", "/api/call-sync/recordings/check", body).optString("status")
    }

    fun upload(meta: Map<String, String?>, size: Long, mime: String, open: () -> InputStream): JSONObject {
        val query = meta.filterValues { !it.isNullOrBlank() }.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val conn = connect("POST", "/api/call-sync/recordings?$query")
        conn.setRequestProperty("Content-Type", mime)
        conn.doOutput = true
        conn.setFixedLengthStreamingMode(size)
        try {
            conn.outputStream.use { out -> open().use { it.copyTo(out, 64 * 1024) } }
        } catch (e: java.io.IOException) {
            conn.disconnect()
            throw ApiError(0, "The upload was interrupted. It will be tried again.")
        }
        return read(conn)
    }

    private fun request(method: String, path: String, body: JSONObject?): JSONObject {
        val conn = connect(method, path)
        try {
            if (body != null) {
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
        } catch (e: java.io.IOException) {
            conn.disconnect()
            throw ApiError(0, "Cannot reach the CRM. Check the internet connection.")
        }
        return read(conn)
    }

    private fun connect(method: String, path: String): HttpURLConnection {
        val conn = URL(server + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 20_000
        conn.readTimeout = 120_000
        conn.setRequestProperty("Accept", "application/json")
        if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
        return conn
    }

    private fun read(conn: HttpURLConnection): JSONObject {
        try {
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            val json = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
            if (status !in 200..299) throw ApiError(status, json.optString("error").ifBlank { "The CRM answered with error $status." })
            return json
        } catch (e: java.io.IOException) {
            throw ApiError(0, "Cannot reach the CRM. Check the internet connection.")
        } finally {
            conn.disconnect()
        }
    }
}
