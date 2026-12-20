package com.niki914.zafiro.app.watch

import android.content.Context
import com.niki914.zafiro.app.R

internal enum class BriefTopic(val wire: String, val missing: Int) {
    Order("order", R.string.shift_order_missing),
    Telegram("telegram", R.string.shift_telegram_missing),
    Build("build", R.string.shift_build_missing),
}

// The only values admitted into a brief are fixed statuses and a bounded unread count.
// Never read an arbitrary notification, title, screen label, order number or workflow name aloud.
internal data class BriefValue(val key: String, val label: Int, val count: Int = 0) {
    fun render(context: Context): String = context.getString(label, count)
}

private val orderLabel = Regex("""(?:(?:статус(?: заказа)?|order status|status)[: —-]+)?(?:заказ |order )?(.+)""")
private val unreadLabel = Regex("""(?:непрочитанные(?: сообщения| чаты)?|не прочитано|unread(?: messages| chats)?|непрочитанных(?: сообщений| чатов)?)[: —-]+([0-9]{1,3})""")
private val unreadFirst = Regex("""([0-9]{1,3}) (?:непрочитанн(?:ых|ое) сообщени[йея]|непрочитанн(?:ых|ый) чат(?:ов|а)?|unread messages?|unread chats?)""")

internal fun BriefTopic.decode(raw: String): BriefValue? {
    val value = raw.trim().lowercase()
    return when (this) {
        BriefTopic.Telegram -> {
            val match = unreadLabel.matchEntire(value) ?: unreadFirst.matchEntire(value) ?: return null
            val n = match.groupValues[1].toInt()
            BriefValue("unread=$n", R.string.shift_unread, n)
        }
        BriefTopic.Order -> when (orderLabel.matchEntire(value)?.groupValues?.get(1)) {
            "принят", "accepted" -> BriefValue("accepted", R.string.shift_accepted)
            "собирается", "в сборке", "сборка", "собирают", "preparing" -> BriefValue("preparing", R.string.shift_preparing)
            "готов", "собран", "готов к выдаче", "готов к получению", "ready", "ready for pickup" -> BriefValue("ready", R.string.shift_ready)
            "в пути", "в доставке", "in transit", "out for delivery" -> BriefValue("in_transit", R.string.shift_transit)
            "доставлен", "выполнен", "delivered" -> BriefValue("delivered", R.string.shift_delivered)
            "отменен", "отменён", "cancelled", "canceled" -> BriefValue("cancelled", R.string.shift_order_cancelled)
            else -> null
        }
        BriefTopic.Build -> when (value) {
            "queued", "pending", "requested", "waiting" -> BriefValue("queued", R.string.shift_queued)
            "in_progress", "running" -> BriefValue("running", R.string.shift_building)
            "completed" -> BriefValue("completed", R.string.shift_completed)
            "success" -> BriefValue("success", R.string.shift_passed)
            "failure", "failed", "timed_out" -> BriefValue("failure", R.string.shift_failed)
            "cancelled", "canceled" -> BriefValue("cancelled", R.string.shift_cancelled)
            else -> null
        }
    }
}

internal data class BriefReading(val value: BriefValue, val sampledAt: Long) {
    fun current(now: Long, intervalSeconds: Int, deadline: Long): BriefValue? =
        value.takeIf { now < deadline && now - sampledAt in 0..minOf(120_000L, intervalSeconds * 1000L + 10_000L) }
}

internal fun shiftBrief(context: Context, owner: String?, topics: Set<BriefTopic>, now: Long): String? {
    val tasks = WatchService.tasks.values.filter { it.owner == owner && it.rule.brief != null }
    // Ordinary questions without a configured source retain the agent's full conversation context.
    if (topics.isNotEmpty() && tasks.none { it.rule.brief in topics }) return null
    if (tasks.isEmpty()) return context.getString(R.string.shift_empty)
    return BriefTopic.entries.mapNotNull { topic ->
        if (topics.isNotEmpty() && topic !in topics) return@mapNotNull null
        val matching = tasks.filter { it.rule.brief == topic }
        if (topics.isEmpty() && matching.isEmpty()) return@mapNotNull null
        val task = matching.singleOrNull()
        val value = task?.reading?.current(now, task.rule.seconds, task.deadline)
        value?.render(context) ?: context.getString(topic.missing)
    }.joinToString(" ")
}
