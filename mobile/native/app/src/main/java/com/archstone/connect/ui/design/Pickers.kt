package com.archstone.connect.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain
import com.archstone.connect.ui.theme.Crm
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Pick a date, then a time; returns the moment in the phone's time zone. Only future days can be picked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateTimePicker(onPicked: (Instant) -> Unit, onDismiss: () -> Unit) {
    var date by remember { mutableStateOf<LocalDate?>(null) }
    val today = LocalDate.now()
    if (date == null) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = today.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
            selectableDates = object : androidx.compose.material3.SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) =
                    !Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate().isBefore(today)
            },
        )
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(onClick = {
                    date = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() } ?: today
                }) { Text("Next") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        ) { DatePicker(state) }
    } else {
        val state = rememberTimePickerState(initialHour = 11, initialMinute = 0, is24Hour = false)
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Pick a time") },
            text = { TimePicker(state) },
            confirmButton = {
                TextButton(onClick = {
                    onPicked(Domain.localDateTime(date!!, LocalTime.of(state.hour, state.minute), ZoneId.systemDefault()))
                }) { Text("Done") }
            },
            dismissButton = { TextButton(onClick = { date = null }) { Text("Back") } },
        )
    }
}

/** Quick follow-up times plus "Pick date & time". [selected] is the chosen moment. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FollowUpTimes(selected: Instant?, onSelect: (Instant?) -> Unit, modifier: Modifier = Modifier) {
    val quick = remember { Domain.quickFollowUps(Instant.now()) }
    var picking by remember { mutableStateOf(false) }
    val custom = selected != null && quick.none { it.at == selected }
    Column(modifier) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            quick.forEach { q ->
                val on = q.at == selected
                CrmChip(q.label, on, onClick = { onSelect(if (on) null else q.at) }, icon = if (on) Icons.Outlined.Check else null)
            }
            CrmChip(if (custom) Domain.dueLabel(selected, Instant.now()) else "Pick date & time", custom, onClick = { picking = true }, icon = Icons.Outlined.CalendarMonth)
        }
    }
    if (picking) DateTimePicker(onPicked = { picking = false; onSelect(it) }, onDismiss = { picking = false })
}
