package com.mediacutter.data.save

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.mediacutter.MainActivity
import com.mediacutter.MediaCutterApp
import com.mediacutter.data.fs.TAG
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the process alive while saves run (todo §14, 3.5): a foreground service with a
 * notification that shows the current save's progress and a *Cancel* action. It stops itself
 * when [Saves] has nothing left to do.
 */
class SaveService : Service() {
    private val scope = MainScope()
    private var watch: Job? = null
    private val saves get() = (application as MediaCutterApp).saves

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) saves.running.firstOrNull()?.cancel()
        // Every start through startForegroundService must be answered with startForeground.
        val n = notification()
        if (Build.VERSION.SDK_INT >= 29) {
            val type = if (Build.VERSION.SDK_INT >= 35) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            startForeground(ID, n, type)
        } else {
            startForeground(ID, n)
        }
        if (watch == null) watch = scope.launch { follow() }
        return START_NOT_STICKY
    }

    private suspend fun follow() {
        val nm = getSystemService(NotificationManager::class.java)
        while (true) {
            // A little after the last save, so the next file of a series doesn't restart the service.
            delay(500)
            if (!saves.busy) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            nm.notify(ID, notification())
        }
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Saving cuts", NotificationManager.IMPORTANCE_LOW))
        }
        val tasks = saves.running.toList()
        val task = tasks.firstOrNull()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, SaveService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_save)
            .setContentTitle(if (task != null) "Saving ${task.name}" else "Saving")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (tasks.size > 1) b.setContentText("and ${tasks.size - 1} more")
        val p = task?.progress
        if (p == null) b.setProgress(0, 0, true) else b.setProgress(1000, (p * 1000).toInt(), false)
        if (task != null) b.addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Cancel", cancel).build())
        return b.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "saves"
        private const val ACTION_CANCEL = "com.mediacutter.CANCEL_SAVE"

        /** Called when a save starts, from the app in the foreground. */
        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, SaveService::class.java))
            } catch (e: IllegalStateException) {
                // Android 12+ refuses a start from the background; the save goes on without it.
                Log.w(TAG, "Can't start the save service", e)
            }
        }
    }
}
