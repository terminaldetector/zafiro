package com.niki914.zafiro.chat.agentic.buildin.impl

import com.niki914.zafiro.chat.agentic.AgentTenantContext
import com.niki914.zafiro.chat.agentic.buildin.BuiltinToolRequest
import com.niki914.zafiro.chat.agentic.buildin.TextToolResult
import com.niki914.zafiro.chat.agentic.buildin.TextToolResultCodec
import com.niki914.zafiro.service.ServiceRegistry
import com.niki914.zafiro.service.installService
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RecurringTaskBuiltinTest {
    private val calls = mutableListOf<Pair<String, String?>>()

    @Before
    fun setUp() {
        ServiceRegistry.clearForTest()
        installService<RecurringTaskTools>(RecurringTaskTools { owner, args ->
            calls += owner to args.text("operation")
            TextToolResult.success("Recorded")
        })
    }

    @After
    fun tearDown() {
        ServiceRegistry.clearForTest()
    }

    @Test
    fun proposeAndResumeRequireConfirmationAndUseCurrentChat() = runTest {
        withContext(AgentTenantContext("runtime-tenant", conversationId = "current-chat")) {
            for (result in listOf(
                invoke("""{"operation":"propose","text":"Summarize today's public release.","minutes":30}"""),
                invoke("""{"operation":"resume","id":"task-1"}"""),
            )) {
                assertEquals(TextToolResult.Status.Success, result.status)
                assertTrue(result.payload.contains("confirm in the Tasks panel"))
                assertTrue(result.payload.contains("API quota"))
            }
        }
        assertEquals(listOf("current-chat" to "propose", "current-chat" to "resume"), calls)
    }

    @Test
    fun missingChatAndUnexpectedOwnerNeverReachGateway() = runTest {
        assertEquals("NO_CHAT", invoke("""{"operation":"list"}""").code)
        val result = withContext(AgentTenantContext("tenant", conversationId = "current-chat")) {
            invoke("""{"operation":"pause","id":"task-1","owner":"other-chat"}""")
        }
        assertEquals("INVALID_ARGUMENTS", result.code)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun unsupportedIntervalsAndInvalidTaskTextNeverReachGateway() = runTest {
        withContext(AgentTenantContext("tenant", conversationId = "current-chat")) {
            val invalidCalls = listOf(
                """{"operation":"propose","text":"Check releases.","minutes":10}""",
                """{"operation":"propose","text":"Check releases.","minutes":15.5}""",
                """{"operation":"propose","text":" ","minutes":15}""",
                """{"operation":"propose","text":"${"x".repeat(2001)}","minutes":15}""",
            )
            for (call in invalidCalls) {
                assertEquals("INVALID_ARGUMENTS", invoke(call).code)
            }
        }
        assertTrue(calls.isEmpty())
    }

    private suspend fun invoke(args: String): TextToolResult =
        checkNotNull(TextToolResultCodec.decode(
            RecurringTaskBuiltin().invokeRaw(BuiltinToolRequest("recurring_task", args)),
        ))
}
