package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.app.parallel.TaskRoute
import com.niki914.zafiro.app.parallel.TaskRouting
import com.niki914.zafiro.api.TurnStart
import com.niki914.zafiro.api.model.Draft
import com.niki914.zafiro.api.model.TurnBlock
import com.niki914.zafiro.api.model.isRunning
import com.niki914.zafiro.api.text.PreviewMarkers

/** Main thread only. A sentence can finish while the agent is still in a tool call. */
internal class VoiceTurns(private val owner: Agent) {
    private var id = owner.conversation.value.id
    var pending = ""
        private set

    fun matches(current: Agent): Boolean {
        if (current !== owner) return false
        if (id == null) id = owner.conversation.value.id
        return owner.conversation.value.id == id
    }

    fun clearPending() { pending = "" }

    fun append(text: String): Boolean {
        val combined = "$pending $text".trim()
        if (combined.length > 8000) return false
        pending = combined
        return true
    }

    fun flush(current: Agent, dispatch: ((TaskRoute.Parallel) -> Unit)? = null): Boolean {
        if (pending.isBlank() || !matches(current) || owner.status.value.isRunning) return false
        // Two ASR finals can form one command. Consume a batch once even when the queue
        // rejects it, so it cannot fire unexpectedly after a later task frees a slot.
        if (dispatch != null) {
            val route = TaskRouting.route(pending, busy = false)
            if (route is TaskRoute.Parallel) {
                pending = ""
                dispatch(route)
                return true
            }
        }
        val draft = owner.draft.value
        val started = try {
            owner.updateDraft { Draft(text = TaskRouting.normalize(pending)) }
            owner.stream("voice") == TurnStart.Started
        } finally {
            owner.updateDraft { draft }
        }
        if (started) pending = ""
        return started
    }

    fun answer(index: Int = owner.conversation.value.turns.lastIndex): String {
        val blocks = owner.conversation.value.turns.getOrNull(index)?.blocks.orEmpty()
        return PreviewMarkers.strip(blocks.filterIsInstance<TurnBlock.Text>().joinToString("\n") { it.text }).trim()
    }
}
