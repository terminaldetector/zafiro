package com.niki914.zafiro.app.parallel

import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.api.model.isRunning
import com.niki914.zafiro.app.trigger.LiveVoice

/** The composer and the floating line use the same dispatch before touching the primary draft. */
internal enum class TextDispatch { Main, Accepted, InChat, Full, DeferredUnavailable }

internal fun dispatchText(owner: Agent, message: String, forceBusy: Boolean = false): TextDispatch {
    val busy = forceBusy || owner.status.value.isRunning
    val voice = LiveVoice.ask.takeIf { LiveVoice.owner === owner && LiveVoice.state.value.ready }
    if (voice != null && !LiveVoice.state.value.paused && ShiftRequest.parse(message) != null) {
        return if (voice(message)) TextDispatch.InChat else TextDispatch.Full
    }
    val accepted = when (val route = TaskRouting.route(message, busy)) {
        TaskRoute.Main -> return TextDispatch.Main
        is TaskRoute.Parallel -> ParallelTasks.start(owner, route)
        is TaskRoute.Deferred -> if (!busy) return TextDispatch.Main
            else voice?.invoke(message) ?: return TextDispatch.DeferredUnavailable
        TaskRoute.Dialogue -> {
            val reply = voice ?: owner.liveInput
            if (reply != null) return if (reply(message)) TextDispatch.InChat else TextDispatch.DeferredUnavailable
            ParallelTasks.start(owner, message)
        }
    }
    return if (accepted) TextDispatch.Accepted else TextDispatch.Full
}
