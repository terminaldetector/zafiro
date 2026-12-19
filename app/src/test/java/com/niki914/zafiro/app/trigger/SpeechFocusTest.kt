// 保护：语音被打断后必须交还同一个音频焦点，不能让背景音乐一直被压低。
package com.niki914.zafiro.app.trigger

import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeechFocusTest {
    @Test fun cancellingMultiPartSpeechRestoresMusicAndUsesOnlyOneTransientRequest() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audio = shadowOf(context.getSystemService(AudioManager::class.java))
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            SpeechFocus(context).use { focus ->
                focus.start()
                val request = audio.lastAudioFocusRequest.audioFocusRequest
                assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, request.focusGain)
                focus.start()
                assertSame(request, audio.lastAudioFocusRequest.audioFocusRequest)
                awaitCancellation()
            }
        }
        job.cancelAndJoin()
        assertSame(audio.lastAudioFocusRequest.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
    }
}
