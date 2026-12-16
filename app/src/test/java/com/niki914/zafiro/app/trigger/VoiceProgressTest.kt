// 保护：语音播报不泄露工具参数，打断或任务切换后不补播过时步骤。
package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.model.ToolInvocation
import com.niki914.zafiro.api.model.ToolOutcome
import com.niki914.zafiro.api.model.TurnBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceProgressTest {
    private val call = AgentState.ToolRunning("screen_operation", "SECRET",
        """{"operation":"set_text","text":"SECRET","token":"SECRET"}""")
    private val invocation = ToolInvocation("id", call.toolName, call.label, call.argumentsJson)

    @Test fun onlyKnownActionsProduceSpeechAndNeverRepeatArguments() {
        val action = VoiceAction.from(call)
        assertEquals(VoiceAction.Input, action)
        assertFalse(action!!.phrase(false).contains("SECRET"))
        assertNull(VoiceAction.from(call.copy(toolName = "custom")))
    }

    @Test fun ignorePendingMalformedOrUnknownOperation() {
        assertNull(VoiceAction.from(call.copy(argumentsJson = null)))
        assertNull(VoiceAction.from(call.copy(argumentsJson = "{")))
        assertNull(VoiceAction.from(call.copy(argumentsJson = """{"operation":"secret"}""")))
    }

    @Test fun completedCallDoesNotKeepClaimingAnActionInFlight() {
        val failed = TurnBlock.Tool("id", invocation, ToolOutcome.Failed("SECRET"))
        assertEquals(VoiceAction.Blocked, VoiceAction.from(call, failed))
        assertEquals(VoiceAction.Review, VoiceAction.from(call, failed.copy(outcome = ToolOutcome.Succeeded("SECRET"))))
        assertEquals(VoiceAction.Input, VoiceAction.from(call, failed.copy(invocation = invocation.copy(name = "other"))))
    }

    @Test fun bargeInInvalidatesPendingCommentAndBusyAudioDoesNotQueueIt() {
        val cues = VoiceProgress(false)
        cues.update(VoiceAction.Input, null, 0, 1)
        assertNull(cues.take(350, 2, true))
        cues.update(VoiceAction.Scroll, null, 400, 2)
        assertNull(cues.take(800, 2, false))
        assertNull(cues.take(900, 2, true))
    }

    @Test fun fastTransitionsSpeakOnlyTheLatestAndThenLeaveSpaceForDialogue() {
        val cues = VoiceProgress(true)
        cues.update(VoiceAction.Search, null, 0, 1)
        cues.update(VoiceAction.Scroll, VoiceAction.Window, 180, 1)
        assertEquals(VoiceAction.Scroll.phrase(true), cues.take(550, 1, true))
        cues.update(null, VoiceAction.Window, 650, 1)
        assertNull(cues.take(1100, 1, true))
        cues.update(null, VoiceAction.Launch, 8000, 1)
        assertNotNull(cues.take(8400, 1, true))
    }

    @Test fun sessionWakeOrTaskCompletionCannotReplayStaleSpeech() {
        val cues = VoiceProgress(true)
        cues.update(null, VoiceAction.Input, 0, 1)
        assertNull(cues.take(10000, 1, true))
        cues.update(null, VoiceAction.Screen, 11000, 1)
        cues.update(null, null, 11080, 1)
        assertNull(cues.take(11400, 1, true))
    }
}
