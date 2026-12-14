@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.calls

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Settings → "Calls and AI" (web Settings.tsx CallsAndAi = CallSyncSettings + CallAiSettings). The settings hub
 * (P1) shows this as a tab. Better on a phone: the long form is split in two with a sticky Save under each half,
 * and success shows only after the server confirms.
 */
@Composable
fun CallsAiSettingsTab(graph: AppGraph, session: Session, onOpenConnections: () -> Unit, modifier: Modifier = Modifier) {
    var part by remember { mutableIntStateOf(0) }
    Column(modifier.fillMaxSize()) {
        Segmented(
            listOf(SegmentOption(0, "Call sync", icon = CrmIcons.Smartphone), SegmentOption(1, "AI analysis", icon = CrmIcons.Sparkles)),
            part, { part = it }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (!session.can("settings.manage")) {
            InfoNote("You do not have access to this section.", CrmIcons.Lock, Modifier.padding(16.dp))
            return@Column
        }
        val api = remember(graph) { CallsAdminApi(graph.client) }
        if (part == 0) CallSyncForm(api) else CallAiForm(api, onOpenConnections)
    }
}

/** The same tab as its own page, for opening it straight from a link. */
@Composable
fun CallsAiSettingsScreen(graph: AppGraph, session: Session, onBack: () -> Unit, onOpenConnections: () -> Unit) {
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Calls and AI", subtitle = "Settings", onBack = onBack)
            PageBand(
                "Calls and AI", Modifier.padding(horizontal = 16.dp).padding(top = 8.dp),
                subtitle = "Call sync from company phones, recording uploads, and AI call analysis.",
                icon = CrmIcons.PhoneCall, iconTone = Tone.Brand,
            )
            CallsAiSettingsTab(graph, session, onOpenConnections, Modifier.weight(1f))
        }
    }
}

// ---------- Call sync ----------

private val SYNC_NUMBER_KEYS = listOf("max_upload_mb", "sync_interval_minutes", "lookback_days", "min_app_version_code", "daily_call_target", "daily_talk_minutes_target", "retention_days", "offline_minutes")

@Composable
private fun CallSyncForm(api: CallsAdminApi) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var data by remember { mutableStateOf<JsonObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    // The form: text for numbers, plain values for the rest. Refilled only from what the server sends.
    val nums = remember { mutableStateMapOf<String, String>() }
    var scopeValue by remember { mutableStateOf("crm_only") }
    var network by remember { mutableStateOf("any") }
    var concurrent by remember { mutableIntStateOf(1) }
    var limited by remember { mutableStateOf(false) }
    var start by remember { mutableIntStateOf(9) }
    var end by remember { mutableIntStateOf(21) }
    var incoming by remember { mutableStateOf(true) }
    var outgoing by remember { mutableStateOf(true) }
    var missed by remember { mutableStateOf(false) }
    var recordingsOn by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf<List<String>?>(null) }
    // What the server last sent, to tell "Unsaved changes" from "No changes yet" on the sticky Save bar.
    fun sig(): List<Any?> = listOf(nums.toMap(), scopeValue, network, concurrent, limited, start, end, incoming, outgoing, missed, recordingsOn)
    var savedSig by remember { mutableStateOf<List<Any?>?>(null) }

    LaunchedEffect(reloadKey) {
        error = null
        try {
            val d = api.get("call-settings")
            val p = d.obj("policy")
            SYNC_NUMBER_KEYS.forEach { k -> nums[k] = (if (k == "retention_days" || k == "offline_minutes") d.long(k) else p.long(k, defaultOf(k))).toString() }
            scopeValue = p.str("scope").ifEmpty { "crm_only" }
            network = p.str("upload_network").ifEmpty { "any" }
            concurrent = p.int("concurrent_uploads", 1)
            val hours = p.obj("upload_hours")
            limited = hours != null
            start = hours.int("start", 9); end = hours.int("end", 21)
            incoming = p.bool("record_incoming", true); outgoing = p.bool("record_outgoing", true)
            missed = p.bool("auto_callback_task_on_missed", false)
            recordingsOn = p.bool("recordings_enabled", true)
            savedSig = sig()
            data = d
        } catch (e: Exception) {
            error = e.plain
        }
    }

    val d = data
    if (d == null) {
        if (error != null) ErrorState("The call settings could not be loaded. $error", { reloadKey++ }) else SkeletonCards(4)
        return
    }
    val policy = d.obj("policy")
    val canSwitch = d.bool("can_switch_recordings")
    val maxLimit = d.long("max_upload_mb_limit", 100)

    fun save() = scope.launch {
        busy = true
        val body = mutableMapOf<String, Any?>(
            "scope" to scopeValue, "upload_network" to network, "concurrent_uploads" to concurrent,
            "upload_hours" to if (limited) mapOf("start" to start, "end" to end) else null,
            "record_incoming" to incoming, "record_outgoing" to outgoing, "auto_callback_task_on_missed" to missed,
        )
        SYNC_NUMBER_KEYS.forEach { k -> body[k] = nums[k]?.toLongOrNull() ?: 0 }
        // Only an admin may switch "Call recording upload"; otherwise it is left out and the server keeps it.
        if (canSwitch) body["recordings_enabled"] = recordingsOn
        try {
            api.put("call-settings", body.toJson())
            confirming = null
            snackbar.showSnackbar("Call settings saved")
            reloadKey++
        } catch (e: Exception) {
            snackbar.showSnackbar(e.plain)
        } finally {
            busy = false
        }
    }

    fun ask() {
        val problem = CallsAdminRules.rangeProblem(nums, CallsAdminRules.syncRanges(maxLimit)) ?: CallsAdminRules.hoursProblem(limited, start, end)
        if (problem != null) { scope.launch { snackbar.showSnackbar(problem) }; return }
        val lines = CallsAdminRules.syncConfirmLines(
            scopeValue, policy.str("scope"), canSwitch, recordingsOn, policy.bool("recordings_enabled", true),
            nums["retention_days"]?.toLongOrNull() ?: 0, d.long("retention_days"),
        )
        if (lines.isNotEmpty()) confirming = lines else save()
    }

    @Composable
    fun num(k: String, label: String, hint: String, min: Long, max: Long) = NumberField(label, nums[k].orEmpty(), { nums[k] = it }, hint, min, max)

    val dirty = savedSig != null && sig() != savedSig
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FormCard("Which calls are synced") {
                RadioOption("Only calls started from the CRM Call button", "Other calls on the phone are not sent to the CRM.", scopeValue == "crm_only") { scopeValue = "crm_only" }
                RadioOption("Every call on company phones", "Incoming, outgoing and missed calls are all listed. Calls from numbers that match no lead wait in the review queue on the Calls page.", scopeValue == "all") { scopeValue = "all" }
                InfoNote(
                    "Employees see this notice in the phone app today${if (scopeValue != policy.str("scope")) " (it changes when you save)" else ""}: ${d.str("notice")}",
                    CrmIcons.Smartphone,
                )
                Hint("Call sync never records calls itself and never uses the microphone. It never deletes anything from the phone. The phone's own dialer makes the recording.")
            }
            FormCard("Call recording upload") {
                TickRow(
                    "Upload call recordings from company phones", recordingsOn, { recordingsOn = it },
                    "When off, calls still sync and are listed, but recording files stay on the phones. Employees see \"Recording upload is off (admin)\" in the app.",
                    enabled = canSwitch,
                )
                if (!canSwitch) Hint("Only an admin can switch this on or off.")
                Hint("Call sync is for employees only. Admins are never synced or recorded, and their phones cannot sign in to call sync.")
            }
            FormCard("Uploads from the phones") {
                ChoiceField("Upload recordings over", listOf("any" to "Wi-Fi or mobile data", "wifi_only" to "Wi-Fi only"), network, { network = it })
                num("max_upload_mb", "Largest recording (MB)", "Bigger files stay on the phone and are shown as too large. The most the server accepts is $maxLimit MB.", 1, maxLimit)
                ChoiceField("Uploads at the same time, per phone", listOf(1, 2, 3).map { it to it.toString() }, concurrent, { concurrent = it })
                num("sync_interval_minutes", "Check for new calls every (minutes)", "15 to 360. Phones also sync soon after a call ends, when Android allows it.", 15, 360)
                num("lookback_days", "Look back for calls (days)", "1 to 30. How far back a newly signed-in phone reads its call list.", 1, 30)
                num("min_app_version_code", "Oldest app version allowed (version code)", "0 allows every version. Older apps are told to update.", 0, 100000)
                TickRow("Upload recordings only during set hours (India time)", limited, { limited = it })
                if (limited) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ChoiceField("From", (0..23).map { it to CallsAdminRules.hourLabel(it) }, start, { start = it }, Modifier.weight(1f))
                        ChoiceField("Until", (1..24).map { it to CallsAdminRules.hourLabel(it) }, end, { end = it }, Modifier.weight(1f))
                    }
                    val bad = CallsAdminRules.hoursProblem(true, start, end)
                    if (bad != null) ErrorNote(bad) else Hint("Must be later than From, on the same day.")
                }
                Hint("The call list itself is small and always syncs. These rules are for recording files.")
            }
            FormCard("Recording direction & missed-call follow-up") {
                TickRow("Upload recordings for incoming calls", incoming, { incoming = it })
                TickRow("Upload recordings for outgoing calls", outgoing, { outgoing = it })
                TickRow("Automatically create a follow-up \"Call back\" task when a known lead's call is missed", missed, { missed = it })
                num("daily_call_target", "Daily calls target per employee", "Shown on the Overview employee table (0 hides the target).", 0, 500)
                num("daily_talk_minutes_target", "Daily talk-time target (minutes)", "Shown on the Overview employee table (0 hides the target).", 0, 720)
            }
            FormCard("Keeping recordings") {
                num("retention_days", "Keep call recordings for (days)", "0 keeps them for ever. Older recordings are deleted each night. This is the same setting as on the Rules tab.", 0, 3650)
                num("offline_minutes", "Show a phone as offline after (minutes)", "30 to 1440. Used on the Calls page.", 30, 1440)
            }
            StorageCard(d)
        }
        CallsSaveBar(dirty, busy, onSave = { ask() }, saveLabel = "Save call settings", onUndo = { reloadKey++ })
    }
    confirming?.let { ConfirmLinesSheet("Please confirm", it, busy, { save() }, { confirming = null }) }
}

private fun defaultOf(k: String): Long = when (k) { "daily_call_target" -> 50; "daily_talk_minutes_target" -> 120; "concurrent_uploads" -> 1; else -> 0 }

@Composable
private fun StorageCard(d: JsonObject) {
    val s = d.obj("storage")
    val used = s.long("bytes") + s.long("parked_bytes")
    val devices = d.obj("devices")
    val oldPolicy = devices.long("on_old_policy")
    SectionCard("Storage", icon = CrmIcons.CloudUpload, iconTone = Tone.Accent, tone = Tone.Accent, hint = "Recordings are kept encrypted on the server's own disk. They have no public link.") {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            FactGrid(
                listOf(
                    "Recordings filed on leads" to "${s.long("recordings")} · ${CallsAdminRules.megabytes(s.long("bytes"))}",
                    "Recordings waiting for review" to "${s.long("parked")} · ${CallsAdminRules.megabytes(s.long("parked_bytes"))}",
                    "Space used by recordings" to CallsAdminRules.megabytes(used) + (s.longOrNull("limit_mb")?.takeIf { it > 0 }?.let { " (the limit for all uploads is ${CallsAdminRules.megabytes(it * 1048576)})" } ?: ""),
                    "Free space on the server disk" to (s.longOrNull("disk_free_bytes")?.takeIf { it > 0 }?.let { CallsAdminRules.megabytes(it) } ?: "Could not be read on this server"),
                    "Company phones signed in" to devices.long("active").toString(),
                    "Phones still on older settings" to oldPolicy.toString() + if (oldPolicy > 0) " · they pick up the new settings at their next sync" else "",
                ),
            )
        }
        Hairline()
        Hint("Recordings are not part of the backup download on the Integrations tab. Back up the server's data folder as well.", Modifier.padding(16.dp))
    }
}

// ---------- AI call analysis ----------

private val AI_LANGUAGES = listOf("en" to "English", "hi" to "Hindi", "mr" to "Marathi")

@Composable
private fun CallAiForm(api: CallsAdminApi, onOpenConnections: () -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var data by remember { mutableStateOf<JsonObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    val nums = remember { mutableStateMapOf<String, String>() }
    var mode by remember { mutableStateOf("off") }
    var provider by remember { mutableStateOf("auto") }
    var model by remember { mutableStateOf("") }
    var languages by remember { mutableStateOf(listOf<String>()) }
    var drafts by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf<List<String>?>(null) }
    fun sig(): List<Any?> = listOf(nums.toMap(), mode, provider, model.trim(), languages, drafts, suggestions)
    var savedSig by remember { mutableStateOf<List<Any?>?>(null) }

    LaunchedEffect(reloadKey) {
        error = null
        try {
            val d = api.get("call-ai/settings")
            val f = d.obj("settings")
            listOf("max_call_minutes", "max_minutes_per_day", "min_call_seconds").forEach { nums[it] = f.long(it).toString() }
            mode = f.str("mode").ifEmpty { "off" }
            provider = f.str("analysis_provider").ifEmpty { "auto" }
            model = f.str("transcribe_model")
            languages = f.arr("languages").mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            drafts = f.bool("whatsapp_drafts"); suggestions = f.bool("task_suggestions")
            savedSig = sig()
            data = d
        } catch (e: Exception) {
            error = e.plain
        }
    }
    val d = data
    if (d == null) {
        if (error != null) {
            Column(Modifier.padding(16.dp)) {
                FormCard("AI call analysis") { ErrorNote("The AI settings could not be loaded, so nothing can be changed here. $error", onRetry = { reloadKey++ }) }
            }
        } else SkeletonCards(4)
        return
    }
    val st = d.obj("status")
    val available = st.obj("transcription").bool("available")

    fun save() = scope.launch {
        busy = true
        try {
            api.put(
                "call-ai/settings",
                mapOf(
                    "mode" to mode, "analysis_provider" to provider, "transcribe_model" to model.trim(),
                    "max_call_minutes" to (nums["max_call_minutes"]?.toLongOrNull() ?: 0), "max_minutes_per_day" to (nums["max_minutes_per_day"]?.toLongOrNull() ?: 0),
                    "min_call_seconds" to (nums["min_call_seconds"]?.toLongOrNull() ?: 0),
                    "languages" to languages, "whatsapp_drafts" to drafts, "task_suggestions" to suggestions,
                ).toJson(),
            )
            confirming = null
            snackbar.showSnackbar("AI settings saved")
            reloadKey++
        } catch (e: Exception) {
            snackbar.showSnackbar(e.plain)
        } finally {
            busy = false
        }
    }

    fun ask() {
        val problem = CallsAdminRules.rangeProblem(nums, CallsAdminRules.aiRanges)
        if (problem != null) { scope.launch { snackbar.showSnackbar(problem) }; return }
        val lines = CallsAdminRules.aiConfirmLines(mode, d.obj("settings").str("mode"), nums["max_minutes_per_day"].orEmpty())
        if (lines.isNotEmpty()) confirming = lines else save()
    }

    fun service(x: JsonObject?): String {
        if (x == null || !x.bool("available")) return "Not set up"
        val p = x.str("provider")
        val name = when (p) { "claude" -> "Claude"; "gemini" -> "Gemini"; "simulated" -> "Sample results (demo mode)"; "" -> "Ready"; else -> p }
        return name + x.str("model").let { if (it.isNotEmpty()) " · $it" else "" }
    }

    val dirty = savedSig != null && sig() != savedSig
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FormCard("AI call analysis") {
                BadgeRow {
                    Badge(
                        if (!available) "Not set up" else when (st.str("mode")) { "off" -> "Off"; "auto" -> "On, automatic"; else -> "On, manual" },
                        if (st.bool("ready")) "green" else "neutral",
                    )
                    if (st.bool("simulated")) Badge("Demo mode: sample results only", "amber")
                }
                if (available) Hint(st.str("message"))
                else Notice(
                    "${st.str("message").ifEmpty { "AI is not set up." }} Open Integrations to add the key. Keys are stored encrypted on the server and never reach the browser or the phone app.",
                    actionLabel = "Open Integrations", onAction = onOpenConnections,
                )
                val usage = st.obj("usage_today")
                val queue = st.obj("queue")
                FactGrid(
                    buildList {
                        add("Transcription (audio to text)" to service(st.obj("transcription")))
                        add("Analysis (summary and suggestions)" to service(st.obj("analysis")))
                        if (usage != null) add("Used today" to "${usage.long("audio_minutes")} of ${usage.long("limit_minutes")} minutes · ${CallsAdminRules.plural(usage.long("calls"), "call")}")
                        if (queue != null) add("Queue now" to "${queue.long("queued")} waiting · ${queue.long("running")} running · ${queue.long("failed")} failed")
                    },
                )
            }
            FormCard("When the AI runs") {
                RadioOption("Off", "No recording is sent to an AI service.", mode == "off") { mode = "off" }
                RadioOption("Manual", "Only when someone taps Analyse on a call.", mode == "manual") { mode = "manual" }
                RadioOption("Automatic", "Every new recording filed on a lead, within the limits below.", mode == "auto") { mode = "auto" }
            }
            FormCard("AI service") {
                ChoiceField(
                    "Analysis by",
                    listOf("auto" to "Automatic: Claude when it has a key, otherwise Gemini", "claude" to "Claude", "gemini" to "Gemini"),
                    provider, { provider = it }, hint = "Transcription always uses Gemini, because Claude cannot listen to audio.",
                )
                CrmTextField(model, { model = it.take(60) }, label = "Gemini model for transcription", supporting = "Leave empty to use the Gemini model set in Integrations.")
                Text("Languages spoken on calls", style = CrmText.label, color = Crm.colors.body)
                AI_LANGUAGES.forEach { (code, label) ->
                    TickRow(label, code in languages, { on -> languages = if (on) languages + code else languages - code })
                }
                if (languages.isEmpty()) ErrorNote("Choose at least one language.")
            }
            FormCard("Limits that cap the cost") {
                NumberField("Longest call (minutes)", nums["max_call_minutes"].orEmpty(), { nums["max_call_minutes"] = it }, "Longer calls are not analysed. 120 at most.", 1, 120)
                NumberField("Most audio a day (minutes)", nums["max_minutes_per_day"].orEmpty(), { nums["max_minutes_per_day"] = it }, "When reached, AI waits until tomorrow.", 1, 100000)
                NumberField("Shortest call (seconds)", nums["min_call_seconds"].orEmpty(), { nums["min_call_seconds"] = it }, "Shorter calls are skipped in automatic mode. 0 to 600.", 0, 600)
            }
            FormCard("Suggestions for the team") {
                TickRow("Suggest follow-ups from the call", suggestions, { suggestions = it }, "A person must press Create follow-up. Nothing is added by itself.")
                TickRow("Draft a WhatsApp message when the customer asked for one", drafts, { drafts = it }, "A person reads it, can change it, and must confirm before it is sent through the normal WhatsApp rules.")
            }
        }
        CallsSaveBar(
            dirty, busy, onSave = { ask() }, saveLabel = "Save AI settings", onUndo = { reloadKey++ },
            enabled = languages.isNotEmpty(), note = if (dirty && languages.isEmpty()) "Choose at least one language." else null,
        )
    }
    confirming?.let { ConfirmLinesSheet("Switch on automatic AI?", it, busy, { save() }, { confirming = null }) }
}

// ---------- Shared bits of the forms ----------

@Composable
private fun FormCard(title: String, content: @Composable () -> Unit) {
    CrmCard(padding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FormHeading(title)
            content()
        }
    }
}
