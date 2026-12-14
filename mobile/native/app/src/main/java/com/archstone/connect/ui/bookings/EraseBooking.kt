@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.bookings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.admin.workplace.OpsApi
import com.archstone.connect.ui.admin.workplace.d
import com.archstone.connect.ui.admin.workplace.get
import com.archstone.connect.ui.admin.workplace.i
import com.archstone.connect.ui.admin.workplace.jObj
import com.archstone.connect.ui.admin.workplace.jStr
import com.archstone.connect.ui.admin.workplace.s
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EraseLine
import com.archstone.connect.ui.design.EraseSheet
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement

/** The "This removes for good" lines of web EraseBooking, from GET /erase/bookings/:id. Pure, tested. */
object EraseBookingText {
    fun plural(n: Int, one: String) = "$n $one${if (n == 1) "" else "s"}"

    fun header(impact: JsonElement?): String {
        val b = impact["booking"]
        return listOf(
            b.s("project_name").orEmpty(), "Flat ${b.s("flat").orEmpty()}", SalesFormat.lakhs(b.d("amount_lakhs")),
            if (b.s("status") == "active") "Active" else "Cancelled",
        ).filter { it.isNotBlank() }.joinToString(" · ")
    }

    fun lines(impact: JsonElement?): List<String> {
        val r = impact["removes"]
        val receipts = r.i("receipts")
        val c = r["commission"]
        return listOf(
            "The booking record",
            plural(r.i("payment_stages"), "payment stage"),
            plural(receipts, "receipt") + if (receipts > 0) ", worth ${SalesFormat.lakhs(r.d("receipts_lakhs"))}" else "",
            plural(r.i("followups"), "payment follow-up note"),
            if (c != null) "Commission of ${SalesFormat.lakhs(c.d("amount_lakhs"))} for ${c.s("partner_name").orEmpty()} (${c.s("status").orEmpty()})" else "No commission",
        )
    }
}

/**
 * Admin-only "Erase booking" (web components/Erase.tsx EraseBooking): loads what goes, needs a reason and the word
 * ERASE, then POST /erase/bookings/:id. [onDone] runs only after the server confirmed. The server refuses anyone but
 * an admin; callers show the button to admins only.
 */
@Composable
fun EraseBookingSheet(api: OpsApi, bookingId: Long, onDismiss: () -> Unit, onDone: () -> Unit) {
    var impact by remember(bookingId) { mutableStateOf<JsonElement?>(null) }
    var error by remember(bookingId) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(bookingId) {
        try { impact = api.get("/erase/bookings/$bookingId") } catch (e: CancellationException) { throw e } catch (e: Throwable) { error = e.message ?: "Could not load the booking." }
    }
    val data = impact
    when {
        error != null -> CrmBottomSheet(onDismiss, title = "Erase booking", icon = CrmIcons.Trash2, iconTone = Tone.Danger) { ErrorNote(error!!) }
        data == null -> CrmBottomSheet(onDismiss, title = "Erase booking", icon = CrmIcons.Trash2, iconTone = Tone.Danger) { InlineLoader() }
        else -> EraseSheet(
            title = "Erase booking: ${data["booking"].s("lead_name").orEmpty()}",
            onDismiss = onDismiss, busy = busy, word = "ERASE", needReason = true,
            onConfirm = { reason ->
                busy = true
                scope.launch {
                    try {
                        api.post("/erase/bookings/$bookingId", jObj("reason" to jStr(reason), "confirm" to jStr("ERASE")))
                        snackbar.showSnackbar("Erased")
                        onDone()
                    } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                        snackbar.showSnackbar(e.message ?: "The booking could not be erased.")
                    } finally { busy = false }
                }
            },
        ) {
            Text(EraseBookingText.header(data), style = CrmText.hint, color = Crm.colors.muted)
            Text("This removes for good:", style = CrmText.label, color = Crm.colors.ink)
            Column { EraseBookingText.lines(data).forEach { EraseLine(it) } }
            data.s("flat")?.let { Text(it, style = CrmText.body, color = Crm.colors.ink) }
            data.s("customer")?.let { Text(it, style = CrmText.body, color = Crm.colors.ink) }
            Text("To keep the record instead, use Cancel booking.", style = CrmText.hint, color = Crm.colors.muted)
        }
    }
}
