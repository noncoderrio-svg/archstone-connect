@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.callsdash

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Session
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.admin.calls.Badge
import com.archstone.connect.ui.admin.calls.CallsAdminApi
import com.archstone.connect.ui.admin.calls.DeleteFlow
import com.archstone.connect.ui.admin.calls.arr
import com.archstone.connect.ui.admin.calls.bool
import com.archstone.connect.ui.admin.calls.has
import com.archstone.connect.ui.admin.calls.int
import com.archstone.connect.ui.admin.calls.jsonOf
import com.archstone.connect.ui.admin.calls.long
import com.archstone.connect.ui.admin.calls.obj
import com.archstone.connect.ui.admin.calls.objs
import com.archstone.connect.ui.admin.calls.plain
import com.archstone.connect.ui.admin.calls.str
import com.archstone.connect.ui.admin.workplace.SelectBox
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.DateTimePicker
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.InfoRow
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/** Words and rules of web CallAiPanel (components/CallPlayer.tsx, shared/domain.ts). Pure, tested. */
object CallAiRules {
    val WORKING = setOf("queued", "transcribing", "analysing")
    val WORKING_TEXT = mapOf(
        "queued" to "Waiting in the AI queue. This page updates by itself.",
        "transcribing" to "Transcribing: the AI is listening to the call and writing it down.",
        "analysing" to "The transcript is ready. The AI is now reading it to write the summary.",
    )
    val LANGUAGE_NAMES = mapOf("en" to "English", "hi" to "Hindi", "mr" to "Marathi", "mixed" to "Mixed languages", "other" to "Another language")
    val SPEAKERS = mapOf("agent" to "Agent", "customer" to "Customer")
    val INTEREST = mapOf("high" to "High interest", "medium" to "Medium interest", "low" to "Low interest", "none" to "No interest")
    val QUALIFICATIONS = mapOf("hot" to "Hot", "warm" to "Warm", "cold" to "Cold", "not_interested" to "Not interested", "follow_up_required" to "Follow-up required")
    val QUALIFICATION_TONE = mapOf("hot" to "red", "warm" to "amber", "cold" to "neutral", "not_interested" to "neutral", "follow_up_required" to "brand")
    val OBJECTIONS = mapOf(
        "price_too_high" to "Price too high", "location_concern" to "Location concern", "construction_concern" to "Construction concern",
        "possession_timeline" to "Possession timeline", "loan_issue" to "Loan issue", "family_decision" to "Family decision",
        "competitor_project" to "Competitor project", "not_ready_to_buy" to "Not ready to buy",
        "infrastructure_concern" to "Nearby infrastructure concern", "lack_of_availability" to "Lack of availability", "other" to "Other",
    )
    val TASK_TYPES = listOf("Call back", "Site Visit", "Send documents", "WhatsApp", "Other")

    fun objectionLabel(k: String) = OBJECTIONS[k] ?: k.replace('_', ' ')
    fun working(status: String?) = status in WORKING

    /** Analyse needs ai.use and recording.listen (web mayRun). */
    fun mayRun(s: Session?) = s != null && s.can("ai.use") && s.can("recording.listen")
    /** Editing the summary: recording.manage or calls.monitor, and not a view-only role. */
    fun mayEdit(s: Session?) = s != null && !s.viewOnly && (s.can("recording.manage") || s.can("calls.monitor"))

    /** "Agent: …" lines of the transcript, with their start second for "Play from here". */
    data class Line(val start: Int, val speaker: String, val text: String)
    fun lines(transcript: JsonObject?): List<Line> = transcript.objs("segments").map {
        Line(it.int("start_seconds"), SPEAKERS[it.str("speaker")] ?: "Speaker", it.str("text"))
    }

    private fun strings(o: JsonObject?, key: String) = o.arr(key).mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() } }
    fun list(o: JsonObject?, key: String) = strings(o, key)
}

/**
 * Everything the AI has for one recording (web CallAiPanel): where the job stands, Analyse / Transcript only, the
 * summary (Edit summary for managers), what the AI suggests with "Update lead fields" (POST apply-to-lead), facts,
 * objections, next actions, suggested follow-ups and WhatsApp drafts a person approves or dismisses, the transcript
 * with "Play from here", Analyse again and Delete AI results. The AI only suggests: nothing changes on its own.
 */
@Composable
fun CallAiPanel(api: CallsAdminApi, session: Session?, recordingId: Long, del: DeleteFlow?, onSeek: (Int) -> Unit, onChanged: () -> Unit) {
    var data by remember(recordingId) { mutableStateOf<JsonObject?>(null) }
    var error by remember(recordingId) { mutableStateOf<String?>(null) }
    var key by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    var showTranscript by remember { mutableStateOf(false) }
    var english by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var confirmAgain by remember { mutableStateOf(false) }
    val draft = remember { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(recordingId, key) {
        try { data = api.get("call-ai/recordings/$recordingId"); error = null } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.plain }
    }
    val job = data.obj("job")
    val status = data.obj("status")
    // While a job runs, look again every few seconds (web: 6s). Nothing is polled otherwise.
    LaunchedEffect(job.str("status")) {
        if (CallAiRules.working(job.str("status"))) { delay(6000); key++ }
    }
    val doing: (String, suspend () -> Unit) -> Unit = { what, block ->
        if (busy.isEmpty()) scope.launch {
            busy = what; problem = ""
            try { block(); key++; onChanged() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = e.plain } finally { busy = "" }
        }
    }
    val start: (String, Boolean) -> Unit = { kind, force -> doing(kind) { api.post("call-ai/recordings/$recordingId/$kind", jsonOf("force" to force)) } }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (data == null && error == null) { InlineLoader("Checking AI for this call"); return@Column }
        if (data == null) { ErrorNote("The AI details for this call could not be loaded. ${error.orEmpty()}"); return@Column }
        val canListen = session?.can("recording.listen") == true
        val mayRun = CallAiRules.mayRun(session)
        val canStart = status.bool("ready")
        val canAct = session?.viewOnly == false
        val usage = status.obj("usage_today")
        val limitReached = usage != null && usage.long("limit_minutes") > 0 && usage.long("audio_minutes") >= usage.long("limit_minutes")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("AI call analysis", style = CrmText.cardTitle, color = Crm.colors.ink, modifier = Modifier.align(Alignment.CenterVertically))
            if (job.bool("simulated") || status.bool("simulated")) Badge("Sample result, demo mode", "amber")
            when (job?.str("status")) {
                "done" -> Badge(if (job.str("step") == "transcript_only") "Transcript ready" else "Analysed", "green")
                "queued" -> Badge("In queue", "brand"); "transcribing" -> Badge("Transcribing", "brand"); "analysing" -> Badge("Analysing", "brand")
                "failed" -> Badge("Failed", "red"); "skipped" -> Badge("Skipped")
            }
        }
        if (!canStart) Notice(status.str("message").ifBlank { "AI is not set up." } + if (session?.can("settings.manage") == true) " Open Settings, Calls and AI." else " Ask an admin.")
        if (canStart && limitReached) Notice(status.str("message"))
        val startButtons: @Composable (String, Boolean) -> Unit = { label, force ->
            if (mayRun) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton(label, { start("analyse", force) }, variant = ButtonVariant.Primary, size = ButtonSize.Sm, icon = CrmIcons.Sparkles, loading = busy == "analyse", enabled = busy.isEmpty())
                CrmButton("Transcript only", { start("transcribe", force) }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.ScrollText, loading = busy == "transcribe", enabled = busy.isEmpty())
            } else Text("To analyse a call you need permission to use AI and to listen to recordings. Ask an admin.", style = CrmText.hint, color = Crm.colors.muted)
        }
        val js = job?.str("status")
        if (CallAiRules.working(js)) {
            Text(if (js == "queued" && job.has("next_attempt_at"))
                "The AI service had a problem${job.str("error").takeIf { it.isNotBlank() }?.let { ": $it" } ?: "."} It will be tried again by itself around ${Fmt.dateTime(job.str("next_attempt_at"))}. This updates by itself."
            else CallAiRules.WORKING_TEXT[js].orEmpty(), style = CrmText.body, color = Crm.colors.body)
        }
        if (job == null && canStart) {
            Text(if (status.str("mode") == "auto") "This call has not been analysed. New recordings are analysed automatically; you can also start this one now."
                else "This call has not been analysed. The recording is sent to the AI service only when someone starts it here.", style = CrmText.hint, color = Crm.colors.muted)
            startButtons("Analyse this call", false)
        }
        if (js == "failed") { ErrorNote("The AI could not finish this call. ${job.str("error")}"); if (canStart) startButtons("Try again", true) }
        if (js == "skipped") { Text("This call was not analysed automatically. ${job.str("error")}", style = CrmText.hint, color = Crm.colors.muted); if (canStart) startButtons("Analyse this call", true) }
        val a = if (js == "done") job.obj("analysis") else null
        val re = if (js == "done") job.obj("real_estate") else null
        if (js == "done" && job.str("step") == "transcript_only" && a == null) {
            Text("Only the transcript was made. There is no summary yet.", style = CrmText.hint, color = Crm.colors.muted)
            if (canStart && mayRun) CrmButton("Analyse this call", { start("analyse", true) }, variant = ButtonVariant.Primary, size = ButtonSize.Sm, icon = CrmIcons.Sparkles, loading = busy == "analyse")
        }
        if (problem.isNotEmpty()) ErrorNote(problem)

        if (a != null) {
            if (a.obj("call_quality").bool("too_short_or_unclear")) Notice("The call was short or unclear, so this summary may be incomplete.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Summary", style = CrmText.label, color = Crm.colors.ink)
                androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp))
                if (job.str("edited_by_name").isNotBlank()) Badge("Edited by ${job.str("edited_by_name")}", "brand") else Badge("AI-generated")
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                if (CallAiRules.mayEdit(session) && !editing) CrmButton("Edit summary", {
                    draft.clear()
                    listOf("summary", "budget", "location_preference", "unit_type", "purchase_timeline").forEach { draft[it] = a.str(it) }
                    editing = true
                }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
            }
            if (editing) CrmCard(padding = PaddingValues(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrmTextField(draft["summary"].orEmpty(), { draft["summary"] = it.take(600) }, label = "Summary", singleLine = false, minLines = 3)
                    CrmTextField(draft["budget"].orEmpty(), { draft["budget"] = it.take(120) }, label = "Budget", placeholder = "e.g. 85 Lakhs")
                    CrmTextField(draft["location_preference"].orEmpty(), { draft["location_preference"] = it.take(120) }, label = "Location")
                    CrmTextField(draft["unit_type"].orEmpty(), { draft["unit_type"] = it.take(120) }, label = "Configuration", placeholder = "e.g. 2 BHK")
                    CrmTextField(draft["purchase_timeline"].orEmpty(), { draft["purchase_timeline"] = it.take(120) }, label = "Buying timeline")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CrmButton("Cancel", { editing = false }, size = ButtonSize.Sm)
                        CrmButton("Save summary", {
                            doing("edit") {
                                api.patch("call-ai/recordings/$recordingId", JsonObject(draft.mapValues { JsonPrimitive(it.value) }))
                                editing = false
                                snackbar.showSnackbar("AI summary updated")
                            }
                        }, variant = ButtonVariant.Primary, size = ButtonSize.Sm, enabled = draft["summary"].orEmpty().trim().length >= 3, loading = busy == "edit")
                    }
                }
            } else Text(a.str("summary").ifBlank { "The AI did not write a summary for this call." }, style = CrmText.body, color = Crm.colors.ink)

            if (a.str("qualification").isNotBlank() || a.str("interest_level").isNotBlank() || re != null) CrmCard(padding = PaddingValues(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("AI suggests:", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.align(Alignment.CenterVertically))
                        CallAiRules.QUALIFICATIONS[a.str("qualification")]?.let { Badge(it, CallAiRules.QUALIFICATION_TONE[a.str("qualification")] ?: "neutral") }
                        CallAiRules.INTEREST[a.str("interest_level")]?.let { Badge(it) }
                        re?.str("customer_sentiment")?.takeIf { it.isNotBlank() }?.let { s ->
                            Badge("Sentiment: $s", when (s) { "Positive" -> "green"; "Negative" -> "red"; "Concerned" -> "amber"; else -> "neutral" })
                        }
                        if (re.has("conversion_probability")) Badge("Conversion: ${re.long("conversion_probability")}%", "brand")
                    }
                    a.str("qualification_reason").takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.body, color = Crm.colors.body) }
                    Text("AI-generated intelligence. Review before updating verified CRM lead fields.", style = CrmText.caption, color = Crm.colors.muted)
                    val applicable = listOf("budget", "location_preference", "unit_type", "purchase_timeline").any { a.str(it).isNotBlank() } || re?.str("lead_temperature")?.isNotBlank() == true
                    if (canAct && applicable) CrmButton("Update lead fields", {
                        doing("apply") {
                            val r = api.post("call-ai/recordings/$recordingId/apply-to-lead", jsonOf("only_empty" to false))
                            val fields = r.arr("updated_fields").mapNotNull { (it as? JsonPrimitive)?.content }
                            snackbar.showSnackbar(if (fields.isNotEmpty()) "Lead updated: ${fields.joinToString(", ")}" else "Lead already matches these details")
                        }
                    }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.Check, loading = busy == "apply")
                }
            }
            InfoRow("Requirement", a.str("requirement"))
            re?.str("property_type")?.takeIf { it.isNotBlank() }?.let { InfoRow("Property type", listOf(it, re.str("transaction_type").takeIf { t -> t.isNotBlank() }?.let { t -> "($t)" }.orEmpty()).joinToString(" ").trim()) }
            InfoRow("Project", a.str("project_discussed"))
            InfoRow("Budget", a.str("budget"))
            InfoRow("Location", a.str("location_preference"))
            InfoRow("Configuration", a.str("unit_type"))
            InfoRow("Carpet area", re?.str("carpet_area"))
            InfoRow("Possession", re?.str("possession_timeline"))
            InfoRow("Buying timeline", a.str("purchase_timeline"))
            InfoRow("Loan requirement", re?.str("loan_required"))
            InfoRow("Site visit", re?.str("site_visit_interest"))
            Bullets("Questions asked by customer", CallAiRules.list(re, "customer_questions"))
            re?.obj("agent_performance")?.let { ap ->
                CrmCard(padding = PaddingValues(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val sc = ap.long("score")
                        Text("Agent performance insights", style = CrmText.label, color = Crm.colors.ink)
                        Badge("Score: $sc/100 · Talk ratio: ${ap.long("talk_ratio_agent_percent")}% agent", if (sc >= 80) "green" else if (sc >= 60) "amber" else "red")
                        Text(listOf(ap.str("greeting_and_rapport"), ap.str("objection_handling"), ap.str("next_step_clarity")).filter { it.isNotBlank() }.joinToString(" · "), style = CrmText.hint, color = Crm.colors.body)
                        ap.str("coaching_note").takeIf { it.isNotBlank() }?.let { Text("Coaching tip: $it", style = CrmText.caption, color = Crm.colors.muted) }
                    }
                }
            }
            val objections = a.objs("objections")
            if (objections.isNotEmpty()) {
                Text("Objections", style = CrmText.label, color = Crm.colors.ink)
                objections.forEach { o ->
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) { Badge(CallAiRules.objectionLabel(o.str("type")), "amber"); if (o.str("detail").isNotBlank()) Text("  ${o.str("detail")}", style = CrmText.body, color = Crm.colors.ink) }
                        if (o.str("quote").isNotBlank()) Text("\"${o.str("quote")}\"", style = CrmText.hint, color = Crm.colors.muted)
                    }
                }
            }
            val fu = a.obj("follow_up")
            Bullets("Next actions", (CallAiRules.list(a, "next_steps") + listOfNotNull(fu.str("next_action").takeIf { it.isNotBlank() && it !in CallAiRules.list(a, "next_steps") })))
            if (fu != null && (fu.str("callback_text").isNotBlank() || fu.str("callback_at").isNotBlank() || fu.bool("site_visit_requested") || fu.bool("whatsapp_requested"))) {
                Bullets("What the customer asked for", listOfNotNull(
                    (fu.str("callback_text").ifBlank { fu.str("callback_at").replace("T", " at ") }).takeIf { it.isNotBlank() }?.let { "Call back: $it" },
                    if (fu.bool("site_visit_requested")) "Site visit" + fu.str("site_visit_when").takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty() else null,
                    if (fu.bool("whatsapp_requested")) "Details on WhatsApp" else null,
                ))
            }
            Bullets("Documents to send", CallAiRules.list(fu, "documents_to_send"))
            Bullets("Payment or booking questions", CallAiRules.list(fu, "payment_questions"))
            val tags = CallAiRules.list(a, "tags")
            if (tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { tags.forEach { Badge(it) } }
        }

        // Suggestions wait here until a person approves or dismisses each one.
        val suggestions = job.objs("suggestions")
        val open = suggestions.filter { it.str("status") == "suggested" }
        val decided = suggestions.filter { it.str("status") != "suggested" }
        if (open.isNotEmpty()) {
            Text("Suggested by AI, waiting for you", style = CrmText.label, color = Crm.colors.ink)
            open.forEach { s ->
                if (s.str("kind") == "task") TaskSuggestion(api, s, canAct) { m -> scope.launch { snackbar.showSnackbar(m) }; key++; onChanged() }
                else WhatsAppSuggestion(api, s, canAct, session?.can("whatsapp.send") == true) { m -> scope.launch { snackbar.showSnackbar(m) }; key++; onChanged() }
            }
        }
        decided.forEach { s ->
            Text((if (s.str("kind") == "task") "Follow-up \"${s.obj("payload").str("type")}\"" else "WhatsApp message") +
                (if (s.str("status") == "approved") (if (s.str("kind") == "task") " created" else " sent") else " dismissed") +
                s.str("decided_by_name").takeIf { it.isNotBlank() }?.let { " by $it" }.orEmpty() +
                s.str("decided_at").takeIf { it.isNotBlank() }?.let { ", ${Fmt.dateTime(it)}" }.orEmpty(), style = CrmText.caption, color = Crm.colors.muted)
        }

        // Transcript: only for people who may listen to the recording.
        if (job.bool("has_transcript")) {
            val t = job.obj("transcript")
            if (!canListen || t == null) Text("A transcript exists. Ask an admin for permission to listen to recordings to read it.", style = CrmText.hint, color = Crm.colors.muted)
            else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    CrmButton(if (showTranscript) "Hide transcript" else "Show transcript", { showTranscript = !showTranscript }, size = ButtonSize.Sm, icon = CrmIcons.ScrollText)
                    if (showTranscript && t.str("english").isNotBlank()) CrmButton(if (english) "Show as spoken" else "Show in English", { english = !english }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
                    if (showTranscript) Text("Spoken in: ${CallAiRules.LANGUAGE_NAMES[t.str("language")] ?: t.str("language")}", style = CrmText.caption, color = Crm.colors.muted, modifier = Modifier.align(Alignment.CenterVertically))
                }
                if (showTranscript) CrmCard(padding = PaddingValues(12.dp)) {
                    if (english) Text(t.str("english"), style = CrmText.body, color = Crm.colors.ink)
                    else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val lines = CallAiRules.lines(t)
                        if (lines.isEmpty()) Text("The transcript is empty. Nobody may have spoken on this recording.", style = CrmText.hint, color = Crm.colors.muted)
                        lines.forEach { l ->
                            Row {
                                Text(CallRules.clock(l.start), style = CrmText.label, color = Crm.colors.brandInk,
                                    modifier = Modifier.heightIn(min = 40.dp).clickable(role = Role.Button, onClickLabel = "Play from here") { onSeek(l.start) }.padding(end = 8.dp, top = 2.dp))
                                Text("${l.speaker}: ${l.text}", style = CrmText.body, color = if (l.speaker == "Agent") Crm.colors.brandInk else Crm.colors.ink, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        if (js == "done") {
            Text(
                (if (job.bool("simulated")) "Sample result, not from a real AI service" else "Made by AI") +
                    job.str("completed_at").takeIf { it.isNotBlank() }?.let { ", ${Fmt.dateTime(it)}" }.orEmpty() +
                    job.str("requested_by_name").takeIf { it.isNotBlank() }?.let { ", started by $it" }.orEmpty() + ". AI can make mistakes: check against the recording.",
                style = CrmText.caption, color = Crm.colors.muted,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canStart && mayRun && a != null) {
                    if (confirmAgain) CrmButton("Yes, analyse again", { confirmAgain = false; start("analyse", true) }, variant = ButtonVariant.Primary, size = ButtonSize.Sm)
                    else CrmButton("Analyse again", { confirmAgain = true }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
                }
                if (session?.can("calls.delete") == true && del != null) CrmButton("Delete AI results", {
                    del.simple("call-delete/ai/$recordingId", "Delete the AI summary and transcript?",
                        "The AI summary, the transcript and any suggested follow-ups of this call go to the Trash for 30 days. The recording itself stays.", "AI results deleted.")
                }, variant = ButtonVariant.Danger, size = ButtonSize.Sm, icon = CrmIcons.Trash2)
            }
            if (confirmAgain) Text("It uses AI minutes again and replaces the current summary.", style = CrmText.caption, color = Crm.colors.muted)
        }
    }
}

@Composable
private fun Bullets(title: String, items: List<String>) {
    if (items.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = CrmText.label, color = Crm.colors.ink)
        items.forEach { Text("•  $it", style = CrmText.body, color = Crm.colors.body) }
    }
}

/** A follow-up the AI suggests (web TaskSuggestion). Nothing is created until a person presses Create follow-up. */
@Composable
private fun TaskSuggestion(api: CallsAdminApi, s: JsonObject, canAct: Boolean, onDone: (String) -> Unit) {
    val p = s.obj("payload")
    var type by remember(s) { mutableStateOf(p.str("type").ifBlank { "Call back" }) }
    var due by remember(s) { mutableStateOf(CrmTime.parse(p.str("due_at"))) }
    var notes by remember(s) { mutableStateOf(p.str("notes")) }
    var busy by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val act: (String) -> Unit = { what ->
        scope.launch {
            busy = what; error = ""
            try {
                if (what == "approve") api.post("call-ai/suggestions/${s.long("id")}/approve", jsonOf("type" to type, "due_at" to due?.toString(), "notes" to notes.trim()))
                else api.post("call-ai/suggestions/${s.long("id")}/dismiss")
                onDone(if (what == "approve") "Follow-up created" else "Suggestion dismissed")
            } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.plain } finally { busy = "" }
        }
    }
    CrmCard(padding = PaddingValues(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Suggested follow-up", style = CrmText.label, color = Crm.colors.ink)
            if (canAct) {
                SelectBox("Follow-up type", type, (CallAiRules.TASK_TYPES + type).distinct().map { it to it }, { type = it })
                CrmButton(due?.let { "Due ${Fmt.dateTime(CrmTime.toDb(it))}" } ?: "Choose date and time", { picking = true }, size = ButtonSize.Sm, icon = CrmIcons.CalendarPlus)
                CrmTextField(notes, { notes = it.take(500) }, label = "Notes", singleLine = false, minLines = 2)
                if (due == null) Text("The call did not give a clear time. Choose a date and time to create this follow-up.", style = CrmText.caption, color = Crm.colors.muted)
            } else {
                Text("$type${due?.let { " · ${Fmt.dateTime(CrmTime.toDb(it))}" }.orEmpty()}${if (notes.isNotBlank()) " · $notes" else ""}", style = CrmText.body, color = Crm.colors.body)
                Text("You can view this lead but not change it.", style = CrmText.caption, color = Crm.colors.muted)
            }
            if (error.isNotEmpty()) ErrorNote(error)
            if (canAct) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Create follow-up", { act("approve") }, variant = ButtonVariant.Primary, size = ButtonSize.Sm, icon = CrmIcons.Check,
                    enabled = due != null && type.trim().length >= 2 && busy.isEmpty(), loading = busy == "approve")
                CrmButton("Dismiss", { act("dismiss") }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.X, enabled = busy.isEmpty(), loading = busy == "dismiss")
            }
        }
    }
    if (picking) DateTimePicker({ due = it; picking = false }, { picking = false })
}

/** A WhatsApp message the AI drafted (web WhatsAppSuggestion). It is only sent after a person reads it and confirms. */
@Composable
private fun WhatsAppSuggestion(api: CallsAdminApi, s: JsonObject, canAct: Boolean, maySend: Boolean, onDone: (String) -> Unit) {
    val p = s.obj("payload")
    var body by remember(s) { mutableStateOf(p.str("body")) }
    var confirming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val act: (String) -> Unit = { what ->
        scope.launch {
            busy = what; error = ""
            try {
                if (what == "approve") {
                    val sample = api.post("call-ai/suggestions/${s.long("id")}/approve", jsonOf("body" to body.trim())).bool("simulated")
                    onDone(if (sample) "Saved as a sample only. WhatsApp is not connected, so nothing was sent." else "Sent on WhatsApp")
                } else { api.post("call-ai/suggestions/${s.long("id")}/dismiss"); onDone("Suggestion dismissed") }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.plain; confirming = false } finally { busy = "" }
        }
    }
    CrmCard(padding = PaddingValues(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Suggested WhatsApp message" + p.str("language").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(), style = CrmText.label, color = Crm.colors.ink)
            Text("Written by AI from the call. Read it and change it if needed. Nothing is sent until you confirm.", style = CrmText.caption, color = Crm.colors.muted)
            CrmTextField(body, { body = it.take(4096) }, label = "WhatsApp message", singleLine = false, minLines = 3, enabled = canAct && maySend && !confirming)
            if (error.isNotEmpty()) { ErrorNote(error); Text("The message was not sent. Open the WhatsApp chat to see what can be sent to this customer.", style = CrmText.caption, color = Crm.colors.muted) }
            when {
                !canAct -> Text("You can view this lead but not change it.", style = CrmText.caption, color = Crm.colors.muted)
                !maySend -> Text("You do not have permission to send WhatsApp messages. Ask an admin, or dismiss this suggestion.", style = CrmText.caption, color = Crm.colors.muted)
                confirming -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Send this message to the customer on WhatsApp now?", style = CrmText.body, color = Crm.colors.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CrmButton("Yes, send now", { act("approve") }, variant = ButtonVariant.WhatsApp, size = ButtonSize.Sm, icon = CrmIcons.MessageCircle, loading = busy == "approve", enabled = busy.isEmpty())
                        CrmButton("Go back", { confirming = false }, size = ButtonSize.Sm, enabled = busy.isEmpty())
                    }
                }
            }
            if (canAct && !confirming) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (maySend) CrmButton("Approve and send", { error = ""; confirming = true }, variant = ButtonVariant.Primary, size = ButtonSize.Sm, icon = CrmIcons.Check, enabled = body.isNotBlank() && busy.isEmpty())
                CrmButton("Dismiss", { act("dismiss") }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.X, enabled = busy.isEmpty(), loading = busy == "dismiss")
            }
        }
    }
}
