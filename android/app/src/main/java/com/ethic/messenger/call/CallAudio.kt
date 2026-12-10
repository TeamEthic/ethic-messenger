package com.ethic.messenger.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * Holds the audio mode and focus of a voice call.
 *
 * LiveKit's AudioSwitch does set [AudioManager.MODE_IN_COMMUNICATION], but Android drops that mode
 * (and the microphone with it) a few seconds after the app leaves the foreground unless something
 * still owns the call. Re-requesting focus and putting the mode back is that owner, together with
 * the telecom connection in [CallTelecom].
 */
object CallAudio {
    private var request: AudioFocusRequest? = null
    private var listener: AudioManager.OnAudioFocusChangeListener? = null

    fun acquire(ctx: Context) {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        val l = AudioManager.OnAudioFocusChangeListener { change ->
            if (CallManager.state.value == null) return@OnAudioFocusChangeListener
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                requestFocus(am)
            }
        }
        listener = l
        requestFocus(am)
    }

    /** App went to the background mid-call: the mode is what keeps the mic open. */
    fun reassert(ctx: Context) {
        if (CallManager.state.value == null) return
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        requestFocus(am)
    }

    fun release(ctx: Context) {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            request?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        } else {
            @Suppress("DEPRECATION")
            listener?.let { am.abandonAudioFocus(it) }
        }
        request = null
        listener = null
        if (am.mode == AudioManager.MODE_IN_COMMUNICATION) am.mode = AudioManager.MODE_NORMAL
    }

    private fun requestFocus(am: AudioManager) {
        val l = listener ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(l)
                .build()
            request = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(l, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN)
        }
    }
}
