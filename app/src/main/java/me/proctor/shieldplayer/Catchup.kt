package me.proctor.shieldplayer

import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

/**
 * Catch-up (timeshift) for channels with tv_archive=1. Xtream panels take the start time as wall-clock
 * "YYYY-MM-DD:HH-MM" in the SERVER's time zone (server_info.timezone), plus a duration in minutes.
 * Two URL forms exist in the wild; the path form is tried first, then the query form.
 */
object Catchup {
    private val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd:HH-mm", Locale.ROOT)

    fun zone(serverTimeZone: String?): ZoneId =
        runCatching { ZoneId.of(serverTimeZone?.trim()?.ifEmpty { null } ?: "UTC", ZoneId.SHORT_IDS) }.getOrDefault(ZoneId.of("UTC"))

    /** Server wall-clock start. Note: in the repeated hour when clocks fall back, two instants share one label. */
    fun startLabel(epochSec: Long, zone: ZoneId): String = fmt.format(Instant.ofEpochSecond(epochSec).atZone(zone))

    /** Whole minutes, rounded up, at least 1. */
    /** Clamped to 1 minute .. 24 hours: guide times are untrusted (threat-1.12 M3). */
    fun durationMinutes(start: Long, stop: Long): Int = ((stop - start + 59) / 60).coerceIn(1, 24 * 60).toInt()

    /** A programme can be replayed if it started inside the archive window and has already started. */
    fun isReplayable(start: Long, nowSec: Long, archiveDays: Int): Boolean =
        archiveDays > 0 && start < nowSec && start >= nowSec - archiveDays * 86_400L

    private fun seg(v: String) = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
    private fun q(v: String) = URLEncoder.encode(v, "UTF-8")

    fun pathUrl(c: Credentials, streamId: String, start: Long, stop: Long, zone: ZoneId): String =
        "${c.server}/timeshift/${seg(c.username)}/${seg(c.password)}/${durationMinutes(start, stop)}/${startLabel(start, zone)}/${seg(streamId)}.ts"

    fun queryUrl(c: Credentials, streamId: String, start: Long, stop: Long, zone: ZoneId): String =
        "${c.server}/streaming/timeshift.php?username=${q(c.username)}&password=${q(c.password)}" +
            "&stream=${q(streamId)}&start=${startLabel(start, zone)}&duration=${durationMinutes(start, stop)}"
}
