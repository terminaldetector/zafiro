package com.niki914.zafiro.app.game

import com.niki914.zafiro.chat.game.GameDecision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class GameFrame(val png: ByteArray, val index: Int, val previous: String)

internal data class GameMetrics(
    val decisionMs: Long = 0,
    val planMs: Long = 0,
    val plansUsed: Int = 0,
    val missedPlans: Int = 0,
    val planning: Boolean = false,
)

// All coordination is confined to the session dispatcher. Only the decision lane returns a gesture.
internal class GameBrain(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val onMetrics: (GameMetrics) -> Unit,
    private val planner: (suspend (GameFrame) -> String?)?,
    private val decide: suspend (GameFrame, String?) -> GameDecision?,
) {
    private data class Plan(val frame: Int, val started: Long, val text: String)

    private var metrics = GameMetrics()
    private var lastRequest = -2
    private var latest: Plan? = null
    private var job: Job? = null

    private fun publish(value: GameMetrics) {
        metrics = value
        onMetrics(value)
    }

    suspend fun step(frame: GameFrame, final: Boolean): GameDecision? {
        currentCoroutineContext().ensureActive()
        val now = clock()
        val plan = latest
        latest = null
        val hint = plan?.takeIf { frame.index - it.frame in 1..3 && now - it.started <= TTL_MS }?.text
        if (plan != null && hint == null) publish(metrics.copy(missedPlans = metrics.missedPlans + 1))
        if (!final && planner != null && job?.isActive != true && frame.index - lastRequest >= 2) {
            lastRequest = frame.index
            publish(metrics.copy(planning = true))
            job = scope.launch {
                val text = try {
                    withTimeoutOrNull(TTL_MS) { planner.invoke(frame)?.trim()?.take(480) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                currentCoroutineContext().ensureActive()
                val elapsed = clock() - now
                if (!text.isNullOrBlank() && elapsed <= TTL_MS) latest = Plan(frame.index, now, text)
                publish(metrics.copy(planning = false, planMs = elapsed,
                    missedPlans = metrics.missedPlans + if (latest == null) 1 else 0))
            }
        }
        val decision = decide(frame, hint)
        currentCoroutineContext().ensureActive()
        publish(metrics.copy(decisionMs = clock() - now,
            plansUsed = metrics.plansUsed + if (hint == null) 0 else 1))
        return decision
    }

    fun close() {
        job?.cancel()
        latest = null
    }

    private companion object {
        const val TTL_MS = 15_000L
    }
}
