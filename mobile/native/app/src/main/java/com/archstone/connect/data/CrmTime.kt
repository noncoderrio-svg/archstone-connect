package com.archstone.connect.data

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The CRM's times: DB strings `YYYY-MM-DD HH:MM:SS` in UTC without a `Z`, sometimes ISO. */
object CrmTime {
    private val DB = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val SHOW = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH)

    fun parse(s: String?): Instant? {
        if (s.isNullOrBlank()) return null
        return runCatching { LocalDateTime.parse(s.trim().take(19), DB).toInstant(ZoneOffset.UTC) }.getOrNull()
            ?: runCatching { Instant.parse(s.trim()) }.getOrNull()
    }

    /** For sending: tasks `due_at`, snooze `due_at` (UTC, the server checks the pattern). */
    fun toDb(t: Instant): String = DB.format(t.atOffset(ZoneOffset.UTC))

    fun friendly(s: String?, zone: ZoneId = ZoneId.systemDefault()): String =
        parse(s)?.let { SHOW.format(it.atZone(zone)).replace("AM", "am").replace("PM", "pm") } ?: (s ?: "")
}
