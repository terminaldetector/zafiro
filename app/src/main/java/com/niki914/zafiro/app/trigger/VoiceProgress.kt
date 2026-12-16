package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.model.ToolOutcome
import com.niki914.zafiro.api.model.TurnBlock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The speech language belongs to the microphone session, independent of Android's UI language.
// Never interpolate labels, arguments, task titles or tool results into automatic speech.
internal enum class VoiceAction(private val ru: String, private val en: String) {
    Windows("Проверяю доступные окна.", "Checking available windows."),
    Window("Открываю отдельное окно.", "Opening a separate window."),
    App("Ищу приложение.", "Looking for the app."),
    Launch("Открываю приложение.", "Opening the app."),
    Site("Открываю страницу.", "Opening the page."),
    Screen("Проверяю экран.", "Checking the screen."),
    Search("Ищу элемент на экране.", "Looking for a control on the screen."),
    Scroll("Прокручиваю страницу.", "Scrolling the page."),
    Tap("Нажимаю на элемент.", "Selecting a control."),
    Input("Заполняю поле.", "Filling in a field."),
    Navigate("Перехожу между страницами.", "Navigating between pages."),
    Tabs("Работаю с вкладками.", "Working with tabs."),
    Review("Проверяю результат действия.", "Checking the outcome of the action."),
    Blocked("Этот шаг не удался.", "This step failed.");

    fun phrase(english: Boolean) = if (english) en else ru

    companion object {
        fun from(state: AgentState?, latest: TurnBlock.Tool? = null): VoiceAction? {
            val call = state as? AgentState.ToolRunning ?: return null
            val raw = call.argumentsJson?.takeIf { it.length <= 8192 } ?: return null
            if (call.toolName !in tools) return null
            val args = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
            val op = (args["operation"] as? JsonPrimitive)?.content
            val action = when (call.toolName) {
                "screens" -> when (op) {
                    "list" -> Windows
                    "open", "open_window" -> Window
                    else -> null
                }
                "find_installed_apps" -> App
                "open" -> when {
                    "uri" in args -> Site
                    "package_name" in args -> Launch
                    else -> null
                }
                "screenshot" -> Screen
                "screen_operation" -> when (op) {
                    "read" -> Screen
                    "search" -> Search
                    "scroll_forward", "scroll_backward", "swipe" -> Scroll
                    "tap", "long_click" -> Tap
                    "set_text" -> Input
                    "history_back", "history_forward" -> Navigate
                    "tabs", "new_tab", "switch_tab", "close_tab" -> Tabs
                    else -> null
                }
                else -> null
            } ?: return null
            // ToolRunning can outlive the call while the model is considering its result.
            if (latest == null || latest.invocation.name != call.toolName ||
                latest.invocation.argumentsJson != raw) return action
            return when (latest.outcome) {
                is ToolOutcome.Failed -> Blocked
                is ToolOutcome.Succeeded -> when (action) {
                    Screen, Search, Windows, App, Tabs -> action
                    else -> Review
                }
                null -> action
            }
        }

        private val tools = setOf("screens", "find_installed_apps", "open", "screenshot", "screen_operation")
    }
}

// One live cue across the current chat. No backlog behind user speech or another response.
internal class VoiceProgress(private val english: Boolean) {
    private data class Cue(val action: VoiceAction, val parallel: Boolean)
    private var current: Cue? = null
    private var changedAt = 0L
    private var ticket: Long? = null
    private var lastAt: Long? = null
    private var last: Cue? = null

    fun update(main: VoiceAction?, worker: VoiceAction?, now: Long, generation: Long) {
        val next = main?.let { Cue(it, false) } ?: worker?.let { Cue(it, true) }
        if (next == current) return
        current = next
        changedAt = now
        ticket = generation
    }

    fun description(): String? {
        val cue = current ?: return null
        val prefix = if (!cue.parallel) "" else if (english) "Parallel task. " else "Параллельная задача. "
        return prefix + cue.action.phrase(english)
    }

    fun take(now: Long, generation: Long, available: Boolean): String? {
        val cue = current ?: return null
        if (ticket != generation || now - changedAt < 300) return null
        ticket = null
        if (!available || now - changedAt > 1500) return null
        val elapsed = lastAt?.let { now - it } ?: Long.MAX_VALUE
        if (elapsed < 6500 || (last == cue && elapsed < 20000)) return null
        last = cue
        lastAt = now
        return description()
    }
}
