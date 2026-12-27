package com.lanraragi.reader.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** User initiated only. Work is checkpointed, never scheduled for automatic restart. */
class InspectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
    private var active: Job? = null
    private var latestStart = 0

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        if (active?.isActive == true) return START_NOT_STICKY
        val manager = getSystemService(NotificationManager::class.java)
        try {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.inspect_books), NotificationManager.IMPORTANCE_LOW)
            )
            startForeground(ID, notification(0, 0))
        } catch (e: RuntimeException) {
            Log.e(CHANNEL, "Cannot promote inspection", e)
            android.widget.Toast.makeText(this, R.string.inspect_denied, android.widget.Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        val previous = active
        val next = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                previous?.join()
                var notified = 0L
                ServiceRegistry.inspections?.run { plan ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - notified >= 1000L) {
                        notified = now
                        manager.notify(ID, notification(plan.position, plan.targets.size))
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(CHANNEL, "Inspection paused", e)
            } finally {
                if (active === coroutineContext[Job]) {
                    active = null
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(latestStart)
                }
            }
        }
        active = next
        next.start()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        active?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(done: Int, total: Int): Notification {
        val intent = Intent("start_scene").setClassName(packageName, DownloadService.TARGET_ACTIVITY)
            .putExtra("stage_activity_scene_name", DownloadService.TARGET_SCENE)
        val open = PendingIntent.getActivity(this, ID, intent, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.inspect_books))
            .setContentText(if (total == 0) null else "$done / $total")
            .setContentIntent(open)
            .setProgress(total, done, total == 0)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .build()
    }

    private companion object {
        const val CHANNEL = "download_inspection"
        const val ID = 217
    }
}
