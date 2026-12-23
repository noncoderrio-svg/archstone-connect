package com.archstone.connect.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import com.archstone.connect.ui.design.reducedMotion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.DashboardTask
import com.archstone.connect.data.DashboardVisit
import com.archstone.connect.data.Domain
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.QueueLead
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.Motion
import com.archstone.connect.ui.design.Skeleton
import com.archstone.connect.ui.design.Skyline
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.shell.HomeKind
import com.archstone.connect.ui.theme.Crm
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

/** The one thing to do next. [why] says why it is first; [late] turns that line red (it also says "Overdue"). */
data class NextUp(
    val kind: Kind,
    val title: String = "",
    val why: String = "",
    val detail: String? = null,
    val late: Boolean = false,
    val leadId: Long? = null,
    val taskId: Long? = null,
    val temperature: String? = null,
    val score: Int? = null,
    /** A follow-up of the "Call back" kind: its main button calls. Other kinds open the lead. */
    val isCall: Boolean = true,
) {
    enum class Kind { Task, NewLead, HotLead, Visit, Approvals, Payments, Clear }

    /** Changes only when a different thing comes first, so a refresh doesn't replay the swap. */
    val key: String get() = "$kind-${taskId ?: leadId ?: 0}"
}

/** Picks [NextUp] from what Home already loaded. Pure, no calls of its own. */
object NextUpRules {
    private val SOON: Duration = Duration.ofMinutes(30)
    private val VISIT_SOON: Duration = Duration.ofHours(2)
    private val OPEN_VISIT = setOf("scheduled", "confirmed")

    /**
     * Order: a site visit about to start (closing roles), late follow-ups, approvals (managers), a follow-up due within
     * half an hour, the first lead in "Calls to make", today's next visit, the next follow-up, the best hot lead.
     */
    fun pick(
        kind: HomeKind,
        tasks: List<DashboardTask>,
        queue: List<QueueLead>,
        visits: List<DashboardVisit>,
        hot: List<LeadSummary>,
        approvals: Int,
        now: Instant,
    ): NextUp {
        if (kind == HomeKind.Payments) return NextUp(NextUp.Kind.Payments)
        val dated = tasks.filter { it.leadId != null }
            .mapNotNull { t -> CrmTime.parse(t.dueAt)?.let { t to it } }
            .sortedBy { it.second }
        val nextVisit = visits.filter { it.leadId != null && (it.status == null || it.status.lowercase() in OPEN_VISIT) }
            .mapNotNull { v -> CrmTime.parse(v.scheduledAt)?.let { v to it } }
            .filter { it.second.isAfter(now.minus(SOON)) }
            .minByOrNull { it.second }
        if (kind == HomeKind.Site && nextVisit != null && nextVisit.second.isBefore(now.plus(VISIT_SOON))) return visit(nextVisit, now)
        dated.firstOrNull()?.takeIf { it.second.isBefore(now) }?.let { return task(it, now) }
        if (kind == HomeKind.Manager && approvals > 0) {
            return NextUp(NextUp.Kind.Approvals, title = if (approvals == 1) "1 approval" else "$approvals approvals", why = "Waiting for your answer")
        }
        dated.firstOrNull()?.takeIf { it.second.isBefore(now.plus(SOON)) }?.let { return task(it, now) }
        queue.firstOrNull()?.let { q ->
            return NextUp(
                NextUp.Kind.NewLead, title = q.name.ifBlank { "Lead #${q.id}" }, why = "First in calls to make",
                detail = listOfNotNull(q.source, q.projectName, q.stage.ifBlank { null }).joinToString(" · ").ifEmpty { null },
                leadId = q.id, temperature = q.temperature,
            )
        }
        nextVisit?.let { return visit(it, now) }
        dated.firstOrNull()?.let { return task(it, now) }
        // A manager's hot list is the whole team's: suggesting a colleague's customer would cause double calls.
        if (kind != HomeKind.Manager) hot.firstOrNull { !it.doNotContact }?.let { l ->
            return NextUp(
                NextUp.Kind.HotLead, title = l.name.ifBlank { "Lead #${l.id}" }, why = "Your best hot lead",
                detail = l.projectName, leadId = l.id, temperature = l.temperature, score = l.score,
            )
        }
        return NextUp(NextUp.Kind.Clear)
    }

    private fun task(t: Pair<DashboardTask, Instant>, now: Instant) = NextUp(
        NextUp.Kind.Task, title = t.first.leadName?.ifBlank { null } ?: "Lead",
        why = "${t.first.type} · ${Domain.dueLabel(t.second, now)}", detail = t.first.notes?.ifBlank { null },
        late = t.second.isBefore(now), leadId = t.first.leadId, taskId = t.first.id, temperature = t.first.temperature,
        isCall = "call" in t.first.type.lowercase(),
    )

    private fun visit(v: Pair<DashboardVisit, Instant>, now: Instant): NextUp {
        val started = v.second.isBefore(now)
        return NextUp(
            NextUp.Kind.Visit, title = v.first.leadName?.ifBlank { null } ?: "Visit",
            why = if (started) "Site visit · started" else "Site visit · ${Domain.dueLabel(v.second, now)}",
            detail = v.first.projectName, leadId = v.first.leadId,
        )
    }

    /** "Call Priya": the first name only, so the button stays short. */
    fun callLabel(name: String) = name.trim().substringBefore(' ').let { if (it.isEmpty() || it == "Lead") "Call now" else "Call $it" }
}

/**
 * The loudest thing on Home: what to do next, one big button, and quiet ways round it. Null [next] = still loading.
 * Call opens the lead and starts its normal call check there (the same path as a "Call now" alert).
 */
@Composable
internal fun NextUpCard(next: NextUp?, session: Session, nav: HomeNav, onTaskDone: (Long) -> Unit) {
    val still = reducedMotion()
    CrmCard(Modifier.padding(horizontal = 16.dp), shape = CrmShape.band, padding = PaddingValues(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 10.dp)) {
        AnimatedContent(
            targetState = next,
            transitionSpec = {
                if (still) ContentTransform(fadeIn(tween(0)), fadeOut(tween(0)), sizeTransform = null)
                else ContentTransform(fadeIn(tween(Motion.base, delayMillis = 60)), fadeOut(tween(Motion.fast)), sizeTransform = null)
            },
            contentKey = { it?.key ?: "loading" },
            label = "nextUp",
        ) { n ->
            if (n == null) NextUpLoading() else NextUpBody(n, session, nav, onTaskDone)
        }
    }
}

@Composable
private fun NextUpLoading() {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Skeleton(Modifier.width(72.dp), 14.dp)
        Skeleton(Modifier.fillMaxWidth(0.6f), 26.dp)
        Skeleton(Modifier.fillMaxWidth(0.45f), 14.dp)
        Skeleton(Modifier.fillMaxWidth(), 56.dp)
    }
}

@Composable
private fun NextUpBody(n: NextUp, session: Session, nav: HomeNav, onTaskDone: (Long) -> Unit) {
    val canDial = !session.viewOnly && session.on("dialer")
    val openLead: () -> Unit = { n.leadId?.let(nav.lead) }
    val call: () -> Unit = { n.leadId?.let { nav.web("/leads/$it?open=call", "") } }
    when (n.kind) {
        NextUp.Kind.Task -> {
            val done: Pair<String, () -> Unit>? = n.taskId?.let { id -> "Mark done" to { onTaskDone(id) } }
            if (n.isCall) NextUpFrame(n, Icons.Outlined.AlarmOn, NextUpRules.callLabel(n.title), Icons.Outlined.Call, call, "Open lead" to openLead, done)
            // A meeting, a cost sheet or a message starts on the lead's page; calling is still one tap away.
            else NextUpFrame(n, Icons.Outlined.AlarmOn, "Open lead", Icons.Outlined.PersonSearch, openLead, "Call" to call, done)
        }
        NextUp.Kind.NewLead, NextUp.Kind.HotLead -> NextUpFrame(n, Icons.Outlined.PhoneInTalk, NextUpRules.callLabel(n.title), Icons.Outlined.Call, call,
            "Open lead" to openLead)
        NextUp.Kind.Visit -> NextUpFrame(n, Icons.Outlined.Place, "Open site visits", Icons.Outlined.Place, { nav.web("/visits", "Site visits") },
            "Open lead" to openLead, "Call" to call)
        NextUp.Kind.Approvals -> NextUpFrame(n, Icons.Outlined.FactCheck, "Review approvals", Icons.Outlined.FactCheck, { nav.web("/approvals", "Approvals") })
        NextUp.Kind.Payments -> {
            val p = n.copy(title = "Payment follow-up", why = "See which customers have a payment due")
            when {
                session.on("payments") -> NextUpFrame(p, Icons.Outlined.AccountBalanceWallet, "Open payments", Icons.Outlined.AccountBalanceWallet, { nav.web("/payments", "Payment Follow-up") })
                session.on("bookings") -> NextUpFrame(p.copy(title = "Bookings", why = "See the latest bookings"), Icons.Outlined.EventAvailable, "Open bookings", Icons.Outlined.EventAvailable, { nav.web("/bookings", "Bookings") })
                else -> NextUpFrame(p.copy(title = "Leads", why = "Look up a customer"), Icons.Outlined.Groups, "Open leads", Icons.Outlined.Groups, { nav.leads(null) })
            }
        }
        NextUp.Kind.Clear -> Column(Modifier.fillMaxWidth()) {
            // The skyline has this strip to itself: no text or button ever sits on it.
            Skyline(Modifier.fillMaxWidth().height(64.dp))
            Spacer(Modifier.height(12.dp))
            val c = n.copy(title = "Nothing waiting", why = if (canDial) "A good time to call more leads" else "A good time to look through your leads")
            if (canDial) NextUpFrame(c, null, "Start a calling session", Icons.Outlined.PhoneInTalk, nav.calls)
            else NextUpFrame(c, null, "Open leads", Icons.Outlined.Groups, { nav.leads(null) })
        }
    }
}

@Composable
private fun NextUpFrame(
    n: NextUp,
    whyIcon: ImageVector?,
    main: String,
    mainIcon: ImageVector,
    onMain: () -> Unit,
    vararg quiet: Pair<String, () -> Unit>?,
) {
    val c = Crm.colors
    val whyInk = if (n.late) c.dangerInk else c.body
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Next up", style = CrmText.label, color = c.muted, modifier = Modifier.weight(1f).semantics { heading() })
            if (!n.temperature.isNullOrBlank()) TemperatureChip(n.temperature, score = n.score)
        }
        Spacer(Modifier.height(2.dp))
        Text(n.title, style = CrmText.pageTitle, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (whyIcon != null) { Icon(whyIcon, null, Modifier.size(16.dp), tint = whyInk); Spacer(Modifier.width(6.dp)) }
            Text(n.why, style = CrmText.label, color = whyInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (n.detail != null) {
            Spacer(Modifier.height(4.dp))
            Text(n.detail, style = CrmText.hint, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(14.dp))
        BigButton(main, onMain, icon = mainIcon)
        val rest = quiet.filterNotNull()
        if (rest.isEmpty()) Spacer(Modifier.height(8.dp))
        else {
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rest.forEach { (label, go) -> CrmButton(label, go, Modifier.weight(1f), variant = ButtonVariant.Ghost) }
            }
        }
    }
}

/**
 * A figure that counts up once, with a small quiet [suffix] ("412" + " / 600"). Like the design system's CountUpText,
 * which has one style only. Screen readers hear just the final text.
 */
@Composable
internal fun CountText(value: Int, style: TextStyle, color: Color, suffix: String) {
    val still = reducedMotion()
    var played by rememberSaveable { mutableStateOf(false) }
    val k = remember { Animatable(if (played || still) 1f else 0f) }
    LaunchedEffect(Unit) {
        played = true
        if (k.value < 1f) k.animateTo(1f, tween(Motion.long, easing = Motion.out))
    }
    val shown by remember(value) { derivedStateOf { (value * k.value).roundToInt() } }
    val quiet = SpanStyle(color = Crm.colors.muted, fontSize = CrmText.label.fontSize, fontWeight = CrmText.label.fontWeight)
    Text(
        buildAnnotatedString {
            append(shown.toString())
            withStyle(quiet) { append(suffix) }
        },
        Modifier.clearAndSetSemantics { text = AnnotatedString("$value$suffix") },
        style = style, color = color, maxLines = 1,
    )
}
