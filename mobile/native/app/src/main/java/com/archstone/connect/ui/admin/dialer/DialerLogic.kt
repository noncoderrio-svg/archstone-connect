package com.archstone.connect.ui.admin.dialer

/** Pure rules of web pages/Dialer.tsx (calling lists), unit-tested. */
object DialerLogic {
    data class Field(val key: String, val label: String, val guess: Regex, val required: Boolean = false)

    /** The fields a calling list can fill, and the column names that usually hold them (web LIST_FIELDS). */
    val LIST_FIELDS = listOf(
        Field("phone", "Phone", Regex("^(phone|mobile|mobile_?no|mobile_?number|phone_?number|contact|contact_?no|number|whatsapp|cell)$", RegexOption.IGNORE_CASE), true),
        Field("name", "Name", Regex("^(name|full_?name|customer|customer_?name|client|client_?name|lead_?name)$", RegexOption.IGNORE_CASE)),
        Field("email", "Email", Regex("^(e-?mail|email_?id|mail)$", RegexOption.IGNORE_CASE)),
        Field("configuration", "Configuration", Regex("^(config|configuration|bhk|unit|requirement)$", RegexOption.IGNORE_CASE)),
        Field("budget_lakhs", "Budget (lakhs)", Regex("^(budget|budget_?lakhs|budget_?\\(lakhs\\))$", RegexOption.IGNORE_CASE)),
        Field("preferred_location", "Location", Regex("^(location|area|city|locality|preferred_?location)$", RegexOption.IGNORE_CASE)),
        Field("notes", "Notes", Regex("^(notes?|remarks?|comments?)$", RegexOption.IGNORE_CASE)),
    )

    val KINDS = listOf("CP" to "CP list", "Database" to "Database", "Event" to "Event", "Other" to "Other")

    val IDLE_NEW = listOf(
        "0" to "Move their untouched numbers only when switched off", "2" to "Also after 2 idle office hours",
        "4" to "Also after 4 idle office hours", "8" to "Also after a full idle office day",
    )
    val IDLE_EDIT = listOf(
        "0" to "Move only when switched off or taken off", "2" to "Also after 2 idle office hours",
        "4" to "Also after 4 idle office hours", "8" to "Also after a full idle office day",
    )

    /** The same rule the server uses, so the preview can mark numbers that will be rejected. */
    fun looksValid(raw: String): Boolean {
        val digits = raw.replace(Regex("[^\\d+]"), "")
        val plain = digits.removePrefix("+")
        return Regex("^(0|91)?[6-9]\\d{9}$").matches(plain) || (digits.startsWith("+") && Regex("^\\+\\d{8,15}$").matches(digits))
    }

    /** web lib/format parseCsv: quoted cells, "" escapes, header keys lower-cased with spaces as underscores. */
    fun parseCsv(text: String): List<Map<String, String>> {
        val rows = mutableListOf<List<String>>()
        var cell = StringBuilder()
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
                ',' -> { row.add(cell.toString()); cell = StringBuilder() }
                '\n' -> { row.add(cell.toString().removeSuffix("\r")); rows.add(row); row = mutableListOf(); cell = StringBuilder() }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString().removeSuffix("\r")); rows.add(row) }
        val header = rows.firstOrNull() ?: return emptyList()
        val keys = header.map { it.trim().lowercase().replace(Regex("\\s+"), "_") }
        return rows.drop(1).filter { r -> r.any { it.isNotBlank() } }
            .map { r -> keys.mapIndexed { idx, k -> k to (r.getOrNull(idx) ?: "").trim() }.toMap() }
    }

    /** Match columns by name; each column is used once. */
    fun guessColumns(columns: List<String>): Map<String, String> {
        val guessed = linkedMapOf<String, String>()
        for (f in LIST_FIELDS) {
            columns.firstOrNull { f.guess.matches(it) && it !in guessed.values }?.let { guessed[f.key] = it }
        }
        return guessed
    }

    /** Only the matched columns are sent, under the CRM's own names; blank cells are left out (phone always kept). */
    fun mapRows(raw: List<Map<String, String>>, map: Map<String, String>): List<Map<String, String>> {
        if (map["phone"].isNullOrEmpty()) return emptyList()
        return raw.map { r ->
            LIST_FIELDS.filter { !map[it.key].isNullOrEmpty() }
                .map { it.key to (r[map.getValue(it.key)] ?: "").trim() }
                .filter { (k, v) -> v.isNotEmpty() || k == "phone" }
                .toMap()
        }
    }

    data class Preview(val invalid: Int, val repeats: Int)

    fun preview(rows: List<Map<String, String>>): Preview {
        val valid = rows.filter { looksValid(it["phone"].orEmpty()) }.map { it["phone"].orEmpty().filter(Char::isDigit).takeLast(10) }
        return Preview(rows.size - valid.size, valid.size - valid.toSet().size)
    }

    /** "x numbers shared out now…" line under the people (web). */
    fun shareLine(rows: Int, agents: Int, rolling: Boolean, batch: Int, typed: Int): String = when {
        rolling -> "${minOf(rows, agents * batch)} numbers shared out now, the rest wait in the list and go out as people work."
        typed > 0 -> "${minOf(typed, rows)} by count, about ${maxOf(0, rows - typed)} shared equally (before repeats and invalid numbers are removed)."
        else -> "About ${(rows + agents - 1) / agents} each."
    }

    data class ListCard(
        val id: Long, val name: String, val kind: String?, val project: String?, val rolling: Boolean, val paused: Boolean,
        val total: Int, val untouched: Int, val waiting: Int, val interested: Int,
    ) {
        val worked get() = total - untouched
        val all get() = total + waiting
        val percent get() = if (all > 0) Math.round(worked * 100.0 / all).toInt() else 0
        val finished get() = total > 0 && untouched == 0 && waiting == 0
    }

    /** web filterRows for lists: search name/project, Project, Progress (open/done), Sort (newest/left/interested). */
    fun filterLists(lists: List<ListCard>, q: String, project: String, progress: String, sort: String): List<ListCard> {
        val needle = q.trim().lowercase()
        val out = lists.filter { l ->
            (needle.isEmpty() || l.name.lowercase().contains(needle) || l.project.orEmpty().lowercase().contains(needle)) &&
                (project.isEmpty() || l.project == project) &&
                (progress.isEmpty() || if (progress == "done") l.untouched == 0 else l.untouched > 0)
        }
        return when (sort) {
            "left" -> out.sortedByDescending { it.untouched }
            "interested" -> out.sortedByDescending { it.interested }
            else -> out
        }
    }

    /** Re-split: uncalled numbers available from the chosen holders. */
    fun available(holders: List<Triple<Long, Int, Int>>, from: Set<Long>): Int = holders.filter { it.first in from }.sumOf { it.second }
}
