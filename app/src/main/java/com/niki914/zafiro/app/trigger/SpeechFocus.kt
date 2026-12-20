package com.niki914.zafiro.app.trigger

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

internal val speechAttributes: AudioAttributes by lazy {
    AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
}

// One lease per utterance. Leave music alone during idle listening, network waits and model loading.
internal class SpeechFocus(private val context: Context) : AutoCloseable {
    private var release: (() -> Unit)? = null

    suspend fun start() {
        val playback = currentCoroutineContext().job
        playback.ensureActive()
        if (release != null) return
        val manager = context.getSystemService(AudioManager::class.java) ?: return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(speechAttributes)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    playback.cancel(CancellationException("Speech interrupted by another audio source"))
                }
            }.build()
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            throw CancellationException("Speech focus unavailable")
        }
        release = { manager.abandonAudioFocusRequest(request) }
        playback.ensureActive()
    }

    override fun close() {
        val abandon = release
        release = null
        abandon?.invoke()
    }
}
