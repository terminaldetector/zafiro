// 保护：多行密钥不能拼接为单个请求头，也不能随脱敏备份导出。
package com.niki914.zafiro.repo

import com.niki914.zafiro.backup.stripModelSecrets
import org.junit.Assert.*
import org.junit.Test

class ProviderSecretsTest {
    @Test fun distinctKeysSurviveEditsAndAreAllRemovedFromSanitizedBackup() {
        val keys = LlmConfigSanitizer.apiKeys(" sk-first\r\n\n sk-second\nsk-first \nsk-third")
        val profile = SavedLlmConfig("p", "profile", "openai", "https://example.test", keys.first(), "m",
            protocol = "openai", proxy = "", additionalApiKeys = keys.drop(1))
        val stored = LlmConfigsSettingsCodec.encode(LlmConfigsDocument(activeId = "p", configs = listOf(profile)))
        val loaded = LlmConfigsSettingsCodec.parse(stored).activeConfig()!!
        assertEquals("sk-first", loaded.apiKey)
        assertEquals(listOf("sk-second", "sk-third"), loaded.additionalApiKeys)
        assertFalse(stripModelSecrets(stored).contains("sk-"))
    }

    @Test fun backupUsesItsOwnCredentialsAndDoesNotFollowAReferenceLoop() {
        val a = SavedLlmConfig("a", "primary", "openai", "https://a.example", "a-key", "m",
            protocol = "openai-responses", proxy = "", fallbackId = "b")
        val b = a.copy(id = "b", endpoint = "https://b.example/v1/responses", apiKey = "b-key", fallbackId = "a")
        val doc = LlmConfigsSettingsCodec.parse(LlmConfigsSettingsCodec.encode(
            LlmConfigsDocument(activeId = "a", configs = listOf(a, b))))
        assertEquals("b-key", doc.fallbackFor(doc.activeConfig())?.apiKey)
        assertNull(doc.copy(configs = listOf(a)).fallbackFor(a))
        assertNull(doc.fallbackFor(a.copy(fallbackId = "a")))
    }
}
