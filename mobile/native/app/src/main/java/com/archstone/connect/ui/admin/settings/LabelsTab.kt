package com.archstone.connect.ui.admin.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.CenteredLoading
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import androidx.compose.foundation.layout.PaddingValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The web's LABEL_COLORS, in its order. */
internal val LABEL_COLORS = listOf("teal", "green", "amber", "red", "violet", "slate")

internal data class LabelRow(val name: String, val color: String)

/** Settings, Labels: the label list staff pick on leads and chats. Renaming one does not change leads already tagged. */
@Composable
internal fun LabelsTab(api: SettingsApi, onBack: () -> Unit) {
    val load = rememberLoad(Unit) { api.get("/directory") }
    val run = rememberRunner()
    var rows by remember { mutableStateOf<List<LabelRow>?>(null) }
    val saved = load.data?.objects("labels")?.map { LabelRow(it.str("name"), it.str("color").ifBlank { "slate" }) }
    LaunchedEffect(load.data) { if (saved != null) rows = saved }
    val r = rows ?: saved ?: emptyList()
    val dirty = rows != null && rows != saved
    SettingsPage(
        "Labels", onBack, subtitle = "For leads and WhatsApp chats",
        bottom = if (saved != null) ({
            SaveBar(dirty, run.busy, onUndo = { rows = saved }, onSave = {
                val body = JsonObject(mapOf("labels" to JsonArray(r.filter { it.name.isNotBlank() }.map {
                    JsonObject(mapOf("name" to JsonPrimitive(it.name.trim()), "color" to JsonPrimitive(it.color)))
                })))
                run.run("Labels saved", onDone = { load.reload() }) { api.put("/labels", body) }
            })
        }) else null,
    ) {
        when {
            load.data == null && load.loading -> CenteredLoading()
            load.data == null -> ErrorState(load.error ?: "Could not load the labels.", load.reload)
            else -> {
                Muted("Staff pick from these labels on leads and WhatsApp chats. Renaming one does not change leads already tagged.")
                SectionCard("Labels", icon = Icons.AutoMirrored.Outlined.Label, iconTone = Tone.Teal, count = r.size) {
                    r.forEachIndexed { i, row ->
                        if (i > 0) Hairline()
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CrmTextField(row.name, { v -> rows = r.mapIndexed { n, x -> if (n == i) x.copy(name = v.take(30)) else x } }, Modifier.weight(1f), label = "Label name")
                                Pill(row.name.ifBlank { "Label" }, Domain.labelTone(row.color))
                                IconAction(Icons.Outlined.DeleteOutline, "Remove label", { rows = r.filterIndexed { n, _ -> n != i } })
                            }
                            ChipRow(contentPadding = PaddingValues(0.dp)) {
                                LABEL_COLORS.forEach { c ->
                                    CrmChip(c.replaceFirstChar { it.uppercase() }, row.color == c, { rows = r.mapIndexed { n, x -> if (n == i) x.copy(color = c) else x } })
                                }
                            }
                        }
                    }
                    Column(Modifier.padding(16.dp)) {
                        CrmButton("Add label", { rows = r + LabelRow("", "teal") }, size = ButtonSize.Sm, icon = Icons.Outlined.Add)
                    }
                }
            }
        }
    }
}
