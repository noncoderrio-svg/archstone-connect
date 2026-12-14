package com.archstone.connect;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** A follow-up alarm went off (set by FollowUpAlarms; not exported). */
public class FollowUpAlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        FollowUpAlarms.fire(context, intent);
    }
}
