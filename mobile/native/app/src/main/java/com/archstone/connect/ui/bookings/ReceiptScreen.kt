package com.archstone.connect.ui.bookings

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.BrandMark
import com.archstone.connect.ui.design.CenteredLoading
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.projects.BookingInfo
import com.archstone.connect.ui.projects.Payment
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.SalesPage
import java.io.FileOutputStream

/** What a receipt says (web Receipt): the same lines on screen and on paper. */
data class ReceiptText(val number: String, val date: String, val lines: List<Pair<String, String>>, val amount: String, val footer: String) {
    companion object {
        fun of(b: BookingInfo, p: Payment) = ReceiptText(
            number = p.receiptNumber.orEmpty(),
            date = SalesFormat.dateTime(p.paidAt),
            lines = listOf(
                "Received from" to b.leadName,
                "Project" to b.projectName.orEmpty(),
                "Unit" to "Tower ${b.tower.orEmpty()}, ${b.unitNumber.orEmpty()}",
                "Towards" to p.label,
                "Reference" to p.reference.orEmpty(),
            ),
            amount = SalesFormat.fullRupees(p.amountLakhs),
            footer = BookingRules.COMPANY,
        )
    }
}

/**
 * A payment receipt (web /bookings/:id/receipt/:paymentId): white paper look in both themes, with "Print or save as
 * PDF" through Android's print screen (which offers Save as PDF and sharing).
 */
@Composable
fun ReceiptScreen(vm: BookingViewModel, paymentId: Long, onBack: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SalesPage("Receipt", onBack) {
        val d = ui.detail
        val p = d?.payments?.firstOrNull { it.id == paymentId }
        when {
            d == null && ui.error != null -> ErrorState(ui.error!!, vm::load)
            d == null -> CenteredLoading()
            p?.paidAt == null -> ErrorState("Receipt not found.", vm::load)
            else -> {
                val r = ReceiptText.of(d.booking, p)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.page), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.fillMaxWidth().background(Color.White, CrmShape.card).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BrandMark(44.dp)
                            Spacer(Modifier.weight(1f))
                            Column(horizontalAlignment = Alignment.End) {
                                Text("Payment Receipt", style = CrmText.display.copy(fontSize = CrmText.barTitle.fontSize), color = Color(0xFF0F172A))
                                Text(r.number, style = CrmText.hint, color = Color(0xFF334155))
                                Text(r.date, style = CrmText.hint, color = Color(0xFF334155))
                            }
                        }
                        Spacer(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFFCBD5E1)))
                        r.lines.forEach { (k, v) ->
                            Row(Modifier.fillMaxWidth()) {
                                Text(k, style = CrmText.hint, color = Color(0xFF64748B), modifier = Modifier.weight(1f))
                                Text(v, style = CrmText.label, color = Color(0xFF1E293B), textAlign = TextAlign.End, modifier = Modifier.weight(1.4f))
                            }
                        }
                        Text(r.amount, style = CrmText.statValue, color = Color(0xFF0F172A), textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
                        Text(r.footer, style = CrmText.caption, color = Color(0xFF64748B))
                    }
                    BigButton("Print or save as PDF", { printReceipt(context, r) }, icon = Icons.Outlined.Print)
                }
            }
        }
    }
}

/** Sends the receipt to Android's print screen as a one-page PDF drawn here (no web page, no extra permission). */
fun printReceipt(context: Context, r: ReceiptText) {
    val pm = context.getSystemService(PrintManager::class.java) ?: return
    pm.print("Receipt ${r.number}", ReceiptAdapter(context, r), PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
}

private class ReceiptAdapter(private val context: Context, private val r: ReceiptText) : PrintDocumentAdapter() {
    private var attrs: PrintAttributes? = null

    override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?) {
        if (cancel?.isCanceled == true) { callback.onLayoutCancelled(); return }
        attrs = new
        callback.onLayoutFinished(PrintDocumentInfo.Builder("receipt-${r.number}.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(1).build(), true)
    }

    override fun onWrite(pages: Array<out PageRange>?, destination: ParcelFileDescriptor, cancel: CancellationSignal?, callback: WriteResultCallback) {
        val doc = PrintedPdfDocument(context, attrs ?: PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
        try {
            val page = doc.startPage(0)
            val cv = page.canvas
            val w = page.info.contentRect.width().toFloat()
            val left = 48f
            val right = w - 48f
            val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f; typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD); color = 0xFF0F172A.toInt() }
            val brand = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f; typeface = Typeface.DEFAULT_BOLD; color = 0xFF0F172A.toInt() }
            val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = 0xFF334155.toInt() }
            val muted = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = 0xFF64748B.toInt() }
            val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; typeface = Typeface.DEFAULT_BOLD; color = 0xFF1E293B.toInt(); textAlign = Paint.Align.RIGHT }
            val amount = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f; typeface = Typeface.DEFAULT_BOLD; color = 0xFF0F172A.toInt(); textAlign = Paint.Align.RIGHT }
            var y = 70f
            cv.drawText(r.footer, left, y, brand)
            val titleW = title.measureText("Payment Receipt")
            cv.drawText("Payment Receipt", right - titleW, y, title)
            y += 18f
            cv.drawText(r.number, right - small.measureText(r.number), y, small)
            y += 14f
            cv.drawText(r.date, right - small.measureText(r.date), y, small)
            y += 14f
            cv.drawLine(left, y, right, y, muted)
            y += 26f
            r.lines.forEach { (k, v) ->
                cv.drawText(k, left, y, muted)
                cv.drawText(v, right, y, value)
                y += 6f
                cv.drawLine(left, y, right, y, Paint().apply { color = 0xFFF1F5F9.toInt() })
                y += 18f
            }
            y += 16f
            cv.drawText(r.amount, right, y, amount)
            y += 50f
            cv.drawText(r.footer, left, y, muted)
            doc.finishPage(page)
            FileOutputStream(destination.fileDescriptor).use { doc.writeTo(it) }
            callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (e: Exception) {
            callback.onWriteFailed(e.message)
        } finally {
            doc.close()
        }
    }
}
