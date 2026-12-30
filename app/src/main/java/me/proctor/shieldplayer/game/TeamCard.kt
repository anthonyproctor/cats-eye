package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.GameGroups
import me.proctor.shieldplayer.SportsItem

/** 1.49.2: what a Your Teams card says of its game. Plain Kotlin, tested in TeamCardTest. */
object TeamCard {
    /** [line]: the score and clock, or the game to come; null: the programme's title is shown. [over]: this programme's game has ended in its channel's picture. */
    data class Shown(val line: String?, val over: Boolean = false, val live: Boolean = false, val game: Game? = null,
        /** 1.51: false while the scoreboard hasn't answered yet: a game the guide lists may be last night's, shown again, so it isn't called LIVE before that. */
        val known: Boolean = true)

    /**
     * The game this programme names, else [team]'s game today. Nothing is ahead of the picture: the score is ESPN's from [delayMs] ago, and
     * none until there is one that old. A final is shown only for the programme's own game, so a game on now that ESPN spells some
     * other way never wears an earlier one's.
     */
    fun shown(item: SportsItem, team: String, games: List<Game>, delayMs: Long): Shown {
        val own = GameGroups.gameFor(item, games)
        val g = own ?: GameMatch.forTeam(listOf(team), null, games) ?: return Shown(null)
        if (g.state == "pre") return Shown("${g.away.abbr} at ${g.home.abbr}  ·  ${g.detail}", game = g)
        val then = GameData.fresh(g.id, delayMs)
        val line = then?.takeIf { it.live || it.final && own != null }?.let { "${it.scoreLine}  ·  ${it.detail}" }
        return Shown(line, over = own?.final == true && !GameData.stillOn(g.id, delayMs), live = then?.live == true, game = g)
    }
}
