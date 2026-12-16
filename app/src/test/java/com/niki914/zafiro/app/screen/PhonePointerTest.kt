// 保护：光标动画不阻塞手势，取消指令会结束关联动画，不会补发手势。
package com.niki914.zafiro.app.screen

import com.niki914.zafiro.accessibility.port.DefaultDisplayPort
import com.niki914.zafiro.api.screen.ActResult
import com.niki914.zafiro.api.screen.ActionStatus
import com.niki914.zafiro.api.screen.NodeAction
import com.niki914.zafiro.api.screen.NodeInfo
import com.niki914.zafiro.api.screen.PointerAction
import com.niki914.zafiro.api.screen.Rect
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.SemanticType
import com.niki914.zafiro.api.screen.SemanticToken
import com.niki914.zafiro.api.screen.Target
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePointerTest {

    @Test
    fun nodeScrollUsesTheNativeActionAndReturnsTheSettledTree() = runTest {
        val node = NodeInfo(0, SemanticType.TEXT, "before", "", Rect(0, 0, 50, 600),
            false, false, false, true, false, emptyList())
        val actions = mutableListOf<NodeAction>()
        val port = object : DefaultDisplayPort() {
            override suspend fun perform(token: SemanticToken, action: NodeAction, text: String?): ActionStatus {
                actions += action
                return ActionStatus.Done
            }
            override suspend fun inject(action: PointerAction): ActionStatus = error("Unexpected swipe")
            override suspend fun readNodes(version: String) = listOf(node)
            override suspend fun readAfterAction(version: String) = listOf(node.copy(text = "after"))
        }
        val access = object : PhoneScreenAccess() {
            override suspend fun prepare(need: PhoneScreenAccess.Need): PhoneScreenDenial? = null
        }
        val screen = PhoneDisplayScreen(port = port, access = access, locked = { false })
        val target = Target.Node(SemanticToken(screen.snapshot().version, 0))
        val result = screen.act(ScreenAction.Scroll(target, forward = true)) as ActResult.Done
        assertEquals(listOf(NodeAction.ScrollForward), actions)
        assertEquals("after", result.snapshot.nodes.single().text)
    }

    @Test
    fun aStalledCursorCannotBlockTheActionOrItsResult() = runTest {
        val fake = FakeMotion(showing = true)
        val result = withTimeout(500L) {
            PhonePointerPlay { fake }.atPoint(8f, 9f) {
                fake.events += "action"
                42
            }
        }
        assertEquals(42, result)
        assertEquals(listOf("fly", "action", "stop"), fake.events)
    }

    @Test
    fun cancellingASwipeCancelsTheTraceAndNeverRedispatches() = runTest {
        val fake = FakeMotion(showing = true)
        val job = launch {
            PhonePointerPlay { fake }.glide<Unit>(1f, 2f, 1f, 20f, 300L) {
                fake.events += "swipe"
                awaitCancellation()
            }
        }
        testScheduler.runCurrent()
        job.cancelAndJoin()
        assertEquals(listOf("show", "stroke", "swipe", "stop"), fake.events)
        assertTrue(job.isCancelled)
    }

    @Test
    fun missingPointerStillRunsTheAction() = runTest {
        val play = PhonePointerPlay { null }
        var taps = 0
        var swipes = 0
        play.atPoint(1f, 2f) { taps += 1 }
        play.glide(1f, 2f, 3f, 4f, 80L) { swipes += 1 }
        assertEquals(1, taps)
        assertEquals(1, swipes)
    }

    @Test
    fun scrollIsAVerticalStrokeAndAMissingNodeDoesNotMove() {
        val node = Target.Node(SemanticToken("v", 1))
        assertEquals(
            PhoneCue.Glide(10, 400, 10, 200, 300L),
            phoneCue(ScreenAction.Scroll(node, forward = true)) { 10 to 400 },
        )
        assertEquals(
            PhoneCue.Glide(10, 50, 10, 0, 300L),
            phoneCue(ScreenAction.Scroll(node, forward = true)) { 10 to 50 },
        )
        assertEquals(
            PhoneCue.Glide(10, 400, 10, 600, 300L),
            phoneCue(ScreenAction.Scroll(node, forward = false)) { 10 to 400 },
        )
    }

    @Test
    fun missingNodeIsRejectedBeforeThePointerMoves() {
        val node = Target.Node(SemanticToken("v", 1))
        assertEquals(PhoneCue.Reject("NODE_STALE"), phoneCue(ScreenAction.Tap(node)) { null })
        assertEquals(
            PhoneCue.Reject("NODE_STALE"),
            phoneCue(ScreenAction.Scroll(node, forward = true)) { null },
        )
    }

    @Test
    fun swipeKeepsItsOwnPathAndAPointSetTextDoesNotFly() {
        assertEquals(
            PhoneCue.Glide(1, 2, 9, 8, 80L),
            phoneCue(ScreenAction.Swipe(1, 2, 9, 8, 80L)) { error("swipe has its own points") },
        )
        assertEquals(
            PhoneCue.Skip,
            phoneCue(ScreenAction.SetText(Target.Point(1, 2), "hi")) {
                error("a point cannot take text")
            },
        )
        assertEquals(
            PhoneCue.Skip,
            phoneCue(ScreenAction.Key(4)) { error("keys have no pointer") },
        )
    }

    private class FakeMotion(showing: Boolean) : PointerMotion {
        val events = mutableListOf<String>()
        override val isShowing = showing
        override fun show(x: Float, y: Float) { events += "show" }
        override fun hide() = Unit
        override suspend fun flyTo(x: Float, y: Float) = trace("fly")
        override suspend fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) =
            trace("stroke")

        private suspend fun trace(name: String) {
            events += name
            try {
                awaitCancellation()
            } finally {
                events += "stop"
            }
        }
    }
}
