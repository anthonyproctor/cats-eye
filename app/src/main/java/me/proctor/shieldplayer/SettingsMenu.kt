package me.proctor.shieldplayer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * 1.17 Settings as a two-pane menu (owner: "some menu instead of one big mess"). Every setting block lives in exactly
 * one section; SettingsMenuTest proves it, and the screen renders blocks with an exhaustive `when`, so a block
 * can't be added without a place in the menu.
 */
object SettingsMenu {
    enum class Block {
        WHO_IS_WATCHING, ACCOUNT,
        APPEARANCE, HOME_ROWS, ARTWORK, STREAMING_SERVICES, WHERE_TO_WATCH,
        PLAYBACK_DOCTOR, PICTURE, PERFORMANCE,
        AUDIO, SUBTITLES,
        LIVE_TV, BRING_FAVORITES, LINEUP, GUIDE, EXTRA_GUIDE,
        HIDDEN_AND_NEW,
        SPORTS_ON_HOME, GAME_COMPANION, BETTING, YOUR_TEAMS,
        HUB_AND_SYNC, GOOGLE_DRIVE, STREAMS_ON_TV,
        ADVANCED, PLAYER_TOOLS, LIBRARY_COVERAGE, CONTENT_AND_KEYBOARD, CLEAR_CACHE, UPDATES_AND_HELP,
        ABOUT,
    }

    enum class Section(val label: String, val blocks: List<Block>) {
        PROFILES("Profiles and account", listOf(Block.WHO_IS_WATCHING, Block.ACCOUNT)),
        APPEARANCE("Appearance", listOf(Block.APPEARANCE, Block.HOME_ROWS, Block.ARTWORK, Block.STREAMING_SERVICES, Block.WHERE_TO_WATCH)),
        // 1.18: the Playback doctor leads Playback (the menu has no room for an eleventh section).
        PLAYBACK("Playback", listOf(Block.PLAYBACK_DOCTOR, Block.PICTURE, Block.PERFORMANCE)),
        AUDIO("Audio and subtitles", listOf(Block.AUDIO, Block.SUBTITLES)),
        LIVE("Live TV and guide", listOf(Block.LIVE_TV, Block.BRING_FAVORITES, Block.LINEUP, Block.GUIDE)),
        HIDDEN("Hidden and new", listOf(Block.HIDDEN_AND_NEW)),
        SPORTS("Sports and scores", listOf(Block.BETTING, Block.YOUR_TEAMS, Block.GAME_COMPANION, Block.SPORTS_ON_HOME)), // 1.46: betting first (under the team list it was a dozen presses down); 1.18: Your Teams on the TV
        HUB("Hub and sync", listOf(Block.HUB_AND_SYNC, Block.GOOGLE_DRIVE, Block.STREAMS_ON_TV)),
        // 1.17 cuts (owner): the technical tools moved here: the extra guide and logo source, the player tools
        // (stream info, picture-in-picture, per-channel buffer, decoder and Test feeds) and library coverage.
        ADVANCED("Advanced", listOf(Block.ADVANCED, Block.CLEAR_CACHE, Block.PLAYER_TOOLS, Block.EXTRA_GUIDE, Block.LIBRARY_COVERAGE, Block.CONTENT_AND_KEYBOARD, Block.UPDATES_AND_HELP)),
        ABOUT("About", listOf(Block.ABOUT)),
    }

    /** The section holding [b] (exactly one; see SettingsMenuTest). */
    fun sectionOf(b: Block): Section = Section.entries.single { b in it.blocks }

    /** The section Settings opens on next (used once; null opens the first). Screenshot tests open a section with it. */
    @Volatile var openOn: Section? = null

    /**
     * 1.18: a jump to one block ("Guide off by an hour?" from the Guide or the doctor page). Settings shows the block's
     * section and the block takes focus once ([takeFocus]). [backTo]: where Back on the menu returns (the Guide).
     */
    var jumpTo by androidx.compose.runtime.mutableStateOf<Block?>(null)
    @Volatile var focusBlock: Block? = null
    @Volatile var backTo: me.proctor.shieldplayer.Screen? = null

    /** Opens Settings on [b]'s section with focus on [b], from anywhere. */
    fun open(state: me.proctor.shieldplayer.AppState, b: Block, back: me.proctor.shieldplayer.Screen?) {
        openOn = sectionOf(b); focusBlock = b; backTo = back
        state.screen = me.proctor.shieldplayer.Screen.Settings
    }

    /** Settings closed, whichever way: a jump's return screen and pending focus are dropped. */
    fun leftSettings() { backTo = null; focusBlock = null; jumpTo = null }

    /** True once for the block that a jump asked to focus. */
    fun takeFocus(b: Block): Boolean = if (focusBlock == b) { focusBlock = null; true } else false

    /** Menu share of the screen width (spec: 28 to 32%). */
    const val MENU_FRACTION = 0.30f
    /** No option row taller than this, except preview cards (spec). */
    const val MAX_ROW_DP = 64
}
