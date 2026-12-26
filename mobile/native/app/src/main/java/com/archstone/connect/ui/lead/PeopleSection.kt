@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.lead

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.admin.calls.int
import com.archstone.connect.ui.admin.calls.obj
import com.archstone.connect.ui.admin.calls.str
import com.archstone.connect.ui.admin.calls.callIcon
import com.archstone.connect.ui.callsdash.CallRules
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.ButtonHint
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.InfoRow
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.StageChip
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonObject
import java.time.Instant

/** What the admin is doing with the people on a lead (one sheet at a time). */
sealed interface PeopleSheet {
    data class Person(val userId: Long) : PeopleSheet
    data class Project(val userId: Long) : PeopleSheet
    data class Work(val userId: Long) : PeopleSheet
    data class Close(val userId: Long) : PeopleSheet
    data class Remove(val userId: Long) : PeopleSheet
    data object Add : PeopleSheet
    data object Share : PeopleSheet
    data object Stop : PeopleSheet
    data object UndoStop : PeopleSheet
}

/** A call opened from the combined timeline; [play] starts its recording at once. */
data class OpenedCall(val call: JsonObject, val play: Boolean)

/**
 * The People tab of a shared lead: choose Everyone or one person, their card(s), then one timeline of everything that
 * was done, newest first, with names and playable recordings. An admin can change things ([onSheet]); a manager sees
 * only the people under them, read only, and not a word about anyone else.
 */
internal fun LazyListScope.peopleTab(ui: PeopleUi, admin: Boolean, now: Instant, people: PeopleController, onSheet: (PeopleSheet) -> Unit, onCall: (OpenedCall) -> Unit) {
    val page = ui.page
    if (page == null) {
        item("p-wait") { if (ui.error != null) ErrorNote(ui.error, onRetry = people::reload) else InlineLoader("Loading the people on this lead") }
        return
    }
    // A manager's cards are their own people, so nothing here is called "everyone" for them, and one person needs no choice.
    if (admin || page.people.size + page.earlier.size > 1) item("p-chips") { PersonChips(page, ui.person, if (admin) "Everyone" else "My team", people::choose) }
    if (admin && page.lead.stopped) item("p-stopped") {
        InfoNote("Everyone is stopped on this lead. Nobody can call or message this customer.", CrmIcons.Ban, actionLabel = "Undo", onAction = { onSheet(PeopleSheet.UndoStop) })
    }
    val shown = if (ui.person == null) page.people else page.people.filter { it.userId == ui.person }
    shown.forEach { p ->
        item("p-card-${p.userId}") {
            PersonCardView(
                p, SharedRules.toneOf(page.people, p.userId), now, detailed = ui.person != null,
                onOpen = if (ui.person == null) ({ people.choose(p.userId) }) else null,
                onManage = if (admin && page.canEdit) ({ onSheet(PeopleSheet.Person(p.userId)) }) else null,
            )
        }
    }
    if (ui.person == null) {
        if (admin && page.canEdit) item("p-actions") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val room = page.sharingOn && !page.lead.stopped && page.people.count { it.active } < page.maxPeople
                if (room) CrmButton("Add a person", { onSheet(PeopleSheet.Add) }, Modifier.weight(1f), ButtonVariant.Soft, icon = CrmIcons.UserPlus)
                if (!page.lead.stopped) CrmButton("Stop everyone", { onSheet(PeopleSheet.Stop) }, Modifier.weight(1f), ButtonVariant.Danger, icon = CrmIcons.Ban)
            }
        }
        if (admin) page.safety?.let { s -> item("p-safety") { SafetyCard(s, now) } }
        if (page.earlier.isNotEmpty()) item("p-earlier") { EarlierCard(page.earlier, now, people::choose) }
    }
    val entries = ui.timeline
    item("p-title") {
        val name = ui.chosen?.name ?: page.earlier.firstOrNull { it.userId == ui.person }?.name
        Text(if (ui.person == null) (if (admin) "What everyone did" else "What was done") else "What ${name ?: "this person"} did", style = CrmText.cardTitle, color = Crm.colors.ink, modifier = Modifier.padding(top = 6.dp))
    }
    ui.timelineError?.let { e -> item("p-error") { ErrorNote("Part of the history could not be loaded. $e", onRetry = { people.loadTimeline(quiet = false) }) } }
    if (ui.timelineLoading) { item("p-loading") { InlineLoader("Loading the history") }; return }
    if (entries.isEmpty() && ui.timelineError == null) item("p-none") {
        EmptyState(CrmIcons.History, "Nothing yet", if (ui.person == null) "Calls, notes, visits and stage changes will show here." else "This person has not worked the lead yet.")
    }
    var day = ""
    entries.forEach { e ->
        val heading = TimelineRules.dayHeading(CrmTime.toDb(e.at), now)
        if (heading != day) {
            day = heading
            item("p-day-$heading") { Text(heading, style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.padding(top = 6.dp)) }
        }
        item("p-" + e.key) {
            if (e.call != null) CallEntry(e.call, ui.can, page.people, onCall) else e.work?.let { WorkEntry(it, now) }
        }
    }
    if (ui.workMore || ui.callsMore) item("p-older") {
        CrmButton("Show older", people::loadOlder, Modifier.fillMaxWidth(), ButtonVariant.Soft, loading = ui.olderLoading)
    }
}

@Composable
private fun PersonChips(page: PeoplePage, person: Long?, all: String, onPick: (Long?) -> Unit) {
    ChipRow(contentPadding = PaddingValues(0.dp)) {
        CrmChip(all, person == null, { onPick(null) }, icon = CrmIcons.Users)
        page.people.forEach { p -> CrmChip(p.name, person == p.userId, { onPick(if (person == p.userId) null else p.userId) }) }
        // Someone who left the lead is chosen from the Earlier card; their chip shows only while they are chosen.
        page.earlier.firstOrNull { it.userId == person }?.let { e -> CrmChip(e.name, true, { onPick(null) }) }
    }
}

/** One person: project, stage and heat, their figures, then what comes next. */
@Composable
internal fun PersonCardView(p: PersonCard, tone: Tone, now: Instant, detailed: Boolean, onOpen: (() -> Unit)?, onManage: (() -> Unit)?) {
    val c = Crm.colors
    CrmCard(onClick = onOpen, padding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(p.name, tone, 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    // A long name keeps its whole line; the mark then goes under it.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, style = CrmText.cardTitle, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (p.main) Pill("Main", Tone.Brand, icon = CrmIcons.Star)
                    }
                    Text(listOf(p.project?.name ?: "No project", SharedRules.roleName(p.role)).filter { it.isNotBlank() }.joinToString(" · "),
                        style = CrmText.hint, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (onManage != null) IconAction(CrmIcons.Ellipsis, "Change ${p.name}", onManage)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                StageChip(p.stage)
                TemperatureChip(p.temperature, score = p.score)
                SharedRules.closedText(p)?.let { Pill(it, Tone.Danger, icon = CrmIcons.Ban) }
            }
            // Four across; two by two with large text, so "Recordings" is never cut short.
            FlowRow(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.15f) 2 else 4) {
                Figure(Modifier.weight(1f), p.calls.toString(), if (p.calls == 1) "Call" else "Calls")
                Figure(Modifier.weight(1f), SharedRules.talk(p.talkSeconds), "Talk time")
                Figure(Modifier.weight(1f), p.recordings.toString(), if (p.recordings == 1) "Recording" else "Recordings")
                Figure(Modifier.weight(1f), p.visits.toString(), if (p.visits == 1) "Visit" else "Visits")
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Fact(CrmIcons.Phone, SharedRules.lastCallLine(p, now))
                if (p.active) Fact(CrmIcons.AlarmClock, SharedRules.followUpLine(p, now), late = SharedRules.followUpLate(p, now))
                CrmTime.parse(p.nextVisitAt)?.let { Fact(CrmIcons.CalendarCheck, "Next visit: ${CrmTime.friendly(p.nextVisitAt, Domain.IST)}") }
            }
            if (detailed) Column {
                Hairline()
                InfoRow("Last result", p.lastResult)
                InfoRow("Lost reason", p.lostReason)
                InfoRow("Tags", p.labels.joinToString(", "))
                InfoRow("First response", p.firstResponseMinutes?.let(SharedRules::minutes))
                InfoRow("On this lead since", CrmTime.friendly(p.addedAt, Domain.IST))
                if (!p.active) InfoRow("Closed", CrmTime.friendly(p.closedAt, Domain.IST))
                CrmTime.parse(p.heldUntil)?.takeIf { it.isAfter(now) }?.let { InfoRow("Queue waits until", CrmTime.friendly(p.heldUntil, Domain.IST)) }
            }
            Noted(p)
        }
    }
}

/** What they wrote down about the customer, closed until it is wanted. Nothing at all when they noted nothing. */
@Composable
private fun Noted(p: PersonCard) {
    val rows = SharedRules.notedRows(p.details)
    if (rows.isEmpty()) return
    var open by rememberSaveable(p.userId) { mutableStateOf(false) }
    val c = Crm.colors
    Column {
        Hairline()
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = if (open) "Close" else "Open", role = Role.Button) { open = !open },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("What they noted", style = CrmText.rowTitle, color = c.brandInk, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = c.muted)
        }
        if (open) rows.forEach { (label, value) -> InfoRow(label, value) }
    }
}

@Composable
private fun Figure(modifier: Modifier, value: String, label: String) {
    Column(modifier.semantics(mergeDescendants = true) { contentDescription = "$label: $value" }) {
        Text(value, style = CrmText.cardTitle.copy(fontFeatureSettings = "tnum"), color = Crm.colors.ink, maxLines = 1)
        Text(label, style = CrmText.caption, color = Crm.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Fact(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, late: Boolean = false) {
    val ink = if (late) Crm.colors.dangerInk else Crm.colors.body
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(15.dp), tint = if (late) ink else Crm.colors.muted)
        Spacer(Modifier.width(8.dp))
        Text(text, style = CrmText.hint, color = ink)
    }
}

/** What the silent limits are doing right now. Admins only. */
@Composable
private fun SafetyCard(s: SharedSafety, now: Instant) {
    SectionCard("Customer safety", icon = CrmIcons.ShieldCheck, iconTone = Tone.Slate) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SharedRules.safetyLines(s, now).forEach { Text(it, style = CrmText.body, color = Crm.colors.body) }
        }
    }
}

@Composable
private fun EarlierCard(list: List<EarlierPerson>, now: Instant, onPick: (Long) -> Unit) {
    SectionCard("Earlier", icon = CrmIcons.History, iconTone = Tone.Slate, hint = "Worked this lead before") {
        list.forEachIndexed { i, e ->
            if (i > 0) Hairline()
            ListRow(
                e.name, subtitle = listOfNotNull(
                    "${e.calls} ${if (e.calls == 1) "call" else "calls"}", if (e.talkSeconds > 0) "${SharedRules.talk(e.talkSeconds)} talk time" else null,
                    CrmTime.parse(e.lastAt)?.let { "last here ${Domain.ago(it, now, Domain.IST)}" },
                ).joinToString(" · "),
                leading = { Avatar(e.name, Tone.Slate, 36.dp) }, chevron = true, onClick = { onPick(e.userId) },
            )
        }
    }
}

@Composable
private fun WorkEntry(r: WorkRow, now: Instant) {
    val c = Crm.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        IconChip(timelineIcon(r.type), t = timelineTone(r.type), size = ChipSize.Sm)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(r.title, style = CrmText.rowTitle, color = c.ink)
            if (!r.body.isNullOrBlank()) Text(r.body, style = CrmText.body, color = c.body)
            Text(listOfNotNull(SharedRules.byLine(r), Domain.ago(CrmTime.parse(r.createdAt), now, Domain.IST), CrmTime.friendly(r.createdAt, Domain.IST).ifBlank { null }).joinToString(" · "),
                style = CrmText.caption, color = c.muted)
        }
    }
}

/** A phone call in the timeline: who called, how long, and Play when its recording may be heard. Tap for the details. */
@Composable
private fun CallEntry(call: JsonObject, can: JsonObject?, people: List<PersonCard>, onCall: (OpenedCall) -> Unit) {
    val c = Crm.colors
    val missed = call.str("status") in setOf("missed", "rejected")
    val seconds = call.int("duration_seconds")
    val who = call.obj("employee").str("name")
    val playable = SharedRules.canPlay(call.obj("recording"), can)
    CrmCard(onClick = { onCall(OpenedCall(call, false)) }, padding = PaddingValues(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            IconChip(callIcon(if (missed) call.str("status") else call.str("direction")), t = if (missed) Tone.Danger else SharedRules.toneOf(people, call.obj("employee")?.let { e -> e.str("id").toLongOrNull() }), size = ChipSize.Sm)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(CallRules.callLabel(call.str("type"), call.str("status")) + if (seconds > 0) " · ${CallRules.clock(seconds)}" else "", style = CrmText.rowTitle, color = c.ink)
                Text(listOf(if (who.isNotBlank()) "by $who" else "", CrmTime.friendly(call.str("started_at"), Domain.IST)).filter { it.isNotBlank() }.joinToString(" · "), style = CrmText.caption, color = c.muted)
                call.str("note").takeIf { it.isNotBlank() }?.let { Text("Note: $it", style = CrmText.hint, color = c.body, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            if (playable) IconAction(CrmIcons.Play, "Play $who's recording", { onCall(OpenedCall(call, true)) }, t = Tone.Brand)
        }
    }
}

// ---------- Sheets ----------

/** The admin's sheets over the People tab, and the first share of a lead with one owner. */
@Composable
internal fun PeopleSheets(sheet: PeopleSheet?, ui: PeopleUi, people: PeopleController, ownerId: Long?, projects: List<ProjectPick>?, onProjects: () -> Unit, onSheet: (PeopleSheet?) -> Unit) {
    val close = { onSheet(null) }
    fun card(id: Long) = ui.page?.people?.firstOrNull { it.userId == id }
    when (sheet) {
        null -> Unit
        is PeopleSheet.Person -> card(sheet.userId)?.let { p -> PersonActionsSheet(p, ui, people, close, onSheet) } ?: LaunchedEffect(sheet) { close() }
        is PeopleSheet.Project -> card(sheet.userId)?.let { p ->
            LoadOnce(p.userId, onProjects)
            ProjectSheet(p, projects, ui.busy, close) { people.setProject(p, it, close) }
        } ?: LaunchedEffect(sheet) { close() }
        is PeopleSheet.Work -> card(sheet.userId)?.let { p ->
            WorkSheet(p, ui.page?.let { SharedRules.workOwners(it, p.userId) }.orEmpty(), ui.busy, close) { from -> people.giveWork(p, from, close) }
        } ?: LaunchedEffect(sheet) { close() }
        is PeopleSheet.Close -> card(sheet.userId)?.let { p ->
            ConfirmDialog("Close ${p.name}'s part?", "${p.name} can no longer work this lead and sees \"Do not contact\". Their work is kept, and nobody else is stopped." +
                if (p.main) " ${p.name} is the main person, so choose a new one after this." else "",
                "Close part", onConfirm = { people.setOpen(p, false) {}; close() }, onDismiss = close, danger = true)
        } ?: LaunchedEffect(sheet) { close() }
        is PeopleSheet.Remove -> card(sheet.userId)?.let { p ->
            ConfirmDialog("Remove ${p.name}?", "The lead leaves ${p.name}'s lists. Their calls, notes and visits stay here for you." +
                if (p.main) " The person who has been on the lead longest becomes the main person." else "",
                "Remove", onConfirm = { people.remove(p) {}; close() }, onDismiss = close, danger = true)
        } ?: LaunchedEffect(sheet) { close() }
        PeopleSheet.Stop -> StopSheet(ui.busy, close) { reason -> people.stopEveryone(true, reason, close) }
        PeopleSheet.UndoStop -> ConfirmDialog("Let people contact this customer again?", "Everyone you stopped together can work the lead again. Parts that were closed for another reason stay closed.",
            "Undo stop", onConfirm = { people.stopEveryone(false, "") {}; close() }, onDismiss = close)
        PeopleSheet.Add, PeopleSheet.Share -> {
            val adding = sheet == PeopleSheet.Add
            LoadOnce(sheet) { onProjects(); people.loadOptions() }
            ShareSheet(
                title = if (adding) "Add people" else "Share with several people",
                subtitle = null, leads = 1, adding = adding,
                free = if (adding) (ui.page?.let { p -> p.maxPeople - p.people.count { it.active } } ?: 1).coerceAtLeast(0) else ui.options?.maxPeople ?: 5,
                options = ui.options, error = ui.optionsError, onRetry = people::loadOptions,
                ownerId = ownerId, projects = projects.orEmpty(), busy = ui.busy, onDismiss = close,
            ) { onDuty, picks, main -> if (adding) people.add(picks, close) else people.share(onDuty, picks, main, close) }
        }
    }
}

@Composable
private fun PersonActionsSheet(p: PersonCard, ui: PeopleUi, people: PeopleController, close: () -> Unit, onSheet: (PeopleSheet?) -> Unit) {
    CrmBottomSheet(close, title = p.name, subtitle = listOfNotNull(p.project?.name, if (p.main) "Main person" else null, SharedRules.closedText(p)).joinToString(" · ").ifBlank { null }, icon = CrmIcons.UserCog) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            ListRow("Change project", subtitle = "Their script, cost sheet and visits use it", icon = CrmIcons.Building2, iconTone = Tone.Gold, chevron = true, onClick = { onSheet(PeopleSheet.Project(p.userId)) })
            if (!p.main) {
                Hairline()
                ListRow("Make main person", subtitle = "They answer the WhatsApp chat", icon = CrmIcons.Star, iconTone = Tone.Brand, onClick = { people.makeMain(p, close) })
            }
            if (p.active && ui.page?.let { SharedRules.workOwners(it, p.userId).isNotEmpty() } == true) {
                Hairline()
                ListRow("Give open work", subtitle = "Visits and follow-ups of someone else", icon = CrmIcons.ArrowRightLeft, iconTone = Tone.Violet, chevron = true, onClick = { onSheet(PeopleSheet.Work(p.userId)) })
            }
            Hairline()
            if (p.active) ListRow("Close their part", subtitle = "Only this person stops", icon = CrmIcons.Ban, iconTone = Tone.Danger, chevron = true, onClick = { onSheet(PeopleSheet.Close(p.userId)) })
            else ListRow("Open their part again", subtitle = "They can call this customer again", icon = CrmIcons.RotateCw, iconTone = Tone.Ok, onClick = { people.setOpen(p, true, close) })
            if (ui.page?.people.orEmpty().any { it.active && it.userId != p.userId }) {
                Hairline()
                ListRow("Remove from this lead", subtitle = "Their work stays for you to see", icon = CrmIcons.UserRoundX, iconTone = Tone.Danger, chevron = true, onClick = { onSheet(PeopleSheet.Remove(p.userId)) })
            }
        }
    }
}

@Composable
private fun ProjectSheet(p: PersonCard, projects: List<ProjectPick>?, busy: Boolean, onDismiss: () -> Unit, onSave: (ProjectPick) -> Unit) {
    var chosen by remember { mutableStateOf(p.project) }
    FormSheet("${p.name}'s project", onDismiss, subtitle = "Work already done keeps its own project", icon = CrmIcons.Building2, iconTone = Tone.Gold) {
        SelectField("Project", chosen, projects.orEmpty(), { it.name }, { chosen = it }, loading = projects == null)
        SheetActions("Save", { chosen?.let(onSave) }, secondary = "Cancel", onSecondary = onDismiss, enabled = chosen != null && chosen?.id != p.project?.id, loading = busy)
    }
}

/** The visits and follow-ups of someone who left, or whose part is closed, go to a person who is working the lead. */
@Composable
private fun WorkSheet(p: PersonCard, owners: List<SharedRules.WorkOwner>, busy: Boolean, onDismiss: () -> Unit, onSave: (SharedRules.WorkOwner) -> Unit) {
    var chosen by remember { mutableStateOf(owners.firstOrNull()) }
    FormSheet("Give open work to ${p.name}", onDismiss, icon = CrmIcons.ArrowRightLeft, iconTone = Tone.Violet) {
        SelectField("Whose work", chosen, owners, { it.name }, { chosen = it })
        Text("Their open site visits and follow-ups on this lead move, and leave their own list. Neither person sees a name.", style = CrmText.hint, color = Crm.colors.muted)
        SheetActions("Give work", { chosen?.let(onSave) }, secondary = "Cancel", onSecondary = onDismiss, enabled = chosen != null, loading = busy)
    }
}

@Composable
private fun StopSheet(busy: Boolean, onDismiss: () -> Unit, onStop: (String) -> Unit) {
    var reason by rememberSaveable { mutableStateOf("") }
    FormSheet("Stop everyone?", onDismiss, icon = CrmIcons.Ban, iconTone = Tone.Danger) {
        Text("Nobody can call or message this customer until you undo it. Use this when the customer asked your company to stop.", style = CrmText.body, color = Crm.colors.body)
        CrmTextField(reason, { reason = it.take(300) }, label = "Reason (optional)", placeholder = "e.g. Asked us to stop", singleLine = false, minLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmButton("Cancel", onDismiss, Modifier.weight(1f), size = ButtonSize.Lg)
            CrmButton("Stop everyone", { onStop(reason) }, Modifier.weight(1.4f), ButtonVariant.Danger, ButtonSize.Lg, loading = busy, haptic = true)
        }
    }
}

/** On a shared lead every stage, tag, heat and follow-up belongs to one person, so the admin says whose first. */
@Composable
internal fun WhosePartSheet(title: String, ui: PeopleUi, office: Boolean, openOnly: Boolean, onRetry: () -> Unit, onDismiss: () -> Unit, onPick: (Long?) -> Unit) {
    CrmBottomSheet(onDismiss, title = title, subtitle = "This changes only that person's work", icon = CrmIcons.Users) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            val page = ui.page
            when {
                page == null && ui.error != null -> ErrorNote(ui.error, onRetry = onRetry)
                page == null -> InlineLoader("Loading the people on this lead")
                else -> {
                    val list = page.people.filter { it.active || !openOnly }
                    list.forEachIndexed { i, p ->
                        if (i > 0) Hairline()
                        ListRow(p.name, subtitle = listOfNotNull(p.project?.name, p.stage, SharedRules.closedText(p)).joinToString(" · "),
                            leading = { Avatar(p.name, SharedRules.toneOf(page.people, p.userId), 36.dp) }, chevron = true, onClick = { onPick(p.userId) })
                    }
                    if (list.isEmpty() && !office) Text("Nobody on this lead is active. Open someone's part again first.", style = CrmText.body, color = Crm.colors.muted)
                    if (office) {
                        if (list.isNotEmpty()) Hairline()
                        ListRow("Only the office", subtitle = "Callers do not see it", icon = CrmIcons.Lock, iconTone = Tone.Slate, chevron = true, onClick = { onPick(null) })
                    }
                }
            }
        }
    }
}

/**
 * Share one or many leads: all callers on duty, or people the admin chooses, each with a project and one main person.
 * Used by the lead page and by the bulk bar of the leads list.
 */
@Composable
fun ShareSheet(
    title: String,
    subtitle: String?,
    leads: Int,
    /** Adding to a lead that is already shared: one person is enough, and there is no "all on duty". */
    adding: Boolean,
    free: Int,
    options: PeopleOptions?,
    error: String?,
    onRetry: () -> Unit,
    /** The person who has the lead now: chosen from the start, and the main person. Null from the leads list, where each lead has its own. */
    ownerId: Long?,
    projects: List<ProjectPick>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onShare: (onDuty: Boolean, picks: Map<Long, Long?>, main: Long?) -> Unit,
) {
    var onDuty by rememberSaveable { mutableStateOf(false) }
    var q by rememberSaveable { mutableStateOf("") }
    var picks by remember { mutableStateOf<Map<Long, Long?>>(emptyMap()) }
    var main by remember { mutableStateOf<Long?>(null) }
    var started by remember { mutableStateOf(false) }
    val list = options?.people.orEmpty().filter { !(adding && it.onLead) }
    LaunchedEffect(options) {
        if (options == null || started) return@LaunchedEffect
        started = true
        if (!adding && ownerId != null && options.people.any { it.id == ownerId }) { picks = mapOf(ownerId to null); main = ownerId }
    }
    val c = Crm.colors
    CrmBottomSheet(onDismiss, title = title, subtitle = subtitle, icon = CrmIcons.Users) {
        if (options == null) { if (error != null) ErrorNote(error, onRetry = onRetry) else InlineLoader("Loading people"); return@CrmBottomSheet }
        if (!adding) Segmented(listOf(SegmentOption(false, "Choose people"), SegmentOption(true, "All on duty")), onDuty, { onDuty = it })
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (onDuty) {
                Text(when {
                    options.onDutyCount == 0 -> "No caller is on duty now."
                    options.onDutyCount > options.maxPeople -> "${options.onDutyCount} telecallers are on duty. The ${options.maxPeople} who have waited longest get ${if (leads == 1) "this lead" else "these leads"}."
                    else -> "${options.onDutyCount} ${if (options.onDutyCount == 1) "telecaller is" else "telecallers are"} on duty now."
                }, style = CrmText.body, color = c.ink)
            } else {
                if (list.size > 6) SearchField(q, { q = it }, "Search people")
                // The people already chosen stay on top, so a search never hides them.
                val shown = SharedRules.search(list, q).let { found -> list.filter { it.id in picks } + found.filter { it.id !in picks } }
                shown.forEach { p ->
                    val on = p.id in picks
                    CheckRow(p.name, on, { yes ->
                        picks = if (yes) picks + (p.id to null) else picks - p.id
                        if (!yes && main == p.id) main = null
                    }, line = listOf(SharedRules.roleName(p.role), if (p.onDuty) "on duty" else "off duty", "${p.openLeads} open leads").joinToString(" · "))
                    if (on) Column(Modifier.padding(start = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val own = projects.firstOrNull { it.id == p.defaultProjectId } ?: p.projects.firstOrNull { it.id == p.defaultProjectId }
                        // The person's own projects first, then the rest.
                        val choices = (p.projects + projects).distinctBy { it.id }
                        SelectField("Project for ${p.name}", choices.firstOrNull { it.id == picks[p.id] }, choices, { it.name },
                            { chosen -> picks = picks + (p.id to chosen?.id) }, noneLabel = if ((adding || ownerId != null) && own != null) "Automatic: ${own.name}" else "Automatic")
                        if (!adding) CrmChip("Main person", main == p.id, { main = if (main == p.id) null else p.id }, icon = CrmIcons.Star)
                    }
                }
                if (shown.isEmpty()) Text(if (list.isEmpty()) "Nobody else can be added right now." else "Nobody matches this search.", style = CrmText.hint, color = c.muted)
            }
        }
        Text(listOfNotNull(
            "Callers will not see each other.",
            if (!adding && !onDuty) "The main person answers the WhatsApp chat." else null,
            if (!adding && ownerId == null) "Whoever has a lead now stays on it only if you choose them." else null,
            if (!adding && ownerId != null && (onDuty || ownerId !in picks)) "The person who has this lead now is taken off unless they are chosen." else null,
        ).joinToString(" "), style = CrmText.hint, color = c.muted)
        val problem = if (onDuty) (if (options.onDutyCount == 0) "No caller is on duty now." else null) else SharedRules.pickProblem(picks.size, adding, free)
        SheetActions(if (adding) "Add" else "Share", { onShare(onDuty, picks, main) }, secondary = "Cancel", onSecondary = onDismiss, enabled = problem == null, loading = busy)
        ButtonHint(problem ?: if (onDuty) null else "${picks.size} of $free chosen")
    }
}
