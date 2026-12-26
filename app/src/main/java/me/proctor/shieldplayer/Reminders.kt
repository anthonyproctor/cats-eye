package me.proctor.shieldplayer

import android.content.Context
import me.proctor.shieldplayer.sync.Json

/**
 * Programme reminders (1.12). A minute before a programme starts, Cats Eye shows a prompt; at the start time it
 * switches to the channel unless the viewer said no. When the app isn't on screen, a notification (see
 * [ReminderAlarm]) offers it instead. Stores the stream id, names and times only: never an address or login.
 */
data class Reminder(val streamId: String, val channelName: String, val title: String, val start: Long, val stop: Long,
    /**
     * 1.31 Coming Up: a game reminder names the household team key here, and [streamId] is "game:<league path>:<ESPN id>".
     * It never switches by itself: at the start it asks "Tune in?" ([tune] is the channel the guide had for it, if any).
     */
    val game: String? = null, val tune: String? = null,
    /**
     * Review S2: a game ESPN has no time for yet ([start] is its midnight-Eastern placeholder). It never prompts or arms;
     * Coming Up's refresh sets the real time when ESPN posts it.
     */
    val pending: Boolean = false) {
    val key get() = "$streamId@$start"
    val isGame get() = game != null
    /**
     * How long after its start a reminder is kept and still offered. Review S6: a game's for 15 minutes, so a late
     * tap on its notification still gets "Tune in?"; a pending one for the whole day (it could start at any hour).
     */
    val graceS get() = when { pending -> 86_400L; isGame -> ReminderList.GAME_GRACE_S; else -> ReminderList.GRACE_S }
    fun kept(nowSec: Long) = start > nowSec - graceS
}

class ReminderList(items: List<Reminder>) {
    val items: List<Reminder> = items.sortedBy { it.start }

    fun has(streamId: String, start: Long) = items.any { it.streamId == streamId && it.start == start }

    fun add(r: Reminder, nowSec: Long): ReminderList? {
        if (r.start <= nowSec || has(r.streamId, r.start)) return null
        val live = items.filter { it.kept(nowSec) }
        if (live.size >= MAX) return null
        return ReminderList(live + r.copy(title = r.title.take(120), channelName = r.channelName.take(80)))
    }

    fun remove(streamId: String, start: Long) = ReminderList(items.filterNot { it.streamId == streamId && it.start == start })

    /**
     * 1.18 review LOW 4: every reminder moved by [deltaSec], when "Guide off by an hour?" changes, so a reminder keeps
     * matching its (moved) programme in the guide and fires at the moved time.
     */
    fun shifted(deltaSec: Long) = if (deltaSec == 0L) this else ReminderList(items.map { if (it.isGame) it else it.copy(start = it.start + deltaSec, stop = it.stop + deltaSec) }) // 1.31: ESPN's game times aren't the guide's

    /** Drops reminders whose start passed more than their grace ago (the app was closed when they fell due). */
    fun pruned(nowSec: Long) = ReminderList(items.filter { it.kept(nowSec) })

    /** The reminder to prompt for now: starting within [LEAD_S] (or just started). Never a pending game. */
    fun due(nowSec: Long): Reminder? = items.firstOrNull { !it.pending && it.start - nowSec <= LEAD_S && nowSec - it.start < it.graceS }

    /** Seconds until the next prompt, for the wait between checks. */
    fun secondsToNext(nowSec: Long): Long? = items.firstOrNull { !it.pending && it.start - LEAD_S > nowSec }?.let { it.start - LEAD_S - nowSec }

    /**
     * Review S2: Coming Up's refresh hands over each game's current start ([starts]: game id -> (start, time known)).
     * A moved game (NFL flex) or one whose time ESPN just posted gets the new start and stop; saving re-arms the alarm.
     * Unchanged: this same list (no write).
     */
    fun retimed(starts: Map<String, Pair<Long, Boolean>>): ReminderList {
        var changed = false
        val out = items.map { r ->
            val (s, known) = starts[r.streamId]?.takeIf { r.isGame } ?: return@map r
            if (r.start == s && r.pending == !known) r else { changed = true; r.copy(start = s, stop = s + (r.stop - r.start).coerceIn(3600, 6 * 3600), pending = !known) }
        }
        return if (changed) ReminderList(out) else this
    }

    /** 1.31: a game reminder by its game id, whatever its start (ESPN may move the time). */
    fun hasGame(gameId: String) = items.any { it.isGame && it.streamId == gameId }
    fun removeGame(gameId: String) = ReminderList(items.filterNot { it.isGame && it.streamId == gameId })

    fun toJson(): String = Json.value(items.map { r ->
        mapOf("id" to r.streamId, "ch" to r.channelName, "t" to r.title, "s" to r.start, "e" to r.stop).let { m ->
            if (r.game == null) m else m + mapOf("g" to r.game, "tu" to r.tune) + (if (r.pending) mapOf("p" to true) else emptyMap())
        }
    })

    companion object {
        const val MAX = 50
        const val LEAD_S = 60L
        /** A reminder that fell due while the prompt couldn't show is still offered for this long after its start. */
        const val GRACE_S = 120L
        /** Review S6: a game reminder is kept, and its notification still offers Tune in, this long after the start. */
        const val GAME_GRACE_S = 15 * 60L

        fun parse(json: String?): ReminderList {
            val l = json?.let { runCatching { MiniJson.parse(it) as? List<*> }.getOrNull() } ?: return ReminderList(emptyList())
            return ReminderList(l.mapNotNull { o ->
                val m = o as? Map<*, *> ?: return@mapNotNull null
                val id = Json.s(m, "id") ?: return@mapNotNull null
                val s = Json.l(m, "s") ?: return@mapNotNull null
                Reminder(id, Json.s(m, "ch").orEmpty().take(80), Json.s(m, "t").orEmpty().take(120), s, Json.l(m, "e") ?: s,
                    Json.s(m, "g")?.take(20), Json.s(m, "tu")?.take(40), m["p"] == true)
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

/** 1.31 review N7: a game reminder's game, from its id ("game:<path>:<ESPN id>") and title ("Broncos at Jets"). Pure. */
object GameReminders {
    /** 1.48: the race weekend of a Formula 1 session's reminder ("game:f1:<weekend>:<session>"), else null. */
    fun f1Race(r: Reminder): String? = r.streamId.takeIf { r.isGame && it.startsWith("game:f1:") }?.removePrefix("game:f1:")?.substringBeforeLast(':')?.takeIf { it.isNotBlank() }

    fun fixture(r: Reminder): me.proctor.shieldplayer.game.Fixture? {
        if (!r.isGame || !r.streamId.startsWith("game:")) return null
        val rest = r.streamId.removePrefix("game:")
        val path = rest.substringBeforeLast(':'); val id = rest.substringAfterLast(':')
        if (!id.matches(Regex("[0-9]{1,15}")) || path.isBlank()) return null
        val away = r.title.substringBefore(" at "); val home = r.title.substringAfter(" at ", "")
        if (home.isBlank() || away.isBlank()) return null
        fun side(n: String) = me.proctor.shieldplayer.game.SideTeam(n, n, n, n, null)
        return me.proctor.shieldplayer.game.Fixture(id, path, r.start * 1000, true, "in", side(home), side(away), null)
    }
}
