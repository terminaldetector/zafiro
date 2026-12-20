package com.niki914.zafiro.app.parallel

import android.media.AudioManager
import android.view.KeyEvent
import com.niki914.zafiro.app.R
import com.niki914.zafiro.business.application.ApplicationService
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.delay

internal data class LocalResult(val confirmed: Boolean, val message: String)

internal suspend fun controlPlayer(action: PlayerAction): LocalResult {
    val app = requireService<ApplicationService>().getApplication()
    val audio = app.getSystemService(AudioManager::class.java)
    if (action == PlayerAction.Quieter || action == PlayerAction.Louder) {
        // Only explicit user commands change the media stream. Speech ducking uses audio focus.
        return try {
            if (audio.mode != AudioManager.MODE_NORMAL || !audio.isMusicActive || audio.isVolumeFixed) {
                LocalResult(false, app.getString(R.string.music_volume_unavailable))
            } else {
                val direction = if (action == PlayerAction.Quieter) AudioManager.ADJUST_LOWER else AudioManager.ADJUST_RAISE
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
                LocalResult(true, app.getString(R.string.music_key_sent))
            }
        } catch (_: SecurityException) {
            LocalResult(false, app.getString(R.string.music_denied))
        }
    }
    // Never toggle or retry. A second skip would lose a track.
    val key = when (action) {
        PlayerAction.Quieter, PlayerAction.Louder -> error("Expected playback key")
        PlayerAction.Pause -> KeyEvent.KEYCODE_MEDIA_PAUSE
        PlayerAction.Resume -> KeyEvent.KEYCODE_MEDIA_PLAY
        PlayerAction.Next -> KeyEvent.KEYCODE_MEDIA_NEXT
        PlayerAction.Previous -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
    }
    return try {
        val wasPlaying = audio.isMusicActive
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        if (action == PlayerAction.Next || action == PlayerAction.Previous) {
            // Android cannot confirm a track change without access to the playback session.
            return LocalResult(true, app.getString(R.string.music_key_sent))
        }
        val resume = action == PlayerAction.Resume
        repeat(5) {
            delay(100)
            if (audio.isMusicActive == resume) {
                return LocalResult(true, app.getString(when {
                    resume -> R.string.music_playing
                    wasPlaying -> R.string.music_paused
                    else -> R.string.music_inactive
                }))
            }
        }
        LocalResult(false, app.getString(if (resume) R.string.music_not_started else R.string.music_unconfirmed))
    } catch (_: SecurityException) {
        LocalResult(false, app.getString(R.string.music_denied))
    }
}
