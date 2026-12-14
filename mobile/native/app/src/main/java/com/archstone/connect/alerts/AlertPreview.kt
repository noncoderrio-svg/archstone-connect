package com.archstone.connect.alerts

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer

/** Plays a built-in alert sound once on the alarm stream, for the sound picker. */
object AlertPreview {
    private var player: MediaPlayer? = null

    fun play(context: Context, key: String) {
        stop()
        val p = MediaPlayer()
        player = p
        runCatching {
            p.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            p.setDataSource(context, AlertChannels.soundUri(context, key))
            p.setOnCompletionListener { it.release(); if (player === it) player = null }
            p.prepare()
            p.start()
        }.onFailure { p.release(); if (player === p) player = null }
    }

    fun stop() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
    }
}
