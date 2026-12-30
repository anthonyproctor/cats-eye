package me.proctor.shieldplayer

import me.proctor.shieldplayer.SettingsMenu.Block
import me.proctor.shieldplayer.SettingsMenu.Section
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 1.17 two-pane Settings: every setting from the old single page is reachable in exactly one section. */
class SettingsMenuTest {
    /** The old page's headings (1.17 before the menu) and the block each one became. */
    private val oldPage = mapOf(
        "Appearance" to Block.APPEARANCE, "Audio" to Block.AUDIO, "Content" to Block.CONTENT_AND_KEYBOARD,
        "Hidden and new" to Block.HIDDEN_AND_NEW, "Sports Now on Home" to Block.SPORTS_ON_HOME, "Game Companion" to Block.GAME_COMPANION,
        "Profiles and sync" to Block.HUB_AND_SYNC, "Performance" to Block.PERFORMANCE, "Artwork and trailers" to Block.ARTWORK,
        "Where to watch" to Block.WHERE_TO_WATCH, "Streaming services" to Block.STREAMING_SERVICES, "Who's watching" to Block.WHO_IS_WATCHING,
        "Lineup" to Block.LINEUP, "Home rows" to Block.HOME_ROWS, "Updates and help" to Block.UPDATES_AND_HELP, "Subtitles" to Block.SUBTITLES,
        "Live TV" to Block.LIVE_TV, "Picture" to Block.PICTURE, "Guide" to Block.GUIDE, "Extra guide" to Block.EXTRA_GUIDE,
        "Account" to Block.ACCOUNT, "Streams on this TV" to Block.STREAMS_ON_TV, "Advanced" to Block.ADVANCED, "About" to Block.ABOUT,
    )

    @Test fun everyBlockIsInExactlyOneSection() {
        for (b in Block.entries) assertEquals("$b", 1, Section.entries.count { b in it.blocks })
        for (s in Section.entries) assertEquals("$s lists a block twice", s.blocks.size, s.blocks.toSet().size)
        assertEquals(Block.entries.toSet(), Section.entries.flatMap { it.blocks }.toSet())
    }

    /** 1.17 cuts: blocks gathered from the player and the lists, not the old page. */
    private val moved = setOf(Block.PLAYER_TOOLS, Block.LIBRARY_COVERAGE, Block.PLAYBACK_DOCTOR, Block.CLEAR_CACHE, Block.YOUR_TEAMS, Block.BRING_FAVORITES, Block.BETTING, Block.GOOGLE_DRIVE) // the last four are newer

    @Test fun everyOldSettingHasAHome() {
        assertEquals("every block came from the old page", Block.entries.toSet() - moved, oldPage.values.toSet())
        oldPage.forEach { (heading, b) -> SettingsMenu.sectionOf(b) } // throws if not exactly one
        assertEquals(Section.SPORTS, SettingsMenu.sectionOf(Block.SPORTS_ON_HOME))
        assertEquals(Section.ADVANCED, SettingsMenu.sectionOf(Block.CONTENT_AND_KEYBOARD)) // the adult PIN
        assertEquals(Section.AUDIO, SettingsMenu.sectionOf(Block.AUDIO))
        assertEquals(Section.HUB, SettingsMenu.sectionOf(Block.STREAMS_ON_TV)) // streams: beside the hub items
        // 1.17 cuts: the technical tools are under Advanced.
        for (b in listOf(Block.EXTRA_GUIDE, Block.PLAYER_TOOLS, Block.LIBRARY_COVERAGE)) assertEquals("$b", Section.ADVANCED, SettingsMenu.sectionOf(b))
        // 1.18: the Playback doctor leads Playback; Clear cache sits in Advanced.
        assertEquals(Block.PLAYBACK_DOCTOR, Section.PLAYBACK.blocks.first())
        assertEquals(Section.ADVANCED, SettingsMenu.sectionOf(Block.CLEAR_CACHE))
        assertEquals(Section.LIVE, SettingsMenu.sectionOf(Block.BRING_FAVORITES)) // 1.45
        assertEquals(Section.SPORTS, SettingsMenu.sectionOf(Block.BETTING)) // 1.46
    }

    @Test fun theScreenDrawsEveryBlockAndNoLongPage() {
        val src = listOf(File("src/main/java/me/proctor/shieldplayer/ui/SettingsScreen.kt"), File("app/src/main/java/me/proctor/shieldplayer/ui/SettingsScreen.kt")).first { it.exists() }.readText()
        for (b in Block.entries) assertTrue("$b drawn", src.contains("SettingsMenu.Block.${b.name} ->"))
        // The old one-page composables are gone (split into blocks).
        assertTrue("MoreSettings(" !in src)
        assertTrue(SettingsMenu.MENU_FRACTION in 0.28f..0.32f)
    }
}
