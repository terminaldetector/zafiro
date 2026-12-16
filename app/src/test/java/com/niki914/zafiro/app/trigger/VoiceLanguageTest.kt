// 保护：双语端点不能截断另一种语言、重复发令或将回声误判为用户打断。
package com.niki914.zafiro.app.trigger

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLanguageTest {
    private val language = VoiceLanguage()

    private fun english(ru: Float, en: Float, final: Boolean = false, playback: PlaybackReference? = null) =
        language.chooseAlternate("открой", floatArrayOf(ru), "open", floatArrayOf(en, en, en), final, playback)

    @Test fun stablePartialDoesNotFlickerButTheFinalPhraseCanSwitchLanguage() {
        assertTrue(english(-1.2f, -.3f))
        assertTrue(english(-.4f, -.45f))
        assertFalse(english(-.4f, -.45f, final = true))
        assertTrue(english(-1.4f, -.3f))
        language.reset()
        assertFalse(english(-.4f, -.45f))
    }

    @Test fun silentOrInvalidAlternateDoesNotReplaceRecognizedSpeech() {
        assertFalse(english(-.5f, Float.NaN, true))
        assertFalse(language.chooseAlternate("стоп", floatArrayOf(-1f), "", floatArrayOf(), true, null))
        assertTrue(language.chooseAlternate("", floatArrayOf(), "stop", floatArrayOf(-.2f), true, null))
    }

    @Test fun echoMatchInEitherLanguageWinsOverAnUnrelatedCommandDuringPlayback() {
        assertFalse(english(-1.5f, -.2f, playback = PlaybackReference("Открой страницу")))
        assertTrue(english(-.2f, -1.5f, playback = PlaybackReference("Open the page")))
    }

    @Test fun onlyActiveDecodersVoteOnTheEndpoint() {
        assertTrue(phraseEnd("открой", true, speechWords(" ."), false))
        assertFalse(phraseEnd("открой", true, "open", false))
        assertFalse(phraseEnd("", true, "open", false))
        assertTrue(phraseEnd("", false, "open", true))
        assertTrue(phraseEnd("открой", true, "", false))
        assertTrue(phraseEnd("открой", true, "open", true))
    }
}
