package me.proctor.shieldplayer.guide

import java.time.Instant
import java.time.ZoneId

/** Time math for the guide grid. All times are epoch seconds; labels and slots follow the TV's zone. */
object GridMath {
    const val SLOT = 1800L

    /** Start of the local half hour containing [t]. Works for zones with :30 and :45 offsets and across DST. */
    fun floorToSlot(t: Long, zone: ZoneId): Long {
        val offset = zone.rules.getOffset(Instant.ofEpochSecond(t)).totalSeconds
        val local = t + offset
        val flooredLocal = Math.floorDiv(local, SLOT) * SLOT
        return flooredLocal - offset
    }

    /** Local half-hour boundaries in [from, to). Skipped local times (spring forward) simply don't appear. */
    fun slots(from: Long, to: Long, zone: ZoneId): List<Long> {
        val out = ArrayList<Long>()
        var t = floorToSlot(from, zone)
        if (t < from) t = nextSlot(t, zone)
        while (t < to) {
            out += t
            t = nextSlot(t, zone)
        }
        return out
    }

    private fun nextSlot(t: Long, zone: ZoneId): Long {
        // Step 30 real minutes, then snap to the local half hour (handles :45 zones and DST shifts).
        var n = floorToSlot(t + SLOT, zone)
        if (n <= t) n = floorToSlot(t + 2 * SLOT, zone)
        return n
    }

    /** Horizontal position in dp of time [t] relative to [origin]. */
    fun x(t: Long, origin: Long, dpPerMinute: Float): Float = (t - origin) / 60f * dpPerMinute

    /** Width in dp of a programme, from its real duration (a 1:00-3:00 show on a spring-forward night is 60 min wide). */
    fun width(start: Long, stop: Long, dpPerMinute: Float): Float = (stop - start).coerceAtLeast(0) / 60f * dpPerMinute

    /** True if [t] is the first slot of a new local day (draw a date marker there). */
    fun isNewDay(t: Long, zone: ZoneId): Boolean {
        val d = Instant.ofEpochSecond(t).atZone(zone)
        val prev = Instant.ofEpochSecond(t - 1).atZone(zone)
        return d.toLocalDate() != prev.toLocalDate()
    }

    /** "Today", "Tomorrow", "Yesterday" or null (caller formats a date). */
    fun relativeDay(t: Long, nowSec: Long, zone: ZoneId): String? {
        val day = Instant.ofEpochSecond(t).atZone(zone).toLocalDate()
        val today = Instant.ofEpochSecond(nowSec).atZone(zone).toLocalDate()
        return when (day) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            today.minusDays(1) -> "Yesterday"
            else -> null
        }
    }
}
