package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.game.CompanionFocus.Effect
import me.proctor.shieldplayer.game.CompanionFocus.Key
import me.proctor.shieldplayer.game.CompanionFocus.S
import me.proctor.shieldplayer.game.CompanionFocus.Zone
import org.junit.Assert.assertEquals
import org.junit.Test

/** gc-fix: the Game Companion's one focus model (spec.md "Game Companion focus model"). */
class CompanionFocusTest {
    private val tabs = 5
    private fun go(s: S, vararg keys: Key, rows: Int = 8): Pair<S, Effect> {
        var cur = s; var last = Effect.NONE
        for (k in keys) { val (n, e) = CompanionFocus.press(cur, k, tabs, rows); cur = n; last = e }
        return cur to last
    }

    @Test fun rightFromTheVideoEntersOnTheSelectedTab() {
        val (s, e) = go(S(Zone.VIDEO, 2, 0), Key.RIGHT)
        assertEquals(S(Zone.TABS, 2, 0), s); assertEquals(Effect.NONE, e)
    }

    @Test fun leftAndRightMoveBetweenTabsAndLeftAtTheFirstGoesToTheVideo() {
        assertEquals(3, go(S(Zone.TABS, 2, 0), Key.RIGHT).first.tab)
        assertEquals(tabs - 1, go(S(Zone.TABS, tabs - 1, 0), Key.RIGHT).first.tab) // stops at the last tab, no wrap
        assertEquals(1, go(S(Zone.TABS, 2, 0), Key.LEFT).first.tab)
        val (s, e) = go(S(Zone.TABS, 0, 0), Key.LEFT)
        assertEquals(Zone.VIDEO, s.zone); assertEquals(Effect.TO_VIDEO, e)
    }

    @Test fun downEntersTheContentWhichScrollsAndUpAtTheTopReturnsToTheTabs() {
        val (s1, _) = go(S(Zone.TABS, 1, 0), Key.DOWN, Key.DOWN, Key.DOWN)
        assertEquals(S(Zone.CONTENT, 1, 2), s1)
        assertEquals(7, go(s1, *Array(20) { Key.DOWN }).first.row) // stops at the last row
        assertEquals(S(Zone.TABS, 1, 0), go(s1, Key.UP, Key.UP, Key.UP).first)
        // Left and Right inside the content never leave the panel or switch tab under the viewer.
        assertEquals(s1, go(s1, Key.LEFT, Key.RIGHT).first)
    }

    @Test fun backGoesToTheVideoThenASecondBackCloses() {
        val (s1, e1) = go(S(Zone.CONTENT, 3, 4), Key.BACK)
        assertEquals(Zone.VIDEO, s1.zone); assertEquals(Effect.TO_VIDEO, e1)
        assertEquals(3, s1.tab) // the tab is kept for the next Right
        assertEquals(Effect.CLOSE, go(s1, Key.BACK).second)
        assertEquals(Effect.TO_VIDEO, go(S(Zone.TABS, 0, 0), Key.BACK).second)
    }

    @Test fun channelAndMediaKeysPassToThePlayerFromEveryZone() {
        for (z in Zone.entries) assertEquals(z.name, Effect.PASS, go(S(z, 1, 1), Key.OTHER).second)
    }

    @Test fun okActivatesAContentRow() {
        assertEquals(Effect.ACTIVATE, go(S(Zone.CONTENT, 4, 1), Key.OK).second)
        assertEquals(Effect.NONE, go(S(Zone.TABS, 4, 0), Key.OK).second)
    }

    @Test fun whichGameHasNoTabs() {
        val (s, _) = CompanionFocus.press(S(Zone.CONTENT, 0, 0), Key.UP, 0, 3, tabbed = false)
        assertEquals(Zone.CONTENT, s.zone)
        assertEquals(Effect.TO_VIDEO, CompanionFocus.press(S(Zone.CONTENT, 0, 1), Key.LEFT, 0, 3, tabbed = false).second)
        assertEquals(Zone.CONTENT, CompanionFocus.press(S(Zone.VIDEO, 0, 0), Key.RIGHT, 0, 3, tabbed = false).first.zone)
    }

    @Test fun aRefreshNeverMovesTheHighlight() {
        // Newest play first: a new play arrives on top, the highlighted play moves down one and keeps the highlight.
        val before = listOf("p3", "p2", "p1")
        val after = listOf("p4", "p3", "p2", "p1")
        assertEquals(2, CompanionFocus.keepRow("p2", 1, after))
        assertEquals(1, CompanionFocus.keepRow("p2", 1, before)) // same data: same row
        assertEquals(1, CompanionFocus.keepRow("gone", 5, listOf("a", "b"))) // its row left: the nearest one
        assertEquals(0, CompanionFocus.keepRow(null, 0, emptyList()))
    }
}
