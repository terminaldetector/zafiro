package com.niki914.zafiro.app.game

import android.os.Build
import android.os.SystemClock
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.api.screen.ActResult
import com.niki914.zafiro.api.screen.OpenKind
import com.niki914.zafiro.api.screen.OpenResult
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.ShowTarget
import com.niki914.zafiro.api.screen.Target
import com.niki914.zafiro.app.screen.AppScreens
import com.niki914.zafiro.app.screen.PRIVATE_GAME_DISPLAY_OWNER_PREFIX
import com.niki914.zafiro.app.screen.VirtualDisplayScreen
import com.niki914.zafiro.chat.game.GameDecision
import com.niki914.zafiro.chat.game.GameDecisionModel
import com.niki914.zafiro.repo.XRepo
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal sealed interface GameSessionResult {
    data class Completed(val report: String) : GameSessionResult
    data class Failed(val code: String) : GameSessionResult
    data object LimitReached : GameSessionResult
    data object TimedOut : GameSessionResult
}

internal class GameSession {
    suspend fun run(
        packageName: String,
        objective: String,
        reason: GameProfile,
        decision: GameProfile?,
        onMetrics: (GameMetrics) -> Unit,
        onAction: (Int) -> Unit,
    ): GameSessionResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return failed("ANDROID_VERSION")
        val owner = PRIVATE_GAME_DISPLAY_OWNER_PREFIX + UUID.randomUUID()
        try {
            return withTimeoutOrNull(SESSION_TIMEOUT_MS) {
                if (decision != null && !decision.distinctFrom(reason)) return@withTimeoutOrNull failed("DISTINCT_MODELS")
                val profiles = XRepo.llmConfigs.document()
                val reasoning = profiles.resolveGameModel(reason)?.let(::GameDecisionModel)
                    ?: return@withTimeoutOrNull failed("MODEL_MISSING")
                val executor = if (decision == null) reasoning else
                    profiles.resolveGameModel(decision)?.let(::GameDecisionModel)
                        ?: return@withTimeoutOrNull failed("MODEL_MISSING")

                val open = AppScreens.open(OpenKind.VirtualDisplay, owner)
                if (open is OpenResult.Rejected) return@withTimeoutOrNull failed(open.code)
                if (open !is OpenResult.Opened) return@withTimeoutOrNull failed("DISPLAY_UNAVAILABLE")
                val screen = AppScreens.get(open.info.id, owner) as? VirtualDisplayScreen
                    ?: return@withTimeoutOrNull failed("DISPLAY_UNAVAILABLE")
                val launch = screen.show(ShowTarget.PackageName(packageName))
                if (launch is ShowResult.Failed) return@withTimeoutOrNull failed(launch.code)
                if (launch !is ShowResult.Shown) return@withTimeoutOrNull failed("START_FAILED")

                val ready = withTimeoutOrNull(STARTUP_TIMEOUT_MS) {
                    while (!screen.isShowing(packageName)) delay(200L)
                    true
                }
                if (ready != true) return@withTimeoutOrNull failed("GAME_NOT_VISIBLE")

                val brain = GameBrain(
                    scope = this,
                    clock = SystemClock::elapsedRealtime,
                    onMetrics = onMetrics,
                    planner = if (decision == null) null else { frame ->
                        reasoning.plan(frame.png, objective, frame.index, ACTION_LIMIT, frame.previous)
                    },
                    decide = { frame, plan ->
                        executor.decide(frame.png, objective, frame.index, ACTION_LIMIT, frame.previous, plan)
                    },
                )
                try {
                    var previousAction = "None"
                    for (index in 0..ACTION_LIMIT) {
                        if (!screen.isShowing(packageName)) return@withTimeoutOrNull failed("GAME_NOT_VISIBLE")
                        val image = screen.image()
                        if (!screen.isShowing(packageName)) return@withTimeoutOrNull failed("GAME_NOT_VISIBLE")
                        val decision = brain.step(GameFrame(image.png, index, previousAction), final = index == ACTION_LIMIT)
                            ?: return@withTimeoutOrNull failed("MODEL_RESPONSE_FAILED")
                        if (decision is GameDecision.Finish) {
                            return@withTimeoutOrNull GameSessionResult.Completed(decision.report)
                        }
                        if (index == ACTION_LIMIT) return@withTimeoutOrNull GameSessionResult.LimitReached
                        val action = gesture(decision, open.info.width, open.info.height)
                        if (!screen.isShowing(packageName)) return@withTimeoutOrNull failed("GAME_NOT_VISIBLE")
                        currentCoroutineContext().ensureActive()
                        when (val result = screen.act(action)) {
                            is ActResult.Done -> Unit
                            is ActResult.Failed -> return@withTimeoutOrNull failed(result.code)
                            is ActResult.Unsupported -> return@withTimeoutOrNull failed("ACTION_UNSUPPORTED")
                        }
                        previousAction = when (decision) {
                            is GameDecision.Tap -> "Tapped at (${decision.x}, ${decision.y})"
                            is GameDecision.Swipe -> "Swiped from (${decision.x}, ${decision.y}) to " +
                                "(${decision.endX}, ${decision.endY})"
                            is GameDecision.Finish -> error("A completed decision cannot execute a gesture")
                        }
                        onAction(index + 1)
                    }
                    GameSessionResult.LimitReached
                } finally {
                    brain.close()
                }
            } ?: GameSessionResult.TimedOut
        } catch (error: ScreenImageUnavailable) {
            return failed(error.code)
        } finally {
            withContext(NonCancellable) {
                AppScreens.closeForConversation(owner)
            }
        }
    }

    private fun VirtualDisplayScreen.isShowing(packageName: String): Boolean {
        val root = SystemAccessibilityDriver.getActiveWindowRoot(port.displayId) ?: return false
        return try {
            root.packageName?.toString() == packageName
        } finally {
            @Suppress("DEPRECATION")
            root.recycle()
        }
    }

    private fun gesture(decision: GameDecision, width: Int, height: Int): ScreenAction {
        fun x(value: Int) = value * (width - 1) / 999
        fun y(value: Int) = value * (height - 1) / 999
        return when (decision) {
            is GameDecision.Tap -> ScreenAction.Tap(Target.Point(x(decision.x), y(decision.y)))
            is GameDecision.Swipe -> ScreenAction.Swipe(
                x1 = x(decision.x),
                y1 = y(decision.y),
                x2 = x(decision.endX),
                y2 = y(decision.endY),
                durationMs = 350,
            )
            is GameDecision.Finish -> error("A completed decision cannot execute a gesture")
        }
    }

    private fun failed(code: String): GameSessionResult = GameSessionResult.Failed(code)

    companion object {
        const val ACTION_LIMIT = 12
        private const val STARTUP_TIMEOUT_MS = 8_000L
        private const val SESSION_TIMEOUT_MS = 120_000L
    }
}
