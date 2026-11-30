package me.proctor.shieldplayer

/**
 * 1.17 Settings as a two-pane menu (owner: "some menu instead of one big mess"). Every setting block lives in exactly
 * one section; SettingsMenuTest proves it, and the screen renders blocks with an exhaustive `when`, so a block
 * can't be added without a place in the menu.
 */
object SettingsMenu {
    enum class Block {
        WHO_IS_WATCHING, ACCOUNT,
        APPEARANCE, HOME_ROWS, ARTWORK, STREAMING_SERVICES, WHERE_TO_WATCH,
        PICTURE, PERFORMANCE,
        AUDIO, SUBTITLES,
        LIVE_TV, LINEUP, GUIDE, EXTRA_GUIDE,
        HIDDEN_AND_NEW,
        SPORTS_ON_HOME, GAME_COMPANION,
        HUB_AND_SYNC, STREAMS_ON_TV,
        ADVANCED, PLAYER_TOOLS, LIBRARY_COVERAGE, CONTENT_AND_KEYBOARD, UPDATES_AND_HELP,
        ABOUT,
    }

    enum class Section(val label: String, val blocks: List<Block>) {
        PROFILES("Profiles and account", listOf(Block.WHO_IS_WATCHING, Block.ACCOUNT)),
        APPEARANCE("Appearance", listOf(Block.APPEARANCE, Block.HOME_ROWS, Block.ARTWORK, Block.STREAMING_SERVICES, Block.WHERE_TO_WATCH)),
        PLAYBACK("Playback", listOf(Block.PICTURE, Block.PERFORMANCE)),
        AUDIO("Audio and subtitles", listOf(Block.AUDIO, Block.SUBTITLES)),
        LIVE("Live TV and guide", listOf(Block.LIVE_TV, Block.LINEUP, Block.GUIDE)),
        HIDDEN("Hidden and new", listOf(Block.HIDDEN_AND_NEW)),
        SPORTS("Sports and scores", listOf(Block.GAME_COMPANION, Block.SPORTS_ON_HOME)),
        HUB("Hub and sync", listOf(Block.HUB_AND_SYNC, Block.STREAMS_ON_TV)),
        // 1.17 cuts (owner): the technical tools moved here: the extra guide and logo source, the player tools
        // (stream info, picture-in-picture, per-channel buffer, decoder and Test feeds) and library coverage.
        ADVANCED("Advanced", listOf(Block.ADVANCED, Block.PLAYER_TOOLS, Block.EXTRA_GUIDE, Block.LIBRARY_COVERAGE, Block.CONTENT_AND_KEYBOARD, Block.UPDATES_AND_HELP)),
        ABOUT("About", listOf(Block.ABOUT)),
    }

    /** The section holding [b] (exactly one; see SettingsMenuTest). */
    fun sectionOf(b: Block): Section = Section.entries.single { b in it.blocks }

    /** The section Settings opens on next (used once; null opens the first). Screenshot tests open a section with it. */
    @Volatile var openOn: Section? = null

    /** Menu share of the screen width (spec: 28 to 32%). */
    const val MENU_FRACTION = 0.30f
    /** No option row taller than this, except preview cards (spec). */
    const val MAX_ROW_DP = 64
}
