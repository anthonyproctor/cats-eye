package me.proctor.shieldplayer.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps "This device is the hub" reachable while the TV is off (the Shield sleeps with the TV over HDMI-CEC
 * but stays on the network). A foreground service with a quiet notification, plus a partial wake lock so the
 * CPU answers sync requests. Runs only while hub mode is on.
 */
class HubService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("hub", "Home hub", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, "hub")
            .setContentTitle("Cats Eye hub is on")
            .setContentText("Keeping lists and history in step for the other TVs.")
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
        if (wake == null) {
            wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "catseye:hub").apply { setReferenceCounted(false); acquire() }
        }
        SyncManager.get(this).start()
        return START_STICKY
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        super.onDestroy()
    }
}
