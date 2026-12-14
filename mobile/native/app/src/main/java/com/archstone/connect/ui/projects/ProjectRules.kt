package com.archstone.connect.ui.projects

import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session

/** The rules of web Projects.tsx (project list and the flat window), plain so they are tested on the JVM. */
object ProjectRules {
    data class Filters(val q: String = "", val type: String = "", val location: String = "", val stock: String = "", val rera: String = "", val sort: String = "") {
        val active get() = listOf(type, location, stock, rera).count { it.isNotEmpty() } + (if (sort.isNotEmpty()) 1 else 0)
        fun with(key: String, value: String) = when (key) {
            "type" -> copy(type = value); "location" -> copy(location = value); "stock" -> copy(stock = value)
            "rera" -> copy(rera = value); "sort" -> copy(sort = value); else -> this
        }
        fun values() = mapOf("type" to type, "location" to location, "stock" to stock, "rera" to rera, "sort" to sort)
    }

    fun filter(all: List<Project>, f: Filters): List<Project> {
        val rows = all.filter { p ->
            matchesSearch(f.q, listOf(p.name, p.location, p.configuration)) &&
                (f.type.isEmpty() || p.type == f.type) &&
                (f.location.isEmpty() || p.location == f.location) &&
                (f.stock.isEmpty() || when (f.stock) {
                    "available" -> p.availableUnits > 0
                    "none" -> p.totalUnits == 0
                    else -> p.totalUnits > 0 && p.availableUnits == 0
                }) &&
                (f.rera.isEmpty() || (if (f.rera == "missing") p.reraNumber.isBlank() else p.reraNumber.isNotBlank()))
        }
        return when (f.sort) {
            "price_low" -> rows.sortedBy { it.priceFromLakhs ?: Double.MAX_VALUE }
            "price_high" -> rows.sortedByDescending { it.priceFromLakhs ?: -1.0 }
            "available" -> rows.sortedByDescending { it.availableUnits }
            else -> rows
        }
    }

    /** The card's accent: sold out = muted, MahaRERA added = ok, missing = warn. */
    fun projectTone(p: Project): Tone = when {
        p.totalUnits > 0 && p.availableUnits == 0 -> Tone.Slate
        p.reraNumber.isNotBlank() -> Tone.Ok
        else -> Tone.Warn
    }

    fun soldOrHeldPercent(p: Project) = if (p.totalUnits > 0) Math.round((p.totalUnits - p.availableUnits) * 100.0 / p.totalUnits).toInt() else 0

    // ---------- Units ----------
    data class UnitFilters(val q: String = "", val status: String = "", val tower: String = "", val configuration: String = "", val budget: String = "") {
        val active get() = listOf(status, tower, configuration, budget).count { it.isNotEmpty() }
        fun with(key: String, value: String) = when (key) {
            "status" -> copy(status = value); "tower" -> copy(tower = value); "configuration" -> copy(configuration = value)
            "budget" -> copy(budget = value); else -> this
        }
        fun values() = mapOf("status" to status, "tower" to tower, "configuration" to configuration, "budget" to budget)
    }

    fun filterUnits(all: List<Flat>, f: UnitFilters): List<Flat> = all.filter { u ->
        matchesSearch(f.q, listOf(u.number)) &&
            (f.status.isEmpty() || u.status == f.status) &&
            (f.tower.isEmpty() || u.tower == f.tower) &&
            (f.configuration.isEmpty() || u.configuration == f.configuration) &&
            (f.budget.isEmpty() || u.priceLakhs.let { p ->
                p != null && when (f.budget) { "lt100" -> p < 100; "100-200" -> p in 100.0..200.0; else -> p > 200 }
            })
    }

    /** Tower → floors (top floor first, as the server sorts) → flats. */
    fun towers(units: List<Flat>): Map<String, Map<Int, List<Flat>>> =
        units.groupBy { it.tower }.mapValues { (_, list) -> list.groupBy { it.floor } }

    fun unitTone(status: String): Tone = when (status) {
        "Available" -> Tone.Ok
        "Hold" -> Tone.Warn
        else -> Tone.Slate
    }

    /** "2 BHK" → "2B", as on the web's flat buttons. */
    fun shortConfig(c: String?) = c?.replace(" BHK", "B").orEmpty()

    // ---------- What a person may do with one flat (web UnitModal) ----------
    data class UnitRights(val hold: Boolean, val book: Boolean, val changeCustomer: Boolean, val release: Boolean)

    fun rights(s: Session, u: Flat): UnitRights {
        val holder = u.heldBy != null && u.heldBy == s.user.id
        val manage = s.can("inventory.manage")
        return UnitRights(
            hold = s.can("unit.hold") && u.status == "Available",
            book = s.can("unit.book") && (u.status == "Available" || (u.status == "Hold" && !u.pendingBooking)) && !u.hasBooking,
            changeCustomer = !u.hasBooking && (
                (u.status == "Hold" && !u.pendingBooking && (holder || manage)) ||
                    (u.status in setOf("Booked", "Sold") && s.can("unit.book"))
                ),
            release = u.status == "Hold" && (manage || holder),
        )
    }

    /** An admin's booking is final at once; anyone else's goes to an approver. */
    fun bookNote(isAdmin: Boolean) =
        if (isAdmin) "As an admin, this books the flat at once." else "This goes to an approver. You cannot approve your own request."
}
