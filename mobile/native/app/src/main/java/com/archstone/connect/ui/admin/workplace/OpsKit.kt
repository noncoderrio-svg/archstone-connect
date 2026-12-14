@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.workplace

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.about
import com.archstone.connect.data.errorMessage
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Shared by the P6 admin-ops screens (Workplace, Monitor, Dialer lists, Permissions, Cost sheet).
 * The screens read the same endpoints as the web pages, as loose JSON, so a newer server never breaks them.
 */

/** Plain JSON calls to `/api/...` with the app's signed-in session. Errors come back as [ApiError] in plain words. */
class OpsApi(private val graph: AppGraph) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }
    private val jsonType = "application/json".toMediaType()

    fun url(path: String): String = graph.client.serverUrl.resolve("api/" + path.trimStart('/'))!!.toString()

    suspend fun get(path: String): JsonElement = send("GET", path, null)
    suspend fun post(path: String, body: JsonElement = JsonObject(emptyMap())): JsonElement = send("POST", path, body)
    suspend fun put(path: String, body: JsonElement): JsonElement = send("PUT", path, body)
    suspend fun patch(path: String, body: JsonElement): JsonElement = send("PATCH", path, body)
    suspend fun delete(path: String): JsonElement = send("DELETE", path, null)

    /** Raw bytes as the body (web api.upload): used for the Excel file of a new calling list. */
    suspend fun upload(path: String, bytes: ByteArray): JsonElement =
        exec(Request.Builder().url(url(path)).post(bytes.toRequestBody("application/octet-stream".toMediaType())).build())
            .let { parse(it) }

    /** A file from the CRM (e.g. the rejected rows CSV), with the session cookie. */
    suspend fun bytes(path: String): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(path)).get().build()
        try {
            graph.client.http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw fail(r.code, r.body?.string())
                r.body?.bytes() ?: ByteArray(0)
            }
        } catch (e: IOException) { throw ApiError(0, "No internet connection. Check your network and try again.") }
    }

    private suspend fun send(method: String, path: String, body: JsonElement?): JsonElement {
        val rb: RequestBody? = when {
            body != null -> body.toString().toRequestBody(jsonType)
            method == "DELETE" -> null
            method == "GET" -> null
            else -> "{}".toRequestBody(jsonType)
        }
        return parse(exec(Request.Builder().url(url(path)).method(method, rb).build()))
    }

    private fun parse(text: String): JsonElement = if (text.isBlank()) JsonObject(emptyMap()) else runCatching { json.parseToJsonElement(text) }.getOrElse { JsonObject(emptyMap()) }

    private suspend fun exec(req: Request): String = withContext(Dispatchers.IO) {
        try {
            graph.client.http.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw fail(r.code, text)
                text
            }
        } catch (e: IOException) { throw ApiError(0, "No internet connection. Check your network and try again.") }
    }

    private suspend fun fail(code: Int, body: String?): ApiError {
        if (code == 401) runCatching { graph.auth.signedOutByServer() }
        return ApiError(code, errorMessage(code, body))
    }
}

// ---------- loose JSON reading ----------

val JsonElement?.o: JsonObject get() = this as? JsonObject ?: JsonObject(emptyMap())
val JsonElement?.a: List<JsonElement> get() = (this as? JsonArray)?.toList() ?: emptyList()
fun JsonElement?.s(key: String): String? = (this.o[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.takeIf { it.isNotEmpty() }
fun JsonElement?.l(key: String): Long? = (this.o[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: it.contentOrNull?.toLongOrNull() }
fun JsonElement?.i(key: String): Int = l(key)?.toInt() ?: 0
fun JsonElement?.d(key: String): Double? = (this.o[key] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
/** SQLite sends booleans as 0/1. */
fun JsonElement?.b(key: String): Boolean = (this.o[key] as? JsonPrimitive)?.let { p -> p.booleanOrNull ?: p.longOrNull?.let { it != 0L } ?: (p.contentOrNull == "true") } ?: false
operator fun JsonElement?.get(key: String): JsonElement? = this.o[key]?.takeIf { it !is JsonNull }

fun jStr(v: String?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
fun jNum(v: Number?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
fun jObj(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(pairs.toMap())

/**
 * Like [jObj], but a pair whose value is Kotlin null is LEFT OUT (the web sends `undefined`). Use it for fields the
 * server declares `.optional()`: zod's optional() refuses an explicit JSON null with a 400. Fields declared
 * `.nullable()`/`.nullish()` that must be cleared still take JsonNull in [jObj].
 */
fun jObjOmit(vararg pairs: Pair<String, JsonElement?>): JsonObject =
    JsonObject(pairs.mapNotNull { (k, v) -> v?.let { k to it } }.toMap())
fun jArr(items: List<JsonElement>): JsonArray = JsonArray(items)

// ---------- domain (shared/domain.ts) ----------

object OpsDomain {
    val ROLES = listOf("admin", "site_head", "sourcing_manager", "closing_manager", "payment_followup", "telecaller")
    val ROLE_LABELS = mapOf(
        "admin" to "Admin", "site_head" to "Site Head", "sourcing_manager" to "Sourcing Manager",
        "closing_manager" to "Closing Manager", "payment_followup" to "Payment Follow-up", "telecaller" to "Telecaller",
    )
    fun roleLabel(r: String?) = ROLE_LABELS[r] ?: r.orEmpty()
    val LEAD_ROLES = setOf("site_head", "sourcing_manager", "closing_manager", "telecaller")
    val WEEKDAYS = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

    /** web components/Bulletin.tsx BULLETIN_KINDS */
    val BULLETIN_KINDS = linkedMapOf("news" to "News", "target" to "Target", "launch" to "New launch", "offer" to "Offer", "birthday" to "Birthday")

    data class PermGroup(val group: String, val items: List<Pair<String, String>>)

    val PERMISSION_GROUPS = listOf(
        PermGroup("Leads", listOf("lead.create" to "Add leads", "lead.reassign" to "Reassign leads", "lead.import" to "Import leads", "lead.export" to "Export leads", "lead.delete" to "Delete and erase leads")),
        PermGroup("WhatsApp", listOf("whatsapp.send" to "Send WhatsApp messages", "campaign.create" to "Create broadcasts", "campaign.approve" to "Approve broadcasts", "campaign.direct" to "Send broadcasts without approval", "template.manage" to "Manage templates", "whatsapp.monitor" to "Monitor all inboxes")),
        PermGroup("Sales", listOf(
            "call.office" to "Call through the office line", "visit.checkin" to "Check in site visits", "unit.hold" to "Hold a flat", "unit.book" to "Book a flat",
            "inventory.manage" to "Manage units", "approval.review" to "Approve bookings and discounts", "booking.manage" to "Manage bookings and payment schedules",
            "payment.record" to "Record payments received", "payment.followup" to "Log payment follow-ups", "partner.manage" to "Manage channel partners",
            "redevelopment.manage" to "Manage redevelopment deals", "recording.listen" to "Listen to call recordings (only on leads they can see)",
            "recording.download" to "Download call recordings", "recording.manage" to "Manage call recordings and call sync phones",
            "calls.monitor" to "See the Calls dashboard for their team: call counts, talk time and phones",
            "calls.delete" to "Delete calls, recordings, phones and AI results (kept in the Trash for 30 days)",
        )),
        PermGroup("Content and AI", listOf("media.manage" to "Upload and delete property files", "ai.use" to "Use the AI assistant", "ai.connector" to "Use Archstone in Claude")),
        PermGroup("Marketing AI", listOf("marketing.use" to "Use the AI marketing team: briefs, drafts and reports", "marketing.approve" to "Approve what the AI team sends to Meta, including budgets")),
        PermGroup("Workplace", listOf("bulletin.view" to "See the bulletin bar", "bulletin.manage" to "Write bulletin messages", "duty.manage" to "Set weekly offs, shifts and absences for their team", "kyc.view" to "See KYC numbers and open KYC documents")),
        PermGroup("Administration", listOf("reports.view" to "View reports", "user.manage" to "Manage users", "settings.manage" to "Change settings", "audit.view" to "View the audit log")),
    )
    val ACTIONS: List<String> = PERMISSION_GROUPS.flatMap { g -> g.items.map { it.first } }

    /**
     * The choices PUT /users/:id/permissions accepts (control.ts: '', own, team, projects, all). "bookings" (buyers on
     * assigned projects) exists in shared/domain.ts as a ROLE default only; the per-person endpoint refuses it, so it
     * is not offered here until the server accepts it (reported to the owner as a server/shared mismatch).
     */
    val DATA_SCOPES = listOf(
        "" to "Default for role", "own" to "Own leads only", "team" to "Own and their team",
        "projects" to "Assigned projects", "all" to "All leads",
    )
}

// ---------- time (web lib/format.ts, IST) ----------

object OpsTime {
    private val DT = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH)

    /** "2026-12-14 10:15:00" (UTC, SQLite) or ISO → Instant. */
    fun parse(s: String?): Instant? {
        if (s.isNullOrBlank()) return null
        return runCatching { if (s.contains('T')) Instant.parse(if (s.endsWith("Z") || s.contains('+')) s else s + "Z") else LocalDateTime.parse(s.replace(' ', 'T')).toInstant(ZoneOffset.UTC) }.getOrNull()
    }

    fun dateTime(s: String?): String = parse(s)?.let { DT.format(it.atZone(Domain.IST)).replace("AM", "am").replace("PM", "pm") } ?: "—"

    /** web timeAgo: now, 5m, 3h, 2d */
    fun ago(s: String?, now: Instant = Instant.now()): String {
        val t = parse(s) ?: return "—"
        val mins = Math.round((now.toEpochMilli() - t.toEpochMilli()) / 60000.0)
        if (mins < 1) return "now"
        if (mins < 60) return "${mins}m"
        val hours = Math.round(mins / 60.0)
        if (hours < 24) return "${hours}h"
        return "${Math.round(hours / 24.0)}d"
    }

    /** Monitor "waited": 45m, 2h 5m, 1d 3h */
    fun waited(since: String?, now: Instant = Instant.now()): String {
        val t = parse(since) ?: return ""
        val mins = maxOf(0L, Math.round((now.toEpochMilli() - t.toEpochMilli()) / 60000.0))
        return when {
            mins < 60 -> "${mins}m"
            mins < 1440 -> "${mins / 60}h ${mins % 60}m"
            else -> "${mins / 1440}d ${(mins % 1440) / 60}h"
        }
    }

    /** Today in IST as yyyy-mm-dd (web istToday). */
    fun istToday(now: Instant = Instant.now()): String = now.atZone(Domain.IST).toLocalDate().toString()
    fun plusDays(date: String, days: Long): String = runCatching { java.time.LocalDate.parse(date).plusDays(days).toString() }.getOrDefault(date)
}

/** "+91 98200 12345" style (web prettyPhone, simplified). */
fun prettyPhone(p: String?): String {
    if (p.isNullOrBlank()) return "—"
    val d = p.filter { it.isDigit() }
    return if (d.length == 12 && d.startsWith("91")) "+91 ${d.substring(2, 7)} ${d.substring(7)}" else p
}

/** web fullRupees: lakhs → "₹12,34,500" (Indian grouping). */
fun fullRupees(lakhs: Double): String {
    val n = Math.round(lakhs * 100000)
    val neg = n < 0
    val s = kotlin.math.abs(n).toString()
    val grouped = if (s.length <= 3) s else {
        val last3 = s.takeLast(3)
        val rest = s.dropLast(3).reversed().chunked(2).joinToString(",").reversed()
        "$rest,$last3"
    }
    return (if (neg) "-" else "") + "₹" + grouped
}

// ---------- screen state helpers ----------

/** One GET that reloads itself when one of [topics] changes on the server (web useApi). */
class Loaded(val data: JsonElement?, val error: String?, val loading: Boolean, val reload: () -> Unit)

@Composable
fun rememberLoad(graph: AppGraph, path: String?, vararg topics: String): Loaded {
    val api = remember(graph) { OpsApi(graph) }
    var data by remember(path) { mutableStateOf<JsonElement?>(null) }
    var error by remember(path) { mutableStateOf<String?>(null) }
    var loading by remember(path) { mutableStateOf(path != null) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(path, tick) {
        if (path == null) { loading = false; return@LaunchedEffect }
        loading = true
        try { data = api.get(path); error = null } catch (e: CancellationException) { throw e } catch (e: Throwable) { error = e.message ?: "Something went wrong. Please try again." }
        loading = false
    }
    if (topics.isNotEmpty()) LaunchedEffect(path) { graph.live.topics.about(*topics).collect { tick++ } }
    return Loaded(data, error, loading, reload = { tick++ })
}

/** web useAction: runs a change, shows the server's answer as a toast, and reports success only when the server confirmed. */
class Runner(val busy: Boolean, val run: (success: String?, block: suspend () -> Unit, done: () -> Unit) -> Unit)

@Composable
fun rememberRunner(): Runner {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var busy by remember { mutableStateOf(false) }
    return Runner(busy) { success, block, done ->
        if (!busy) {
            busy = true
            scope.launch {
                val ok = try { block(); true } catch (e: CancellationException) { throw e } catch (e: Throwable) { snackbar.showSnackbar(e.message ?: "Something went wrong. Please try again."); false }
                busy = false
                if (ok) { if (success != null) launch { snackbar.showSnackbar(success) }; done() }
            }
        }
    }
}

// ---------- small shared pieces, built only from ui/design ----------

/** A filter pill (web FilterPill): "Label" or "Label: value"; a tap opens a sheet with the choices. */
@Composable
fun FilterPill(label: String, value: String, options: List<Pair<String, String>>, onChange: (String) -> Unit, clearable: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    val picked = options.firstOrNull { it.first == value }?.second
    CrmChip(
        text = if (picked != null && value.isNotEmpty()) "$label: $picked" else label,
        selected = value.isNotEmpty(),
        onClick = { open = true },
        onRemove = if (value.isNotEmpty() && clearable) ({ onChange("") }) else null,
    )
    if (open) {
        CrmBottomSheet(onDismiss = { open = false }, title = label) {
            Column(Modifier.verticalScroll(rememberScrollState()).heightIn(max = 480.dp)) {
                if (clearable) OptionRow("Any", value.isEmpty()) { onChange(""); open = false }
                options.forEach { (v, l) -> OptionRow(l, v == value) { onChange(v); open = false } }
            }
        }
    }
}

@Composable
fun OptionRow(text: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = CrmText.body, color = if (selected) Crm.colors.brandInk else Crm.colors.ink, modifier = Modifier.weight(1f))
        if (selected) Icon(Icons.Outlined.Check, null, tint = Crm.colors.brandInk)
    }
    Hairline()
}

/** A select box (web SelectField) that opens a sheet of choices. */
@Composable
fun SelectBox(label: String, value: String, options: List<Pair<String, String>>, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String? = null) {
    var open by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        Text(label, style = CrmText.label, color = Crm.colors.ink)
        Spacer(Modifier.size(4.dp))
        com.archstone.connect.ui.design.CrmCard(Modifier.heightIn(min = 52.dp), padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 14.dp), shape = CrmShape.field, onClick = { open = true }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(options.firstOrNull { it.first == value }?.second ?: "Choose", style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                Icon(Icons.Outlined.KeyboardArrowDown, null, tint = Crm.colors.muted)
            }
        }
        if (hint != null) Text(hint, style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(top = 4.dp))
    }
    if (open) {
        CrmBottomSheet(onDismiss = { open = false }, title = label) {
            Column(Modifier.verticalScroll(rememberScrollState()).heightIn(max = 480.dp)) {
                options.forEach { (v, l) -> OptionRow(l, v == value) { onChange(v); open = false } }
            }
        }
    }
}

/** "Showing 3 of 9 messages · Clear filters" (web FilterBar footer). */
@Composable
fun ShownLine(shown: Int, total: Int, noun: String, active: Int, onClear: () -> Unit) {
    if (active == 0) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Showing $shown of $total $noun", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f))
        com.archstone.connect.ui.design.GhostButton("Clear filters", onClear)
    }
}

/** A padded column of form fields for a sheet. */
@Composable
fun FormColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

fun statusTone(t: String): Tone = when (t) {
    "green" -> Tone.Ok; "red" -> Tone.Danger; "amber" -> Tone.Warn; "brand" -> Tone.Brand; "violet" -> Tone.Violet; "info" -> Tone.Teal; else -> Tone.Slate
}

// ---------- files: private cache + FileProvider, or a place the person picks ----------

object OpsFiles {
    /**
     * Writes bytes into the app's private cache (cacheDir/attachments, the only folder the FileProvider exposes) and
     * returns a read-only content Uri to share. Customer files never land in the shared Downloads folder, where any
     * app with storage or media access could read them; to keep a copy the person picks a place with "Save as"
     * (ActivityResultContracts.CreateDocument). Copies older than a day are cleared.
     */
    fun saveToCache(context: Context, name: String, bytes: ByteArray): Uri {
        val app = context.applicationContext
        val dir = java.io.File(app.cacheDir, "attachments").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.delete() }
        val safe = name.replace(Regex("[^A-Za-z0-9 ._-]"), "_").ifBlank { "file" }
        val file = java.io.File(dir, safe)
        file.writeBytes(bytes)
        return androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", file)
    }

    /** Writes to a Uri the person picked; throws when the write fails so callers show "Saved" only on success. */
    fun writeTo(context: Context, uri: Uri, bytes: ByteArray) {
        val out = context.contentResolver.openOutputStream(uri) ?: error("The file could not be opened for writing.")
        out.use { it.write(bytes) }
    }

    fun share(context: Context, uri: Uri, mime: String, title: String) {
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun readAll(context: Context, uri: Uri): ByteArray? = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()

    fun displayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "file"
            }
        }
        return uri.lastPathSegment ?: "file"
    }
}

// ---------- date and time boxes (Material 3 pickers in the design's colours) ----------

/** A date box (web input type=date): value is yyyy-mm-dd, a tap opens the calendar. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun DateBox(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    PickBox(label, value.ifEmpty { "Choose a date" }, modifier) { open = true }
    if (open) {
        val start = runCatching { java.time.LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
        val state = androidx.compose.material3.rememberDatePickerState(initialSelectedDateMillis = start)
        androidx.compose.material3.DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                com.archstone.connect.ui.design.GhostButton("OK", {
                    state.selectedDateMillis?.let { onChange(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()) }
                    open = false
                })
            },
            dismissButton = { com.archstone.connect.ui.design.GhostButton("Cancel", { open = false }) },
        ) { androidx.compose.material3.DatePicker(state) }
    }
}

/** A time box (web input type=time): value is HH:mm or empty, a tap opens the clock. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun TimeBox(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    PickBox(label, value.ifEmpty { "Not set" }, modifier) { open = true }
    if (open) {
        val parts = value.split(":")
        val state = androidx.compose.material3.rememberTimePickerState(parts.getOrNull(0)?.toIntOrNull() ?: 9, parts.getOrNull(1)?.toIntOrNull() ?: 30, is24Hour = false)
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { open = false },
            containerColor = Crm.colors.surface,
            title = { Text(label, style = CrmText.barTitle, color = Crm.colors.ink) },
            text = { androidx.compose.material3.TimePicker(state) },
            confirmButton = { com.archstone.connect.ui.design.GhostButton("OK", { onChange(String.format(Locale.US, "%02d:%02d", state.hour, state.minute)); open = false }) },
            dismissButton = { com.archstone.connect.ui.design.GhostButton("Cancel", { open = false }) },
        )
    }
}

@Composable
private fun PickBox(label: String, shown: String, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier) {
        Text(label, style = CrmText.label, color = Crm.colors.ink)
        Spacer(Modifier.size(4.dp))
        com.archstone.connect.ui.design.CrmCard(Modifier.heightIn(min = 52.dp), padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 14.dp), shape = CrmShape.field, onClick = onClick) {
            Text(shown, style = CrmText.body, color = Crm.colors.ink)
        }
    }
}
