package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.model.TurnBlock
import com.niki914.zafiro.api.model.ToolOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.niki914.zafiro.api.text.PreviewMarkers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal fun spokenCommand(text: String) = text.trim().lowercase().trim('.', '!', '?', ',').trim()

internal fun deferredCommand(text: String): String? {
    for (prefix in listOf("после задачи ", "после задачи, ", "после задачи: ", "after the task ", "after the task, ", "after the task: ")) {
        if (text.startsWith(prefix, ignoreCase = true)) return text.drop(prefix.length).trim().ifBlank { null }
    }
    return null
}

// Bound the side conversation to the recent sequence of actions. Never forward raw page data,
// app names, form text, tool labels, URI parameters, screenshots or tool errors in this trace.
internal fun voiceActionTrace(blocks: List<TurnBlock>): String {
    val steps = blocks.asReversed().asSequence().take(24).filterIsInstance<TurnBlock.Tool>().mapNotNull { tool ->
        val call = tool.invocation
        val action = VoiceAction.from(AgentState.ToolRunning(call.name, "", call.argumentsJson)) ?: return@mapNotNull null
        val outcome = when (tool.outcome) {
            is ToolOutcome.Succeeded -> "tool returned"
            is ToolOutcome.Failed -> "failed"
            null -> "pending"
        }
        val args = runCatching { Json.parseToJsonElement(call.argumentsJson.orEmpty()) as? JsonObject }.getOrNull()
        val window = (args?.get("screen") as? JsonPrimitive)?.content?.takeIf { traceWindow.matches(it) }
        listOfNotNull(window, action.name, outcome).joinToString(" ")
    }.take(6).toList().asReversed()
    return if (steps.isEmpty()) "" else "Recent steps (verify results before claiming success): " +
        steps.joinToString(" -> ") + "\n"
}

private val traceWindow = Regex("phone|new_window|vd-[0-9]{1,10}")

internal class ParallelDialogue(
    private val agent: Agent,
    private val english: Boolean,
    private val transfer: (String, Int) -> Boolean = { _, _ -> false },
) {
    private val recent = ArrayDeque<String>()

    private fun progress(state: AgentState) = if (english) {
        when (state) {
            is AgentState.WaitingApproval -> "The task needs your approval in chat."
            is AgentState.ToolRunning -> "The task is using ${state.toolName}."
            is AgentState.Thinking -> "I am planning the next step."
            is AgentState.Generating -> "I am preparing the response."
            is AgentState.Stopping -> "The task is stopping."
            is AgentState.Idle -> "The task has stopped running."
        }
    } else {
        when (state) {
            is AgentState.WaitingApproval -> "Для продолжения нужно подтверждение в чате."
            is AgentState.ToolRunning -> "Сейчас выполняется шаг с инструментом ${state.toolName}."
            is AgentState.Thinking -> "Обдумываю следующий шаг."
            is AgentState.Generating -> "Готовлю ответ по задаче."
            is AgentState.Stopping -> "Останавливаю задачу."
            is AgentState.Idle -> "Задача уже не выполняется."
        }
    }

    fun contextFor(question: String): String {
        val task = agent.conversation.value.turns.lastOrNull()
        val visible = task?.blocks?.filterIsInstance<TurnBlock.Text>()?.lastOrNull()?.text.orEmpty()
        val status = progress(agent.status.value)
        return "Latest request: ${task?.userText.orEmpty().take(600)}\nStatus: $status\n" +
            voiceActionTrace(task?.blocks.orEmpty()) +
            "Visible progress: ${PreviewMarkers.strip(visible).takeLast(500)}\n" +
            recent.joinToString("\n").takeLast(1200) + "\nSpoken question: ${question.take(2000)}"
    }

    fun remember(question: String, answer: String) {
        recent.addLast("User: $question\nZephyr: $answer")
        if (recent.size > 4) recent.removeFirst()
        agent.recordDialogue(question, answer)
    }

    suspend fun reply(question: String, display: (String) -> Unit, speak: (String) -> Unit) {
        val status = progress(agent.status.value)
        val prompt = contextFor(question)
        val output = StringBuilder()
        val phrases = SpokenStream()
        var buffered = true
        var finished = false
        if (spokenCommand(question) in setOf("как дела с задачей", "что с задачей", "что задачи", "статус задачи", "что ты делаешь", "что ты сейчас делаешь",
                "task status", "what are you doing", "how is the task going")) {
            output.append(status)
            speak(status)
        } else {
            try {
                withTimeoutOrNull(30000L) {
                    agent.voiceDialogue(prompt).collect { delta ->
                        if (output.length < 2400) {
                            val part = delta.take(2400 - output.length)
                            output.append(part)
                            // Hold a possible routing marker until the whole response has arrived.
                            val prefix = output.toString().trimStart()
                            if (!buffered || (!"[TASK ".startsWith(prefix) && !prefix.startsWith("[TASK "))) {
                                display("$question\n$output")
                                phrases.push(if (buffered) output.toString() else part).forEach(speak)
                                buffered = false
                            }
                        }
                    }
                    finished = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed side request never retries as a device command or interrupts the main task.
            }
            if (buffered) {
                val priority = Regex("""\[TASK ([0-9])\]""").matchEntire(output.toString().trim())
                    ?.groupValues?.get(1)?.toIntOrNull()
                if (finished && priority != null) {
                    if (transfer(question, priority)) return
                    output.clear()
                    output.append(if (english) "The task queue is full." else "В очереди нет места.")
                } else if (!finished || output.toString().trimStart().startsWith("[TASK ")) output.clear()
            }
            phrases.push(if (buffered) output.toString() else "", final = true).forEach(speak)
            if (output.isBlank()) {
                output.append(if (english) "Voice reply unavailable. " else "Не удалось получить ответ. ").append(status)
                speak(output.toString())
            }
        }
        display("$question\n$output")
        remember(question, output.toString())
    }
}
