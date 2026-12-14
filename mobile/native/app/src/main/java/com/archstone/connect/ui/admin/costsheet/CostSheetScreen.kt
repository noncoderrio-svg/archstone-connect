@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.costsheet

import android.content.Context
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.workplace.OpsFiles
import com.archstone.connect.ui.admin.workplace.a
import com.archstone.connect.ui.admin.workplace.d
import com.archstone.connect.ui.admin.workplace.fullRupees
import com.archstone.connect.ui.admin.workplace.get
import com.archstone.connect.ui.admin.workplace.rememberLoad
import com.archstone.connect.ui.admin.workplace.s
import com.archstone.connect.ui.design.BrandMark
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InfoRow
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The cost sheet as the server sends it (GET /leads/:id/cost-sheet?unit_id=&discount=, server/routes/postsales.ts). */
data class CostSheet(
    val customer: String, val project: String, val location: String?, val rera: String?,
    val unit: String, val configuration: String,
    val lines: List<Pair<String, Double>>, val total: Double, val missing: List<String>, val preparedBy: String?,
) {
    companion object {
        fun from(d: JsonElement): CostSheet {
            val u = d["unit"]
            val p = d["project"]
            val carpet = u.d("carpet_sqft")
            return CostSheet(
                customer = d["lead"].s("name").orEmpty(),
                project = p.s("name").orEmpty(), location = p.s("location"), rera = p.s("rera_number"),
                unit = "Tower ${u.s("tower").orEmpty()}, ${u.s("number").orEmpty()} (Floor ${u.s("floor") ?: "—"})",
                configuration = (u.s("configuration") ?: "—") + (if (carpet != null && carpet > 0) ", ${fmt(carpet)} sq ft carpet" else ""),
                lines = d["lines"].a.map { (it.s("label").orEmpty()) to (it.d("amount") ?: 0.0) },
                total = d.d("total") ?: 0.0,
                missing = d["missing"].a.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content },
                preparedBy = d.s("prepared_by"),
            )
        }

        private fun fmt(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()

        /** web: negative amounts read "− ₹…". */
        fun amount(v: Double): String = if (v < 0) "− " + fullRupees(-v) else fullRupees(v)
    }

    val footnote: String
        get() = "Indicative only, and subject to the final agreement and the rates in force at registration." +
            (if (missing.isNotEmpty()) " Excludes ${missing.joinToString(", ")}." else "") +
            (preparedBy?.let { " Prepared by $it." } ?: "")
}

/** A one-page A4 PDF of the cost sheet, drawn natively with Android's PdfDocument. */
object CostSheetPdf {
    fun render(sheet: CostSheet, date: LocalDate = LocalDate.now(Domain.IST)): ByteArray {
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        val c = page.canvas
        val brand = AColor.rgb(232, 105, 32)
        val ink = AColor.rgb(15, 23, 42)
        val muted = AColor.rgb(100, 116, 139)
        fun paint(size: Float, color: Int = ink, bold: Boolean = false, right: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; this.color = color; typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
            textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
        }
        val left = 48f; val right = 547f
        c.drawText("ARCHSTONE", left, 70f, paint(22f, brand, bold = true))
        c.drawText("Design. Build. Deliver.", left, 88f, paint(10f, muted))
        c.drawText("Cost Sheet", right, 66f, paint(20f, bold = true, right = true))
        c.drawText(date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)), right, 84f, paint(10f, muted, right = true))
        sheet.rera?.let { c.drawText("MahaRERA: $it", right, 98f, paint(10f, muted, right = true)) }
        c.drawLine(left, 110f, right, 110f, paint(1f, AColor.rgb(203, 213, 225)))
        var y = 136f
        listOf("Customer" to sheet.customer, "Project" to listOfNotNull(sheet.project, sheet.location).joinToString(", "), "Unit" to sheet.unit, "Configuration" to sheet.configuration).forEach { (k, v) ->
            c.drawText(k, left, y, paint(11f, muted)); c.drawText(v, left + 110f, y, paint(11f, bold = true)); y += 18f
        }
        y += 12f
        sheet.lines.forEach { (label, amount) ->
            val strong = label == "Agreement value"
            c.drawText(label, left, y, paint(11f, bold = strong)); c.drawText(CostSheet.amount(amount), right, y, paint(11f, bold = strong, right = true))
            y += 8f; c.drawLine(left, y, right, y, paint(0.5f, AColor.rgb(226, 232, 240))); y += 14f
        }
        c.drawText("Total", left, y + 4f, paint(13f, bold = true)); c.drawText(fullRupees(sheet.total), right, y + 4f, paint(13f, bold = true, right = true))
        y += 34f
        val foot = paint(9f, muted)
        wrap(sheet.footnote, 95).forEach { line -> c.drawText(line, left, y, foot); y += 13f }
        c.drawText("Archstone", left, y + 4f, foot)
        doc.finishPage(page)
        val out = ByteArrayOutputStream()
        doc.writeTo(out); doc.close()
        return out.toByteArray()
    }

    fun wrap(text: String, width: Int): List<String> {
        val lines = mutableListOf<String>()
        var cur = StringBuilder()
        text.split(' ').forEach { w ->
            if (cur.isNotEmpty() && cur.length + 1 + w.length > width) { lines += cur.toString(); cur = StringBuilder() }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(w)
        }
        if (cur.isNotEmpty()) lines += cur.toString()
        return lines
    }

    /** The system print dialog (it also offers "Save as PDF") with the same page. */
    fun print(context: Context, name: String, bytes: ByteArray) {
        val pm = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        pm.print(name, object : PrintDocumentAdapter() {
            override fun onLayout(old: PrintAttributes?, new: PrintAttributes?, cancel: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
                if (cancel?.isCanceled == true) { cb.onLayoutCancelled(); return }
                cb.onLayoutFinished(PrintDocumentInfo.Builder(name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(1).build(), true)
            }
            override fun onWrite(pages: Array<out PageRange>?, dest: ParcelFileDescriptor, cancel: CancellationSignal?, cb: WriteResultCallback) {
                runCatching { FileOutputStream(dest.fileDescriptor).use { it.write(bytes) } }
                    .onSuccess { cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES)) }
                    .onFailure { cb.onWriteFailed(it.message) }
            }
        }, null)
    }
}

/**
 * Cost sheet (web /leads/:id/cost-sheet?unit=&discount=). Gate: the projects feature. Shows the same header,
 * line items, total and notes as the printable web page, with "Share PDF" and "Print" at the bottom.
 */
@Composable
fun CostSheetScreen(graph: AppGraph, session: Session, leadId: Long, unitId: Long?, discount: Double = 0.0, onBack: () -> Unit) {
    val allowed = session.on("projects")
    val path = if (allowed && unitId != null) "/leads/$leadId/cost-sheet?unit_id=$unitId&discount=${discount.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }}" else null
    val load = rememberLoad(graph, path)
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val sheet = remember(load.data) { load.data?.let { runCatching { CostSheet.from(it) }.getOrNull() } }
    val fileName = remember(sheet) { "Cost sheet ${sheet?.customer.orEmpty()}".trim().replace(Regex("[^A-Za-z0-9 _-]"), "") + ".pdf" }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val s = sheet ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            runCatching { OpsFiles.writeTo(context, uri, CostSheetPdf.render(s)) }
                .onSuccess { scope.launch { snackbar.showSnackbar("Cost sheet saved") } }
                .onFailure { scope.launch { snackbar.showSnackbar("The PDF could not be saved.") } }
        }
    }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Cost sheet", subtitle = sheet?.customer, onBack = onBack)
            when {
                !allowed -> Box(Modifier.padding(16.dp)) { Notice("Projects are switched off. An administrator can turn them on in Settings → Features.") }
                unitId == null -> Box(Modifier.padding(16.dp)) { Notice("No flat was picked for this cost sheet. Go back to the customer, pick a flat and open the cost sheet again.") }
                load.error != null -> ErrorState(load.error, load.reload)
                sheet == null -> SkeletonCards(3, Modifier.padding(16.dp))
                else -> {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CrmCard(tone = Tone.Brand) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    BrandMark(40.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("Cost Sheet", style = CrmText.display, color = Crm.colors.ink)
                                        Text(LocalDate.now(Domain.IST).format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)), style = CrmText.hint, color = Crm.colors.muted)
                                        sheet.rera?.let { Text("MahaRERA: $it", style = CrmText.hint, color = Crm.colors.muted) }
                                    }
                                }
                                Hairline(Modifier.padding(vertical = 8.dp))
                                InfoRow("Customer", sheet.customer)
                                InfoRow("Project", listOfNotNull(sheet.project, sheet.location).joinToString(", "))
                                InfoRow("Unit", sheet.unit)
                                InfoRow("Configuration", sheet.configuration)
                            }
                        }
                        CrmCard {
                            Column {
                                sheet.lines.forEachIndexed { i, (label, amount) ->
                                    if (i > 0) Hairline()
                                    val strong = label == "Agreement value"
                                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(label, style = if (strong) CrmText.rowTitle else CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                                        Text(CostSheet.amount(amount), style = (if (strong) CrmText.rowTitle else CrmText.body).copy(fontFeatureSettings = "tnum"), color = if (amount < 0) Crm.colors.ok else Crm.colors.ink)
                                    }
                                }
                                Box(Modifier.fillMaxWidth().padding(top = 6.dp).background(Crm.colors.brandSoft, com.archstone.connect.ui.design.CrmShape.button).padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Total", style = CrmText.cardTitle.copy(fontWeight = FontWeight.Bold), color = Crm.colors.brandInk, modifier = Modifier.weight(1f))
                                        Text(fullRupees(sheet.total), style = CrmText.statValue.copy(fontSize = CrmText.barTitle.fontSize), color = Crm.colors.brandInk)
                                    }
                                }
                            }
                        }
                        if (sheet.missing.isNotEmpty()) Notice("Not included, because rates are not set on this project: ${sheet.missing.joinToString(", ")}.")
                        Text(sheet.footnote, style = CrmText.caption, color = Crm.colors.muted)
                    }
                    Column(Modifier.fillMaxWidth().background(Crm.colors.surface).navigationBarsPadding()) {
                        Hairline()
                        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CrmButton("Print", { CostSheetPdf.print(context, fileName, CostSheetPdf.render(sheet)) }, Modifier.weight(1f), ButtonVariant.Secondary, ButtonSize.Lg, icon = CrmIcons.Printer)
                            CrmButton("Save", { saveAs.launch(fileName) }, Modifier.weight(1f), ButtonVariant.Secondary, ButtonSize.Lg, icon = CrmIcons.Download)
                            CrmButton("Share PDF", {
                                val bytes = CostSheetPdf.render(sheet)
                                // Shared from the app's private cache through the FileProvider (read-only grant); never
                                // written to the shared Downloads folder. "Save PDF" asks where to keep a copy.
                                runCatching { OpsFiles.saveToCache(context, fileName, bytes) }
                                    .onSuccess { OpsFiles.share(context, it, "application/pdf", "Cost sheet") }
                                    .onFailure { saveAs.launch(fileName) }
                            }, Modifier.weight(1.4f), ButtonVariant.Primary, ButtonSize.Lg, icon = CrmIcons.Share, haptic = true)
                        }
                    }
                }
            }
        }
    }
}
