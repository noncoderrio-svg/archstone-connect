package com.archstone.callsync

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Who call sync is for. Admins (and any owner or super-admin role) are never synced or recorded. Plain Kotlin, checked on the laptop. */
object CallSyncAudience {
    private val NOT_TRACKED = setOf("admin", "super_admin", "superadmin", "owner")

    /** True for employees. The app hides call recording setup when this is false. */
    fun appliesTo(role: String?): Boolean = role.isNullOrBlank() || role.trim().lowercase(Locale.ROOT) !in NOT_TRACKED

    const val NOT_FOR_ADMINS = "Call sync is for employees; admins are not tracked."
}

/** The steps of "Test call recording", in the order shown. */
enum class CheckStep(val title: String) {
    CALL_LOG("Call logs permission"),
    PHONE_STATE("Phone state permission"),
    CONTACTS("Contacts permission"),
    AUDIO_OR_FOLDER("Audio files or recordings folder"),
    NOTIFICATIONS("Notifications"),
    BATTERY("Battery optimisation off"),
    AUTOSTART("Autostart"),
    SERVER("CRM reachable and signed in"),
    ALLOWED("Call sync allowed for you"),
    FOLDER("Recorder folder found"),
    LATEST_CALL("Latest call found"),
    MATCH("Its recording matched"),
    TEST_UPLOAD("Test upload"),
    RULES("Upload rules"),
}

enum class CheckState { OK, FAIL, WARN, INFO, SKIPPED }

/** What the fix button of a step does. The screen maps each to its own action (permission request, settings page, folder picker). */
enum class FixAction {
    NONE, REQUEST_PERMISSION, CHOOSE_FOLDER, FIND_FOLDER_AGAIN, OPEN_NOTIFICATION_SETTINGS, OPEN_BATTERY_SETTINGS,
    OPEN_AUTOSTART_SETTINGS, OPEN_RECORDER_SETTINGS, SIGN_IN, RETRY, OPEN_APP_SETTINGS,
}

/** One step's result. permission is set when fix is REQUEST_PERMISSION. */
data class CheckResult(
    val step: CheckStep,
    val state: CheckState,
    val detail: String,
    val fix: FixAction = FixAction.NONE,
    val fixLabel: String? = null,
    val permission: String? = null,
) {
    val ok get() = state == CheckState.OK || state == CheckState.INFO
    val title get() = step.title
}

/**
 * "Test call recording": each step checks one thing and says how to fix it. Steps that ask the CRM (SERVER, ALLOWED,
 * TEST_UPLOAD) use the network: run every step off the main thread. Nothing here records audio; the test upload sends the
 * phone's own recording of the latest call through the normal upload path (the CRM refuses a file it already has).
 */
class SelfCheck(context: Context) {
    private val app = context.applicationContext
    private val store = Store(app)
    private val finder = Finder(app)
    private val info = DeviceInfo(app)
    private val setup = RecordingSetup(app)

    /** What the steps found, shared between them (the latest call, its recording, the CRM's answer). */
    private var status: JSONObject? = null
    private var latestCall: CallEntry? = null
    private var match: RecordingMatch? = null
    private var matchedRecording: Recording? = null
    private var uploadedSha: String? = null
    private var uploaded = false

    /** The recording paired with the latest call, after the MATCH step. */
    val latestMatch: RecordingMatch? get() = match

    fun steps(): List<CheckStep> = CheckStep.entries.filter { step ->
        when (step) {
            // Asked only where this app asks for them at all; call sync itself needs neither.
            CheckStep.PHONE_STATE -> declared(Manifest.permission.READ_PHONE_STATE)
            CheckStep.CONTACTS -> declared(Manifest.permission.READ_CONTACTS)
            CheckStep.AUTOSTART -> autostartIntents(setup.brand).isNotEmpty()
            else -> true
        }
    }

    fun runAll(includeUpload: Boolean = true): List<CheckResult> = steps().filter { includeUpload || it != CheckStep.TEST_UPLOAD }.map { run(it) }

    fun run(step: CheckStep): CheckResult = try {
        when (step) {
            CheckStep.CALL_LOG -> permission(step, Manifest.permission.READ_CALL_LOG, "Needed to list your calls.")
            CheckStep.PHONE_STATE -> permission(step, Manifest.permission.READ_PHONE_STATE, "Tells which SIM a call used.")
            CheckStep.CONTACTS -> permission(step, Manifest.permission.READ_CONTACTS, "Helps pair recordings named after a contact.")
            CheckStep.AUDIO_OR_FOLDER -> audioOrFolder()
            CheckStep.NOTIFICATIONS -> if (info.notificationsAllowed()) ok(step, "Allowed")
                else CheckResult(step, CheckState.FAIL, "Off: you will not be told when call sync stops.",
                    if (Build.VERSION.SDK_INT >= 33) FixAction.REQUEST_PERMISSION else FixAction.OPEN_NOTIFICATION_SETTINGS, "Allow notifications",
                    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null)
            CheckStep.BATTERY -> if (info.batteryUnrestricted()) ok(step, "Off: call sync can run in the background")
                else CheckResult(step, CheckState.FAIL, "On: the phone may stop call sync in the background.", FixAction.OPEN_BATTERY_SETTINGS, "Turn off for this app")
            CheckStep.AUTOSTART -> CheckResult(step, CheckState.INFO,
                "On ${setup.brand.label} phones, allow Autostart for this app so call sync starts after a restart. The phone does not let apps check this.",
                FixAction.OPEN_AUTOSTART_SETTINGS, "Open Autostart")
            CheckStep.SERVER -> server()
            CheckStep.ALLOWED -> allowed()
            CheckStep.FOLDER -> folder()
            CheckStep.LATEST_CALL -> latestCall()
            CheckStep.MATCH -> matchLatest()
            CheckStep.TEST_UPLOAD -> testUpload()
            CheckStep.RULES -> rules()
        }
    } catch (e: Exception) {
        CheckResult(step, CheckState.FAIL, e.message ?: "This check could not run.", FixAction.RETRY, "Try again")
    }

    private fun ok(step: CheckStep, detail: String) = CheckResult(step, CheckState.OK, detail)

    private fun granted(p: String) = ContextCompat.checkSelfPermission(app, p) == PackageManager.PERMISSION_GRANTED

    private fun declared(p: String): Boolean = try {
        val pkg = if (Build.VERSION.SDK_INT >= 33) app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        else @Suppress("DEPRECATION") app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        pkg.requestedPermissions?.contains(p) == true
    } catch (e: Exception) {
        false
    }

    private fun permission(step: CheckStep, p: String, why: String) =
        if (granted(p)) ok(step, "Allowed") else CheckResult(step, CheckState.FAIL, "Not allowed. $why", FixAction.REQUEST_PERMISSION, "Allow", p)

    private fun audioOrFolder(): CheckResult {
        val audio = finder.canReadAudio()
        val folder = finder.canReadAnyFolder(store.manualFolders)
        return when {
            audio && folder -> ok(CheckStep.AUDIO_OR_FOLDER, "Audio files allowed, and a chosen folder can be read")
            audio -> ok(CheckStep.AUDIO_OR_FOLDER, "Audio files allowed")
            folder -> ok(CheckStep.AUDIO_OR_FOLDER, "A chosen recordings folder can be read")
            else -> CheckResult(CheckStep.AUDIO_OR_FOLDER, CheckState.FAIL,
                "Not allowed: recordings cannot be found. Allow ${if (Build.VERSION.SDK_INT >= 33) "Music and audio" else "Storage"}, or choose the recordings folder.",
                FixAction.REQUEST_PERMISSION, "Allow", Finder.audioPermission())
        }
    }

    private fun api(): Api? = store.token?.let { try { Api(store.server, it) } catch (e: ApiError) { null } }

    private fun server(): CheckResult {
        val api = api() ?: return CheckResult(CheckStep.SERVER, CheckState.FAIL, "Not signed in to call sync on this phone.", FixAction.SIGN_IN, "Sign in")
        return try {
            val s = api.status()
            status = s
            store.lastContactAt = System.currentTimeMillis()
            val name = s.optJSONObject("user")?.optString("name").orEmpty()
            ok(CheckStep.SERVER, "Connected to ${Uri.parse(store.server).host ?: store.server}${if (name.isNotBlank()) " as $name" else ""}")
        } catch (e: ApiError) {
            when {
                e.signedOut -> CheckResult(CheckStep.SERVER, CheckState.FAIL, "Signed out by the CRM. Sign in again.", FixAction.SIGN_IN, "Sign in")
                e.unreachable -> CheckResult(CheckStep.SERVER, CheckState.FAIL, e.message ?: "Cannot reach the CRM.", FixAction.RETRY, "Try again")
                else -> CheckResult(CheckStep.SERVER, CheckState.FAIL, e.message ?: "The CRM refused.", FixAction.RETRY, "Try again")
            }
        }
    }

    private fun allowed(): CheckResult {
        val s = status ?: run { server(); status }
            ?: return CheckResult(CheckStep.ALLOWED, CheckState.SKIPPED, "Needs the CRM first.", FixAction.RETRY, "Try again")
        val role = s.optJSONObject("user")?.optString("role")
        if (!CallSyncAudience.appliesTo(role)) return CheckResult(CheckStep.ALLOWED, CheckState.FAIL, CallSyncAudience.NOT_FOR_ADMINS)
        // The latest rules from the CRM; the ones the last sync kept when the CRM does not answer.
        val policy = try { api()?.policy()?.optJSONObject("policy")?.let { Policy.parse(it.toString()) } } catch (e: Exception) { null } ?: store.policy
        return when {
            !policy.recordingsEnabled -> CheckResult(CheckStep.ALLOWED, CheckState.WARN, "Recording upload is off (admin). Your calls still sync.")
            !policy.recordIncoming && !policy.recordOutgoing -> CheckResult(CheckStep.ALLOWED, CheckState.WARN, "Your admin has switched off recordings for incoming and outgoing calls.")
            else -> ok(CheckStep.ALLOWED, "Call sync is on for you. ${if (policy.allCalls) "All calls" else "Calls with CRM customers"} are saved to the lead.")
        }
    }

    private fun folder(): CheckResult {
        val plan = setup.plan()
        if (plan.mode == "manual") {
            val readable = plan.pickerFolders.filter { finder.canReadFolder(it) }
            return if (readable.isNotEmpty()) ok(CheckStep.FOLDER, "Chosen: ${plan.labels.joinToString(", ")}")
            else CheckResult(CheckStep.FOLDER, CheckState.FAIL, "The chosen folder can no longer be read.", FixAction.CHOOSE_FOLDER, "Choose folder")
        }
        val d = if (plan.mode == "auto") null else setup.detect(true)
        val now = setup.plan()
        if (now.mode == "auto") return ok(CheckStep.FOLDER, "Found: ${now.labels.joinToString(", ")}")
        val pixel = setup.guide().privateNote
        return when {
            d != null && d.found -> CheckResult(CheckStep.FOLDER, CheckState.WARN, "Not sure which folder: ${d.candidates.joinToString("; ") { it.label }}. Pick one.",
                FixAction.FIND_FOLDER_AGAIN, "Pick a folder")
            pixel != null -> CheckResult(CheckStep.FOLDER, CheckState.FAIL, pixel, FixAction.CHOOSE_FOLDER, "Choose folder")
            else -> CheckResult(CheckStep.FOLDER, CheckState.FAIL, "No recordings folder found. ${setup.guide().usualFolder}", FixAction.CHOOSE_FOLDER, "Choose folder")
        }
    }

    private fun latestCall(): CheckResult {
        if (!finder.canReadCalls()) return CheckResult(CheckStep.LATEST_CALL, CheckState.FAIL, "The Call logs permission is not allowed.", FixAction.REQUEST_PERMISSION, "Allow", Manifest.permission.READ_CALL_LOG)
        // Never a private call (personal SIM, or a number marked private on this phone): the test must not pick one.
        val c = finder.calls(System.currentTimeMillis() - 7 * FolderDetector.DAY_MS).calls
            .lastOrNull { it.answered && RecordingPrivacy.allowed(it, store::allowsSim, store::isPrivate) }
        latestCall = c
        return if (c == null) CheckResult(CheckStep.LATEST_CALL, CheckState.FAIL, "No answered call in the last 7 days. Make a short call to a colleague, then check again.", FixAction.RETRY, "Check again")
        else ok(CheckStep.LATEST_CALL, describe(c))
    }

    /** "Outgoing call, 1 min 5 s, 14 Dec 10:15, number ending 2345". The full number is never shown. */
    fun describe(c: CallEntry): String {
        val time = SimpleDateFormat("d MMM HH:mm", Locale.ENGLISH).format(Date(c.startMs))
        val len = if (c.durationSec >= 60) "${c.durationSec / 60} min ${c.durationSec % 60} s" else "${c.durationSec} s"
        val end = c.number.filter { it.isDigit() }.takeLast(4)
        return "${c.type.replaceFirstChar { it.uppercase() }} call, $len, $time${if (end.isNotBlank()) ", number ending $end" else ""}"
    }

    private fun matchLatest(): CheckResult {
        val c = latestCall ?: run { latestCall(); latestCall }
            ?: return CheckResult(CheckStep.MATCH, CheckState.SKIPPED, "Needs an answered call first.")
        val plan = setup.plan()
        val since = c.startMs - 30 * 60_000
        val files = finder.recordings(since, plan.pickerFolders, plan.libraryFolders).filter { it.size > 0 }
        // The calls around it compete for the files too, so a neighbour's recording is not taken for this call.
        val calls = finder.calls(since - 30 * 60_000).calls
        val result = RecordingMatcher.match(files.map { FileFacts(it.key, it.name, it.modifiedMs, it.durationMs, it.folder) }, calls)
        val m = result.forCall(c)
        match = m
        matchedRecording = m?.let { hit -> files.firstOrNull { it.key == hit.file.id } }
        if (m == null) {
            return if (files.isEmpty()) CheckResult(CheckStep.MATCH, CheckState.FAIL,
                "No recording file near this call. Is automatic call recording on in your Phone app?", FixAction.OPEN_RECORDER_SETTINGS, "Open Phone settings")
            else CheckResult(CheckStep.MATCH, CheckState.FAIL, "${files.size} recording file(s) found, but none belongs to this call.", FixAction.CHOOSE_FOLDER, "Choose folder")
        }
        return ok(CheckStep.MATCH, "${m.file.name} · score ${m.score.total} (${m.score.confidence.name.lowercase(Locale.ROOT)}: ${m.score.reasons().joinToString(", ")})")
    }

    /**
     * Uploads the latest call's recording through the normal path: the same queue, the same check with the CRM, the same rules.
     * A file already uploaded is not sent again (its fingerprint is known). Kept to the admin's network and hours rules.
     */
    private fun testUpload(): CheckResult {
        val rec = matchedRecording ?: run { matchLatest(); matchedRecording }
            ?: return CheckResult(CheckStep.TEST_UPLOAD, CheckState.SKIPPED, "Needs a matched recording first.")
        val call = match?.call
        // The test upload is the real upload path: a private call's recording (or one without a known call) never goes.
        if (call == null || !RecordingPrivacy.allowed(call, store::allowsSim, store::isPrivate) || store.isPrivate(Finder.digitsOf(rec.name))) {
            return CheckResult(CheckStep.TEST_UPLOAD, CheckState.SKIPPED, "This call is private on this phone, so its recording is not uploaded.")
        }
        val api = api() ?: return CheckResult(CheckStep.TEST_UPLOAD, CheckState.FAIL, "Not signed in.", FixAction.SIGN_IN, "Sign in")
        val policy = store.policy
        when {
            !policy.recordingsEnabled -> return CheckResult(CheckStep.TEST_UPLOAD, CheckState.SKIPPED, "Recording upload is off (admin).")
            !policy.allowsRecording(call.type) -> return CheckResult(CheckStep.TEST_UPLOAD, CheckState.SKIPPED, "Your admin does not keep recordings of ${call.type} calls.")
            !policy.insideUploadHours() -> return CheckResult(CheckStep.TEST_UPLOAD, CheckState.WARN, "Not now: uploads run ${policy.hoursLabel()}.")
            policy.wifiOnly && info.metered() -> return CheckResult(CheckStep.TEST_UPLOAD, CheckState.WARN, "Waiting for Wi-Fi: your admin allows uploads on Wi-Fi only.")
        }
        val queue = QueueDb.get(app)
        val before = queue.get(rec.key)
        if (before?.state == "done") {
            uploaded = true; uploadedSha = before.sha256
            return ok(CheckStep.TEST_UPLOAD, "Already uploaded: ${rec.name}")
        }
        if (before == null) {
            val full = if (rec.durationMs == null) rec.copy(durationMs = finder.durationOf(rec.uri)) else rec
            queue.addFound(full, Finder.startOf(full), call)
        }
        val row = queue.get(rec.key) ?: return CheckResult(CheckStep.TEST_UPLOAD, CheckState.FAIL, "The file could not be queued.", FixAction.RETRY, "Try again")
        val state = try { Uploader(app, api, queue, store).upload(row) } catch (e: ApiError) {
            return CheckResult(CheckStep.TEST_UPLOAD, CheckState.FAIL, e.message ?: "Signed out.", FixAction.SIGN_IN, "Sign in")
        }
        val after = queue.get(rec.key)
        uploadedSha = after?.sha256
        return when (state) {
            "done" -> { uploaded = true; ok(CheckStep.TEST_UPLOAD, "Uploaded and checked by the CRM: ${rec.name}") }
            "skipped" -> CheckResult(CheckStep.TEST_UPLOAD, CheckState.WARN, after?.lastError?.ifBlank { null } ?: "The CRM did not need this recording.")
            else -> CheckResult(CheckStep.TEST_UPLOAD, CheckState.FAIL, after?.lastError?.ifBlank { null } ?: "The upload did not finish.", FixAction.RETRY, "Try again")
        }
    }

    private fun rules(): CheckResult {
        val p = store.policy
        val text = buildString {
            append("Recordings upload on ${p.networkLabel()}, ${p.hoursLabel()}.")
            if (!p.recordingsEnabled) append(" Recording upload is off (admin).")
            if (p.wifiOnly && info.metered()) append(" This phone is not on Wi-Fi now, so uploads wait.")
            else if (!p.insideUploadHours()) append(" It is outside upload hours now, so uploads wait.")
        }
        return CheckResult(CheckStep.RULES, CheckState.INFO, text)
    }

    /**
     * "Send report to admin": sends the check's results as this phone's device report (the existing compatibility report).
     * Returns the CRM's own verdict ("compatible", "partial", "not_compatible") or throws ApiError.
     */
    fun sendReport(results: List<CheckResult>): JSONObject {
        val api = api() ?: throw ApiError(401, "Not signed in.")
        val byStep = results.associateBy { it.step }
        val test = TestResult().apply {
            autoRecordConfirmed = store.autoRecordConfirmed
            val c = latestCall
            callSeen = c != null
            callType = c?.type ?: ""
            callDurationSec = c?.durationSec ?: 0
            val rec = matchedRecording
            recordingFound = rec != null
            recordingSource = rec?.source ?: "none"
            recordingFolder = listOfNotNull(rec?.folder, setup.reportText().takeIf { it.isNotBlank() }).joinToString(" | ")
            recordingFormat = rec?.let { Finder.formatOf(it) } ?: ""
            if (rec != null && c != null) detectionDelaySeconds = ((rec.modifiedMs - c.endMs) / 1000).toInt().coerceAtLeast(0)
            this.uploaded = this@SelfCheck.uploaded
            uploadError = byStep[CheckStep.TEST_UPLOAD]?.takeIf { !it.ok }?.detail ?: ""
            testSha256 = uploadedSha?.takeIf { this@SelfCheck.uploaded }
            notes = Finder.hideNumbers(results.joinToString("\n") { "${if (it.ok) "OK" else it.state.name}: ${it.title}: ${it.detail}" }).take(2000)
        }
        val body = Compat.report(info, test)
        return try {
            api.compat(body).also { Compat.save(store, body, it, "") }
        } catch (e: ApiError) {
            Compat.save(store, body, null, e.message ?: "")
            throw e
        }
    }

    companion object {
        /** The makers' Autostart pages. The phone does not let apps read the setting, so the step only opens the page. */
        fun autostartIntents(brand: Brand): List<ComponentName> = when (brand) {
            Brand.XIAOMI -> listOf(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
            Brand.OPPO -> listOf(
                ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            )
            Brand.VIVO -> listOf(
                ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            )
            else -> emptyList()
        }

        /** Opens this maker's Autostart page, else this app's info page. */
        fun openAutostart(from: Context, brand: Brand): Boolean {
            val tries = autostartIntents(brand).map { Intent().setComponent(it) } +
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${from.packageName}"))
            return open(from, tries)
        }

        /** Opens the "ignore battery optimisation" request for this app, else the battery settings list, else app info. */
        @SuppressLint("BatteryLife")
        fun openBatterySettings(from: Context): Boolean = open(from, listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${from.packageName}")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${from.packageName}")),
        ))

        fun openNotificationSettings(from: Context): Boolean = open(from, listOf(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, from.packageName),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${from.packageName}")),
        ))

        private fun open(from: Context, tries: List<Intent>): Boolean {
            for (intent in tries) {
                if (from !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { from.startActivity(intent); return true } catch (e: Exception) { }
            }
            return false
        }
    }
}
