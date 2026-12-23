package com.archstone.connect.ui.calls

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PhoneCallback
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.data.Domain
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonHint
import com.archstone.connect.ui.design.FollowUpTimes
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.cardBorder
import com.archstone.connect.ui.design.quietFill
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.GhostButton
import java.time.Instant

/** Shows what a [CallController] needs: the dialer, messages, "Call anyway?" and the result sheet. */
@Composable
fun CallHost(controller: CallController) {
    val ui by controller.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current

    LaunchedEffect(controller) {
        controller.dial.collect { tel ->
            // ACTION_DIAL needs no permission: the phone's own dialer opens with the number, the person presses call.
            runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse(tel)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { snackbar.showSnackbar("This phone has no dialer app.") }
        }
    }
    LaunchedEffect(controller) { controller.messages.collect { snackbar.showSnackbar(it) } }

    ui.confirm?.let { warning ->
        AlertDialog(
            containerColor = Crm.colors.surface,
            shape = CrmShape.band,
            onDismissRequest = { controller.answer(false) },
            icon = { Icon(Icons.Outlined.PhoneInTalk, null, tint = Crm.colors.danger) },
            title = { Text("Call anyway?", style = CrmText.barTitle, color = Crm.colors.ink) },
            text = { Text(warning, style = CrmText.body.copy(fontWeight = FontWeight.Medium), color = Crm.colors.ink) },
            confirmButton = {
                CrmButton("Call anyway", { controller.answer(true) }, variant = ButtonVariant.Danger, haptic = true)
            },
            dismissButton = { GhostButton("Cancel", { controller.answer(false) }, color = Crm.colors.body) },
        )
    }

    ui.result?.let { r ->
        CallResultSheet(
            name = r.name,
            saving = ui.saving,
            error = ui.resultError,
            onSave = { d, notes, f -> controller.save(d, notes, f) },
            onLater = { controller.dismissResult() },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CallResultSheet(
    name: String,
    saving: Boolean,
    error: String?,
    onSave: (disposition: String, notes: String, followUp: FollowUpChoice?) -> Unit,
    onLater: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var disposition by rememberSaveable { mutableStateOf<String?>(null) }
    var notes by rememberSaveable { mutableStateOf("") }
    var followAt by remember { mutableStateOf<Instant?>(null) }
    val needs = Domain.needsFollowUp(disposition)

    CrmBottomSheet(onDismiss = onLater, state = sheet, title = "How did the call go?", subtitle = name, icon = Icons.AutoMirrored.Outlined.PhoneCallback) {
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Domain.DISPOSITIONS.forEach { d ->
                    val on = d == disposition
                    val p = tone(Domain.dispositionTone(d))
                    Surface(
                        onClick = { disposition = d },
                        shape = CrmShape.field,
                        color = if (on) p.bg else quietFill(),
                        contentColor = if (on) p.fg else Crm.colors.ink,
                        border = BorderStroke(if (on) 2.dp else 1.dp, if (on) p.dot else cardBorder()),
                        modifier = Modifier.heightIn(min = 48.dp).semantics { selected = on },
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (on) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp))
                            else Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(8.dp).background(p.dot, CircleShape)) }
                            Spacer(Modifier.width(8.dp))
                            Text(d, style = CrmText.button)
                        }
                    }
                }
            }
            Text(
                if (needs) "When should you call back? (needed for this result)" else "Follow-up (optional)",
                style = CrmText.rowTitle,
                color = if (needs && followAt == null) Crm.colors.dangerInk else Crm.colors.ink,
            )
            FollowUpTimes(followAt, { followAt = it })
            CrmTextField(
                value = notes,
                onValueChange = { if (it.length <= 1000) notes = it },
                label = "What did they say? (optional)",
                singleLine = false,
                minLines = 2,
                maxLines = 5,
            )
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (error != null) ErrorNote(error)
            BigButton(
                text = "Save result",
                icon = Icons.Outlined.Save,
                loading = saving,
                enabled = disposition != null && (!needs || followAt != null),
                onClick = { disposition?.let { d -> onSave(d, notes, followAt?.let { FollowUpChoice(it, notes = null) }) } },
            )
            ButtonHint(when {
                disposition == null -> "Pick how the call went"
                needs && followAt == null -> "Pick when to call back"
                else -> null
            })
            GhostButton("Save later", onLater, Modifier.fillMaxWidth(), color = Crm.colors.body)
        }
    }
}
