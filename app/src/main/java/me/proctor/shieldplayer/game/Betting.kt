package me.proctor.shieldplayer.game

/**
 * 1.46: Settings > Sports and scores > "Betting on this TV", and the set-up guide's question. This TV's own choice,
 * never synced. Everything that shows or fetches anything about betting asks here, so a third choice ("My own bets")
 * is one more entry with its own [lines] and [householdBets], not another round through the screens.
 */
enum class Betting(val label: String, /** Spreads, totals, moneylines and win prices for the game on screen. */ val lines: Boolean,
                   /** The open bets a home hub sends, and what they change: the Bets tab's list, events, the game order. */ val householdBets: Boolean) {
    OFF("Off", lines = false, householdBets = false),
    LINES("Lines", lines = true, householdBets = true);

    /** The Bets tab, Full's Bets column and the strip's Bets and Lines pages are there at all. */
    val shown get() = lines || householdBets

    companion object {
        /** A choice this version doesn't know (a newer one's, after going back a version) reads as Off. */
        fun parse(s: String?): Betting = entries.firstOrNull { it.name == s } ?: OFF
    }
}
