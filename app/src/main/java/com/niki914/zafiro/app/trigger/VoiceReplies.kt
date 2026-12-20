package com.niki914.zafiro.app.trigger

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal class VoiceReplies(private val context: Context, english: Boolean = false, private val route: HeadsetRoute? = null) {
    private val language = if (english) "en" else "ru"
    private val initialized = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context) { initialized.complete(it == TextToSpeech.SUCCESS) }

    suspend fun speak(text: String): Boolean {
        if (withTimeoutOrNull(5000) { initialized.await() } != true) return false
        val voice = engine.voices.orEmpty().filter { it.locale.language == language && !it.isNetworkConnectionRequired }
            .maxByOrNull { it.quality } ?: return false
        if (engine.setVoice(voice) != TextToSpeech.SUCCESS) return false
        engine.setAudioAttributes(route?.attributes ?: speechAttributes)
        return SpeechFocus(context).use { focus ->
            val db = VoiceOutput.read(context).gainDb
            var booster: LoudnessEnhancer? = null
            try {
                // Android TTS volume is capped at unity. Request a private audio session
                // for this utterance only. Some engines ignore the requested session.
                val params = Bundle()
                if (db > 0) runCatching {
                    val id = context.getSystemService(AudioManager::class.java).generateAudioSessionId()
                    if (id > 0) {
                        val effect = LoudnessEnhancer(id)
                        booster = effect
                        effect.setTargetGain(db * 100)
                        effect.setEnabled(true)
                        params.putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, id)
                    }
                }
                focus.start()
                playChunks(text, params)
            } finally {
                try { engine.stop() } finally { booster?.release() }
            }
        }
    }

    private suspend fun playChunks(text: String, params: Bundle): Boolean {
        var start = 0
        val limit = TextToSpeech.getMaxSpeechInputLength()
        while (start < text.length) {
            val bound = minOf(start + limit, text.length)
            val end = if (bound == text.length) bound else {
                text.lastIndexOf(' ', bound).takeIf { it > start }
                    ?: if (Character.isHighSurrogate(text[bound - 1])) bound - 1 else bound
            }
            val id = UUID.randomUUID().toString()
            val done = CompletableDeferred<Boolean>()
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { if (id == utteranceId) done.complete(true) }
                override fun onError(utteranceId: String?) { if (id == utteranceId) done.complete(false) }
                override fun onStop(utteranceId: String?, interrupted: Boolean) = onError(utteranceId)
            })
            route?.checkOutput()
            if (engine.speak(text.substring(start, end), TextToSpeech.QUEUE_FLUSH, params, id) != TextToSpeech.SUCCESS) return false
            if (withTimeoutOrNull(600000L) { done.await() } != true) return false
            start = end
        }
        return true
    }

    fun stop() { engine.stop() }
    fun close() {
        stop()
        engine.shutdown()
    }
}
