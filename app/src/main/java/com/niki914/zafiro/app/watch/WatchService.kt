package com.niki914.zafiro.app.watch

import android.app.Notification
import java.io.IOException
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import com.niki914.zafiro.app.MainActivity
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.trigger.TaskSpeech
import com.niki914.zafiro.business.application.ApplicationService
import com.niki914.zafiro.repo.XRepo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WatchService : Service() {
    internal companion object {
        val tasks = linkedMapOf<String, ActiveWatch>()
        private var instance: WatchService? = null
        private const val CHANNEL = "zephyr_watches"
        private const val ID = 42018
        private const val STOP = "zephyr.watch.STOP"
        fun stop(task: ActiveWatch) {
            if (tasks.remove(task.id) == null) return
            task.started.complete(false)
            task.job?.cancel()
            mute(task.id)
            instance?.refresh()
        }
        fun mute(id: String) { instance?.speech?.cancel(id) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private val speech by lazy { TaskSpeech(this, scope) { refresh() } }
    private var latestStart = 0

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        if (intent?.action == STOP) {
            val id = intent.getStringExtra("id")
            tasks.values.filter { id == null || id == it.id }.forEach { stop(it) }
            if (id == null) speech.cancelAll() else mute(id)
            refresh()
            return START_NOT_STICKY
        }
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.watch_name),
            NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(ID, summary())
        } catch (_: RuntimeException) {
            stopSelf()
            return START_NOT_STICKY
        }
        instance = this
        val task = tasks[intent?.getStringExtra("start")]
        if (task != null && task.job == null) {
            task.job = scope.launch {
                try {
                    monitor(task)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (task.started.isCompleted) stopped(task, R.string.shift_watch_lost)
                } finally {
                    tasks.remove(task.id)
                    task.started.complete(false)
                    refresh()
                }
            }
        }
        refresh()
        return START_NOT_STICKY
    }

    private suspend fun monitor(task: ActiveWatch) {
        val rule = task.rule
        val timer = rule.kind == "timer"
        while (true) {
            if (!notifications.areNotificationsEnabled() ||
                notifications.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
            ) return
            val now = SystemClock.elapsedRealtime()
            if (now >= task.deadline && !timer) {
                if (rule.brief != null) stopped(task, R.string.shift_watch_ended)
                return
            }
            val lock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Zephyr:check")
            lock.acquire(20000L)
            try {
                val update = withContext(Dispatchers.IO) {
                    val enabled = XRepo.builtinTools.enabled().map { it.name }
                    if ("watch" !in enabled || (rule.kind == "screen" && "screen_operation" !in enabled)) throw WatchClosed()
                    if (timer) null else {
                        val change = task.changes.update(task.source.sample())
                        if (rule.brief != null && task.changes.briefValue == null) {
                            throw IOException("No unique recognized shift status")
                        }
                        change
                    }
                }
                task.reading = task.changes.briefValue?.let { BriefReading(it, now) }
                task.started.complete(true)
                task.failures = 0
                if (timer && now >= task.deadline) {
                    post(task, getString(R.string.watch_reminder), task.speak)
                    return
                }
                if (update != null && SystemClock.elapsedRealtime() < task.deadline) {
                    task.latest = update
                    post(task, task.reading?.value?.render(this) ?: update, task.speak)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.reading = null
                if (!task.started.isCompleted || e is WatchClosed || ++task.failures >= 3) throw e
            } finally {
                if (lock.isHeld) lock.release()
            }
            val remaining = task.deadline - SystemClock.elapsedRealtime()
            val wait = if (timer) remaining else minOf(rule.seconds * 1000L, remaining)
            delay(wait.coerceAtLeast(1))
        }
    }

    private fun stopAction(id: String? = null): Notification.Action {
        val intent = Intent(this, WatchService::class.java).setAction(STOP).putExtra("id", id)
        val action = PendingIntent.getService(this, id?.hashCode() ?: ID, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(null, getString(if (id == null) R.string.watch_stop_all else R.string.watch_stop), action).build()
    }

    private fun summary() = Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_popup_sync).setContentTitle(getString(R.string.watch_name))
        .setContentText(if (tasks.isEmpty()) getString(R.string.watch_playing) else
            getString(R.string.voice_task_active_count, tasks.size))
        .setStyle(Notification.BigTextStyle().bigText(tasks.values.joinToString("\n") { it.rule.title }))
        .setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true).setOnlyAlertOnce(true)
        .addAction(stopAction()).build()

    private fun stopped(task: ActiveWatch, reason: Int) {
        val message = getString(reason)
        post(task, message, false, terminal = true)
        if (task.speak) speech.enqueue(task.id, task.owner, message)
    }

    private fun post(task: ActiveWatch, message: String, speak: Boolean, terminal: Boolean = false) {
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(ApplicationService.EXTRA_TARGET_CONVERSATION_ID, task.owner)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(task.rule.title)
            .setContentText(message).setStyle(Notification.BigTextStyle().bigText(message))
            .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(this, task.id.hashCode(), open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        if (!terminal && task.rule.kind != "timer" && task.failures < 3) builder.addAction(stopAction(task.id))
        notifications.notify(task.id, ID + 1, builder.build())
        if (speak) speech.enqueue(task.id, task.owner, task.rule.readout(message))
    }

    private fun refresh() {
        if (tasks.isEmpty() && !speech.busy) {
            stopSelfResult(latestStart)
        } else if (instance === this) notifications.notify(ID, summary())
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            tasks.values.toList().forEach { stop(it) }
        }
        scope.cancel()
        super.onDestroy()
    }
}
