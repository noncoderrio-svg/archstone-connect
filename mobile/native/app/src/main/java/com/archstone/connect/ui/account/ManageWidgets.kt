@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.account

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.theme.Crm

/** One entry of a row's "more" sheet (web Menu). */
data class ActionItem(val label: String, val icon: ImageVector? = null, val danger: Boolean = false, val onClick: () -> Unit)

/** A row's actions as a bottom sheet (web Menu / kebab): big rows in thumb reach, danger ones in red. */
@Composable
fun ActionSheet(title: String, items: List<ActionItem>, onDismiss: () -> Unit) {
    CrmBottomSheet(onDismiss = onDismiss, title = title) {
        Column {
            items.forEachIndexed { i, a ->
                if (i > 0) Hairline()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { onDismiss(); a.onClick() }.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val color = if (a.danger) Crm.colors.dangerInk else Crm.colors.ink
                    if (a.icon != null) { Icon(a.icon, null, Modifier.size(22.dp), tint = color); Spacer(Modifier.width(14.dp)) }
                    Text(a.label, style = CrmText.body, color = color)
                }
            }
        }
    }
}

/** Several ticks in a list (projects, languages). */
@Composable
fun MultiCheck(options: List<Choice>, chosen: Set<String>, onChange: (Set<String>) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(0.dp)) {
        options.forEach { o ->
            CheckRow(o.label, o.value in chosen, { on -> onChange(if (on) chosen + o.value else chosen - o.value) })
        }
    }
}

/** Copies text and says so; returns false when the phone refused. */
fun copyText(context: Context, label: String, text: String): Boolean = copyText(context, label, text, sensitive = false)

/**
 * Copies a secret (a password, the two-factor key, recovery codes). The clip is marked sensitive so Android 13+ hides
 * it in the clipboard preview (which would otherwise show it on screen past FLAG_SECURE) and keyboards and clipboard
 * history apps that honour the flag do not keep it.
 */
fun copySecret(context: Context, label: String, text: String): Boolean = copyText(context, label, text, sensitive = true)

fun copyText(context: Context, label: String, text: String, sensitive: Boolean): Boolean = runCatching {
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clipFor(label, text, sensitive))
}.isSuccess

/** The clip itself, with the sensitive extra when asked ("android.content.extra.IS_SENSITIVE" below API 33). */
internal fun clipFor(label: String, text: String, sensitive: Boolean): ClipData {
    val clip = ClipData.newPlainText(label, text)
    if (sensitive) clip.description.extras = android.os.PersistableBundle().apply { putBoolean(SENSITIVE_EXTRA, true) }
    return clip
}

/** ClipDescription.EXTRA_IS_SENSITIVE (API 33); the same string works on older Android, which simply ignores it. */
internal const val SENSITIVE_EXTRA = "android.content.extra.IS_SENSITIVE"

/** Opens a link in the right app (tel:, wa.me, https). False when nothing can open it. */
fun openUri(context: Context, uri: String): Boolean = runCatching {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess

/** The system share sheet with plain text (a file link, a sign-in message). */
fun shareText(context: Context, text: String, title: String = "Share"): Boolean = runCatching {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess
