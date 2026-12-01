package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.17 Looks: migration, per-profile prefs, which rows play on OK, the hero's idle rotation and the player times. */
class LooksTest {
    @Test fun newInstallGetsTheLook() {
        assertEquals(Looks.Resolved(LayoutStyle.LOOK, false), Looks.resolveLayout(null, chosenIn117 = false, classicTheme = null))
    }

    /** Owner, 1.17: Cinematic is the main look, and the classic layouts are cut (anyone on one moves to Cinematic). */
    @Test fun upgradeMovesClassicLayoutsToCinematicAndKeepsLookAndGuide() {
        // Never picked anything (no layout, default or no theme): the Look, nothing to migrate.
        assertEquals(Looks.Resolved(LayoutStyle.LOOK, false), Looks.resolveLayout(null, false, null))
        assertEquals(Looks.Resolved(LayoutStyle.LOOK, false), Looks.resolveLayout(null, false, "GLASS"))
        assertEquals(Looks.Resolved(LayoutStyle.LOOK, false), Looks.resolveLayout("GLASS", false, null))
        // Look and Guide are kept.
        assertEquals(Looks.Resolved(LayoutStyle.GUIDE, false), Looks.resolveLayout("GUIDE", false, null))
        assertEquals(Looks.Resolved(LayoutStyle.LOOK, false), Looks.resolveLayout("LOOK", true, "CINEMA"))
        // On a removed classic layout (chosen, or the old Glass default kept by a classic theme): migrated.
        for (l in listOf("CINEMA", "HUB", "CLASSIC", "cinema")) assertEquals(l, Looks.Resolved(LayoutStyle.LOOK, true), Looks.resolveLayout(l, false, null))
        assertEquals(Looks.Resolved(LayoutStyle.LOOK, true), Looks.resolveLayout("GLASS", true, null))
        assertEquals(Looks.Resolved(LayoutStyle.LOOK, true), Looks.resolveLayout(null, false, "CINEMA"))
        assertEquals(Looks.Resolved(LayoutStyle.LOOK, true), Looks.resolveLayout("GLASS", false, "AMBER"))
        // A value from a newer or broken file: the Look, nothing to migrate, never a crash.
        assertEquals(Looks.Resolved(LayoutStyle.LOOK, false), Looks.resolveLayout("SPACESHIP", false, null))
        // What a migrated profile gets: Cinematic with its default accent (AppState.loadLayoutPrefs stores it).
        val migrated = LookPrefs()
        assertEquals(LookId.CINEMATIC, migrated.look); assertEquals(LookId.CINEMATIC.defaultAccent, migrated.accent)
        assertEquals(migrated, Looks.parse(migrated.toJson()))
    }

    @Test fun lookAppliesAndGuideKeepsAnOlderInstallsTheme() {
        assertTrue(Looks.lookActive(LayoutStyle.LOOK, lookChosen = false, legacyInstall = true))
        // Guide as Home: the Look's palette on new installs or once a Look is picked; an older install keeps its theme.
        assertTrue(Looks.lookActive(LayoutStyle.GUIDE, lookChosen = false, legacyInstall = false))
        assertFalse(Looks.lookActive(LayoutStyle.GUIDE, lookChosen = false, legacyInstall = true))
        assertTrue(Looks.lookActive(LayoutStyle.GUIDE, lookChosen = true, legacyInstall = true))
    }

    @Test fun onlyLookAndGuideAreLeft() {
        assertEquals(listOf(LayoutStyle.LOOK, LayoutStyle.GUIDE), LayoutStyle.entries.toList())
        assertEquals(LayoutStyle.LOOK, LayoutStyle.parse(null))
        assertEquals(LayoutStyle.LOOK, LayoutStyle.parse("HUB")) // an old record is ignored, never a crash
    }

    @Test fun prefsRoundTripWithAnAccentPerLook() {
        val p = LookPrefs(LookId.PILLS).withAccent(AccentId.ROSE)
        val back = Looks.parse(p.toJson())!!
        assertEquals(LookId.PILLS, back.look)
        assertEquals(AccentId.ROSE, back.accent)
        // Switching Look brings that Look's own accent (its default until one is picked).
        assertEquals(AccentId.LAVENDER, back.copy(look = LookId.RAIL).accent)
        assertEquals(AccentId.AMBER, back.copy(look = LookId.CINEMATIC).accent)
        assertNull(Looks.parse(null))
        assertEquals(LookId.CINEMATIC, Looks.parse("""{"look":"NOPE","accents":{"PILLS":"NOPE"}}""")!!.look)
    }

    @Test fun defaultAccentsMatchTheMockups() {
        assertEquals(AccentId.AMBER, LookId.CINEMATIC.defaultAccent)
        assertEquals(AccentId.TEAL, LookId.PILLS.defaultAccent)
        assertEquals(AccentId.LAVENDER, LookId.RAIL.defaultAccent)
    }

    @Test fun okPlaysOnlyOnTheResumeRows() {
        assertTrue(Looks.playsOnOk(AppState.CONTINUE))
        assertTrue(Looks.playsOnOk(AppState.NEW_EPISODES))
        assertTrue(Looks.playsOnOk("home:featured"))
        assertTrue(Looks.playsOnOk("home:hero"))
        assertFalse(Looks.playsOnOk("movies:new"))
        assertFalse(Looks.playsOnOk(AppState.MY_SHOWS))
    }

    @Test fun heroRotatesSlowlyAndOnlyWhenIdle() {
        val t0 = 1_000_000L
        assertFalse("one item never rotates", Looks.heroShouldAdvance(t0 + 60_000, t0, t0, 1))
        assertFalse("remote in use", Looks.heroShouldAdvance(t0 + 60_000, t0 + 55_000, t0, 3))
        assertFalse("not shown long enough", Looks.heroShouldAdvance(t0 + 11_000, t0 - 60_000, t0, 3))
        assertTrue(Looks.heroShouldAdvance(t0 + Looks.HERO_ROTATE_MS, t0 - Looks.HERO_IDLE_MS, t0, 3))
        // Garage 1.17: never under a focused hero button, however long the remote has been idle.
        assertFalse("hero button focused", Looks.heroShouldAdvance(t0 + 10 * 60_000, t0 - 60_000, t0, 3, buttonFocused = true))
        assertTrue("resumes once focus leaves", Looks.heroShouldAdvance(t0 + 10 * 60_000, t0 - 60_000, t0, 3, buttonFocused = false))
    }

    @Test fun timeLeftWording() {
        assertEquals("38 min left", Looks.timeLeft(0, 38 * 60_000L))
        assertEquals("1 h 5 min left", Looks.timeLeft(0, 65 * 60_000L))
        assertEquals("1 min left", Looks.timeLeft(59 * 60_000L + 30_000, 60 * 60_000L))
        assertNull(Looks.timeLeft(10, 0))
        assertNull(Looks.timeLeft(60_000, 60_000))
    }

    @Test fun playerShowsTimeLeftAndWhenItEnds() {
        val zone = java.time.ZoneId.of("America/Denver")
        val now = java.time.ZonedDateTime.of(2026, 11, 29, 22, 4, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("38 min left · Ends 10:42 PM", PlayerTimes.leftAndEnds(0, 38 * 60_000L, now, is24 = false, zone = zone))
        assertEquals("38 min left · Ends 22:42", PlayerTimes.leftAndEnds(0, 38 * 60_000L, now, is24 = true, zone = zone))
        assertEquals("Ends now", PlayerTimes.leftAndEnds(60_000, 60_000, now, false, zone))
    }

    @Test fun chapterTicksSkipTheEdges() {
        val marks = listOf(ChapterMark(0, 60_000, "Intro"), ChapterMark(60_000, 500_000, "Part 1"), ChapterMark(500_000, 595_000, "Credits"), ChapterMark(599_000, 600_000, "End"))
        assertEquals(listOf(0.1f, 500_000f / 600_000f), PlayerTimes.chapterTicks(marks, 600_000))
        assertTrue(PlayerTimes.chapterTicks(marks.take(1), 600_000).isEmpty())
        assertTrue(PlayerTimes.chapterTicks(marks, 0).isEmpty())
    }

    @Test fun keyHintsShowForTheFirstStartsOnly() {
        assertTrue(Prefs.hintsVisible("auto", 1))
        assertTrue(Prefs.hintsVisible("auto", Prefs.HINT_SESSIONS))
        assertFalse(Prefs.hintsVisible("auto", Prefs.HINT_SESSIONS + 1))
        assertTrue(Prefs.hintsVisible("on", 99))
        assertFalse(Prefs.hintsVisible("off", 0))
    }

    @Test fun pluralsAndSubmenuLabels() {
        assertEquals("1 channel", plural(1, "channel"))
        assertEquals("2,345 channels", plural(2345, "channel"))
        assertEquals("1 channel  ·  2 movies", countsLine(1, 2, null))
        assertEquals("Buffer for this channel" to "Normal (OK for Fast start)", me.proctor.shieldplayer.ui.splitLabel("Buffer for this channel: Normal (OK for Fast start)"))
        assertEquals("Game Companion" to null, me.proctor.shieldplayer.ui.splitLabel("Game Companion"))
    }

    @Test fun homeNavTreatsTheLookLikeATopBar() {
        assertEquals(HomeNav.Back.FOCUS_MENU, HomeNav.back(LayoutStyle.LOOK, Tab.HOME, menuFocused = false))
        assertEquals(HomeNav.Back.CONFIRM_EXIT, HomeNav.back(LayoutStyle.LOOK, Tab.HOME, menuFocused = true))
    }

    @Test fun liveOverlaysKeepOffTheClockAndEachOther() {
        val c = me.proctor.shieldplayer.game.CompanionLayout
        val clockBottom = 24 + 30 // TopInfo's 24 dp inset plus one 20 sp line, plain text since 1.17
        val reconnectingHeight = 44
        assertTrue(c.STATUS_TOP_DP >= clockBottom)
        assertTrue(c.STATUS_TOP_DP + reconnectingHeight <= c.CHIP_TOP_DP)
        assertTrue(c.CHIP_TOP_DP >= clockBottom)
        assertTrue("toasts clear the live info panel", c.TOAST_OVER_PANEL_DP >= 250)
    }

    @Test fun markWatchedUpToHereIncludesEarlierSeasons() {
        fun ep(s: Int, n: Int) = Episode("e$s-$n", s, n, "E$n", "mkv", null, null, null)
        val eps = mapOf(0 to listOf(ep(0, 1), ep(0, 2)), 1 to listOf(ep(1, 2), ep(1, 1)), 2 to listOf(ep(2, 1), ep(2, 2), ep(2, 3)))
        val info = SeriesInfo(listOf(0, 1, 2), eps, null, null)
        assertEquals(listOf("e1-1", "e1-2", "e2-1", "e2-2"), EpisodeQueue.upTo(info, ep(2, 2)).map { it.id })
        assertEquals(listOf("e1-1"), EpisodeQueue.upTo(info, ep(1, 1)).map { it.id })
        // Specials only mark earlier specials; with no list, just the episode.
        assertEquals(listOf("e0-1", "e0-2"), EpisodeQueue.upTo(info, ep(0, 2)).map { it.id })
        assertEquals(listOf("e2-3"), EpisodeQueue.upTo(null, ep(2, 3)).map { it.id })
    }

    /** Garage 1.17: S1:E2 half watched and S1:E3 new: the show page says Resume S1:E2, not Play new S1:E3. */
    @Test fun showPageResumeWinsOverNew() {
        assertEquals(Looks.ShowAction.RESUME to "S1:E2", Looks.showPrimary(resume = "S1:E2", firstNew = "S1:E3", first = "S1:E1"))
        assertEquals(Looks.ShowAction.PLAY_NEW to "S1:E3", Looks.showPrimary(resume = null, firstNew = "S1:E3", first = "S1:E1"))
        assertEquals(Looks.ShowAction.PLAY_FIRST to "S1:E1", Looks.showPrimary<String>(resume = null, firstNew = null, first = "S1:E1"))
        assertEquals(null, Looks.showPrimary<String>(null, null, null))
    }

    /** Garage 1.17: our title never goes over art that may carry its own; a card with no art still shows one title. */
    @Test fun widenedPillsCardShowsOneTitle() {
        // Key art from the provider (title lettered in): no overlaid title, the caption under the card names it.
        assertEquals(Looks.WideFace("key-art", null, textTitle = false), Looks.wideFace(null, null, "key-art", captionBelow = true))
        // A text-free TMDB backdrop with a logo: the logo, not our text.
        assertEquals(Looks.WideFace("tmdb-clean", "logo", textTitle = false), Looks.wideFace("tmdb-clean", "logo", "key-art", captionBelow = true))
        // A text-free backdrop and no logo: our title over it.
        assertEquals(Looks.WideFace("tmdb-clean", null, textTitle = true), Looks.wideFace("tmdb-clean", null, "key-art", captionBelow = true))
        // No art at all: exactly one title, on the face (the caption hides).
        assertEquals(Looks.WideFace(null, null, textTitle = true), Looks.wideFace(null, null, null, captionBelow = true))
        // No caption under this card: the face keeps the title.
        assertTrue(Looks.wideFace(null, null, "key-art", captionBelow = false).textTitle)
    }

    /** Garage 1.17: the Pills nav date steps down to fit, or hides; never "Mon, Nov". */
    @Test fun pillsNavDateStepsDown() {
        val now = java.time.LocalDateTime.of(2026, 11, 30, 3, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val choices = me.proctor.shieldplayer.ui.looks.navDateChoices(now)
        assertEquals(2, choices.size)
        assertTrue(choices[0].endsWith("30") && choices[0].contains(","))
        assertTrue(choices[1].endsWith(" 30") && !choices[1].contains(","))
        val w = { s: String -> s.length * 10 }
        assertEquals(choices[0], me.proctor.shieldplayer.ui.looks.firstThatFits(choices, 500, w))
        assertEquals(choices[1], me.proctor.shieldplayer.ui.looks.firstThatFits(choices, choices[1].length * 10, w))
        assertNull(me.proctor.shieldplayer.ui.looks.firstThatFits(choices, 20, w))
    }

    /** 1.19: Settings > Appearance > Size is stored with the Look; a record from before 1.19 (no size) is Compact. */
    @Test fun sizeIsStoredAndDefaultsToCompact() {
        assertEquals(UiSize.COMPACT, LookPrefs().size)
        assertEquals(UiSize.COMPACT, Looks.parse("""{"look":"PILLS","accents":{}}""")!!.size)
        val p = LookPrefs(LookId.RAIL, size = UiSize.COMFORTABLE).withAccent(AccentId.ROSE)
        val back = Looks.parse(p.toJson())!!
        assertEquals(p, back)
        assertEquals(UiSize.COMFORTABLE, back.size)
        assertEquals("an unknown size reads as the default", UiSize.COMPACT, Looks.parse("""{"look":"RAIL","size":"HUGE"}""")!!.size)
        assertTrue(Looks.HERO_SLIDE_MS in 300..500)
    }
}
