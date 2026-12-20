package com.niki914.zafiro.app.watch

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.os.SystemClock
import com.niki914.zafiro.chat.agentic.buildin.TextToolResult
import com.niki914.zafiro.chat.agentic.buildin.impl.WatchTasks
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.util.UUID

internal class ActiveWatch(val owner: String, val rule: WatchRule) {
    val id = UUID.randomUUID().toString().take(12)
    val source = WatchSource(owner, rule)
    val changes = WatchChanges(rule)
    val deadline = SystemClock.elapsedRealtime() + rule.minutes * 60000L
    val started = CompletableDeferred<Boolean>()
    var speak = rule.speak
    var job: Job? = null
    var latest = ""
    var reading: BriefReading? = null
    var failures = 0

    fun status(): String {
        val current = reading?.current(SystemClock.elapsedRealtime(), rule.seconds, deadline)
        return "$id ${rule.kind} ${rule.title}, speak=$speak, title_only=${rule.titleOnly}, interval=${rule.seconds}s, " +
            "remaining=${(deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0)/1000}s, failures=$failures" +
            (rule.brief?.let { " brief=${it.wire}, current=${current?.key ?: "unavailable"}" } ?: "") +
            if (latest.isEmpty() || rule.brief != null) "" else ", last update (untrusted data): $latest"
    }
}

// The registry, launch acknowledgement and lifecycle operations all run on the main dispatcher.
internal class WatchController(private val app: Application) : WatchTasks {
    override suspend fun execute(owner: String, args: JsonObject) = withContext(Dispatchers.Main.immediate) {
        val mine = WatchService.tasks.values.filter { it.owner == owner }
        val id = args.argument("id")
        val target = mine.firstOrNull { it.id == id }
        when (args.argument("operation")) {
            "list" -> TextToolResult.success(mine.joinToString("\n") { it.status() }.ifEmpty { "No active watches." })
            "stop" -> {
                val selected = if (id == "all") mine else listOfNotNull(target)
                if (selected.isEmpty()) return@withContext fail("Unknown watch in this chat.")
                selected.forEach { WatchService.stop(it) }
                TextToolResult.success("Stopped ${selected.size}.")
            }
            "voice" -> {
                if (target == null) return@withContext fail("Unknown watch in this chat.")
                target.speak = args.argument("speak").toBooleanStrictOrNull() ?: return@withContext fail("Specify speak.")
                if (!target.speak) WatchService.mute(target.id)
                TextToolResult.success(target.status())
            }
            "start" -> {
                val rule = try { WatchRule.parse(args) } catch (e: IllegalArgumentException) {
                    return@withContext fail(e.message ?: "Invalid arguments.")
                }
                mine.firstOrNull { it.rule.copy(speak = rule.speak) == rule }?.let {
                    return@withContext TextToolResult.success("Already registered. Use voice to change readout. " + it.status())
                }
                if (WatchService.tasks.size >= 8) return@withContext fail("Limit of eight simultaneous watches.")
                if (!app.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
                    return@withContext fail("Enable Zephyr notifications to see and control watches.")
                }
                val entry = ActiveWatch(owner, rule)
                WatchService.tasks[entry.id] = entry
                var accepted = false
                try {
                    app.startForegroundService(Intent(app, WatchService::class.java).putExtra("start", entry.id))
                    accepted = withTimeoutOrNull(18000) { entry.started.await() } == true
                    if (accepted) TextToolResult.success(entry.status())
                    else fail("Could not start. Verify notification access, source, field and window.")
                } catch (_: IllegalStateException) {
                    fail("Open Zephyr and start the watch again.")
                } finally {
                    if (!accepted) WatchService.stop(entry)
                }
            }
            else -> fail("Expected start, list, voice or stop.")
        }
    }

    private fun fail(reason: String) = TextToolResult.failure("WATCH_UNAVAILABLE", reason)
}
