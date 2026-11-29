package me.proctor.shieldplayer

import android.view.KeyEvent

/**
 * The episode player's queue and its Next / Previous controls, the pure parts (EpisodeQueueTest).
 * 1.13 QA: the queue runs across seasons, so a season's last episode has a Next (review M9); Next is one key away
 * mid-episode; and the episode row's focus can't drift from what the screen shows (item 6).
 */
object EpisodeQueue {
    /**
     * The whole show in watching order (seasons ascending, episodes by number) and [ep]'s place in it.
     * Season 0 (specials) never joins the main run: playing a special keeps the old one-season queue.
     * Without [info], [fallback] (the episode's own season) is used as it was before.
     */
    fun forEpisode(info: SeriesInfo?, ep: Episode, fallback: List<Episode> = listOf(ep)): Pair<List<Episode>, Int> {
        val queue = when {
            info == null -> fallback
            ep.season <= 0 -> info.episodes[ep.season].orEmpty().sortedBy { it.number }
            else -> (info.seasons + info.episodes.keys).distinct().filter { it > 0 }.sorted()
                .flatMap { s -> info.episodes[s].orEmpty().sortedBy { it.number } }
                .distinctBy { it.id }
        }.ifEmpty { fallback }
        val i = queue.indexOfFirst { it.id == ep.id }
        return if (i >= 0) queue to i else fallback to fallback.indexOfFirst { it.id == ep.id }.coerceAtLeast(0)
    }

    enum class Button { PREVIOUS, NEXT, EPISODES }

    /** Down from the scrub bar lands on Next episode when there is one, so Next is a single press away. */
    fun firstFocus(hasPrevious: Boolean, hasNext: Boolean): Button = when {
        hasNext -> Button.NEXT
        hasPrevious -> Button.PREVIOUS
        else -> Button.EPISODES
    }

    /** Skip keys jump episodes from anywhere in the player: +1 next, -1 previous, null for any other key. */
    fun jumpFor(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_CHANNEL_UP -> 1
        KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_CHANNEL_DOWN -> -1
        else -> null
    }

    /**
     * The episode row is left only when focus really goes after having arrived. The first focus callback after the
     * row is attached says "no focus yet"; treating that as a leave cleared the row while its button kept focus.
     */
    fun leftRow(active: Boolean, hadFocus: Boolean, hasFocus: Boolean, trayOrPicker: Boolean): Boolean =
        active && hadFocus && !hasFocus && !trayOrPicker

    /** The controls' timeout: never while paused, scrubbing or in the episode row. */
    fun controlsMayHide(playing: Boolean, scrubbing: Boolean, rowActive: Boolean): Boolean =
        playing && !scrubbing && !rowActive
}
