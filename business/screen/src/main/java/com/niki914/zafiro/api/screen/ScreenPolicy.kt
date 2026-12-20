package com.niki914.zafiro.api.screen

/** A background instruction is a constraint for the whole turn, including every tool call. */
object ScreenPolicy {
    private val background = Regex(
        """(?<![\p{L}\p{N}])(?:в фоне|в фоновом режиме|фоном|фоново|без переключения|не переключай|не переключаясь|""" +
            """не сворачивай|не закрывай|не мешая|не трогай (?:мой |основной )?экран|(?:я |мне )?остаюсь в|оставь .{0,50}на экране|""" +
            """пока я в|я сейчас в|я нахожусь в|внутренн[\p{L}]* окн[\p{L}]*|виртуальн[\p{L}]* (?:окн|диспле|экран)[\p{L}]*|""" +
            """(?:отдельн|фонов|собственн|втор)[\p{L}]* окн[\p{L}]*|не трогая (?:мой |основной )?экран|""" +
            """внутри (?:зефира|zephyr)|в бэкграунде|(?:private|separate|background) (?:display|window)|""" +
            """невидим[\p{L}]* окн[\p{L}]*|in (?:the )?background|without switching|while I|stay in|keep .{0,50}on screen|""" +
            """internal window|virtual (?:window|screen|display))(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE,
    )
    fun requiresWindow(text: String) = background.containsMatchIn(text)

    fun backgroundOnly(source: String, text: String): Boolean =
        source == "followup_private" || source == "recurring_task" || source == "parallel_task" || requiresWindow(text)
}
