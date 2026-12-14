@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.projects

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.admin.workplace.OpsApi
import com.archstone.connect.ui.admin.workplace.SelectBox
import com.archstone.connect.ui.admin.workplace.a
import com.archstone.connect.ui.admin.workplace.d
import com.archstone.connect.ui.admin.workplace.get
import com.archstone.connect.ui.admin.workplace.i
import com.archstone.connect.ui.admin.workplace.jArr
import com.archstone.connect.ui.admin.workplace.jNum
import com.archstone.connect.ui.admin.workplace.jObj
import com.archstone.connect.ui.admin.workplace.jObjOmit
import com.archstone.connect.ui.admin.workplace.jStr
import com.archstone.connect.ui.admin.workplace.l
import com.archstone.connect.ui.admin.workplace.s
import com.archstone.connect.ui.bookings.BookingRules
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EraseLine
import com.archstone.connect.ui.design.EraseSheet
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Native port of web components/InventoryTools.tsx and the project editor / erase windows of pages/Projects.tsx.
 * Gates are the web's: settings.manage adds a project; admin or the project's site head edits it; inventory.manage on
 * a project you manage changes flats; only an admin sets prices and erases. The server checks every one again.
 */

/** Rules shared by the inventory tools (pure, tested). */
object InventoryRules {
    val MANUAL_STATUSES = listOf("Available", "Sold", "Not for sale")
    val PROJECT_STATUSES = listOf("ongoing" to "Ongoing", "upcoming" to "Upcoming", "completed" to "Completed")

    /** web `n`: blank is null, else the number (null when it doesn't parse). */
    fun num(v: String): Double? = v.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()

    /** Price in lakhs from a basic rate (₹/sq ft) and area (saleable, else carpet), as the server works it out. */
    fun priceFromRate(rate: Double?, saleable: Double?, carpet: Double?): Double? {
        val sqft = saleable?.takeIf { it > 0 } ?: carpet?.takeIf { it > 0 }
        if (rate == null || rate <= 0 || sqft == null) return null
        return Math.round(rate * sqft / 1000.0) / 100.0
    }

    /** Only an admin sets prices and basic rates. */
    fun canPrice(role: String) = role == "admin"

    /** web: admin, or the project's site head, edits a project (server managesProject). */
    fun canEditProject(role: String, projectIds: List<Long>, projectId: Long) = role == "admin" || (role == "site_head" && projectId in projectIds)

    /** web canManage: inventory.manage on a project this person manages. */
    fun canManageUnits(can: Boolean, role: String, projectIds: List<Long>, projectId: Long) = can && (role == "admin" || projectId in projectIds)

    /** "13, 7" → [13, 7] (whole numbers only, as the web). */
    fun skipFloors(text: String): List<Int> = text.split(',').mapNotNull { it.trim().takeIf { s -> s.isNotEmpty() }?.toIntOrNull() }

    /** Floors the plan makes: from..to minus skipped ones that are typed. */
    fun floorCount(from: String, to: String, skip: String): Int {
        val f = from.toIntOrNull() ?: 0
        val t = to.toIntOrNull() ?: 0
        return maxOf(0, t - f + 1 - skip.split(',').count { it.isNotBlank() })
    }

    /** Flats on the chosen floors only (Change flats narrows the shown flats). */
    fun pickFloors(units: List<Flat>, from: String, to: String): List<Flat> = units.filter { u ->
        (from.isBlank() || u.floor >= (from.toIntOrNull() ?: Int.MIN_VALUE)) && (to.isBlank() || u.floor <= (to.toIntOrNull() ?: Int.MAX_VALUE))
    }

    /** The sheet columns the server reads, with the web's guesses. */
    data class Field(val key: String, val label: String, val guess: Regex, val required: Boolean = false)
    val FIELDS = listOf(
        Field("flat", "Flat number", Regex("flat|unit|apartment|^no\\.?$", RegexOption.IGNORE_CASE), true),
        Field("type", "Type", Regex("type|bhk|config", RegexOption.IGNORE_CASE)),
        Field("saleable", "Saleable area", Regex("saleable|super|built", RegexOption.IGNORE_CASE)),
        Field("carpet", "Carpet area", Regex("carpet|rera", RegexOption.IGNORE_CASE)),
        Field("status", "Status", Regex("status|sold", RegexOption.IGNORE_CASE)),
        Field("rate", "Basic rate", Regex("rate|psf|per\\s*sq", RegexOption.IGNORE_CASE)),
        Field("price", "Price", Regex("price|amount|package|cost|value", RegexOption.IGNORE_CASE)),
        Field("floor", "Floor", Regex("^floor", RegexOption.IGNORE_CASE)),
        Field("facing", "Facing", Regex("facing|view", RegexOption.IGNORE_CASE)),
    )

    /** First unused column whose name matches each field (web UploadSheetModal guess). */
    fun guessColumns(columns: List<String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (f in FIELDS) columns.firstOrNull { c -> f.guess.containsMatchIn(c) && c !in out.values }?.let { out[f.key] = it }
        return out
    }

    /** Rows as the server takes them: only matched fields, trimmed; rows with nothing in them are dropped. */
    fun sheetRows(raw: List<Map<String, String>>, map: Map<String, String>): List<Map<String, String>> =
        raw.map { r -> FIELDS.filter { map[it.key] != null }.associate { f -> f.key to (r[map[f.key]] ?: "").trim() } }
            .filter { r -> r.values.any { it.isNotEmpty() } }

    /** The PATCH /units/:id body the web sends (EditUnitForm): prices only from an admin, and only ones they changed. */
    fun editBody(u: Flat, f: Map<String, String>, pricing: Boolean): JsonObject {
        val out = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "number" to JsonPrimitive(f["number"].orEmpty().trim()),
            "configuration" to JsonPrimitive(f["configuration"].orEmpty().trim()),
            "carpet_sqft" to jNum(num(f["carpet"].orEmpty())),
            "saleable_sqft" to jNum(num(f["saleable"].orEmpty())),
            "facing" to JsonPrimitive(f["facing"].orEmpty().trim()),
            "note" to JsonPrimitive(f["note"].orEmpty().trim()),
        )
        if (pricing) {
            val rate = num(f["rate"].orEmpty())
            val rateChanged = f["rate"].orEmpty() != (u.ratePsf?.let { BookingRules.num(it) } ?: "")
            if (rateChanged) out["rate_psf"] = jNum(rate)
            val priceChanged = f["price"].orEmpty() != (u.priceLakhs?.let { BookingRules.num(it) } ?: "")
            if (rate == null && (rateChanged || priceChanged)) out["price_lakhs"] = jNum(num(f["price"].orEmpty()))
        }
        f["status"]?.takeIf { it.isNotEmpty() }?.let { out["status"] = JsonPrimitive(it) }
        return JsonObject(out)
    }

    /** The project editor's body (web ProjectModal submit): blanks as null for the numbers. */
    fun projectBody(f: Map<String, String>): JsonObject = jObj(
        "name" to jStr(f["name"].orEmpty().trim()),
        "location" to jStr(f["location"].orEmpty()),
        "configuration" to jStr(f["configuration"].orEmpty()),
        "type" to jStr(f["type"].orEmpty().ifBlank { "Residential" }),
        "price_from_lakhs" to jNum(num(f["price_from_lakhs"].orEmpty())),
        "rera_number" to jStr(f["rera_number"].orEmpty().trim()),
        "brochure_url" to jStr(f["brochure_url"].orEmpty().trim()),
        "status" to jStr(f["status"].orEmpty().ifBlank { "ongoing" }),
        "verify_note" to jStr(f["verify_note"].orEmpty()),
        "gst_percent" to jNum(num(f["gst_percent"].orEmpty())),
        "stamp_duty_percent" to jNum(num(f["stamp_duty_percent"].orEmpty())),
        "registration_lakhs" to jNum(num(f["registration_lakhs"].orEmpty())),
        "other_charges_lakhs" to jNum(num(f["other_charges_lakhs"].orEmpty())),
        "call_script" to jStr(f["call_script"].orEmpty()),
        "objections" to jStr(f["objections"].orEmpty()),
    )

    fun plural(n: Int, one: String) = "$n $one${if (n == 1) "" else "s"}"
}

private fun numText(v: Double?) = v?.let { BookingRules.num(it) }.orEmpty()

/** Runs one server call with busy state; [done] runs only after the server confirmed. */
@Composable
private fun rememberCall(): Pair<Boolean, (String?, suspend () -> JsonElement, (JsonElement) -> Unit) -> Unit> {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var busy by remember { mutableStateOf(false) }
    return busy to { success, block, done ->
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    val r = block()
                    if (success != null) launch { snackbar.showSnackbar(success) }
                    done(r)
                } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                    snackbar.showSnackbar(e.message ?: "Something went wrong. Please try again.")
                } finally { busy = false }
            }
        }
    }
}

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, placeholder: String? = null, decimal: Boolean = true) {
    CrmTextField(value, { v -> onChange(v.filter { it.isDigit() || (decimal && it == '.') || it == '-' }.take(12)) }, modifier, label = label, placeholder = placeholder, enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number))
}

@Composable
private fun TwoUp(content: @Composable (Modifier, Modifier) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { content(Modifier.weight(1f), Modifier.weight(1f)) }
}

@Composable
private fun SheetBody(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.heightIn(max = 600.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

// ---------------- Project editor ----------------

/** Add project / Edit project (web ProjectModal): every field the web form has, saved with POST or PUT /projects. */
@Composable
fun ProjectEditorSheet(api: OpsApi, project: Project?, onDismiss: () -> Unit, onSaved: () -> Unit) {
    val f = remember(project?.id) {
        mutableStateMapOf(
            "name" to project?.name.orEmpty(), "location" to project?.location.orEmpty(), "configuration" to project?.configuration.orEmpty(),
            "type" to (project?.type ?: "Residential"), "price_from_lakhs" to numText(project?.priceFromLakhs), "rera_number" to project?.reraNumber.orEmpty(),
            "brochure_url" to project?.brochureUrl.orEmpty(), "status" to (project?.status ?: "ongoing"), "verify_note" to project?.verifyNote.orEmpty(),
            "gst_percent" to numText(project?.gstPercent), "stamp_duty_percent" to numText(project?.stampDutyPercent),
            "registration_lakhs" to numText(project?.registrationLakhs), "other_charges_lakhs" to numText(project?.otherChargesLakhs),
            "call_script" to project?.callScript.orEmpty(), "objections" to project?.objections.orEmpty(),
        )
    }
    val (busy, call) = rememberCall()
    CrmBottomSheet(onDismiss, title = project?.let { "Edit ${it.name}" } ?: "Add project", icon = CrmIcons.Pencil) {
        SheetBody {
            CrmTextField(f["name"].orEmpty(), { f["name"] = it.take(100) }, label = "Project name")
            CrmTextField(f["location"].orEmpty(), { f["location"] = it.take(120) }, label = "Location")
            CrmTextField(f["configuration"].orEmpty(), { f["configuration"] = it.take(120) }, label = "Configuration")
            TwoUp { a, b ->
                NumberField(f["price_from_lakhs"].orEmpty(), { f["price_from_lakhs"] = it }, "Starting price (₹ Lakhs)", a)
                SelectBox("Status", f["status"].orEmpty(), InventoryRules.PROJECT_STATUSES, { f["status"] = it }, b)
            }
            CrmTextField(f["rera_number"].orEmpty(), { f["rera_number"] = it.take(40) }, label = "MahaRERA number", supporting = "Project campaigns are blocked until this is added.")
            CrmTextField(f["brochure_url"].orEmpty(), { f["brochure_url"] = it.take(400) }, label = "Brochure link", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            Text("Cost sheet rates", style = CrmText.label, color = Crm.colors.ink)
            Text("Enter your confirmed rates. Blank rates are left out of cost sheets.", style = CrmText.hint, color = Crm.colors.muted)
            TwoUp { a, b ->
                NumberField(f["gst_percent"].orEmpty(), { f["gst_percent"] = it }, "GST (%)", a)
                NumberField(f["stamp_duty_percent"].orEmpty(), { f["stamp_duty_percent"] = it }, "Stamp duty (%)", b)
            }
            TwoUp { a, b ->
                NumberField(f["registration_lakhs"].orEmpty(), { f["registration_lakhs"] = it }, "Registration (₹ Lakhs)", a)
                NumberField(f["other_charges_lakhs"].orEmpty(), { f["other_charges_lakhs"] = it }, "Other charges (₹ Lakhs)", b)
            }
            CrmTextField(f["call_script"].orEmpty(), { f["call_script"] = it.take(4000) }, label = "Call script", supporting = "Telecallers see this on each lead.", singleLine = false, minLines = 3)
            CrmTextField(f["objections"].orEmpty(), { f["objections"] = it.take(4000) }, label = "Objection handling", singleLine = false, minLines = 3)
            CrmTextField(f["verify_note"].orEmpty(), { f["verify_note"] = it.take(240) }, label = "Details to verify", supporting = "Clear this once the details are confirmed.", singleLine = false, minLines = 2)
        }
        SheetActions("Save", {
            val body = InventoryRules.projectBody(f)
            call("Project saved", { if (project != null) api.put("/projects/${project.id}", body) else api.post("/projects", body) }) { onSaved() }
        }, secondary = "Cancel", onSecondary = onDismiss, enabled = (f["name"]?.trim()?.length ?: 0) >= 2, loading = busy)
    }
}

// ---------------- Floor plan ----------------

private class PlanRow(pos: String) {
    var pos by mutableStateOf(pos)
    var configuration by mutableStateOf("2 BHK")
    var carpet by mutableStateOf("")
    var saleable by mutableStateOf("")
    var rate by mutableStateOf("")
    var price by mutableStateOf("")
}

/** Floor plan (web FloorPlanModal): the flats on a typical floor, made for every floor of a tower. */
@Composable
fun FloorPlanSheet(api: OpsApi, projectId: Long, pricing: Boolean, onDismiss: () -> Unit, onDone: () -> Unit) {
    var tower by remember { mutableStateOf("A") }
    var from by remember { mutableStateOf("1") }
    var to by remember { mutableStateOf("15") }
    var skip by remember { mutableStateOf("") }
    val rows = remember { mutableStateListOf<PlanRow>().apply { repeat(4) { add(PlanRow((it + 1).toString().padStart(2, '0'))) } } }
    val (busy, call) = rememberCall()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val floors = InventoryRules.floorCount(from, to, skip)
    CrmBottomSheet(onDismiss, title = "Floor plan", icon = CrmIcons.Plus) {
        SheetBody {
            TwoUp { a, b ->
                CrmTextField(tower, { tower = it.take(10) }, a, label = "Tower / wing")
                CrmTextField(skip, { skip = it.take(60) }, b, label = "Skip floors", placeholder = "e.g. 13, 7")
            }
            TwoUp { a, b ->
                NumberField(from, { from = it }, "From floor", a, decimal = false)
                NumberField(to, { to = it }, "To floor", b, decimal = false)
            }
            Text("Flats on a typical floor", style = CrmText.label, color = Crm.colors.ink)
            Text(
                "One row per flat position. Flat numbers are the floor plus the position: floor 15, position 06 is flat 1506." +
                    if (pricing) " Give a basic rate (₹ per sq ft) and the price is worked out from the area, or type a price in ₹ lakhs. Excluding taxes and floor rise." else " Prices and basic rates are set by an admin.",
                style = CrmText.hint, color = Crm.colors.muted,
            )
            rows.forEachIndexed { i, r ->
                CrmCard(padding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CrmTextField(r.pos, { r.pos = it.filter(Char::isDigit).take(3) }, Modifier.width(96.dp), label = "Position", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                            CrmTextField(r.configuration, { r.configuration = it.take(40) }, Modifier.weight(1f), label = "Type", placeholder = "2 BHK")
                            IconAction(CrmIcons.Trash2, "Remove this flat", { rows.removeAt(i) })
                        }
                        TwoUp { a, b ->
                            NumberField(r.carpet, { r.carpet = it }, "Carpet sq ft", a)
                            NumberField(r.saleable, { r.saleable = it }, "Saleable sq ft", b)
                        }
                        if (pricing) {
                            val worked = InventoryRules.priceFromRate(InventoryRules.num(r.rate), InventoryRules.num(r.saleable), InventoryRules.num(r.carpet))
                            TwoUp { a, b ->
                                NumberField(r.rate, { r.rate = it }, "₹ / sq ft", a)
                                NumberField(if (InventoryRules.num(r.rate) != null) "" else r.price, { r.price = it }, "₹ lakhs", b,
                                    enabled = InventoryRules.num(r.rate) == null, placeholder = worked?.let { BookingRules.num(it) })
                            }
                        }
                    }
                }
            }
            CrmButton("Add a flat position", { rows.add(PlanRow((rows.size + 1).toString().padStart(2, '0'))) }, size = ButtonSize.Sm, icon = CrmIcons.Plus)
            Notice("$floors floor${if (floors == 1) "" else "s"} × ${rows.size} flat${if (rows.size == 1) "" else "s"} = up to ${floors * rows.size} flats. Change single flats or floors afterwards (a missing flat, a bigger flat from floor 8 up).")
        }
        SheetActions("Make flats", {
            val body = jObj(
                "tower" to jStr(tower.trim()), "from_floor" to jNum(from.toIntOrNull() ?: 0), "to_floor" to jNum(to.toIntOrNull() ?: 0),
                "skip_floors" to jArr(InventoryRules.skipFloors(skip).map { jNum(it) }),
                "positions" to jArr(rows.map { r ->
                    val rate = InventoryRules.num(r.rate)
                    jObjOmit(
                        "pos" to jStr(r.pos), "configuration" to jStr(r.configuration.trim()),
                        "carpet_sqft" to jNum(InventoryRules.num(r.carpet)), "saleable_sqft" to jNum(InventoryRules.num(r.saleable)),
                        "rate_psf" to if (pricing) jNum(rate) else null,
                        "price_lakhs" to if (pricing) jNum(if (rate != null) null else InventoryRules.num(r.price)) else null,
                    )
                }),
            )
            call(null, { api.post("/projects/$projectId/units/layout", body) }) { r ->
                scope.launch { snackbar.showSnackbar("${r.i("created")} flats added. Flats that already existed were left as they are.") }
                onDone()
            }
        }, secondary = "Cancel", onSecondary = onDismiss, enabled = rows.isNotEmpty() && tower.isNotBlank(), loading = busy)
    }
}

// ---------------- Upload an inventory sheet ----------------

/** Upload inventory sheet (web UploadSheetModal): pick Excel/CSV, match columns, "Check the sheet", then save. */
@Composable
fun UploadSheetSheet(api: OpsApi, projectId: Long, pricing: Boolean, onDismiss: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var raw by remember { mutableStateOf<List<Map<String, String>>>(emptyList()) }
    val map = remember { mutableStateMapOf<String, String>() }
    var tower by remember { mutableStateOf("A") }
    var preview by remember { mutableStateOf<JsonElement?>(null) }
    var fileError by remember { mutableStateOf("") }
    var fileName by remember { mutableStateOf("") }
    val (busy, call) = rememberCall()
    val columns = raw.firstOrNull()?.keys?.toList().orEmpty()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            fileError = ""; preview = null
            val name = com.archstone.connect.ui.admin.workplace.OpsFiles.displayName(context, uri)
            fileName = name
            val bytes = withContext(Dispatchers.IO) { com.archstone.connect.ui.admin.workplace.OpsFiles.readAll(context, uri) }
            try {
                if (bytes == null) error("Could not read that file.")
                if (bytes.size > 20 * 1024 * 1024) error("The file is over 20 MB.")
                val parsed = if (com.archstone.connect.ui.leads.ImportFile.isXlsx(name)) {
                    api.upload("/leads/parse-xlsx", bytes)["rows"].a.map { r -> r.o().mapValues { (_, v) -> (v as? JsonPrimitive)?.content.orEmpty() } }
                } else com.archstone.connect.ui.leads.ImportFile.parseCsv(bytes.toString(Charsets.UTF_8))
                if (parsed.isEmpty()) error("The file has no rows under its header line.")
                raw = parsed
                map.clear(); map.putAll(InventoryRules.guessColumns(parsed.first().keys.toList()))
            } catch (e: CancellationException) { throw e } catch (e: Throwable) { raw = emptyList(); fileError = e.message ?: "Could not read that file." }
        }
    }
    val rows = InventoryRules.sheetRows(raw, map)
    val send: (Boolean, (JsonElement) -> Unit) -> Unit = { save, done ->
        val body = jObj("tower" to jStr(tower.trim()), "rows" to jArr(rows.map { r -> JsonObject(r.mapValues { JsonPrimitive(it.value) }) }), "preview" to JsonPrimitive(!save))
        call(if (save) "Inventory updated" else null, { api.post("/projects/$projectId/units/import", body) }, done)
    }
    CrmBottomSheet(onDismiss, title = "Upload inventory sheet", icon = CrmIcons.Upload) {
        SheetBody {
            TwoUp { a, b ->
                CrmButton(if (fileName.isEmpty()) "Choose Excel or CSV" else fileName, { pick.launch(arrayOf("text/*", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/octet-stream")) }, a, icon = CrmIcons.Upload)
                CrmTextField(tower, { tower = it.take(10); preview = null }, b, label = "Tower / wing")
            }
            Text(
                "Excel or CSV, one row per flat, like \"Inventory Sheet SOLD & UNSOLD\". Prices such as \"1,85,83,000 + Taxes\" are read as ₹1.86 Cr. SOLD becomes Sold and UNSOLD becomes Available. A basic rate (₹ per sq ft) with no price gives price = rate × area." +
                    if (!pricing) " Prices and rates in the sheet are not used: only an admin sets them." else "",
                style = CrmText.hint, color = Crm.colors.muted,
            )
            if (fileError.isNotEmpty()) ErrorNote(fileError)
            if (raw.isNotEmpty()) {
                Text("Match the columns (${raw.size} rows)", style = CrmText.label, color = Crm.colors.ink)
                InventoryRules.FIELDS.forEach { f ->
                    SelectBox(f.label + if (f.required) " *" else "", map[f.key].orEmpty(),
                        listOf("" to if (f.required) "Choose a column" else "Not in this file") + columns.map { it to it },
                        { v -> if (v.isEmpty()) map.remove(f.key) else map[f.key] = v; preview = null })
                }
            }
            preview?.let { p ->
                CrmCard(padding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("If you save: ${p.i("create")} new flats, ${p.i("update")} changed, ${p.i("unchanged")} already right.", style = CrmText.label, color = Crm.colors.ink)
                        Text("${p.i("available")} available and ${p.i("sold")} sold in the sheet.", style = CrmText.hint, color = Crm.colors.muted)
                        if (p.i("rate_mismatch") > 0) Text("On ${p.i("rate_mismatch")} rows the price is not rate × area (it may include floor rise): the sheet's price is kept and the basic rate left blank.", style = CrmText.hint, color = Crm.colors.muted)
                        if (p.i("prices_ignored") > 0) Text("Prices or rates on ${p.i("prices_ignored")} rows were not used: only an admin sets them.", style = CrmText.hint, color = Crm.colors.muted)
                        val kept = p.o()["kept"].a
                        if (kept.isNotEmpty()) Text("Left as they are (${kept.size}): ${kept.take(8).joinToString(", ") { "${it.s("flat").orEmpty()} (${it.s("reason").orEmpty()})" }}${if (kept.size > 8) "…" else ""}", style = CrmText.hint, color = Crm.colors.muted)
                        val problems = p.o()["problems"].a
                        if (problems.isNotEmpty()) {
                            Text("${InventoryRules.plural(problems.size, "row")} skipped:", style = CrmText.label, color = Crm.colors.dangerInk)
                            problems.take(10).forEach { pr -> Text("Row ${pr.l("row") ?: 0}${pr.s("flat")?.let { " ($it)" }.orEmpty()}: ${pr.s("reason").orEmpty()}", style = CrmText.hint, color = Crm.colors.muted) }
                        }
                    }
                }
            }
        }
        val pv = preview
        if (pv == null) SheetActions("Check the sheet", { send(false) { preview = it } }, secondary = "Cancel", onSecondary = onDismiss, enabled = map["flat"] != null && rows.isNotEmpty(), loading = busy)
        else SheetActions("Save to inventory", { send(true) { onDone() } }, secondary = "Cancel", onSecondary = onDismiss, enabled = pv.i("create") > 0 || pv.i("update") > 0, loading = busy)
    }
}

private fun JsonElement?.o(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())

// ---------------- Edit one flat ----------------

/** Edit flat (web EditUnitForm), shown inside the flat sheet for inventory.manage. */
@Composable
fun EditFlatForm(api: OpsApi, u: Flat, pricing: Boolean, onDone: () -> Unit, onCancel: () -> Unit) {
    val f = remember(u.id) {
        mutableStateMapOf(
            "number" to u.number, "configuration" to u.configuration.orEmpty(), "carpet" to numText(u.carpetSqft), "saleable" to numText(u.saleableSqft),
            "price" to numText(u.priceLakhs), "rate" to numText(u.ratePsf), "facing" to u.facing.orEmpty(),
            "status" to if (u.status in InventoryRules.MANUAL_STATUSES) u.status else "", "note" to u.note.orEmpty(),
        )
    }
    val (busy, call) = rememberCall()
    val rate = InventoryRules.num(f["rate"].orEmpty())
    val worked = InventoryRules.priceFromRate(rate, InventoryRules.num(f["saleable"].orEmpty()), InventoryRules.num(f["carpet"].orEmpty()))
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Hairline()
        TwoUp { a, b ->
            CrmTextField(f["number"].orEmpty(), { f["number"] = it.take(12) }, a, label = "Flat number")
            CrmTextField(f["configuration"].orEmpty(), { f["configuration"] = it.take(40) }, b, label = "Type", placeholder = "2 BHK")
        }
        TwoUp { a, b ->
            NumberField(f["carpet"].orEmpty(), { f["carpet"] = it }, "Carpet (sq ft)", a)
            NumberField(f["saleable"].orEmpty(), { f["saleable"] = it }, "Saleable (sq ft)", b)
        }
        if (pricing) {
            NumberField(f["rate"].orEmpty(), { f["rate"] = it }, "Basic rate (₹ per sq ft)", placeholder = "e.g. 15900", decimal = false)
            if (rate != null) {
                Text("Price (₹ lakhs, excl. taxes)", style = CrmText.label, color = Crm.colors.ink)
                val area = InventoryRules.num(f["saleable"].orEmpty()) ?: InventoryRules.num(f["carpet"].orEmpty())
                Text(if (worked != null && area != null) "${SalesFormat.lakhs(worked)} = ${SalesFormat.inr(rate)} × ${BookingRules.num(area)} sq ft" else "Add the area to work out the price",
                    style = CrmText.body, color = Crm.colors.ink)
            } else NumberField(f["price"].orEmpty(), { f["price"] = it }, "Price (₹ lakhs, excl. taxes)")
        }
        CrmTextField(f["facing"].orEmpty(), { f["facing"] = it.take(30) }, label = "Facing", placeholder = "e.g. East, garden")
        if (f["status"].orEmpty().isNotEmpty() || u.status in InventoryRules.MANUAL_STATUSES) {
            SelectBox("Status", f["status"].orEmpty(), InventoryRules.MANUAL_STATUSES.map { it to it }, { f["status"] = it })
        } else Text("Status is ${u.status}; change it from the hold or booking.", style = CrmText.hint, color = Crm.colors.muted)
        if (!pricing) Text("Price ${SalesFormat.lakhs(u.priceLakhs)}${u.ratePsf?.let { " at ${SalesFormat.inr(it)} / sq ft" }.orEmpty()}. Only an admin changes prices and the basic rate.", style = CrmText.hint, color = Crm.colors.muted)
        CrmTextField(f["note"].orEmpty(), { f["note"] = it.take(300) }, label = "Note", singleLine = false, minLines = 2)
        SheetActions("Save flat", { call("Flat saved", { api.patch("/units/${u.id}", InventoryRules.editBody(u, f, pricing)) }) { onDone() } },
            secondary = "Back", onSecondary = onCancel, enabled = f["number"].orEmpty().isNotBlank(), loading = busy)
    }
}

// ---------------- Change many flats ----------------

/** Change flats (web BulkEditModal): the shown flats, optionally some floors; Check, then Save changes. */
@Composable
fun BulkChangeSheet(api: OpsApi, projectId: Long, units: List<Flat>, pricing: Boolean, onDismiss: () -> Unit, onDone: () -> Unit) {
    val f = remember { mutableStateMapOf("from" to "", "to" to "", "configuration" to "", "status" to "", "price" to "", "rate" to "", "mode" to "", "value" to "") }
    var preview by remember { mutableStateOf<JsonElement?>(null) }
    val (busy, call) = rememberCall()
    val picked = InventoryRules.pickFloors(units, f["from"].orEmpty(), f["to"].orEmpty())
    val reset: (Map<String, String>) -> Unit = { patch -> f.putAll(patch); preview = null }
    val pricingChange = f["price"].orEmpty().isNotEmpty() || f["rate"].orEmpty().isNotEmpty() || (f["mode"].orEmpty().isNotEmpty() && f["value"].orEmpty().isNotEmpty())
    val nothing = f["configuration"].orEmpty().isEmpty() && f["status"].orEmpty().isEmpty() && !pricingChange
    val body: (Boolean) -> JsonObject = { isPreview ->
        jObj(
            "ids" to jArr(picked.map { jNum(it.id) }), "preview" to JsonPrimitive(isPreview),
            "set" to jObjOmit(
                "configuration" to f["configuration"]?.takeIf { it.isNotEmpty() }?.let { jStr(it) },
                "status" to f["status"]?.takeIf { it.isNotEmpty() }?.let { jStr(it) },
                "price_lakhs" to InventoryRules.num(f["price"].orEmpty())?.let { jNum(it) },
                "rate_psf" to InventoryRules.num(f["rate"].orEmpty())?.let { jNum(it) },
            ),
            "price_change" to (if (f["mode"].orEmpty().isNotEmpty() && InventoryRules.num(f["value"].orEmpty()) != null)
                jObj("mode" to jStr(f["mode"]), "value" to jNum(InventoryRules.num(f["value"].orEmpty()))) else kotlinx.serialization.json.JsonNull),
        )
    }
    CrmBottomSheet(onDismiss, title = "Change ${InventoryRules.plural(picked.size, "flat")}", icon = CrmIcons.Pencil) {
        SheetBody {
            Text("The flats shown with the page's filters (type, status, tower). Narrow to some floors if needed. Booked and held flats are never changed.", style = CrmText.hint, color = Crm.colors.muted)
            TwoUp { a, b ->
                NumberField(f["from"].orEmpty(), { reset(mapOf("from" to it)) }, "From floor", a, decimal = false)
                NumberField(f["to"].orEmpty(), { reset(mapOf("to" to it)) }, "To floor", b, decimal = false)
            }
            TwoUp { a, b ->
                CrmTextField(f["configuration"].orEmpty(), { reset(mapOf("configuration" to it.take(40))) }, a, label = "New type", placeholder = "Keep")
                SelectBox("New status", f["status"].orEmpty(), listOf("" to "Keep") + InventoryRules.MANUAL_STATUSES.map { it to it }, { reset(mapOf("status" to it)) }, b)
            }
            if (pricing) {
                TwoUp { a, b ->
                    NumberField(f["rate"].orEmpty(), { reset(mapOf("rate" to it, "price" to "", "mode" to "", "value" to "")) }, "Set basic rate (₹/sq ft)", a, decimal = false)
                    NumberField(f["price"].orEmpty(), { reset(mapOf("price" to it, "rate" to "", "mode" to "", "value" to "")) }, "Or set price (₹ lakhs)", b)
                }
                TwoUp { a, b ->
                    SelectBox("Or change price", f["mode"].orEmpty(), listOf("" to "No change", "per_sqft" to "₹ per sq ft (saleable)", "percent" to "Percent"),
                        { reset(mapOf("mode" to it, "price" to "", "rate" to "")) }, a)
                    NumberField(f["value"].orEmpty(), { reset(mapOf("value" to it)) }, if (f["mode"] == "percent") "By % (e.g. 3 or -2)" else "By ₹/sq ft (e.g. 200)", b, enabled = f["mode"].orEmpty().isNotEmpty())
                }
                Text("A basic rate sets price = rate × area (saleable, else carpet). Flats with a basic rate keep it in step when the price changes; setting a price by hand clears the rate.", style = CrmText.hint, color = Crm.colors.muted)
            } else Text("Prices and basic rates are changed by an admin.", style = CrmText.hint, color = Crm.colors.muted)
            preview?.let { p ->
                CrmCard(padding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val kept = p.o()["kept"].a.size
                        Text("${p.i("changed")} flats will change.${if (kept > 0) " $kept left alone (booked or held)." else ""}${if (p.i("no_area") > 0) " ${p.i("no_area")} have no area, so their price stays." else ""}",
                            style = CrmText.label, color = Crm.colors.ink)
                        if (pricingChange) p.o()["plan"].a.take(30).forEach { r ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${r.s("flat").orEmpty()}: ${SalesFormat.lakhs(r.d("old_price"))} → ", style = CrmText.hint, color = Crm.colors.muted)
                                Pill(SalesFormat.lakhs(r.d("new_price")), Tone.Brand)
                                if (r.d("old_rate") != null || r.d("new_rate") != null) Text(" · rate ${r.d("old_rate")?.let { SalesFormat.inr(it) } ?: "—"} → ${r.d("new_rate")?.let { SalesFormat.inr(it) } ?: "—"}", style = CrmText.hint, color = Crm.colors.muted)
                            }
                        }
                    }
                }
            }
        }
        val pv = preview
        if (pv == null) SheetActions("Check", { call(null, { api.post("/projects/$projectId/units/bulk", body(true)) }) { preview = it } },
            secondary = "Cancel", onSecondary = onDismiss, enabled = !nothing && picked.isNotEmpty(), loading = busy)
        else SheetActions("Save changes", { call("Flats updated", { api.post("/projects/$projectId/units/bulk", body(false)) }) { onDone() } },
            secondary = "Cancel", onSecondary = onDismiss, enabled = pv.i("changed") > 0, loading = busy)
    }
}

// ---------------- Erase: one flat, the shown flats, the project ----------------

/** Delete flat (web ConfirmErase for one unit): POST /erase/units with its id. */
@Composable
fun DeleteFlatSheet(api: OpsApi, u: Flat, onDismiss: () -> Unit, onDone: () -> Unit) {
    val (busy, call) = rememberCall()
    EraseSheet("Delete flat ${u.tower}-${u.number}", onDismiss, { call("Erased", { api.post("/erase/units", jObj("ids" to jArr(listOf(jNum(u.id))))) }) { onDone() } }, busy) {
        Text(
            if (u.bookingId != null) "This flat has a booking record. Erase the booking first; the server will refuse otherwise."
            else "The flat is removed from the inventory${if (u.status == "Hold") ", including its hold for ${u.leadName.orEmpty()}" else ""}. Customers are not deleted.",
            style = CrmText.body, color = Crm.colors.ink,
        )
    }
}

/** "Delete N shown flats" (web bulkDelete): preview first, then the word DELETE. */
@Composable
fun DeleteShownFlatsSheet(api: OpsApi, units: List<Flat>, preview: JsonElement, onDismiss: () -> Unit, onDone: () -> Unit) {
    val (busy, call) = rememberCall()
    val count = preview.i("count")
    val held = preview.i("held")
    val approvals = preview.i("approvals")
    val blocked = preview.o()["blocked"].a.mapNotNull { (it as? JsonPrimitive)?.content }
    EraseSheet("Delete ${InventoryRules.plural(count, "flat")}", onDismiss, { call("Erased", { api.post("/erase/units", jObj("ids" to jArr(units.map { jNum(it.id) }))) }) { onDone() } }, busy, word = "DELETE") {
        Text(
            "Every flat shown with the current filters is removed: ${InventoryRules.plural(count, "flat")}${if (held > 0) ", $held on hold" else ""}" +
                "${if (approvals > 0) ", and ${InventoryRules.plural(approvals, "approval request")} for them" else ""}. Customers are not deleted.",
            style = CrmText.body, color = Crm.colors.ink,
        )
        if (blocked.isNotEmpty()) Text(
            "${blocked.size} of them have a booking record (${blocked.take(6).joinToString(", ")}${if (blocked.size > 6) "…" else ""}). Erase those bookings first, or filter them out; otherwise nothing is deleted.",
            style = CrmText.label, color = Crm.colors.dangerInk,
        )
    }
}

/** Delete project (web deleteProject): GET /erase/projects/:id preview, then type the project's name. */
@Composable
fun DeleteProjectSheet(api: OpsApi, project: Project, preview: JsonElement, onDismiss: () -> Unit, onDone: () -> Unit) {
    val (busy, call) = rememberCall()
    val units = preview.i("units")
    val visits = preview.i("visits")
    val customers = preview.i("customers")
    val bookings = preview.i("bookings")
    EraseSheet("Delete project ${project.name}", onDismiss, { call("Erased", { api.post("/erase/projects/${project.id}", jObj("confirm_name" to jStr(project.name))) }) { onDone() } }, busy, word = project.name) {
        EraseLine("${InventoryRules.plural(units, "flat")} and ${InventoryRules.plural(visits, "site visit")} are removed.")
        EraseLine("${InventoryRules.plural(customers, "customer")} stay, without a project.")
        if (bookings > 0) Text(
            "${InventoryRules.plural(bookings, "booking record")} ${if (bookings == 1) "depends" else "depend"} on this project. Erase ${if (bookings == 1) "it" else "them"} first.",
            style = CrmText.label, color = Crm.colors.dangerInk,
        )
    }
}

/** The red text buttons that open an erase window (web EraseButton). */
@Composable
fun EraseButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, loading: Boolean = false) {
    CrmButton(label, onClick, modifier, ButtonVariant.Danger, ButtonSize.Sm, icon = CrmIcons.Trash2, loading = loading)
}
