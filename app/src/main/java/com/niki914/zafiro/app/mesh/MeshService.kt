package com.niki914.zafiro.app.mesh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import com.niki914.zafiro.app.MainActivity
import com.niki914.zafiro.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MeshService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var owner: MeshSession? = null
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "zephyr.mesh.stop") {
            Mesh.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        val channel = "zephyr_mesh"
        val title = getString(R.string.mesh_title)
        manager.createNotificationChannel(NotificationChannel(channel, title, NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, MeshService::class.java).setAction("zephyr.mesh.stop"),
            PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, channel).setContentTitle(title).setContentIntent(open)
            .setSmallIcon(android.R.drawable.ic_popup_sync).setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null, getString(R.string.mesh_disconnect), stop).build())
        try {
            startForeground(42024, builder.build())
            owner = Mesh.start()
            if (owner == null) stopSelf() else scope.launch {
                Mesh.state.collect { value ->
                    if (!value.connected && !value.connecting) {
                        stopSelfResult(startId)
                    } else {
                        val count = value.inbox.count { it.pending }
                        val text = if (value.connecting) getString(R.string.mesh_connecting)
                            else getString(R.string.mesh_summary_counts, value.peers.size, count)
                        manager.notify(42024, builder.setContentText(text).build())
                    }
                }
            }
        } catch (_: RuntimeException) {
            Mesh.stop("service")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        owner?.let { Mesh.stop(owner = it) }
        scope.cancel()
        super.onDestroy()
    }
}
