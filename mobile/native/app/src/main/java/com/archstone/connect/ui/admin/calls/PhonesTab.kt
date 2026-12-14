@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.calls

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import java.time.Instant

private val COMPAT = mapOf(
    "unknown" to ("Not tested yet" to "neutral"), "compatible" to ("Compatible" to "green"),
    "partial" to ("Calls only, no recordings" to "amber"), "not_compatible" to ("Not compatible" to "red"),
)
private val HEALTH_TONE = mapOf(
    "FULLY SUPPORTED" to "green", "PARTIALLY SUPPORTED" to "amber", "RECORDING UNAVAILABLE" to "red",
    "PERMISSION REQUIRED" to "amber", "UPLOAD FAILURE" to "red", "DEVICE OFFLINE" to "red",
)
private val STATUS_WORDS = mapOf("signed_out" to "Signed out", "disabled" to "Switched off by an admin", "unlinked" to "Unlinked")
private val PERMISSIONS = listOf(
    Triple("call_log", "Call logs", "Call logs: not allowed"), Triple("audio", "Audio files", "Audio files: not allowed"),
    Triple("notifications", "Notifications", "Notifications: not allowed"), Triple("battery_unrestricted", "Run in background", "Run in background: not allowed"),
    Triple("folder", "Recordings folder chosen", "No recordings folder chosen"),
)
private val SOURCE_WORDS = mapOf("mediastore" to "The phone's shared audio library", "folder" to "A folder the employee chose", "none" to "No recordings found on this phone", "" to "Not reported yet")
private val NETWORK_WORDS = mapOf("wifi" to "Wi-Fi", "mobile" to "Mobile data", "none" to "No internet")
private val CHECK_WORDS = mapOf(
    "call_log_permission" to "Call logs permission", "audio_permission" to "Audio files permission", "notifications" to "Notifications", "battery" to "Allowed to run in background",
    "dialer_known" to "Phone app recognised", "auto_record_confirmed" to "Employee switched on auto-record", "test_call_seen" to "Test call seen", "recording_found" to "Recording file found",
    "recording_uploaded" to "Recording uploaded", "server_confirmed" to "CRM confirmed it arrived",
)
private val SCENARIOS = listOf(
    "incoming_answered" to "Incoming call, answered", "incoming_missed" to "Incoming call, missed", "outgoing_answered" to "Outgoing call, answered",
    "outgoing_unanswered" to "Outgoing call, not answered", "short_call" to "Short call (under 30 seconds)", "long_call" to "Long call (10 minutes or more)",
    "phone_offline" to "Phone offline during the call", "recorded_offline" to "Recording made while offline", "upload_after_reconnect" to "Upload after the internet returns",
    "duplicate_recording" to "Same recording not stored twice", "app_restarted" to "App closed and opened again", "phone_restarted" to "Phone restarted",
    "logged_out" to "Employee signed out", "permissions_revoked" to "A permission was taken away", "storage_almost_full" to "Phone storage almost full",
)

@Composable private fun CompatBadge(s: String) { val (t, tone) = COMPAT[s] ?: (s to "neutral"); Badge(t, tone) }
@Composable private fun HealthBadge(s: String) { if (s.isNotEmpty()) Badge(s, HEALTH_TONE[s] ?: "neutral") }
@Composable private fun StatusBadge(d: JsonObject) {
    val s = d.str("status")
    if (s == "active") { if (d.bool("online")) Badge("Online", "green") else Badge("Offline", "red") }
    else Badge(STATUS_WORDS[s] ?: s, if (s == "disabled") "red" else "neutral")
}

private fun simText(d: JsonObject) = d.str("selected_sim").let { if (it.isEmpty() || it == "all") "All SIMs" else "Only SIM $it" }
private fun ago(s: String, now: Instant) = CrmTime.parse(s)?.let { Domain.ago(it, now) }

/**
 * Calls → Phones (web pages/calls/Phones.tsx): the Call Sync app file, every company phone with its health as the
 * phone last reported it, details and compatibility tests, and the admin actions.
 */
@OptIn(FlowPreview::class)
@Composable
fun CallsPhonesTab(graph: AppGraph, session: Session, modifier: Modifier = Modifier) {
    if (!(session.can("calls.monitor") || session.can("recording.manage"))) { NoAccess(); return }
    val api = remember(graph) { CallsAdminApi(graph.client) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    val manage = session.can("recording.manage")
    val canDelete = session.can("calls.delete")
    var devices by remember { mutableStateOf<List<JsonObject>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var key by remember { mutableIntStateOf(0) }
    var group by remember { mutableStateOf(CallsAdminRules.PhoneGroup.InUse) }
    var detail by remember { mutableStateOf<Long?>(null) }
    var reassign by remember { mutableStateOf<JsonObject?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, JsonObject>?>(null) }
    var deleting by remember { mutableStateOf<JsonObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    val del = rememberDeleteFlow(api, snackbar) { key++ }
    val now = Instant.now()

    LaunchedEffect(Unit) { graph.live.topics.about("calls", "recordings", "devices").debounce(800).collect { key++ } }
    LaunchedEffect(key) { error = null; try { devices = api.get("call-devices").objs("devices") } catch (e: Exception) { error = e.plain } }

    fun act(d: JsonObject, action: String, done: String) = scope.launch {
        busy = true
        try { api.post("call-devices/${d.long("id")}/$action"); confirm = null; key++; snackbar.showSnackbar(done) } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
    }

    val list = devices
    fun inGroup(g: CallsAdminRules.PhoneGroup, d: JsonObject) = CallsAdminRules.inGroup(g, d.str("status"), d.bool("online"), d.long("queue_pending"), d.long("queue_failed"))

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { AppCard(api, graph, manage, canDelete, del) }
        when {
            list == null && error != null -> item { ErrorState(error!!, { key++ }) }
            list == null -> item { SkeletonCards(3) }
            list.isEmpty() -> item {
                CrmCard(Modifier.padding(horizontal = 16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FormHeading("No company phone has signed in yet", "A phone shows here after an employee signs in to the Call Sync app on it.")
                        listOf(
                            if (manage) "Upload the Call Sync app file above." else "Ask an admin to upload the Call Sync app file above.",
                            "On the company phone, open this CRM in the browser, sign in, come to this tab and tap \"Download the app\". Install it.",
                            "Open the app and sign in with that employee's CRM email and password. One phone belongs to one employee.",
                            "Follow the app's steps: allow the permissions, switch on auto-record in the phone's own Phone app, and make the test call.",
                        ).forEachIndexed { i, s -> Text("${i + 1}. $s", style = CrmText.body, color = Crm.colors.body) }
                    }
                }
            }
            else -> {
                item {
                    val groups = CallsAdminRules.PhoneGroup.entries
                    CrmTabs(groups.map { g -> TabItem(g.label, list.count { inGroup(g, it) }, alert = g == CallsAdminRules.PhoneGroup.Failed && list.any { inGroup(g, it) }) }, groups.indexOf(group), { group = groups[it] })
                }
                item { Hint("Battery, network, queue and permissions are what each phone last reported. A phone reports when it syncs, about every 15 minutes.", Modifier.padding(horizontal = 16.dp)) }
                val shown = list.filter { inGroup(group, it) }
                if (shown.isEmpty()) item { EmptyState(CrmIcons.Smartphone, "No phones in this group", "") }
                items(shown, key = { it.long("id") }) { d ->
                    PhoneCard(
                        d, list, now, manage, canDelete, busy,
                        onDetail = { detail = d.long("id") }, onReassign = { reassign = d }, onEnable = { act(d, "enable", "Sign-in is allowed again. The employee signs in on the phone.") },
                        onConfirm = { confirm = it to d }, onDelete = { deleting = d },
                    )
                }
            }
        }
    }

    DeleteFlowHost(del)
    detail?.let { DeviceDetailSheet(api, it, manage) { detail = null } }
    reassign?.let { d -> ReassignSheet(api, d, onClose = { reassign = null }) { reassign = null; key++ } }
    confirm?.let { (action, d) ->
        val name = d.str("name").ifEmpty { d.str("model") }.ifEmpty { "This phone" }
        val (title, button, text, done) = if (action == "disable") listOf(
            "Switch off this phone?", "Switch off",
            "$name (${d.str("user_name")}) stops syncing at once. Nobody can sign in to the Call Sync app on it until you allow it again. Nothing on the phone is deleted.",
            "Phone switched off.",
        ) else listOf(
            "Unlink this phone?", "Unlink",
            "$name is signed out and no longer belongs to ${d.str("user_name")}. Any employee can sign in on it afterwards. Calls already synced stay with ${d.str("user_name")}.",
            "Phone unlinked.",
        )
        TypedConfirm(title, text, button, false, onAnswer = { if (it == null) confirm = null else act(d, action, done) }, busy = busy)
    }
    deleting?.let { d -> DeletePhoneSheet(d, del) { deleting = null } }
}

@Composable
private fun PhoneCard(
    d: JsonObject, all: List<JsonObject>, now: Instant, manage: Boolean, canDelete: Boolean, busy: Boolean,
    onDetail: () -> Unit, onReassign: () -> Unit, onEnable: () -> Unit, onConfirm: (String) -> Unit, onDelete: () -> Unit,
) {
    val active = d.str("status") == "active"
    val permissions = d.obj("permissions") ?: JsonObject(emptyMap())
    val reported = permissions.isNotEmpty()
    val battery = d.longOrNull("battery_percent")
    // A phone still on the first app version sends no battery, network, dialer or permissions.
    val oldApp = !reported && battery == null && NETWORK_WORDS[d.str("network")] == null && d.str("dialer_label").isEmpty() && d.str("dialer_package").isEmpty()
    val sameOwner = if (active) all.count { it.str("status") == "active" && it.long("user_id") == d.long("user_id") } else 1
    val failed = d.long("queue_failed")
    CrmCard(Modifier.padding(horizontal = 16.dp), padding = PaddingValues(14.dp), tone = if (active && !d.bool("online")) Tone.Danger else null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(CrmIcons.Smartphone, t = if (!active) Tone.Slate else if (d.bool("online")) Tone.Ok else Tone.Danger)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.str("user_name"), style = CrmText.rowTitle, color = Crm.colors.ink)
                    Hint(CallsAdminRules.phoneName(d.str("name"), d.str("manufacturer"), d.str("model")))
                }
            }
            BadgeRow { StatusBadge(d); HealthBadge(d.str("health_status")); CompatBadge(d.str("compat_status")) }
            FactGrid(
                buildList {
                    add("Last seen" to (ago(d.str("last_seen_at"), now) ?: "Never"))
                    if (!oldApp) add("Battery" to (battery?.let { "$it%${if (d.bool("charging")) ", charging" else ""}" } ?: "Not reported"))
                    if (!oldApp) add("Network" to (NETWORK_WORDS[d.str("network")] ?: "Not reported"))
                    add("Android" to d.str("android_version").ifEmpty { "—" })
                    if (!oldApp) add("Phone app (dialer)" to d.str("dialer_label").ifEmpty { d.str("dialer_package") }.ifEmpty { "Not reported" })
                    add("Call Sync app" to d.str("app_version").ifEmpty { "—" })
                    add("Today" to "${CallsAdminRules.plural(d.long("calls_today"), "call")} · ${CallsAdminRules.plural(d.long("uploads_today"), "recording")}")
                    add("Waiting on the phone" to "${CallsAdminRules.plural(d.long("queue_calls"), "call")} · ${CallsAdminRules.plural(d.long("queue_pending"), "recording")}")
                    add("Failed uploads" to failed.toString())
                    if (!oldApp) add("SIM & privacy" to simText(d) + d.long("private_numbers_count").let { if (it > 0) " · $it private" else "" })
                },
            )
            if (!oldApp && battery != null) ProgressBar(battery / 100f, t = if (battery < 20) Tone.Danger else Tone.Ok, height = 6.dp)
            if (failed > 0) Text("$failed failed ${if (failed == 1L) "upload" else "uploads"}", style = CrmText.label, color = Crm.colors.dangerInk)
            when {
                reported -> BadgeRow {
                    PERMISSIONS.filter { permissions.containsKey(it.first) }.forEach { (k, yes, no) ->
                        val on = permissions.bool(k)
                        Badge(if (on) yes else no, if (on) "green" else if (k == "folder") "neutral" else "amber", if (on) CrmIcons.CircleCheck else CrmIcons.CircleAlert)
                    }
                }
                oldApp -> Text("Old app version. Update the Call Sync app on this phone to see battery, network and permissions.", style = CrmText.hint, color = Crm.colors.warnInk)
                else -> Hint("Permissions not reported yet. They show after the phone's next sync.")
            }
            if (sameOwner > 1) Text(
                "${d.str("user_name")} has $sameOwner phones signed in. One phone should belong to one employee${if (manage) ": unlink the ones not in use, or give them to the right person." else "."}",
                style = CrmText.hint, color = Crm.colors.warnInk,
            )
            if (d.str("last_error").isNotEmpty()) Text("Last problem: ${d.str("last_error")}", style = CrmText.hint, color = Crm.colors.dangerInk)
            Hairline()
            ActionRow {
                SmallButton("Details and tests", onDetail, CrmIcons.ListChecks)
                if (manage && active) SmallButton("Give to someone else", onReassign, CrmIcons.Users)
                if (manage && d.str("status") == "disabled") SmallButton("Allow again", onEnable, variant = ButtonVariant.Primary, loading = busy)
                if (manage && d.str("status") != "unlinked") SmallButton("Unlink", { onConfirm("unlink") })
                if (manage && d.str("status") != "disabled") SmallButton("Switch off", { onConfirm("disable") }, CrmIcons.Power, ButtonVariant.Ghost)
                if (canDelete) {
                    var menu by remember { mutableStateOf(false) }
                    Column {
                        IconAction(CrmIcons.Ellipsis, "More actions for this phone", { menu = true })
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Delete this phone…", color = Crm.colors.dangerInk) }, { menu = false; onDelete() }, leadingIcon = { Icon(CrmIcons.Trash2, null, tint = Crm.colors.danger) })
                        }
                    }
                }
            }
        }
    }
}

// ---------- The Call Sync app file ----------

@Composable
private fun AppCard(api: CallsAdminApi, graph: AppGraph, manage: Boolean, canDelete: Boolean, del: DeleteFlow) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var app by remember { mutableStateOf<JsonObject?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var key by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var file by remember { mutableStateOf<Uri?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var problem by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file = it }
    LaunchedEffect(key) { error = null; try { app = api.get("call-app").obj("app"); loaded = true } catch (e: Exception) { error = e.plain } }
    val a = app
    val now = Instant.now()

    SectionCard(
        "Call Sync app for company phones", Modifier.padding(horizontal = 16.dp), icon = CrmIcons.Smartphone,
        hint = "Signed-in staff download it here. It holds no passwords or keys.",
        action = if (manage && !open) (if (a != null) "Upload a new version" else "Upload the app file") else null, onAction = { open = true },
    ) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                error != null -> ErrorNote(error!!) { key++ }
                !loaded -> InlineLoader()
                a != null -> {
                    Text(
                        "Version ${a.str("version_name")} (code ${a.long("version_code")}) · ${CallsAdminRules.fileSize(a.long("size"))} · uploaded ${ago(a.str("uploaded_at"), now).orEmpty()}${a.str("uploaded_by").let { if (it.isNotEmpty()) " by $it" else "" }}",
                        style = CrmText.body, color = Crm.colors.body,
                    )
                    ActionRow {
                        SmallButton("Download the app", { scope.launch { snackbar.showSnackbar(download(context, graph, a.str("version_name"))) } }, CrmIcons.Download)
                        if (canDelete) SmallButton("Delete the app file…", {
                            del.simple(
                                "call-delete/app", "Delete the phone app file?",
                                "Version ${a.str("version_name")} of the Call Sync app can no longer be downloaded until you upload a new file. It stays in the Trash for 30 days. Phones that already have the app are not affected.",
                                "App file deleted.",
                            )
                            key++
                        }, CrmIcons.Trash2, ButtonVariant.Ghost)
                    }
                }
                else -> Text(
                    "The app file has not been uploaded yet, so phones cannot download it from the CRM.${if (manage) " Build the app, then upload the APK file here." else " Ask an admin to upload it."}",
                    style = CrmText.body, color = Crm.colors.body,
                )
            }
            if (open) {
                val current = a?.long("version_code")
                CrmTextField(name, { name = it.take(20) }, label = "Version name", placeholder = "2.0")
                CrmTextField(
                    code, { code = it.filter { c -> c.isDigit() }.take(6) }, label = "Version code", placeholder = ((current ?: 1) + 1).toString(),
                    supporting = if (current != null) "Must be higher than $current." else "A whole number that goes up with each version.",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                SmallButton(file?.let { "App file: " + (it.lastPathSegment ?: "chosen") } ?: "Choose the app file (.apk, up to 80 MB)", { pick.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }, CrmIcons.FolderOpen)
                if (problem.isNotEmpty()) ErrorNote(problem)
                progress?.let { Hint("Uploading… ${(it * 100).toInt()}%"); ProgressBar(it) }
                SheetActions(
                    "Upload", {
                        val f = file ?: return@SheetActions
                        if (!CallsAdminRules.versionNameOk(name)) { problem = "Use letters, numbers and dots for the version name, like 2.0."; return@SheetActions }
                        if (!CallsAdminRules.versionCodeOk(code, current)) { problem = if (current != null) "The version code must be higher than $current." else "Enter the version code, a whole number."; return@SheetActions }
                        problem = ""; progress = 0f
                        scope.launch {
                            try {
                                api.upload("call-app/apk?" + CallsAdminApi.q("version_name" to name.trim(), "version_code" to code.trim()), UriBody(context, f) { progress = it })
                                open = false; file = null; name = ""; code = ""; key++
                                snackbar.showSnackbar("The Call Sync app file was uploaded.")
                            } catch (e: Exception) { problem = e.plain } finally { progress = null }
                        }
                    },
                    secondary = "Cancel", onSecondary = { open = false; problem = "" }, enabled = file != null && progress == null, loading = progress != null,
                )
            }
        }
    }
}

/**
 * Fetches the Call Sync app file with the app's own signed-in client (the session cookie stays in the encrypted jar;
 * no DownloadManager, which would keep the cookie in its database) into the private cache, then offers it to share
 * or install through the FileProvider with a read-only grant.
 */
private suspend fun download(context: Context, graph: AppGraph, version: String): String {
    val url = graph.client.absolute("/api/call-app/download") ?: return "Could not start the download."
    val app = context.applicationContext
    val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            graph.client.http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { res ->
                if (!res.isSuccessful) error(if (res.code == 404) "The phone app has not been uploaded yet." else "The download failed (HTTP ${res.code}).")
                val dir = java.io.File(app.cacheDir, "attachments").apply { mkdirs() }
                val file = java.io.File(dir, "CallSync-${version.replace(Regex("[^A-Za-z0-9._-]"), "")}.apk")
                res.body?.byteStream()?.use { input -> file.outputStream().use { input.copyTo(it) } } ?: error("The download was empty.")
                file
            }
        }
    }
    return result.fold({ file ->
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", file)
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/vnd.android.package-archive")
                .putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(android.content.Intent.createChooser(send, "Call Sync $version").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            "Downloaded. Choose how to share or install it."
        }.getOrElse { "Downloaded, but no app on this phone can open it." }
    }, { it.message ?: "The download failed." })
}

/** Streams a picked file as the request body, reporting how much was sent. */
private class UriBody(private val context: Context, private val uri: Uri, private val onProgress: (Float) -> Unit) : RequestBody() {
    private val size = runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
    override fun contentType() = "application/octet-stream".toMediaType()
    override fun contentLength() = size
    override fun writeTo(sink: BufferedSink) {
        context.contentResolver.openInputStream(uri)?.source()?.use { src ->
            var sent = 0L
            while (true) {
                val n = src.read(sink.buffer, 8192)
                if (n == -1L) break
                sent += n
                sink.flush()
                if (size > 0) onProgress((sent.toFloat() / size).coerceIn(0f, 1f))
            }
        } ?: throw java.io.IOException("The file could not be read.")
    }
}

// ---------- One phone in full ----------

@Composable
private fun DeviceDetailSheet(api: CallsAdminApi, id: Long, manage: Boolean, onClose: () -> Unit) {
    var data by remember { mutableStateOf<JsonObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var key by remember { mutableIntStateOf(0) }
    LaunchedEffect(key) { error = null; try { data = api.get("call-devices/$id") } catch (e: Exception) { error = e.plain } }
    val now = Instant.now()
    CrmBottomSheet(onDismiss = onClose, title = "Phone details", icon = CrmIcons.Smartphone) {
        Column(Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val dd = data
            val d = dd.obj("device")
            when {
                dd == null && error != null -> ErrorNote(error!!) { key++ }
                d == null -> InlineLoader()
                else -> {
                    Text("${d.str("name").ifEmpty { d.str("model") }.ifEmpty { "Phone" }} · ${d.str("user_name")}", style = CrmText.rowTitle, color = Crm.colors.ink)
                    BadgeRow { StatusBadge(d); HealthBadge(d.str("health_status")); CompatBadge(d.str("compat_status")) }
                    val folders = d.obj("recording_folders")
                    val paths = folders.arr("paths").mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    FactGrid(
                        buildList {
                            add("Maker and model" to listOf(d.str("manufacturer"), d.str("model")).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { "—" })
                            add("Android" to d.str("android_version").ifEmpty { "—" } + d.long("sdk_int").let { if (it > 0) " (level $it)" else "" })
                            add("App version" to d.str("app_version").ifEmpty { "—" } + d.long("app_version_code").let { if (it > 0) " (code $it)" else "" })
                            add("Phone app (dialer)" to d.str("dialer_label").ifEmpty { d.str("dialer_package") }.ifEmpty { "Not reported yet" })
                            add("Recordings come from" to (SOURCE_WORDS[d.str("recording_source")] ?: d.str("recording_source")))
                            add((if (paths.size > 1) "Recordings folders" else "Recordings folder") to (if (paths.isNotEmpty()) paths.joinToString(", ") else d.str("recording_folder").ifEmpty { "—" }))
                            if (folders != null) {
                                add("How the folder was set" to if (folders.str("method") == "manual") "Chosen by the employee" else "Found automatically by the app")
                                add("Newest recording file" to (ago(folders.str("last_new_file_at"), now) ?: "None found yet"))
                            }
                            add("SIM cards synced" to simText(d) + d.arr("sim_slots").mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.let { if (it.isNotEmpty()) " (seen: ${it.joinToString(", ")})" else "" })
                            add("Private numbers on phone" to d.long("private_numbers_count").let { if (it > 0) "$it excluded on device" else "None excluded" })
                            add("Free space on the phone" to (d.longOrNull("free_storage_mb")?.let { "$it MB" } ?: "Not reported yet"))
                            add("Last call list sync" to (ago(d.str("last_call_sync_at"), now) ?: "Never"))
                            add("Last recording upload" to (ago(d.str("last_upload_at"), now) ?: "Never"))
                            add("Monitoring notice" to d.str("notice_ack_at").let { if (it.isNotEmpty()) "Accepted ${CrmTime.friendly(it)}" else "Not accepted yet" })
                            add("Sync rules" to if (d.bool("policy_current")) "Up to date" else "Waiting to pick up the latest rules")
                            add("Compatibility checked" to d.str("compat_checked_at").let { if (it.isNotEmpty()) CrmTime.friendly(it) else "Never" })
                        },
                    )
                    if (folders != null && folders.bool("stale")) Text("No new recordings for 2 days. Is the phone's call recorder on?", style = CrmText.hint, color = Crm.colors.warnInk)
                    val steps = d.arr("troubleshooting").mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    if (steps.isNotEmpty()) CrmCard(padding = PaddingValues(12.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Device setup & troubleshooting guide (${d.str("health_status").ifEmpty { "Status" }})", style = CrmText.label, color = Crm.colors.ink)
                            steps.forEach { Text("• $it", style = CrmText.hint, color = Crm.colors.body) }
                        }
                    }
                    if (d.str("last_error").isNotEmpty()) ErrorNote("Last problem the phone reported: ${d.str("last_error")}")
                    val failures = d.objs("last_failures")
                    if (failures.isNotEmpty()) {
                        Text("Recordings that failed to upload", style = CrmText.label, color = Crm.colors.body)
                        failures.forEach { f ->
                            Column {
                                Text(f.str("filename").ifEmpty { "Unnamed file" }, style = CrmText.body, color = Crm.colors.ink)
                                Hint("${f.str("error").ifEmpty { "No reason given" }} · tried ${CallsAdminRules.plural(f.long("attempts"), "time")}")
                            }
                        }
                    }
                    Text("Who has had this phone", style = CrmText.label, color = Crm.colors.body)
                    dd.objs("history").forEach { h ->
                        Row {
                            Text(h.str("user_name"), style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                            Hint(
                                "${h.str("assigned_at").let { if (it.isEmpty()) "?" else CrmTime.friendly(it) }} to ${h.str("released_at").let { if (it.isEmpty()) "now" else CrmTime.friendly(it) }}" +
                                    h.str("status").let { if (it != "active" && it.isNotEmpty()) " · ${STATUS_WORDS[it] ?: it}" else "" },
                            )
                        }
                    }
                    Text("Compatibility reports", style = CrmText.label, color = Crm.colors.body)
                    val reports = dd.objs("reports")
                    if (reports.isEmpty()) Hint("No test has been run on this phone yet. The employee runs the setup test call inside the Call Sync app, and the result shows here.")
                    reports.forEach { r -> ReportView(api, r, manage) { key++ } }
                }
            }
        }
    }
}

@Composable
private fun ReportView(api: CallsAdminApi, report: JsonObject, manage: Boolean, onSaved: () -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    val scenarios = remember(report) {
        mutableStateMapOf<String, Pair<String, String>>().apply {
            SCENARIOS.forEach { (k, _) -> val s = report.obj("scenarios").obj(k); put(k, s.str("result").ifEmpty { "not_tested" } to s.str("note")) }
        }
    }
    var battery by remember(report) { mutableStateOf(report.str("battery_impact")) }
    var background by remember(report) { mutableStateOf(report.str("background_reliability")) }
    var notes by remember(report) { mutableStateOf(report.str("notes")) }
    var dirty by remember(report) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    CrmCard(padding = PaddingValues(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${listOf(report.str("manufacturer"), report.str("model")).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { "Phone" }} · Android ${report.str("android_version").ifEmpty { "?" }}",
                    style = CrmText.label, color = Crm.colors.ink, modifier = Modifier.weight(1f),
                )
                CompatBadge(report.str("status"))
            }
            val claimed = report.str("claimed_status")
            Hint(
                "Tested ${CrmTime.friendly(report.str("created_at"))}${report.str("user_name").let { if (it.isNotEmpty()) " by $it" else "" }}. The result is the CRM's own verdict" +
                    (if (claimed.isNotEmpty() && claimed != report.str("status")) " (the phone itself said \"${COMPAT[claimed]?.first ?: claimed}\")" else "") + ".",
            )
            FactGrid(
                listOf(
                    "Phone app (dialer)" to report.str("dialer_label").ifEmpty { report.str("dialer_package") }.ifEmpty { "Not known" },
                    "Where recordings were found" to (SOURCE_WORDS[report.str("recording_source")] ?: report.str("recording_source")),
                    "Folder" to report.str("recording_folder").ifEmpty { "—" },
                    "File format" to report.str("recording_format").ifEmpty { "—" },
                    "Time to find the file" to (report.longOrNull("detection_delay_seconds")?.let { "$it seconds" } ?: "—"),
                    "Test upload" to when (report.str("upload_result")) { "ok" -> "Worked"; "failed" -> "Failed"; "skipped" -> "Skipped"; else -> "—" },
                ),
            )
            report.objs("checks").forEach { c ->
                Row(verticalAlignment = Alignment.Top) {
                    Icon(if (c.bool("ok")) CrmIcons.CircleCheck else CrmIcons.CircleAlert, null, tint = if (c.bool("ok")) Crm.colors.ok else Crm.colors.danger, modifier = Modifier.padding(top = 2.dp))
                    Spacer(Modifier.width(6.dp))
                    Text((CHECK_WORDS[c.str("key")] ?: c.str("key")) + c.str("detail").let { if (it.isNotEmpty()) " · $it" else "" }, style = CrmText.hint, color = Crm.colors.ink)
                }
            }
            Text("Test scenarios", style = CrmText.label, color = Crm.colors.body)
            Hint("A person marks each one after trying it on the real phone. \"Seen by the CRM\" is counted from real calls since this test.")
            SCENARIOS.forEach { (k, label) ->
                val (result, note) = scenarios[k] ?: ("not_tested" to "")
                val evidence = report.obj("scenarios").obj(k).str("evidence")
                Hairline()
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(label, style = CrmText.body, color = Crm.colors.ink)
                    if (evidence.isNotEmpty()) Hint("Seen by the CRM: $evidence")
                    if (manage) {
                        ChoiceField("Result for $label", listOf("not_tested" to "Not tested", "pass" to "Passed", "fail" to "Failed"), result, { scenarios[k] = it to note; dirty = true })
                        CrmTextField(note, { scenarios[k] = result to it.take(300); dirty = true }, label = "Note")
                    } else BadgeRow {
                        when (result) { "pass" -> Badge("Passed", "green"); "fail" -> Badge("Failed", "red"); else -> Badge("Not tested") }
                        if (note.isNotEmpty()) Hint(note)
                    }
                }
            }
            Hairline()
            Text("After a working day with this phone", style = CrmText.label, color = Crm.colors.body)
            if (manage) {
                CrmTextField(battery, { battery = it.take(300); dirty = true }, label = "Battery use", supporting = "For example: about 4% over a working day.")
                CrmTextField(background, { background = it.take(300); dirty = true }, label = "Does it keep syncing in the background?", supporting = "For example: still syncing the next morning without opening the app.")
                CrmTextField(notes, { notes = it.take(2000); dirty = true }, label = "Notes", singleLine = false, minLines = 3)
                SmallButton("Save test results", {
                    scope.launch {
                        busy = true
                        val body = mutableMapOf<String, Any?>("scenarios" to SCENARIOS.associate { (k, _) -> k to mapOf("result" to (scenarios[k]?.first ?: "not_tested"), "note" to (scenarios[k]?.second ?: "").take(300)) })
                        // Only the facts that changed are sent.
                        if (battery.trim() != report.str("battery_impact")) body["battery_impact"] = battery.trim()
                        if (background.trim() != report.str("background_reliability")) body["background_reliability"] = background.trim()
                        if (notes.trim() != report.str("notes")) body["notes"] = notes.trim()
                        try { api.patch("call-device-reports/${report.long("id")}", body.toJson()); dirty = false; snackbar.showSnackbar("Test results saved."); onSaved() }
                        catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
                    }
                }, CrmIcons.Check, ButtonVariant.Primary, enabled = dirty, loading = busy)
            } else FactGrid(
                buildList {
                    add("Battery use" to report.str("battery_impact").ifEmpty { "Not written down yet" })
                    add("Keeps syncing in the background" to report.str("background_reliability").ifEmpty { "Not written down yet" })
                    if (report.str("notes").isNotEmpty()) add("Notes" to report.str("notes"))
                },
            )
        }
    }
}

@Composable
private fun ReassignSheet(api: CallsAdminApi, device: JsonObject, onClose: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var people by remember { mutableStateOf<List<Pair<Long, String>>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var user by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try { people = api.get("directory").objs("users").filter { it.long("id") != device.long("user_id") }.map { it.long("id") to it.str("name") } } catch (e: Exception) { error = e.plain }
    }
    val name = device.str("name").ifEmpty { device.str("model") }.ifEmpty { "This phone" }
    CrmBottomSheet(onDismiss = onClose, title = "Give this phone to someone else", icon = CrmIcons.Users) {
        Text(
            "$name is with ${device.str("user_name")}. It keeps working with no new sign-in. Calls made before now stay with ${device.str("user_name")}. New calls belong to the person you choose, who will see the monitoring notice on the phone.",
            style = CrmText.body, color = Crm.colors.body,
        )
        val p = people
        when {
            error != null -> ErrorNote(error!!)
            p == null -> InlineLoader()
            else -> ChoiceField("New employee", p, user, { user = it }, placeholder = "Choose a person")
        }
        SheetActions("Hand over the phone", {
            val u = user ?: return@SheetActions
            scope.launch {
                busy = true
                try {
                    api.post("call-devices/${device.long("id")}/reassign", jsonOf("user_id" to u))
                    onDone()
                    snackbar.showSnackbar("Phone handed to ${p?.firstOrNull { it.first == u }?.second ?: "the new person"}.")
                } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
            }
        }, secondary = "Cancel", onSecondary = onClose, enabled = user != null, loading = busy)
    }
}

@Composable
private fun DeletePhoneSheet(device: JsonObject, del: DeleteFlow, onClose: () -> Unit) {
    var withCalls by remember { mutableStateOf(false) }
    val name = device.str("name").ifEmpty { device.str("model") }.ifEmpty { "this phone" }
    CrmBottomSheet(onDismiss = onClose, title = "Delete $name?", icon = CrmIcons.Trash2, iconTone = Tone.Danger) {
        Text(
            "$name (${device.str("user_name")}) is signed out and removed from the list. Its sign-in stops working at once. Nothing on the phone itself is touched.",
            style = CrmText.body, color = Crm.colors.body,
        )
        TickRow("Also delete this phone's calls and recordings", withCalls, { withCalls = it })
        Hint(if (withCalls) "You will see how many calls and recordings that is before anything is deleted." else "Without this, the calls and recordings of this phone stay where they are.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallButton("Cancel", onClose)
            SmallButton("Continue", {
                del.run(
                    "call-delete/phones/${device.long("id")}", mapOf("with_calls" to withCalls), "phone", "Delete $name?",
                    "${device.str("user_name")}'s phone is signed out for good and taken off the list. ${if (withCalls) "" else "Its calls and recordings stay in the CRM."}",
                )
                onClose()
            }, CrmIcons.Trash2, ButtonVariant.Danger)
        }
        Spacer(Modifier.heightIn(min = 4.dp))
    }
}
