package com.niki914.zafiro.app.parallel

import com.niki914.zafiro.app.watch.BriefTopic

/** Only complete read-only clauses and at most one explicit player command. */
internal data class ShiftRequest(val topics: Set<BriefTopic>, val media: String?, val question: String) {
    companion object {
        private val summary = setOf("сводка смены", "сводка по смене", "дай сводку смены", "что по смене", "shift summary", "shift update")
        private val order = Regex("""(?:(?:а )?что (?:там )?(?:с заказом|по заказу)|как там заказ|а заказ|статус заказа|заказ готов|проверь (?:статус )?заказа?|order status|check (?:the )?order|is the order ready)""")
        private val telegram = Regex("""(?:(?:а )?что (?:нового |там )?в |сколько непрочитанных в |проверь |проверь сч[её]тчик в |check |unread in )(?:телеграм(?:м|е|ме)?|телеге|телегу|тг|telegram)|а (?:телега|тг|телеграм|telegram)|telegram (?:status|unread)""")
        private val build = Regex("""(?:(?:(?:а )?что (?:там )?(?:с|со|по)|проверь|как там|статус) (?:билд(?:ом|а|у)?|сборк[ауие]|сборкой|build)|а (?:билд|сборка|build)|сборка прошла|билд прошел|билд прошёл|build status|check (?:the )?build|did the build pass)""")
        private val separator = Regex("""\s*[,;]\s*(?:(?:и|and)\s+)?|\s+(?:и|and)\s+""")
        // Streaming ASR often omits delimiters between two requests.
        private val adjacent = Regex("""\s+(?=(?:что |как там |проверь |статус |сводка |сколько непрочитанных |check |shift summary|build status|order status|telegram status|следующий трек|предыдущий трек|музыку (?:тише|громче)))""")
        private val spaces = Regex("""\s+""")

        fun parse(text: String): ShiftRequest? {
            if (text.length !in 4..240) return null
            val clean = text.trim().lowercase().trimEnd('.', '!').replace(spaces, " ")
            val parts = clean.split(separator).flatMap { part ->
                val phrase = part.removeSuffix("?")
                if (order.matches(phrase) || telegram.matches(phrase) || build.matches(phrase)) {
                    listOf(part)
                } else part.split(adjacent)
            }
            if (parts.size > 4) return null
            var media: String? = null
            val reads = mutableListOf<String>()
            val topics = linkedSetOf<BriefTopic>()
            var all = false
            for (part in parts) {
                val phrase = part.removeSuffix("?")
                when {
                    phrase in summary -> all = true
                    order.matches(phrase) -> topics.add(BriefTopic.Order)
                    telegram.matches(phrase) -> topics.add(BriefTopic.Telegram)
                    build.matches(phrase) -> topics.add(BriefTopic.Build)
                    media == null && TaskRouting.player(part) != null -> {
                        media = part
                        continue
                    }
                    else -> return null
                }
                reads.add(part)
            }
            if (reads.isEmpty()) return null
            return ShiftRequest(if (all) emptySet() else topics, media, reads.joinToString(", "))
        }
    }
}
