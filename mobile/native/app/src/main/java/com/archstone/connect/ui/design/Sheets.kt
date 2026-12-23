package com.archstone.connect.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.theme.Crm

/**
 * A bottom sheet (web dialogs slide up as sheets on phones): surface colour, 28dp top corners, a short grab handle,
 * an optional icon chip + title + line, then the content. Primary actions go at the bottom, in thumb reach.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CrmBottomSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTone: Tone = Tone.Brand,
    state: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Crm.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        sheetState = state,
        shape = CrmShape.sheet,
        containerColor = c.surface,
        contentColor = c.ink,
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(width = 40.dp, height = 4.dp).clip(CrmShape.chip).background(c.muted.copy(alpha = 0.45f))) },
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) SheetTitle(title, subtitle, icon, iconTone)
            content()
        }
    }
}

/** The heading of a sheet or dialog. */
@Composable
fun SheetTitle(title: String, subtitle: String? = null, icon: ImageVector? = null, iconTone: Tone = Tone.Brand) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { IconChip(icon, t = iconTone); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = CrmText.pageTitle.copy(fontSize = CrmText.barTitle.fontSize), color = Crm.colors.ink)
            if (subtitle != null) Text(subtitle, style = CrmText.hint, color = Crm.colors.muted)
        }
    }
}

/** The action row at the bottom of a sheet: a quiet secondary on the left, the main action on the right. */
@Composable
fun SheetActions(primary: String, onPrimary: () -> Unit, modifier: Modifier = Modifier, secondary: String? = null, onSecondary: (() -> Unit)? = null, enabled: Boolean = true, loading: Boolean = false) {
    Row(modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (secondary != null && onSecondary != null) CrmButton(secondary, onSecondary, Modifier.weight(1f), ButtonVariant.Secondary, ButtonSize.Lg)
        CrmButton(primary, onPrimary, Modifier.weight(if (secondary != null) 1.4f else 1f), ButtonVariant.Primary, ButtonSize.Lg, enabled = enabled, loading = loading, haptic = true)
    }
    Spacer(Modifier.height(4.dp))
}

/** A yes/no question (web useConfirm), in the design's colours. [danger] makes the yes red. */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismiss: String = "Cancel",
    danger: Boolean = false,
) {
    val c = Crm.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = CrmShape.band,
        title = { Text(title, style = CrmText.barTitle, color = c.ink) },
        text = { Text(text, style = CrmText.body, color = c.body) },
        confirmButton = { CrmButton(confirm, onConfirm, variant = if (danger) ButtonVariant.Danger else ButtonVariant.Primary) },
        dismissButton = { CrmButton(dismiss, onDismiss, variant = ButtonVariant.Ghost) },
    )
}
