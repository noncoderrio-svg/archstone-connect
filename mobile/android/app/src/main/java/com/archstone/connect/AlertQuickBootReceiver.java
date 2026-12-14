package com.archstone.connect;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/**
 * Some phones (HTC, older Xiaomi) send QUICKBOOT_POWERON instead of BOOT_COMPLETED after a fast restart. It is not a
 * protected broadcast (any app could send it), so it acts only in the first minutes after the phone started, and
 * shares the once-a-minute limit.
 *
 * Best effort only: on Android 8 and later a receiver declared in the manifest does not get implicit broadcasts that
 * are not on Android's exemption list, and QUICKBOOT_POWERON is not, so there it usually never arrives. The restart
 * check relies on BOOT_COMPLETED (AlertBootReceiver); the Autostart guidance covers the phones that hold that back.
 */
public class AlertQuickBootReceiver extends BroadcastReceiver {
    static final String QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON";
    static final long JUST_STARTED_MS = 10 * 60_000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!QUICKBOOT.equals(intent.getAction())) return;
        if (SystemClock.elapsedRealtime() > JUST_STARTED_MS) return;
        AlertBootReceiver.restore(context, goAsync());
    }
}
