package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.model.TurnBlock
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

internal class ParallelDialogue(private val agent: Agent, private val english: Boolean) {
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

    suspend fun reply(question: String, display: (String) -> Unit, speak: (String) -> Unit) {
        val task = agent.conversation.value.turns.lastOrNull()
        val visible = task?.blocks?.filterIsInstance<TurnBlock.Text>()?.lastOrNull()?.text.orEmpty()
        val status = progress(agent.status.value)
        val prompt = "Running request: ${task?.userText.orEmpty().take(600)}\nStatus: $status\n" +
            "Visible progress: ${PreviewMarkers.strip(visible).takeLast(500)}\n" +
            recent.joinToString("\n").takeLast(1200) + "\nSpoken question: ${question.take(2000)}"
        val output = StringBuilder()
        val phrases = SpokenStream()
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
                            display("$question\n$output")
                            phrases.push(part).forEach(speak)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed side request never retries as a device command or interrupts the main task.
            }
            phrases.push("", final = true).forEach(speak)
            if (output.isBlank()) {
                output.append(if (english) "Voice reply unavailable. " else "Не удалось получить ответ. ").append(status)
                speak(output.toString())
            }
        }
        display("$question\n$output")
        recent.addLast("User: $question\nZephyr: $output")
        if (recent.size > 4) recent.removeFirst()
        agent.recordDialogue(question, output.toString())
    }
}
