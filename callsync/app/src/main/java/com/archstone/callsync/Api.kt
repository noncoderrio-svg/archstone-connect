package com.archstone.callsync

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A refusal from the CRM, with its HTTP status, or 0 when the CRM could not be reached. */
class ApiError(val status: Int, message: String) : Exception(message) {
    /** Worth trying again later: no connection, a timeout, a busy server or a full one. */
    val temporary get() = status == 0 || status == 408 || status == 429 || status >= 500
    val signedOut get() = status == 401
    val unreachable get() = status == 0
}

/**
 * Talks to the CRM's call sync routes. HTTPS only, and only to the CRM address the employee signed in to.
 * Every request says it is a version 2 app, so the CRM gives the version 2 answers.
 */
class Api(private val server: String, private val token: String? = null) {
    init {
        if (!server.startsWith("https://")) throw ApiError(-1, "The CRM address must start with https://")
    }

    /** Signs in with a one-time code from the CRM app on this phone (already signed in there), instead of a password. */
    fun pair(pairCode: String, deviceKey: String, info: DeviceInfo): JSONObject {
        val body = JSONObject().put("v", 2).put("pair_code", pairCode).put("device", deviceJson(deviceKey, info))
        return request("POST", "/api/call-sync/login", body)
    }

    private fun deviceJson(deviceKey: String, info: DeviceInfo) = JSONObject()
        .put("key", deviceKey)
        .put("android_id", info.androidId())
        .put("name", info.name.take(80))
        .put("manufacturer", info.manufacturer.take(60))
        .put("model", info.model.take(60))
        .put("android_version", info.androidVersion.take(20))
        .put("sdk_int", info.sdkInt)
        .put("app_version", BuildConfig.VERSION_NAME)
        .put("app_version_code", BuildConfig.VERSION_CODE)
        .put("dialer_package", info.dialerPackage().take(120))
        .put("dialer_label", info.dialerLabel())

    fun login(email: String, password: String, code: String?, deviceKey: String, info: DeviceInfo): JSONObject {
        val device = JSONObject()
            .put("key", deviceKey)
            .put("android_id", info.androidId())
            .put("name", info.name.take(80))
            .put("manufacturer", info.manufacturer.take(60))
            .put("model", info.model.take(60))
            .put("android_version", info.androidVersion.take(20))
            .put("sdk_int", info.sdkInt)
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("app_version_code", BuildConfig.VERSION_CODE)
            .put("dialer_package", info.dialerPackage().take(120))
            .put("dialer_label", info.dialerLabel())
        val body = JSONObject().put("v", 2).put("email", email).put("password", password).put("device", device)
        if (!code.isNullOrBlank()) body.put("code", code)
        return request("POST", "/api/call-sync/login", body)
    }

    fun status() = request("GET", "/api/call-sync/status", null)

    fun logout() = request("POST", "/api/call-sync/logout", JSONObject().put("v", 2))

    fun policy() = request("GET", "/api/call-sync/policy", null)

    fun heartbeat(body: JSONObject) = request("POST", "/api/call-sync/heartbeat", body)

    /** Android reported a screenshot or a screen recording of this app. */
    fun screenCapture(kind: String, screen: String) =
        request("POST", "/api/call-sync/screen-capture", JSONObject().put("kind", kind).put("screen", screen))

    fun sendCalls(calls: JSONArray, trigger: String) =
        request("POST", "/api/call-sync/calls", JSONObject().put("v", 2).put("trigger", trigger).put("calls", calls))

    /** Asks first, so files the CRM does not need, and files it already has, never leave the phone. */
    fun check(body: JSONObject) = request("POST", "/api/call-sync/recordings/check", body.put("v", 2))

    fun upload(meta: Map<String, String?>, size: Long, mime: String, open: () -> InputStream): JSONObject {
        // The file's details go in a header, never in the address. Addresses are kept in server and proxy logs,
        // and these details hold the customer's number and the file name. The header is written like a query string.
        val details = (meta + ("v" to "2")).filterValues { !it.isNullOrBlank() }.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val conn = connect("POST", "/api/call-sync/recordings?v=2")
        conn.setRequestProperty("X-Call-Meta", details)
        conn.setRequestProperty("Content-Type", mime.ifBlank { "application/octet-stream" })
        conn.doOutput = true
        conn.setFixedLengthStreamingMode(size)
        try {
            conn.outputStream.use { out -> open().use { it.copyTo(out, 64 * 1024) } }
        } catch (e: java.io.FileNotFoundException) {
            conn.disconnect()
            throw e
        } catch (e: java.io.IOException) {
            conn.disconnect()
            throw ApiError(0, "The upload was interrupted. It will be tried again.")
        } catch (e: Exception) {
            conn.disconnect() // for example the file's permission was removed part-way
            throw e
        }
        return read(conn)
    }

    /** Asks the CRM whether the set-up test file really arrived. */
    fun testStatus(sha256: String) = request("GET", "/api/call-sync/recordings/test-status?sha256=$sha256", null)

    /** Sends the set-up test report. The answer holds the CRM's own verdict. */
    fun compat(body: JSONObject) = request("POST", "/api/call-sync/compat", body.put("v", 2))

    fun appInfo() = request("GET", "/api/call-sync/app-info", null)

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
        // Never follow a redirect: the sign-in token must only ever go to the CRM address itself.
        conn.instanceFollowRedirects = false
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
