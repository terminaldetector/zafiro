package com.niki914.zafiro.app.parallel

import android.media.AudioManager
import android.view.KeyEvent
import com.niki914.zafiro.app.R
import com.niki914.zafiro.business.application.ApplicationService
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.delay

internal data class LocalResult(val confirmed: Boolean, val message: String)

internal suspend fun pauseCurrentMusic(): LocalResult {
    val app = requireService<ApplicationService>().getApplication()
    val audio = app.getSystemService(AudioManager::class.java)
    // PAUSE is idempotent. A toggle could resume a player that the user just stopped.
    return try {
        val wasPlaying = audio.isMusicActive
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        repeat(5) {
            delay(120)
            if (!audio.isMusicActive) {
                return LocalResult(true, app.getString(
                    if (wasPlaying) R.string.music_paused else R.string.music_inactive))
            }
        }
        LocalResult(false, app.getString(R.string.music_unconfirmed))
    } catch (_: SecurityException) {
        LocalResult(false, app.getString(R.string.music_denied))
    }
}
