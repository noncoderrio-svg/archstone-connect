package com.archstone.callsync

import android.content.Context
import android.provider.CallLog
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.time.Duration

/**
 * Starts a sync soon after a call ends, the way Android allows it.
 *
 * It is a normal background job that Android itself wakes when the phone's call list changes
 * (the dialer writes the finished call there) or when a new audio file is added to the audio library.
 * Nothing listens to calls: there is no phone-state permission, no receiver for call events and no running service.
 * It watches only what the employee has already allowed the app to read.
 * Android may delay it while the phone is dozing; the timer is the fallback.
 */
class CallWatch(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val context = applicationContext
        val store = Store(context)
        if (!store.signedIn) return Result.success()
        // At most one sync a minute from here, however many files or calls changed.
        val now = System.currentTimeMillis()
        if (store.lastWatchMs <= now || store.lastWatchMs > now + 120_000) { // otherwise a sync is already on its way
            val wait = (store.lastWatchMs + 60_000 - now).coerceIn(0, 60_000)
            store.lastWatchMs = now + wait
            Jobs.runNow(context, "call_end", wait)
        }
        arm(context, ExistingWorkPolicy.APPEND_OR_REPLACE) // watch for the next change
        return Result.success()
    }

    companion object {
        /** Makes sure the watch is set, and sets it again when the allowed permissions have changed. */
        fun ensure(context: Context) {
            val store = Store(context)
            if (!store.signedIn) return
            val finder = Finder(context)
            val changed = store.flag("watch_calls") != finder.canReadCalls() || store.flag("watch_audio") != finder.canReadAudio()
            arm(context, if (changed) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
        }

        private fun arm(context: Context, rule: ExistingWorkPolicy) {
            val store = Store(context)
            val finder = Finder(context)
            val calls = finder.canReadCalls()
            val audio = finder.canReadAudio()
            store.setFlag("watch_calls", calls)
            store.setFlag("watch_audio", audio)
            if (!calls && !audio) {
                WorkManager.getInstance(context).cancelUniqueWork(Jobs.WATCH)
                return
            }
            val constraints = Constraints.Builder()
                // Wait for the changes to settle (a call end writes several rows), but never longer than a minute.
                .setTriggerContentUpdateDelay(Duration.ofSeconds(15))
                .setTriggerContentMaxDelay(Duration.ofSeconds(60))
            if (calls) constraints.addContentUriTrigger(CallLog.Calls.CONTENT_URI, true)
            if (audio) constraints.addContentUriTrigger(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true)
            val request = OneTimeWorkRequestBuilder<CallWatch>().setConstraints(constraints.build()).addTag(Jobs.WATCH).build()
            WorkManager.getInstance(context).enqueueUniqueWork(Jobs.WATCH, rule, request)
        }
    }
}
