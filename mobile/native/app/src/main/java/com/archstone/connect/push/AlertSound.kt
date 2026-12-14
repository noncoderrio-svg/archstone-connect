package com.archstone.connect.push

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import com.archstone.connect.AppVisibility
import com.archstone.connect.ArchstoneApplication
import com.archstone.connect.R
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Plays the sound each person chose in the CRM for a phone alert: a built-in CRM sound or one an admin uploaded.
 * Ported 1:1 from app 1.5. Never on silent, vibrate or Do Not Disturb, never during the CRM's quiet hours (the CRM then
 * sends "none"), at most once every two seconds, and not while a CRM web page is open in the app (it plays its own).
 */
object AlertSound {
    private const val MIN_GAP_MS = 2000L
    private const val MAX_UPLOAD_BYTES = 1024 * 1024
    private var lastPlayed = 0L

    private val BUILTIN = mapOf(
        "chime" to R.raw.crm_chime, "pop" to R.raw.crm_pop, "bell" to R.raw.crm_bell, "visit" to R.raw.crm_visit,
        "knock" to R.raw.crm_knock, "success" to R.raw.crm_success, "ping" to R.raw.crm_ping, "glow" to R.raw.crm_glow,
    )

    /** What an older CRM that sends no sound gets: the default for that kind of alert. */
    fun fallbackFor(kind: String?): String = when (kind) {
        "new_lead" -> "builtin:chime"
        "message" -> "builtin:pop"
        "followup", "overdue", "team" -> "builtin:bell"
        else -> "builtin:ping"
    }

    fun volumeOf(value: String?): Float = (value ?: "70").toIntOrNull()?.coerceIn(0, 100)?.div(100f) ?: 0.7f

    fun play(context: Context, data: Map<String, String>) {
        try {
            val choice = data["sound"].takeUnless { it.isNullOrEmpty() } ?: fallbackFor(data["kind"])
            if (choice == "none") return
            if (!allowedNow(context)) return
            synchronized(this) {
                val now = System.currentTimeMillis()
                if (now - lastPlayed < MIN_GAP_MS) return
                lastPlayed = now
            }
            val volume = volumeOf(data["volume"])
            val fallback = builtin(context, fallbackFor(data["kind"]).removePrefix("builtin:"))
            when {
                choice.startsWith("builtin:") -> start(context, builtin(context, choice.removePrefix("builtin:")), volume)
                choice.startsWith("upload:") -> {
                    val file = uploaded(context, choice.removePrefix("upload:"), data["sound_v"], data["sound_url"])
                    // A file this phone cannot play is removed, and the built-in sound for this alert plays instead.
                    if (file == null || !start(context, Uri.fromFile(file), volume)) {
                        file?.delete()
                        start(context, fallback, volume)
                    }
                }
            }
        } catch (_: Exception) {
            // A sound is a bonus; the alert itself has been shown already.
        }
    }

    private fun allowedNow(context: Context): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audio != null && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        val nm = context.getSystemService(NotificationManager::class.java)
        return nm == null || nm.currentInterruptionFilter <= NotificationManager.INTERRUPTION_FILTER_ALL
    }

    private fun builtin(context: Context, key: String): Uri =
        Uri.parse("android.resource://${context.packageName}/${BUILTIN[key] ?: R.raw.crm_ping}")

    private fun start(context: Context, uri: Uri, volume: Float): Boolean {
        val player = MediaPlayer()
        return try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            player.setDataSource(context, uri)
            player.setVolume(volume, volume)
            player.setOnCompletionListener { it.release() }
            player.setOnErrorListener { mp, _, _ -> mp.release(); true }
            player.prepare()
            player.start()
            true
        } catch (_: Exception) {
            player.release()
            false
        }
    }

    /** An uploaded sound, downloaded once with the person's CRM sign-in, only from the company CRM's own address. */
    private fun uploaded(context: Context, id: String, version: String?, url: String?): File? {
        if (!id.matches(Regex("\\d{1,9}")) || version == null || !version.matches(Regex("[a-f0-9]{1,32}"))) return null
        val graph = (context.applicationContext as? ArchstoneApplication)?.graph ?: return null
        if (url == null || !graph.isCrmAddress(url)) return null
        val dir = File(context.filesDir, "crm-sounds")
        val file = File(dir, "$id-$version.snd")
        if (file.isFile && file.length() > 0) return file
        var conn: HttpURLConnection? = null
        return try {
            if (!dir.isDirectory && !dir.mkdirs()) return null
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                graph.cookieHeader(url)?.let { setRequestProperty("Cookie", it) }
            }
            if (conn.responseCode != 200) return null
            val part = File(dir, "$id.part")
            conn.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_UPLOAD_BYTES) { out.close(); part.delete(); return null }
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (!part.renameTo(file)) return null
            dir.listFiles { _, name -> name.startsWith("$id-") && name.endsWith(".snd") && name != file.name }?.forEach { it.delete() }
            file
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
