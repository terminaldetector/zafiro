package com.niki914.zafiro.app.parallel

import com.niki914.zafiro.api.screen.ScreenPolicy
import com.niki914.zafiro.app.trigger.deferredCommand
import com.niki914.zafiro.app.trigger.parallelCommand

/** Only final, user-authored input goes through this router. Never parse model output or page text. */
internal sealed interface TaskRoute {
    data object Main : TaskRoute
    data object Dialogue : TaskRoute
    data class Deferred(val text: String) : TaskRoute
    data class Parallel(val requests: List<String>, val priority: Int = 5) : TaskRoute
}

internal object TaskRouting {
    private val whitespace = Regex("""\s+""")
    private val courtesy = Regex(
        """^(?:(?:а ещё|а еще|и ещё|и еще|ещё|еще|и|также|пожалуйста|давай|and also|also|and|please)[ ,]+)+""",
        RegexOption.IGNORE_CASE,
    )
    private val pause = Regex(
        """(?:(?:останови|остановить|выключи|приостанови|отключи|стоп|пауза) (?:музыку|музыка|трек|воспроизведение|плеер)|""" +
            """поставь (?:(?:музыку|трек|плеер) на паузу|на паузу (?:музыку|трек|плеер))|""" +
            """(?:stop|pause|turn off) (?:the |my )?(?:music|song|track|playback))""", RegexOption.IGNORE_CASE,
    )
    private val directScreen = Regex(
        """^(?:открой|запусти|включи|покажи|сделай скриншот|прочитай экран|open|launch|start|take a screenshot)(?:\s|$)""",
        RegexOption.IGNORE_CASE,
    )
    fun requestsPhone(text: String) = directScreen.containsMatchIn(request(text)) && !ScreenPolicy.requiresWindow(text)
    private val boundary = Regex(
        """(?:\s*[,;.!]\s*|\s+(?:и|а также|а ещё|а еще|параллельно|and also|and)\s+)(?=\S)""",
        RegexOption.IGNORE_CASE,
    )
    private val dependent = Regex(
        """[?«»"“”`]|(?:^|[\s,])(?:не|нет|если|когда|потом|затем|после|сначала|через|там|его|её|ее|их|это|напиши|введи|процитируй|отправь|write|type|send|""" +
            """в нём|в нем|в ней|not|never|if|then|when|after|before|there|it|that|them)(?=$|[\s,.!])""",
        RegexOption.IGNORE_CASE,
    )
    private val brand = Regex(
        """(?:открой|запусти|включи) (?:приложени[ея]? )?вкус[ -]?вилл?""", RegexOption.IGNORE_CASE,
    )

    private fun plain(text: String) = text.trim().trimEnd('.', '!', ',').trim().replace(whitespace, " ")
    private fun request(text: String) = plain(text).replaceFirst(courtesy, "").trim()
    fun pauseMusic(text: String) = pause.matches(request(text))
    fun containsPausePair(text: String) = independent(text)?.any(::pauseMusic) == true

    fun normalize(text: String): String {
        val task = request(text)
        return if (brand.matches(task)) "Открой приложение ВкусВилл" else text.trim()
    }

    // Only optimize the local media key paired with an explicit app launch. Leave planning to the model.
    // Keep multi-step procedures, conditions, questions and dictation intact.
    private fun independent(text: String): List<String>? {
        if (text.length > 512 || dependent.containsMatchIn(text)) return null
        for (separator in boundary.findAll(text)) {
            val first = request(text.substring(0, separator.range.first))
            val second = request(text.substring(separator.range.last + 1))
            if (first.isBlank() || second.isBlank()) continue
            val separate = (pause.matches(first) && directScreen.containsMatchIn(second)) ||
                (pause.matches(second) && directScreen.containsMatchIn(first))
            if (separate) {
                // A window constraint at either end governs both launches.
                if (ScreenPolicy.requiresWindow(text) && (requestsPhone(first) || requestsPhone(second))) return null
                return listOf(normalize(first), normalize(second))
            }
        }
        return null
    }

    // Explicit corrections bypass the side model so the executor sees them before its next action.
    private val correction = Regex(
        """^(?:нет[, ]+|поправка[,: ]+|я (?:имел|имела) в виду |лучше |вместо этого |(?:только )?не (?:отправляй|нажимай|покупай|заказывай|оплачивай|открывай|удаляй|оформляй|трогай)\b|""" +
            """no[, ]+|actually[, ]+|i meant |instead[, ]+|(?:do not|don't|don’t) (?:send|click|buy|order|pay|open|delete|touch)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val reference = Regex(
        """(?:^|\s)(?:этот|эту|это|тот|ту|его|её|ее|там|первый|второй|третий|туда|назад|that|this|it|there|first|second|third)(?=$|[\s,.!?])""",
        RegexOption.IGNORE_CASE,
    )

    fun updatesCurrent(text: String): Boolean {
        val phrase = request(text)
        return correction.containsMatchIn(phrase) ||
            (directScreen.containsMatchIn(phrase) && reference.containsMatchIn(phrase))
    }

    fun route(text: String, busy: Boolean): TaskRoute {
        val raw = text.trim()
        deferredCommand(raw)?.let { return TaskRoute.Deferred(it) }
        val explicit = parallelCommand(raw)
        val command = explicit ?: raw
        independent(command)?.let { return TaskRoute.Parallel(it) }
        if (explicit != null || pauseMusic(command)) return TaskRoute.Parallel(listOf(normalize(command)))
        if (!busy) return TaskRoute.Main
        if (updatesCurrent(command)) return TaskRoute.Dialogue
        val task = request(command)
        if (!task.endsWith('?') && directScreen.containsMatchIn(task)) {
            return TaskRoute.Parallel(listOf(normalize(command)))
        }
        return TaskRoute.Dialogue
    }
}
