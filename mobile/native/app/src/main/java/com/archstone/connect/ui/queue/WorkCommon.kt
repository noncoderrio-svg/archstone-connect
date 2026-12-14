@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.queue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.theme.Crm
import java.time.Duration
import java.time.Instant

/**
 * One call to the CRM for these screens. A 401 signs the app out (like every other screen); errors come back as
 * [ApiError] with the server's plain message.
 */
suspend fun <T> AppGraph.work(block: suspend WorkApi.() -> T): Result<T> {
    val r = call { client.work().block() }
    if ((r.exceptionOrNull() as? ApiError)?.signedOut == true) auth.signedOutByServer()
    return r
}

/** Times for these lists, from the web pages' own helpers. */
object WorkTime {
    /** Web WorkQueue.tsx ago(): "just now", "5 min ago", "3 h ago", "2 d ago" ("" when unknown). */
    fun ago(stored: String?, now: Instant): String {
        val at = CrmTime.parse(stored) ?: return ""
        val m = Math.round(Duration.between(at, now).toMillis() / 60000.0)
        if (m < 1) return "just now"
        if (m < 60) return "$m min ago"
        val h = Math.round(m / 60.0)
        return if (h < 24) "$h h ago" else "${Math.round(h / 24.0)} d ago"
    }

    /** Web dateTime(): "14 Dec, 4:30 pm" in the phone's time zone. */
    fun dateTime(stored: String?): String = if (stored.isNullOrBlank()) "" else CrmTime.friendly(stored)
}

/**
 * A pushed work screen: the design top bar, the warm page background, and the body below. The optional [bottom]
 * holds the one main action in thumb reach.
 */
@Composable
fun WorkPage(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    PageBackground(modifier) {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(title, subtitle = subtitle, onBack = onBack, actions = actions)
            Box(Modifier.weight(1f)) { content() }
            if (bottom != null) Column(
                Modifier.fillMaxWidth().background(Crm.colors.surface).padding(horizontal = 16.dp, vertical = 10.dp),
                content = bottom,
            )
        }
    }
}

/** The round Call button on list rows (48dp); a spinner while the "Call anyway?" check runs. */
@Composable
fun CallButton(name: String, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    if (busy) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(22.dp), color = Crm.colors.brand, strokeWidth = 2.dp)
        }
    } else {
        IconAction(CrmIcons.PhoneCall, "Call $name", onClick, t = Tone.Brand, enabled = enabled)
    }
}

/** A filter choice: `value` goes to the server, `label` is shown. An empty value means "all". */
data class Choice(val value: String, val label: String)

/** A bottom sheet to pick one value for a filter (owner, project, list, label...). */
@Composable
fun ChoiceSheet(title: String, choices: List<Choice>, selected: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    CrmBottomSheet(onDismiss = onDismiss, title = title) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
            items(choices, key = { it.value }) { c ->
                val on = c.value == selected
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .semantics { this.selected = on }
                        .clickable(role = Role.RadioButton) { onPick(c.value); onDismiss() }
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        c.label, style = CrmText.body, color = if (on) Crm.colors.brandInk else Crm.colors.ink,
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (on) { Spacer(Modifier.width(8.dp)); Icon(CrmIcons.Check, null, tint = Crm.colors.brand) }
                }
                Hairline(inset = 20.dp)
            }
        }
    }
}

/** A row of label/value pairs for a list card: "Owner · Project". Blank parts are dropped. */
fun dotted(vararg parts: String?): String = parts.filter { !it.isNullOrBlank() }.joinToString(" · ")

/** Loading spinner row at the end of a growing list. */
@Composable
fun MoreLoader() {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(28.dp), color = Crm.colors.brand)
    }
}

/** For the spacing between cards in these lists. */
val CardGap = Arrangement.spacedBy(10.dp)
