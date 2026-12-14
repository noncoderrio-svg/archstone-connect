package com.archstone.connect.ui.shell.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** Bytes so far and in all (0 when the server didn't say). */
data class Progress(val done: Long, val total: Long) {
    val fraction: Float? get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
}

/** What the installer said. */
sealed interface InstallResult {
    data object Done : InstallResult
    data object NeedsPermission : InstallResult
    data class Failed(val message: String) : InstallResult
}

/** What the update screen needs from the installer side (a fake in tests). */
interface Updater {
    fun canInstall(): Boolean
    fun allowInstallsIntent(): Intent
    suspend fun download(version: String, onProgress: (Progress) -> Unit): File
    suspend fun install(file: File): InstallResult
}

/**
 * The in-app update (contract C.5): download the new APK from the CRM (GET /app/download, the same file the web
 * download page serves) with progress, check it is this app, then hand it to Android's own installer
 * (PackageInstaller session; Android shows its confirmation, and refuses a file signed with another key).
 * Needs `REQUEST_INSTALL_PACKAGES` in the manifest; the person allows "Install unknown apps" once.
 */
class AppUpdater(private val context: Context, private val http: OkHttpClient, private val downloadUrl: String) : Updater {
    private val dir get() = File(context.cacheDir, "updates").apply { mkdirs() }

    override fun canInstall(): Boolean = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** The "Install unknown apps" switch for this app. */
    override fun allowInstallsIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Downloads to the app's cache; a part-file is kept apart so a broken download is never installed. */
    override suspend fun download(version: String, onProgress: (Progress) -> Unit): File = withContext(Dispatchers.IO) {
        dir.listFiles()?.forEach { it.delete() } // only one update file at a time
        val safe = version.replace(Regex("[^\\w.-]"), "")
        val part = File(dir, "Archstone-Connect-$safe.apk.part")
        val done = File(dir, "Archstone-Connect-$safe.apk")
        http.newCall(Request.Builder().url(downloadUrl).build()).execute().use { res ->
            if (!res.isSuccessful) throw IOException(if (res.code == 404) "The new version isn't on the CRM yet. Ask your administrator." else "Download failed (${res.code}). Try again.")
            val body = res.body ?: throw IOException("Download failed. Try again.")
            val total = body.contentLength()
            body.byteStream().use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var sum = 0L
                    var last = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sum += n
                        if (sum - last > 128 * 1024 || sum == total) { last = sum; onProgress(Progress(sum, total)) }
                    }
                    onProgress(Progress(sum, total))
                }
            }
        }
        if (!isThisApp(part)) { part.delete(); throw IOException("That file is not an Archstone Connect update.") }
        part.renameTo(done)
        done
    }

    /** The file's package name must be ours (Android also checks the signing key when installing). */
    fun isThisApp(file: File): Boolean = runCatching {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageArchiveInfo(file.path, 0)
        info?.packageName == context.packageName
    }.getOrDefault(false)

    /**
     * Gives the APK to Android's installer. Returns when Android has the file and has shown its confirmation (the
     * result of the confirmation itself arrives as the app restarting into the new version, or nothing if cancelled).
     */
    override suspend fun install(file: File): InstallResult = withContext(Dispatchers.IO) {
        if (!canInstall()) return@withContext InstallResult.NeedsPermission
        try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                file.inputStream().use { input ->
                    session.openWrite("base.apk", 0, file.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                registerStatusReceiver()
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pi = PendingIntent.getBroadcast(context, id, Intent(ACTION_STATUS).setPackage(context.packageName), flags)
                session.commit(pi.intentSender)
            }
            InstallResult.Done
        } catch (e: SecurityException) {
            InstallResult.NeedsPermission
        } catch (e: Exception) {
            InstallResult.Failed("Couldn't start the installer. Try again.")
        }
    }

    private fun registerStatusReceiver() {
        if (receiverOn) return
        receiverOn = true
        ContextCompat.registerReceiver(context.applicationContext, StatusReceiver, IntentFilter(ACTION_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Android asks the person to confirm: show its screen. Other statuses need nothing from the app. */
    private object StatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
    }

    companion object {
        const val ACTION_STATUS = "com.archstone.connect.UPDATE_STATUS"
        @Volatile private var receiverOn = false

        /** Shown before downloading: "12.4 MB". */
        fun sizeText(bytes: Long): String = when {
            bytes <= 0 -> ""
            bytes < 1024 * 1024 -> "${(bytes + 1023) / 1024} KB"
            else -> String.format(java.util.Locale.ENGLISH, "%.1f MB", bytes / (1024.0 * 1024.0))
        }

        @Suppress("unused") private fun hasPermission(context: Context) =
            context.checkSelfPermission("android.permission.REQUEST_INSTALL_PACKAGES") == PackageManager.PERMISSION_GRANTED
    }
}
