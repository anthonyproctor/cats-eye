package me.proctor.shieldplayer

import me.proctor.shieldplayer.HomeNav.Back
import me.proctor.shieldplayer.HomeNav.Dest
import me.proctor.shieldplayer.HomeNav.MenuKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** recheck-1.8.1 N-H4 and N-L2: no layout traps the viewer on Home. */
class HomeNavTest {
    @Test fun theFirstTabSaysHome() { // owner, 1.13.1: the tab read "Cats Eye"
        assertEquals("Home", HomeNav.tabLabel(Tab.HOME))
        assertEquals(listOf("Home", "Live", "Movies", "Shows", "Sports", "Guide"), Tab.entries.map(HomeNav::tabLabel)) // Sports from 1.15
    }

    @Test fun everyLayoutReachesSettingsSearchTabsAndLayoutPicker() {
        for (l in LayoutStyle.entries) {
            val m = HomeNav.homeMenu(l)
            for (d in listOf(Dest.SETTINGS, Dest.SEARCH, Dest.LIVE, Dest.MOVIES, Dest.SHOWS))
                assertTrue("$l Home can't reach $d: $m", d in m)
            // The layout picker: directly, or in Settings (Layout and Home).
            assertTrue("$l can't reach the layout picker", Dest.LAYOUT in m || Dest.SETTINGS in m)
        }
        // Guide-as-Home's menu also has the picker itself and a way out.
        assertTrue(Dest.LAYOUT in HomeNav.homeMenu(LayoutStyle.GUIDE))
        assertTrue(Dest.EXIT in HomeNav.homeMenu(LayoutStyle.GUIDE))
    }

    /** Presses Back from a fresh Home until the exit prompt, the way the screen applies each answer. */
    private fun backsToExit(l: LayoutStyle, tab: Tab = Tab.HOME, focusedAtStart: Boolean = false): List<Back> {
        var menu = focusedAtStart
        val seen = ArrayList<Back>()
        repeat(4) {
            val b = HomeNav.back(l, tab, menu)
            seen += b
            when (b) {
                Back.CONFIRM_EXIT -> return seen
                Back.FOCUS_MENU, Back.OPEN_MENU -> menu = true
                Back.GO_HOME -> return seen
            }
        }
        return seen
    }

    @Test fun backOnEveryHomeLayoutReachesTheExitPrompt() {
        // final-1.13 Cinema: Back on the rail's Home did nothing. Every layout must end at "Leave Cats Eye?",
        // from Home's content and from Home's menu, within two presses (Guide: menu first).
        for (l in LayoutStyle.entries) {
            for (start in listOf(false, true)) {
                val seen = backsToExit(l, Tab.HOME, start)
                assertEquals("$l from menu=$start: $seen", Back.CONFIRM_EXIT, seen.last())
                assertTrue("$l from menu=$start: $seen", seen.size <= 2)
            }
        }
    }

    @Test fun guideHomeBackOpensTheMenuThenAsksToExit() {
        assertEquals(listOf(Back.OPEN_MENU, Back.CONFIRM_EXIT), backsToExit(LayoutStyle.GUIDE))
        assertEquals(MenuKey.HOME_MENU, HomeNav.menuKey(LayoutStyle.GUIDE, Tab.HOME))
    }

    @Test fun classicHomeBackAsksToExit() {
        // Classic has no tab bar: its tiles are the menu, so the first Back asks (it used to do nothing).
        assertEquals(listOf(Back.CONFIRM_EXIT), backsToExit(LayoutStyle.CLASSIC))
    }

    @Test fun otherLayoutsKeepTabBarThenExit() {
        for (l in listOf(LayoutStyle.GLASS, LayoutStyle.CINEMA, LayoutStyle.HUB)) {
            assertEquals(listOf(Back.FOCUS_MENU, Back.CONFIRM_EXIT), backsToExit(l))
            assertEquals(MenuKey.VIEW_PANEL, HomeNav.menuKey(l, Tab.HOME))
        }
        // Off Home, every layout goes to the menu, then Home (where Guide-as-Home's grid takes over).
        for (l in LayoutStyle.entries) for (tab in listOf(Tab.LIVE, Tab.MOVIES, Tab.SHOWS))
            assertEquals("$l $tab", listOf(Back.FOCUS_MENU, Back.GO_HOME), backsToExit(l, tab))
    }
}
