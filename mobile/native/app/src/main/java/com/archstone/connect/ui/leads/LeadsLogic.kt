package com.archstone.connect.ui.leads

import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.Session

/** Reading an import file the way the web does (web/src/lib/format.ts parseCsv, Leads.tsx ImportModal). */
object ImportFile {
    const val TEMPLATE = "name,phone,email,project,configuration,budget_lakhs,notes\n"
    const val MAX_ROWS = 10_000
    const val NEEDS_COLUMNS = "The file needs \"name\" and \"phone\" columns."

    fun isXlsx(fileName: String): Boolean = fileName.lowercase().endsWith(".xlsx")

    /** CSV text -> rows keyed by the header (trimmed, lower case, spaces to _). Quotes and "" escapes as in Excel. */
    fun parseCsv(text: String): List<Map<String, String>> {
        val rows = mutableListOf<List<String>>()
        val cell = StringBuilder()
        var row = mutableListOf<String>()
        var quoted = false
        val input = text.removePrefix("﻿")
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (quoted) {
                if (c == '"' && i + 1 < input.length && input[i + 1] == '"') { cell.append('"'); i++ }
                else if (c == '"') quoted = false
                else cell.append(c)
            } else when (c) {
                '"' -> quoted = true
                ',' -> { row.add(cell.toString()); cell.clear() }
                '\n' -> { row.add(cell.toString().removeSuffix("\r")); rows.add(row); row = mutableListOf(); cell.clear() }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString().removeSuffix("\r")); rows.add(row) }
        val header = rows.firstOrNull() ?: return emptyList()
        val keys = header.map { it.trim().lowercase().replace(Regex("\\s+"), "_") }
        return rows.drop(1)
            .filter { r -> r.any { it.isNotBlank() } }
            .map { r -> keys.mapIndexed { idx, k -> k to (r.getOrNull(idx) ?: "").trim() }.toMap() }
    }

    /** null = fine; else the message to show (web: the same words). */
    fun problem(rows: List<Map<String, String>>): String? = when {
        rows.isEmpty() || "name" !in rows[0] || "phone" !in rows[0] -> NEEDS_COLUMNS
        rows.size > MAX_ROWS -> "That file has ${rows.size} rows. Import up to $MAX_ROWS at a time."
        else -> null
    }

    fun summary(r: ImportResult): String = "${r.created} added, ${r.duplicates} already existed, ${r.failed.size} failed."
}

/** Who may do what on the Leads page (web Leads.tsx `can(...)`); the server checks every one again. */
data class LeadsGates(
    val canAdd: Boolean,
    val canImport: Boolean,
    val canExport: Boolean,
    val canReassign: Boolean,
    /** Pick several leads (long press): anyone who works leads; view-only roles only look. */
    val canSelect: Boolean,
    val dialerOn: Boolean,
    /** Admins only: shared leads (who is on them, sharing). Nobody else gets a word about them. */
    val admin: Boolean = false,
) {
    companion object {
        fun of(s: Session) = LeadsGates(
            canAdd = s.can("lead.create"),
            canImport = s.can("lead.import"),
            canExport = s.can("lead.export"),
            canReassign = s.can("lead.reassign"),
            canSelect = !s.viewOnly,
            dialerOn = s.on("dialer"),
            admin = s.user.role == "admin",
        )
    }
}

object LeadsRules {
    /** People leads can go to (web: lead roles within this person's team; team_ids null = everyone). */
    fun assignees(dir: LeadsDirectory?): List<DirectoryUser> =
        dir?.users.orEmpty().filter { it.role in Session.LEAD_ROLES && (dir?.teamIds == null || it.id in dir.teamIds) }

    /** Stages a bulk move may choose: every stage but Booked (bookings go through an approved booking request). */
    fun bulkStages(stages: List<String>): List<String> = stages.filter { it != "Booked" }

    /** Stage pills: All first, then stages with leads (or the chosen one), like the web's CountTabs. */
    fun stageTabs(all: List<String>, counts: Map<String, Int>, chosen: String): List<Pair<String, Int>> =
        listOf("" to counts.values.sum()) + all.filter { (counts[it] ?: 0) > 0 || it == chosen }.map { it to (counts[it] ?: 0) }

    /** Call result pills: only results with leads (or the chosen one), in the web's DISPOSITIONS order. */
    fun resultTabs(dispositions: List<String>, counts: Map<String, Int>, chosen: String): List<Pair<String, Int>> =
        dispositions.filter { (counts[it] ?: 0) > 0 || it == chosen }.map { it to (counts[it] ?: 0) }

    /** Adds [label] to a lead's labels (max 12 on the server), or removes it. Null = nothing to change. */
    fun relabel(current: List<String>, label: String, add: Boolean): List<String>? = when {
        add && label in current -> null
        add && current.size >= 12 -> null
        add -> current + label
        label !in current -> null
        else -> current - label
    }

    /** The plain sentence after a bulk change: "3 leads moved to Contacted. 1 could not: This lead is not assigned to you." */
    fun bulkSummary(done: Int, verb: String, failures: List<String>): String {
        val head = if (done > 0) "$done ${if (done == 1) "lead" else "leads"} $verb." else "Nothing changed."
        if (failures.isEmpty()) return head
        val first = failures.first()
        return "$head ${failures.size} could not: $first"
    }

    /** A reason for moving protected leads must be at least 5 characters (web assign.ts). */
    fun reasonOk(reason: String) = reason.trim().length >= 5

    fun distributeMessage(r: DistributeResult): String =
        if (r.waiting > 0) "${r.assigned} assigned. ${r.waiting} are still waiting because no telecaller is available." else "${r.assigned} leads assigned."
}
