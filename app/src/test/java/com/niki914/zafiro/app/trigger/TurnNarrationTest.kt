// 保护：主会话流式朗读不得重复已播文字或在插话后恢复旧内容。
package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.api.model.ConversationTurn
import com.niki914.zafiro.api.model.TurnBlock
import com.niki914.zafiro.api.model.TurnId
import com.niki914.zafiro.app.parallel.TaskRouting
import com.niki914.zafiro.app.parallel.TaskRoute
import org.junit.Assert.*
import org.junit.Test

class TurnNarrationTest {
    private val reader = TurnNarration()
    private fun turn(text: String, id: String = "t0") =
        ConversationTurn(TurnId(id), "query", blocks = listOf(TurnBlock.Text("$id:0", text)))

    @Test fun streamsBeforeCompletionWithoutRepeatingTheSpokenPrefix() {
        val partial = turn("Нашёл два окна. Первое")
        assertEquals(listOf("Нашёл два окна."), reader.read(partial, 1, false))
        assertTrue(reader.read(partial, 1, false).isEmpty())
        assertEquals(listOf("Первое в 18.30."), reader.read(turn("Нашёл два окна. Первое в 18.30."), 1, true))
    }

    @Test fun bargeInDiscardsUnspokenTailAndAllowsNextTurn() {
        reader.read(turn("Found two. Selecting"), 1, false)
        assertTrue(reader.read(turn("Found two. Selecting one."), 2, true).isEmpty())
        assertEquals(listOf("Changed."), reader.read(turn("Changed.", "t1"), 2, true))
    }

    @Test fun rawCodeAndThinkingNeverReachNarration() {
        val draft = turn("Result. " + "\u0060".repeat(3) + "secret. example")
        val chat = draft.copy(blocks = listOf(TurnBlock.Thinking("x", "private", true)) + draft.blocks)
        assertEquals(listOf("Result."), reader.read(chat, 1, true))
    }

    @Test fun relativeTargetsBelongToRunningTaskButIndependentLaunchStaysParallel() {
        assertEquals(TaskRoute.Dialogue, TaskRouting.route("Открой второй", true))
        assertTrue(TaskRouting.updatesCurrent("No, after seven"))
        assertTrue(TaskRouting.route("Открой ВкусВилл", true) is TaskRoute.Parallel)
    }
}
