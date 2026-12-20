package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.app.parallel.TaskRouting
import com.niki914.zafiro.app.watch.BriefTopic

/** Session-local reference to the last successful read. Never retain a command or its value. */
internal class BriefFocus {
    private var last: Set<BriefTopic>? = null
    private var at = 0L

    fun remember(topics: Set<BriefTopic>, now: Long) {
        last = topics
        at = now
    }

    fun followUp(input: String, now: Long): Set<BriefTopic>? {
        val topics = last ?: return null
        if (now - at in 0..60_000L) {
            when (spokenCommand(input)) {
                "а сейчас", "а теперь", "что изменилось", "есть изменения", "and now", "any changes" -> return topics
            }
            if (TaskRouting.player(input) != null) return null
        }
        last = null
        return null
    }
}
