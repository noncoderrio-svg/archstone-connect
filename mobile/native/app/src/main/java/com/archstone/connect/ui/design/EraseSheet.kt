@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.theme.Crm

/** The rule of web ConfirmErase: the typed word must match exactly, and a reason needs 3+ characters. Pure, tested. */
object EraseRules {
    fun ready(word: String?, typed: String, needReason: Boolean, reason: String): Boolean =
        (word == null || typed == word) && (!needReason || reason.trim().length >= 3)
}

/**
 * Permanent removal (web components/Erase.tsx ConfirmErase): shows what will go ([content]), says it cannot be undone
 * and is written to the audit log, then needs the typed [word] (and a reason, when [needReason]) before the red button
 * works. [onConfirm] gets the trimmed reason; the caller closes the sheet only after the server confirms.
 */
@Composable
fun EraseSheet(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (reason: String) -> Unit,
    busy: Boolean,
    word: String? = null,
    needReason: Boolean = false,
    actionLabel: String = "Erase for good",
    content: @Composable ColumnScope.() -> Unit,
) {
    var typed by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    val ready = EraseRules.ready(word, typed, needReason, reason)
    CrmBottomSheet(onDismiss, title = title, icon = CrmIcons.Trash2, iconTone = Tone.Danger) {
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            content()
            Notice("This cannot be undone. It is written to the audit log.")
            if (needReason) CrmTextField(reason, { reason = it.take(300) }, label = "Reason", singleLine = false, minLines = 2)
            if (word != null) CrmTextField(typed, { typed = it }, label = "Type $word to confirm")
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmButton("Cancel", onDismiss, Modifier.weight(1f), ButtonVariant.Secondary, ButtonSize.Lg)
            CrmButton(actionLabel, { onConfirm(reason.trim()) }, Modifier.weight(1.4f), ButtonVariant.Danger, ButtonSize.Lg, enabled = ready && !busy, loading = busy, haptic = true)
        }
    }
}

/** A line of the "This removes for good" list. */
@Composable
fun EraseLine(text: String) {
    Text("•  $text", style = CrmText.body, color = Crm.colors.ink)
}
