package com.powerplayer.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.powerplayer.app.R
import com.powerplayer.app.ui.VideoPlayerActivity

/**
 * Keeps a video's sound playing after the user leaves the player (Settings › Play in background).
 * The libVLC player stays in [VideoPlayerActivity]; this service only makes the process a
 * foreground media app (so Android doesn't kill it), holds CPU/Wi-Fi awake, and shows a
 * notification whose buttons talk to the player through [controller].
 */
class BackgroundVideoService : Service() {

    /** Implemented by the video player while it is playing in the background. */
    interface Controller {
        val isPlaying: Boolean
        val title: String
        fun togglePlay()
        fun stopFromNotification()
    }

    private val wakeLock by lazy {
        (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PowerPlayer:video-bg")
            .apply { setReferenceCounted(false) }
    }

    @Suppress("DEPRECATION")
    private val wifiLock by lazy {
        (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PowerPlayer:video-bg")
            .apply { setReferenceCounted(false) }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    /** Re-draws the notification and wake locks after the player changed state on its own. */
    private fun refreshNow() {
        val c = controller ?: return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(c))
        if (c.isPlaying) {
            if (!wakeLock.isHeld) wakeLock.acquire(6 * 60 * 60 * 1000L)
            if (!wifiLock.isHeld) wifiLock.acquire()
        } else releaseLocks()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> controller?.togglePlay()
            ACTION_STOP -> { controller?.stopFromNotification(); stop(); return START_NOT_STICKY }
        }
        val c = controller
        if (c == null) { stop(); return START_NOT_STICKY }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(c),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            )
        } catch (e: Exception) {
            Log.w("PowerPlayer", "background video: startForeground refused", e)
        }
        if (c.isPlaying) {
            if (!wakeLock.isHeld) wakeLock.acquire(6 * 60 * 60 * 1000L)
            if (!wifiLock.isHeld) wifiLock.acquire()
        } else releaseLocks()
        return START_NOT_STICKY
    }

    private fun buildNotification(c: Controller): Notification {
        createChannel()
        fun pi(action: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, BackgroundVideoService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, VideoPlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_video)
            .setContentTitle(c.title)
            .setContentText(if (c.isPlaying) "Playing in background" else "Paused")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (c.isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
                if (c.isPlaying) "Pause" else "Play", pi(ACTION_TOGGLE, 1)
            )
            .addAction(R.drawable.ic_close, "Stop", pi(ACTION_STOP, 2))
            .setStyle(androidx.media.app.NotificationCompat.MediaStyle().setShowActionsInCompactView(0, 1))
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false) }
            )
        }
    }

    private fun releaseLocks() {
        if (wakeLock.isHeld) wakeLock.release()
        if (wifiLock.isHeld) wifiLock.release()
    }

    private fun stop() {
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        instance = null
        releaseLocks()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 43
        private const val ACTION_TOGGLE = "com.powerplayer.BG_TOGGLE"
        private const val ACTION_STOP = "com.powerplayer.BG_STOP"

        @Volatile
        var controller: Controller? = null

        @Volatile
        private var instance: BackgroundVideoService? = null

        val isRunning get() = instance != null

        /** Player state changed (paused by a call, resumed…): update without restarting the service. */
        fun refresh() {
            instance?.refreshNow()
        }

        /** Start (or refresh the notification) — call while the activity is still in front. */
        fun update(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, BackgroundVideoService::class.java))
            }.onFailure { Log.w("PowerPlayer", "background video service not started", it) }
        }

        fun stop(context: Context) {
            controller = null
            context.stopService(Intent(context, BackgroundVideoService::class.java))
        }
    }
}
