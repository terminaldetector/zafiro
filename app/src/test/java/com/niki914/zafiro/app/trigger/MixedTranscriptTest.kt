// 保护：双语命令保留动作、否定与应用名，时间戳不可靠时不得拼接。
package com.niki914.zafiro.app.trigger

import com.k2fsa.sherpa.onnx.OnlineRecognizerResult
import org.junit.Assert.assertEquals
import org.junit.Test

class MixedTranscriptTest {
    private fun heard(text: String, vararg times: Float) = OnlineRecognizerResult(
        text, text.split(" ").map { " $it" }.toTypedArray(), times, FloatArray(times.size) { -0.3f },
    )

    @Test fun englishNameKeepsRussianRequestEvenIfEnglishWonTheWholePhrase() {
        val ru = heard("открой ю туб мьюзик и найди плейлист", 0f, .8f, 1.1f, 1.5f, 2f, 2.2f, 2.6f)
        val en = heard("YouTube Music", .85f, 1.55f)
        val mixed = mixedTranscript(ru, en, en.text)
        assertEquals("открой YouTube Music и найди плейлист", mixed)
        assertEquals(mixed, refinedText(mixed, "Открой и найди плейлист."))
    }

    @Test fun englishCommandKeepsRussianStoreName() {
        val ru = heard("вкусвилл", 1f)
        val en = heard("Open gooseville", .2f, 1.05f)
        assertEquals("Open ВкусВилл", mixedTranscript(ru, en, en.text))
    }

    @Test fun missingNameNeverJustifiesDiscardingANewNegation() {
        assertEquals("Не открывай приложение.", refinedText("открой Telegram", "Не открывай приложение."))
    }

    @Test fun aRussianNameDoesNotSwallowTheFollowingEnglishConjunction() {
        val ru = heard("вкусвилл", 1f)
        val en = heard("Open gooseville and check", .2f, 1.05f, 1.11f, 1.3f)
        assertEquals("Open ВкусВилл and check", mixedTranscript(ru, en, en.text))
    }

    @Test fun brokenOrWeakTimingNeverReplacesWords() {
        val ru = heard("проверь статус", .2f, .8f)
        val weak = heard("Telegram", 1.4f).copy(ysProbs = floatArrayOf(-2.2f))
        assertEquals(ru.text, mixedTranscript(ru, weak, ru.text))
        assertEquals(ru.text, mixedTranscript(ru, heard("Google Maps", 1f), ru.text))
        assertEquals(ru.text, mixedTranscript(ru, heard("Google Maps", 2f, 1f), ru.text))
    }

    @Test fun overlappingNegationAndLiteralTextAreProtected() {
        val en = heard("Telegram", 1f)
        for (text in listOf("покажи не этот", "покажи 42 заказа", "напиши дословно покажи")) {
            val ru = heard(text, .2f, 1f, 2f)
            assertEquals(text, mixedTranscript(ru, en, text))
        }
    }

    @Test fun recognizesMixedSpellingWithoutRewritingDictatedIdentifiers() {
        assertEquals("проверь GitHub Actions и OpenAI", cleanTranscript("проверь гит хаб actions и open эй ай", true))
        assertEquals("открой YouTube Music", cleanTranscript("открой ютуб music", true))
        assertEquals("напиши ютуб music", cleanTranscript("напиши ютуб music", false))
    }
}
