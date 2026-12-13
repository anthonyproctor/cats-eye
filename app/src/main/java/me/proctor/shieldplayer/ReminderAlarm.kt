package me.proctor.shieldplayer

import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle

/**
 * Reminders when Cats Eye isn't on screen (threat check 1.12, "Reminders"):
 * - an inexact alarm (no exact-alarm permission) wakes [ReminderReceiver] a couple of minutes early;
 * - the receiver only posts a notification. It never starts an activity (Android 12+ blocks that trampoline);
 * - the notification's tap is an immutable, explicit [PendingIntent.getActivity] for [ReminderActivity], which is
 *   not exported. Its only extra is the reminder key; the stream is looked up in the store, never carried.
 * - [ReminderActivity] hands the key to the app in process memory ([PendingTune]) and opens [MainActivity] with no
 *   extras, so nothing another app sends to the exported MainActivity can make it tune a channel.
 * The in-app prompt ([me.proctor.shieldplayer.ui.ReminderHost]) still handles reminders while the app is open.
 */
object ReminderAlarm {
    const val CHANNEL = "reminders"
    const val EXTRA_KEY = "reminder"
    private const val EARLY_S = 120L
    private const val WINDOW_MS = 90_000L

    /** Arms one alarm for the next reminder (or cancels it). Call on app start and whenever the list changes. */
    fun arm(ctx: Context, list: ReminderList, nowSec: Long = System.currentTimeMillis() / 1000) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmIntent(ctx)
        val next = nextAlarmSec(list, nowSec)
        if (next == null) { am.cancel(pi); return }
        val at = next * 1000
        runCatching { am.setWindow(AlarmManager.RTC_WAKEUP, at, WINDOW_MS, pi) }
    }

    /** When to wake for the next reminder not yet announced (a reminder inside its lead time already was). */
    fun nextAlarmSec(list: ReminderList, nowSec: Long): Long? = list.items.firstOrNull { !it.pending && it.start - EARLY_S > nowSec }?.let { it.start - EARLY_S }

    /** Reminders to announce when the alarm fires. */
    fun dueNow(list: ReminderList, nowSec: Long) = list.items.filter { !it.pending && it.start - nowSec in -it.graceS..EARLY_S }

    fun alarmIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 1, Intent(ctx, ReminderReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun tapIntent(ctx: Context, key: String): PendingIntent = PendingIntent.getActivity(
        ctx, key.hashCode(), Intent(ctx, ReminderActivity::class.java).putExtra(EXTRA_KEY, key),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** The words on the notification: title and channel name only. */
    fun text(r: Reminder, nowSec: Long): Pair<String, String> {
        val mins = ((r.start - nowSec + 59) / 60).coerceAtLeast(0)
        return r.title.take(120) to (r.channelName.take(80) + if (mins > 0) " · starts in $mins min" else " · starting now")
    }

    /** Asks for the notification permission (Android 13+) the first time a reminder is set. */
    fun askPermission(activity: Activity?) {
        if (activity == null || Build.VERSION.SDK_INT < 33) return
        if (activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        runCatching { activity.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 41) }
    }

    fun post(ctx: Context, r: Reminder, nowSec: Long) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Programme reminders", NotificationManager.IMPORTANCE_HIGH))
        val (title, body) = text(r, nowSec)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(ctx, CHANNEL) else android.app.Notification.Builder(ctx)
        val n = b.setSmallIcon(R.mipmap.ic_launcher).setContentTitle(title).setContentText(body)
            .setContentIntent(tapIntent(ctx, r.key)).setAutoCancel(true).setCategory(android.app.Notification.CATEGORY_REMINDER).build()
        runCatching { nm.notify(r.key.hashCode(), n) }
    }
}

/** Fired by the alarm: posts notifications for reminders starting soon, then arms the next one. Not exported. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val now = System.currentTimeMillis() / 1000
        val l = ReminderStore.load(context).pruned(now)
        ReminderStore.save(context, l)
        ReminderAlarm.dueNow(l, now).forEach { ReminderAlarm.post(context, it, now) }
        ReminderAlarm.arm(context, l, now)
    }
}

/** In-process hand-off from a notification tap to the running app. Nothing outside the process can set it. */
object PendingTune {
    @Volatile var key: String? = null
    fun take(): String? = key.also { key = null }
}

/** The notification's target. Not exported; reads the reminder key, hands it over, opens the app and closes. */
class ReminderActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = intent?.getStringExtra(ReminderAlarm.EXTRA_KEY)?.take(200)
        if (key != null && ReminderStore.load(this).items.any { it.key == key }) PendingTune.key = key
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
