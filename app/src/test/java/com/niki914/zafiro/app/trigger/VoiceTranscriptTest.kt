package com.niki914.zafiro.app.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// 保护：技术词校正不能改写原文、标识符或否定语，停顿不能拆开未完成的命令。
class VoiceTranscriptTest {
    @Test
    fun preservesNegationAndNumbersWhenRecognizingRussianTechnicalPhrases() {
        assertEquals(
            "не подключай 3 устройства к Zephyr Mesh через Bluetooth или Wi-Fi",
            cleanTranscript("не подключай 3 устройства к зефир меш через блютуз или вай фай", false),
        )
        assertEquals(
            "проверь API модели Qwen и MCP для computer use",
            cleanTranscript("проверь эй пи ай модели квен и эм си пи для компьютер юз", false),
        )
    }

    @Test
    fun spacedEnglishNamesRespectPunctuationAndIdentifiers() {
        val original = "Check git hub, chat g p t and bit chat on my android phone, keep api_v2 and qwen3."
        val expected = "Check GitHub, ChatGPT and BitChat on my Android phone, keep api_v2 and qwen3."
        assertEquals(expected, cleanTranscript(original, true))
        assertEquals(expected, cleanTranscript(expected, true))
    }

    @Test
    fun unrelatedSpeechIsNotReinterpretedAsAProductOrAction() {
        val ordinary = "зефир и чай, а в книге андроид и квен"
        assertEquals(ordinary, cleanTranscript(ordinary, false))
        val sentence = "I saw an android with a blue tooth."
        assertEquals(sentence, cleanTranscript(sentence, true))
    }

    @Test
    fun preservesVerbatimMessagesEvenWhenTheyContainTechnicalTerms() {
        val russian = "напиши дословно зефир меш и гит хаб"
        val english = "Type exactly git hub and do not change a p i"
        assertEquals(russian, cleanTranscript(russian, false))
        assertEquals(english, cleanTranscript(english, true))
    }

    @Test
    fun linksMailboxesAndAddressesKeepTheirOriginalSpelling() {
        val link = "проверь https://github.com/qwen/api?a=42"
        val email = "contact github@example.org"
        val address = "адрес вай фай дом 17"
        assertEquals(link, cleanTranscript(link, false))
        assertEquals(email, cleanTranscript(email, true))
        assertEquals(address, cleanTranscript(address, false))
    }

    @Test
    fun unfinishedThoughtsAllowAnotherBreathEvenWithAutomaticPunctuation() {
        assertTrue(transcriptWaitMs("проверь данные для") > transcriptWaitMs("проверь данные"))
        assertTrue(transcriptWaitMs("Please do not.") > transcriptWaitMs("Please help."))
        assertTrue(transcriptWaitMs("сначала проверим почту,") > transcriptWaitMs("сначала проверим почту"))
    }

    @Test
    fun shortFragmentsAreNotSentAsQuicklyAsCompletePhrases() {
        assertTrue(transcriptWaitMs("открой") > transcriptWaitMs("открой браузер"))
        assertTrue(transcriptWaitMs("and") >= transcriptWaitMs("open"))
    }
}
