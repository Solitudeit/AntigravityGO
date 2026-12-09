package io.github.agy.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import io.github.agy.app.runtime.AgyRuntime

class AgyApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Antigravity runtime",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the local Ubuntu proot and agy acp process active."
            setShowBadge(false)
        }
        mgr.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "agy_runtime"

        @Volatile
        private var instance: AgyApplication? = null

        fun app(): AgyApplication = instance
            ?: error("AgyApplication not initialised")

        /** Lazily created so cold start stays cheap. */
        val runtime: AgyRuntime by lazy { AgyRuntime(app()) }
    }
}
