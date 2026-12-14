package com.archstone.connect

/** App update check against GET /public/app-info (server/routes/mobileApp.ts). */
object UpdateCheck {
    /** "2.0" vs "1.5": compares dotted numbers; anything that isn't a number counts as 0. */
    fun compare(a: String, b: String): Int {
        val x = a.trim().split('.', '-', ' ').map { it.toIntOrNull() ?: 0 }
        val y = b.trim().split('.', '-', ' ').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    fun isNewer(server: String?, installed: String): Boolean = !server.isNullOrBlank() && compare(server, installed) > 0
}
