package com.niki914.zafiro.app.game

import com.niki914.zafiro.repo.LlmConfigsDocument
import com.niki914.zafiro.repo.SavedLlmConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameModelsTest {
    @Test
    fun distinctVisionProfilesResolveTheirOwnConnectionSettings() {
        val executor = profile("executor", "visual-execution")
        val advisor = profile("advisor", "visual-planning")
        val textOnly = profile("text", "text-only").copy(supportsImages = false)
        val document = LlmConfigsDocument(activeId = advisor.id, configs = listOf(executor, advisor, textOnly))

        val profiles = document.gameProfiles()
        assertEquals(listOf(advisor.id, executor.id), profiles.map { it.id })
        assertTrue(profiles[0].distinctFrom(profiles[1]))
        assertFalse(profiles[0].distinctFrom(profiles[0].copy(id = "another-profile", model = " Visual-Planning ")))

        for (saved in listOf(executor, advisor)) {
            val selected = profiles.single { it.id == saved.id }
            val runtime = requireNotNull(document.resolveGameModel(selected))
            assertEquals(saved.endpoint, runtime.endpoint)
            assertEquals(saved.apiKey, runtime.apiKey)
            assertEquals(saved.model, runtime.model)
            assertEquals(saved.protocol, runtime.protocol)
            assertEquals(saved.thinkingLevel, runtime.thinkingLevel)
            assertEquals(saved.proxy, runtime.proxy)
            assertEquals(saved.headers, runtime.headers)
            assertEquals(700, runtime.maxTokens)
        }
    }

    @Test
    fun changedOrRemovedSelectionNeverFallsBackToAnotherActiveProfile() {
        val selected = profile("selected", "original-model")
        val alternate = profile("alternate", "original-model")
        val display = LlmConfigsDocument(configs = listOf(selected)).gameProfiles().single()

        val changedStates = listOf(
            listOf(alternate),
            listOf(alternate, selected.copy(model = "replacement-model")),
            listOf(alternate, selected.copy(name = "Replacement profile")),
            listOf(alternate, selected.copy(supportsImages = false)),
            listOf(alternate, selected.copy(endpoint = "")),
            listOf(alternate, selected, selected.copy(apiKey = "other-key")),
        )
        changedStates.forEach { configs ->
            val document = LlmConfigsDocument(activeId = alternate.id, configs = configs)
            assertNull(document.resolveGameModel(display))
            assertNotNull(document.resolveGameModel(document.gameProfiles().first()))
        }
    }

    private fun profile(id: String, model: String) = SavedLlmConfig(
        id = id,
        name = id,
        provider = "custom",
        endpoint = "https://$id.example/v1/chat/completions",
        apiKey = "fixture-$id",
        model = model,
        protocol = "openai-chat-completions",
        supportsImages = true,
        proxy = "https://$id.proxy.example",
        thinkingLevel = "high",
        maxTokensText = "700",
        headers = mapOf("X-Profile" to id),
    )
}
