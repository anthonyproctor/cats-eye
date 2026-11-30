package me.proctor.shieldplayer

import android.content.Context
import me.proctor.shieldplayer.sync.Json

/**
 * Programme reminders (1.12). A minute before a programme starts, Cats Eye shows a prompt; at the start time it
 * switches to the channel unless the viewer said no. When the app isn't on screen, a notification (see
 * [ReminderAlarm]) offers it instead. Stores the stream id, names and times only: never an address or login.
 */
data class Reminder(val streamId: String, val channelName: String, val title: String, val start: Long, val stop: Long) {
    val key get() = "$streamId@$start"
}

class ReminderList(items: List<Reminder>) {
    val items: List<Reminder> = items.sortedBy { it.start }

    fun has(streamId: String, start: Long) = items.any { it.streamId == streamId && it.start == start }

    fun add(r: Reminder, nowSec: Long): ReminderList? {
        if (r.start <= nowSec || has(r.streamId, r.start)) return null
        val live = items.filter { it.start > nowSec - GRACE_S }
        if (live.size >= MAX) return null
        return ReminderList(live + r.copy(title = r.title.take(120), channelName = r.channelName.take(80)))
    }

    fun remove(streamId: String, start: Long) = ReminderList(items.filterNot { it.streamId == streamId && it.start == start })

    /**
     * 1.18 review LOW 4: every reminder moved by [deltaSec], when "Guide off by an hour?" changes, so a reminder keeps
     * matching its (moved) programme in the guide and fires at the moved time.
     */
    fun shifted(deltaSec: Long) = if (deltaSec == 0L) this else ReminderList(items.map { it.copy(start = it.start + deltaSec, stop = it.stop + deltaSec) })

    /** Drops reminders whose start passed more than [GRACE_S] ago (the app was closed when they fell due). */
    fun pruned(nowSec: Long) = ReminderList(items.filter { it.start > nowSec - GRACE_S })

    /** The reminder to prompt for now: starting within [LEAD_S] (or just started). */
    fun due(nowSec: Long): Reminder? = items.firstOrNull { it.start - nowSec <= LEAD_S && nowSec - it.start < GRACE_S }

    /** Seconds until the next prompt, for the wait between checks. */
    fun secondsToNext(nowSec: Long): Long? = items.firstOrNull { it.start - LEAD_S > nowSec }?.let { it.start - LEAD_S - nowSec }

    fun toJson(): String = Json.value(items.map { mapOf("id" to it.streamId, "ch" to it.channelName, "t" to it.title, "s" to it.start, "e" to it.stop) })

    companion object {
        const val MAX = 50
        const val LEAD_S = 60L
        /** A reminder that fell due while the prompt couldn't show is still offered for this long after its start. */
        const val GRACE_S = 120L

        fun parse(json: String?): ReminderList {
            val l = json?.let { runCatching { MiniJson.parse(it) as? List<*> }.getOrNull() } ?: return ReminderList(emptyList())
            return ReminderList(l.mapNotNull { o ->
                val m = o as? Map<*, *> ?: return@mapNotNull null
                val id = Json.s(m, "id") ?: return@mapNotNull null
                val s = Json.l(m, "s") ?: return@mapNotNull null
                Reminder(id, Json.s(m, "ch").orEmpty().take(80), Json.s(m, "t").orEmpty().take(120), s, Json.l(m, "e") ?: s)
            }.distinctBy { it.key }.take(MAX))
        }
    }
}

object ReminderStore {
    private fun p(ctx: Context) = ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE)
    fun load(ctx: Context): ReminderList = ReminderList.parse(p(ctx).getString("list", null))
    /** Writes only when the list changed (no flash writes on a timer); re-arms the alarm when it did. */
    fun save(ctx: Context, l: ReminderList): Boolean {
        val json = l.toJson()
        if (p(ctx).getString("list", null) == json) return false
        p(ctx).edit().putString("list", json).apply()
        ReminderAlarm.arm(ctx, l)
        return true
    }
}
