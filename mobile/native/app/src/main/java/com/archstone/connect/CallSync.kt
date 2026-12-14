package com.archstone.connect

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.archstone.callsync.LoginActivity
import com.archstone.callsync.Store

/**
 * The built-in CRM Call Sync, opened the same way app 1.5 did from the Account page's bridge (openCallSync):
 * signed out with a pairing code → call sync's sign-in screen with the code; otherwise its main screen.
 * The server address is always call sync's own DEFAULT_SERVER, never one from a page.
 */
object CallSync {
    data class Status(val signedIn: Boolean, val waitingForNotice: Boolean, val name: String, val separateApp: Boolean)

    fun status(context: Context): Status {
        val store = Store(context)
        val on = store.signedIn && store.token != null
        return Status(on, on && store.noticeGate, store.userName, separateAppInstalled(context))
    }

    fun open(context: Context, pairCode: String?) {
        val store = Store(context)
        val signedIn = store.signedIn && store.token != null
        val intent = if (!signedIn && !pairCode.isNullOrEmpty()) {
            Intent(context, LoginActivity::class.java)
                .putExtra(LoginActivity.EXTRA_PAIR_CODE, pairCode)
                .putExtra(LoginActivity.EXTRA_SERVER, com.archstone.callsync.BuildConfig.DEFAULT_SERVER)
        } else {
            Intent(context, com.archstone.callsync.MainActivity::class.java)
        }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun separateAppInstalled(context: Context) = try {
        context.packageManager.getPackageInfo("com.archstone.callsync", 0); true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
