package io.github.agy.app.runtime

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import io.github.agy.app.AgyApplication
import io.github.agy.app.MainActivity
import io.github.agy.app.R

/** Foreground anchor so the agent survives the UI going to background. */
class AgyRuntimeService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        return START_STICKY
    }

    private fun startForegroundCompat() {
        val launch = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification: Notification = Notification.Builder(this, AgyApplication.CHANNEL_ID)
            .setContentTitle("Antigravity GO")
            .setContentText("Runtime is running")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(launch)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
    }

    companion object {
        private const val NOTIFICATION_ID = 0x4159
    }
}
