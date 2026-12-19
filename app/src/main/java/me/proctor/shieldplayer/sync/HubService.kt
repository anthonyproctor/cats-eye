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
    private var wifi: android.net.wifi.WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 1.37 (second opinion #1): a preview process never runs the hub. SyncManager doesn't start it there, but a
        // START_STICKY restart can land in a preview process (a real hub was on when "Look around first" restarted
        // the app): stop before any notification, channel or lock, and ask not to be restarted. The next real start
        // brings the hub back (SyncManager.start() with mode SELF).
        if (refuseInPreview()) { stopSelf(startId); return START_NOT_STICKY }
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
        if (wifi == null) {
            // Keeps Wi-Fi awake too (a sleeping radio drops the hub off the network); harmless on Ethernet.
            @Suppress("DEPRECATION")
            wifi = runCatching { (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager)
                .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "catseye:hub").apply { setReferenceCounted(false); acquire() } }.getOrNull()
        }
        SyncManager.get(this).start()
        return START_STICKY
    }

    /** True (and nothing else done) while a preview runs. */
    internal fun refuseInPreview(): Boolean = me.proctor.shieldplayer.preview.Preview.active

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        wifi?.let { if (it.isHeld) it.release() }
        wifi = null
        super.onDestroy()
    }
}
