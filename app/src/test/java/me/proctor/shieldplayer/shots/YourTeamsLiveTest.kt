package me.proctor.shieldplayer.shots

import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.HomeLearning
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.game.ScheduleData
import me.proctor.shieldplayer.guide.GuideBuilder
import me.proctor.shieldplayer.guide.GuideData
import me.proctor.shieldplayer.guide.GuideRepository
import me.proctor.shieldplayer.preview.PreviewScores
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 1.49.2: "Your Teams, Live now" on Home and Live had a red LIVE on a game that was over (living room, 12/27: IND 102, DEN 125).
 * On the made-up catalog: Nuggets at Bucks (one channel) and Broncos at Chiefs. Shots go to previews/yourteams.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class YourTeamsLiveTest {
    @After fun done() { if (::h.isInitialized) h.close(); GameData.reset(); ScheduleData.reset() }
    private lateinit var h: ShotHarness
    private val nuggets = "pub-27"
    @Volatile private var nba = "in"
    @Volatile private var nfl = "in"
    @Volatile private var ahead = 0L
    /** Changes the NBA board's answer. */
    @Volatile private var nbaBoard: (String) -> String = { it }
    private fun nodes(): List<SemanticsNode> {
        fun find(v: android.view.View): RootForTest? = v as? RootForTest ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val out = ArrayList<SemanticsNode>(); fun add(n: SemanticsNode) { out += n; n.children.forEach(::add) }
        find(h.activity.window.decorView)?.semanticsOwner?.unmergedRootSemanticsNode?.let(::add)
        return out
    }
    private fun texts() = nodes().flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
    private fun said(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull().orEmpty()
    private fun focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map(::said).filter { it.isNotEmpty() }
    private fun focus(name: String) {
        h.leaveTouchMode(); fun there() = nodes().firstOrNull { name in said(it) && it.config.getOrNull(SemanticsActions.RequestFocus) != null }
        h.step(30_000) { there() != null }; val n = there() ?: error("no $name on screen: ${texts()}")
        n.config[SemanticsActions.RequestFocus].action!!.invoke(); h.step(900); assertTrue("on $name: ${focused()}", focused().any { name in it })
    }
    /** The guide, made up here: channel, minutes from now it starts and ends, title. */
    private fun guide(vararg p: Pair<String, Triple<Int, Int, String>>) {
        val s = h.state; val now = System.currentTimeMillis() / 60_000 * 60; val b = GuideBuilder(null, now - 6 * 3600, now + 6 * 3600, null)
        for ((id, t) in p) b.programme(s.surfLineup().first { it.streamId == id }.epgId!!, now + t.first * 60, now + t.second * 60, t.third, null)
        GuideRepository::class.java.getDeclaredMethod("setData", GuideData::class.java).apply { isAccessible = true }.invoke(s.guide, b.build(System.currentTimeMillis(), null))
    }
    private fun start() {
        // Before the app starts, and for the teams' schedules (Coming Up) all through: the real ones had two games really on, 12/29 at 8 PM, and said LIVE here.
        GameData.fetch = { _, _ -> null }; ScheduleData.fetch = { _, _ -> null }
        h = ShotHarness(); h.dirOverride = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("yourteams")
        val s = h.state; h.ready()
        AppState::class.java.getDeclaredMethod("setLearned", HomeLearning.State::class.java).apply { isAccessible = true }.invoke(s, HomeLearning.State(teamsAllowed = true)); s.sportsOnHome = false // (and the rows are worked out again)
        GameData.reset(); GameData.clock = { System.currentTimeMillis() + ahead }
        GameData.fetch = { u, _ -> PreviewScores.answer(u)?.let { a -> val to = if ("/nba/" in u) nba else if ("/nfl/" in u) nfl else "in"
            val b = if ("/nba/" in u) nbaBoard(a) else a
            if (to == "in") b else b.replace("\"state\":\"in\"", "\"state\":\"$to\"").replace(Regex("\"shortDetail\":\"[^\"]*\""), "\"shortDetail\":\"Final\"") } }
    }
    private fun row(tab: Tab) = h.state.withSports(tab, h.state.rowsCached(tab)).firstOrNull { it.id.endsWith(":teams") }
    private fun ids(tab: Tab) = row(tab)?.tiles.orEmpty().filterIsInstance<Tile.Live>().map { it.channel.streamId }
    /** A look at the sports rows, to its end, and time for the screen to follow. */
    private fun minute() {
        val busy = AppState::class.java.getDeclaredField("sportsBusy").apply { isAccessible = true }.get(h.state) as java.util.concurrent.atomic.AtomicBoolean
        h.state.sportsKick(); h.step(30_000) { !busy.get() }; assertFalse("the look at the sports rows never ended", busy.get()); h.step(2_000)
    }

    /** It ends while they're on Home: held for the channel's delay, then gone, and the title goes on being true. */
    @Test fun aGameThatEndsLeavesOnceThePictureIsThere() {
        start(); h.state.go(Tab.LIVE); minute(); h.step(1_500)
        assertTrue("on: ${ids(Tab.LIVE)}", nuggets in ids(Tab.LIVE)); assertEquals("Your Teams · Live now", row(Tab.LIVE)!!.title)
        ahead += 31_000; h.state.go(Tab.HOME); h.step(500); h.state.go(Tab.LIVE); h.step(30_000) { texts().any { "MIL" in it } }
        assertTrue("the score, once the channel is there: ${texts()}", texts().any { "MIL" in it && "Final" !in it }); h.shot("live", settleMs = 800)
        nba = "post"; ahead += 61_000; minute()
        assertTrue("ESPN has it over, the picture isn't there yet: still on", nuggets in ids(Tab.LIVE)); assertTrue("and no word of it: ${texts()}", texts().none { "Final" in it })
        ahead += 31_000; minute()
        assertFalse("over: ${ids(Tab.LIVE)}", nuggets in ids(Tab.LIVE)); assertTrue("the football game is still on", ids(Tab.LIVE).isNotEmpty())
        assertEquals("Your Teams · Live now", row(Tab.LIVE)!!.title); assertFalse(nuggets in ids(Tab.HOME)); h.shot("one_over", settleMs = 800)
        ahead += 400_000; minute(); assertFalse("and it stays gone when the board goes quiet", nuggets in ids(Tab.LIVE))
    }

    /** Over before they open the app: never LIVE, and with nothing else on there's no row and no "LIVE NOW" up top. */
    @Test fun withEverythingOverNothingSaysLive() {
        nba = "post"; nfl = "post"
        start(); h.state.go(Tab.HOME); minute(); h.step(1_000)
        for (t in listOf(Tab.HOME, Tab.LIVE)) assertTrue("$t: ${row(t)?.title} ${ids(t)}", row(t)?.title?.contains("Live now") != true && nuggets !in ids(t))
        assertEquals(emptyList<Any>(), h.state.sports.teamsLive)
        assertTrue(texts().none { it.startsWith("LIVE NOW") }); h.shot("home_all_over", settleMs = 800)
        h.state.go(Tab.LIVE); h.step(1_500); h.shot("live_all_over", settleMs = 800); assertTrue("${texts()}", texts().none { "Final" in it })
    }

    /** Can't reach the scores: the row is as before, by the guide. */
    @Test fun noScoresHidesNothing() {
        start(); GameData.fetch = { _, _ -> null }; h.state.go(Tab.LIVE); minute()
        assertTrue(nuggets in ids(Tab.LIVE)); h.step(45_000) { texts().any { it == "LIVE" } }; assertTrue("${texts()}", texts().any { it == "LIVE" })
    }

    private val game = Triple(-40, 140, "NBA Basketball: Nuggets at Bucks")
    /** The Nuggets game ends, in the picture too. */
    private fun ends() { nba = "post"; ahead += 61_000; minute(); ahead += 31_000; minute(); h.step(1_500) }

    /** The game they're on ends: focus goes to the card now in its place, never nowhere, and the page stays. */
    @Test fun aFocusedCardThatEndsHandsFocusOn() {
        start(); h.state.go(Tab.LIVE); minute()
        focus("Campus Sports"); val i = ids(Tab.LIVE).indexOf(nuggets); ends()
        val now = ids(Tab.LIVE); assertFalse(nuggets in now); val next = h.state.surfLineup().first { it.streamId == now[minOf(i, now.size - 1)] }.name; h.step(10_000) { focused().any { next in it } }
        assertTrue("$next has it: ${focused()}", focused().any { next in it }); assertEquals("live:teams|" + row(Tab.LIVE)!!.tiles[minOf(i, now.size - 1)].key, h.state.browseUi(Tab.LIVE).focusKey)
    }

    /** The only one ends and the row goes: focus goes to the row that was under it. */
    @Test fun aRowThatGoesHandsFocusToTheNext() {
        for (tab in listOf(Tab.LIVE, Tab.HOME)) {
            nba = "in"; if (!::h.isInitialized) start() else { h.state.reruns.clear(); ahead += 600_000 }
            guide(nuggets to game); h.state.go(tab); minute(); assertEquals(listOf(nuggets), ids(tab))
            focus("Campus Sports"); val before = h.state.withSports(tab, h.state.rowsCached(tab)).map { it.id }
            fun at() = h.state.browseUi(tab).column.let { it.firstVisibleItemIndex to it.firstVisibleItemScrollOffset }
            val was = at(); ends()
            if (tab == Tab.HOME) assertTrue("scrolled down to the row: $was", was != 0 to 0); assertEquals("$tab: the page stays where it was", was, at())
            assertEquals("$tab: no row", null, row(tab)); val ui = h.state.browseUi(tab); val on = ui.focusKey!!.substringBefore('|')
            val place = before.indexOfFirst { it.endsWith(":teams") }; val under = setOf(before[place + 1], h.state.withSports(tab, h.state.rowsCached(tab))[place].id) // (Coming Up can arrive meanwhile)
            assertTrue("$tab: $on has it, not the row under it, $under", on in under || on.startsWith("svc"))
            assertTrue("$tab: something has focus: ${focused()}", focused().isNotEmpty()); assertEquals(on, ui.focusRow)
            h.state.go(Tab.MOVIES); h.step(800)
        }
    }

    /** On the tabs when it ends: focus stays on the tabs. */
    @Test fun theTabsKeepTheFocus() {
        start(); h.state.go(Tab.LIVE); minute(); focus("Campus Sports"); h.press(android.view.KeyEvent.KEYCODE_BACK); h.step(10_000) { UiProbe.values["bar-has"] == "true" }
        assertEquals("true", UiProbe.values["bar-has"]); ends()
        assertFalse(nuggets in ids(Tab.LIVE)); assertEquals("true", UiProbe.values["bar-has"])
    }

    /** The same game listed again later on the channel: not theirs to wait for, and it doesn't come back when the board goes quiet. */
    @Test fun aReplayLaterOnTheChannelNeverComesBack() {
        nba = "post"; start(); guide(nuggets to Triple(-160, 20, game.third), nuggets to Triple(20, 200, game.third)); h.state.go(Tab.LIVE); minute(); minute()
        assertEquals("over, and the replay isn't their next game", emptyList<String>(), ids(Tab.LIVE))
        ahead += 400_000; repeat(4) { minute(); assertEquals("look ${it + 1}", emptyList<String>(), ids(Tab.LIVE)) }
    }

    /** Two games in a day between the same teams: the second is still to come. */
    @Test fun aSecondGameTheSameDayStays() {
        nbaBoard = { a -> val e = a.substringAfter("{\"events\":[").substringBeforeLast("]}")
            fun at(min: Int) = java.time.Instant.now().plusSeconds(min * 60L).toString().take(16) + "Z"
            fun ev(id: String, min: Int, st: String) =
                e.replace("900002", id).replace(Regex("\"date\":\"[^\"]*\""), "\"date\":\"${at(min)}\"").replace("\"state\":\"in\"", "\"state\":\"$st\"")
            """{"events":[${ev("1", -200, "post")},${ev("2", 20, "pre")}]}""" }
        start(); guide(nuggets to Triple(-200, 20, game.third), nuggets to Triple(20, 200, game.third)); h.state.go(Tab.LIVE); minute(); minute()
        assertEquals(listOf(nuggets), ids(Tab.LIVE)); assertEquals("Your Teams · Starting soon", row(Tab.LIVE)!!.title)
        ahead += 400_000; repeat(2) { minute(); assertEquals(listOf(nuggets), ids(Tab.LIVE)) }
    }

    /** "Next Game: ..." is a channel saying nothing is on. */
    @Test fun aPlaceholderIsNotTheirGame() {
        start(); guide(nuggets to Triple(-40, 140, "Next Game: Nuggets at Lakers")); h.state.go(Tab.LIVE); minute()
        assertEquals(emptyList<String>(), ids(Tab.LIVE))
    }

    /** The other side isn't known yet: still their game. */
    @Test fun aGameWithOneSideToBeAnnouncedIsTheirs() {
        nbaBoard = { """{"events":[]}""" }
        start(); guide(nuggets to Triple(20, 200, "TBA at Nuggets")); h.state.go(Tab.LIVE); minute()
        assertEquals(listOf(nuggets), ids(Tab.LIVE)); assertEquals("Your Teams · Starting soon", row(Tab.LIVE)!!.title)
    }

    /** One channel is set 90 s behind: it keeps its card until its own picture is there. */
    @Test fun eachChannelWaitsForItsOwnPicture() {
        start(); me.proctor.shieldplayer.game.CompanionPrefs(h.activity).setDelay("pub-25", 90)
        guide(nuggets to game, "pub-25" to game); h.state.go(Tab.LIVE); minute(); assertEquals(setOf(nuggets, "pub-25"), ids(Tab.LIVE).toSet())
        ends(); assertEquals("30 s behind: gone; 90 s: not yet", listOf("pub-25"), ids(Tab.LIVE))
        ahead += 61_000; minute(); assertEquals(emptyList<String>(), ids(Tab.LIVE))
    }

    /** The minutes to a game count down while the card is on screen, with nothing else changing. */
    @Test fun theMinutesCountDown() {
        nbaBoard = { """{"events":[]}""" }
        start(); guide(nuggets to Triple(20, 200, game.third)); h.state.go(Tab.LIVE); minute(); h.step(500)
        fun label() = texts().firstOrNull { it.startsWith("IN ") }
        h.step(15_000) { label() != null }
        val was = label(); assertTrue("${ids(Tab.LIVE)}, ${h.state.sports.teamItems}, ${texts()}", was != null)
        val end = System.currentTimeMillis() + 150_000
        while (label() == was && System.currentTimeMillis() < end) { h.step(300); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2)) }
        assertTrue("still $was", label() != was && label() != null)
    }

    /**
     * 1.51: the app was left asleep on Home and opened again hours later (office, 12/29): last night's game and the morning news were still in the row,
     * the game with a red LIVE, until the minute's look came round. Now they're gone at once, and that look starts right away.
     */
    @Test fun afterANightTheRowStartsClean() {
        start(); guide(nuggets to game); h.state.go(Tab.HOME); minute(); assertEquals(listOf(nuggets), ids(Tab.HOME))
        val old = h.state.sports; val item = old.teamItems.getValue(nuggets); val hour = 3600L
        // What the app remembers from the evening before.
        val night = old.copy(teamItems = mapOf(nuggets to item.copy(start = item.start - 9 * hour, stop = item.stop - 9 * hour)))
        AppState::class.java.getDeclaredMethod("setSports", AppState.SportsRows::class.java).apply { isAccessible = true }.invoke(h.state, night)
        AppState::class.java.getDeclaredField("sportsAt").apply { isAccessible = true }.setLong(h.state, System.currentTimeMillis() - 9 * hour * 1000)
        guide(nuggets to Triple(-40, 140, "Paid Programming")); GameData.fetch = { _, _ -> null }
        h.state.sportsBack(); assertEquals("at once, before anybody answers", emptyList<String>(), ids(Tab.HOME)); h.step(4_000); assertEquals(emptyList<String>(), ids(Tab.HOME))
    }

    /** Until the scoreboard has answered, a game isn't called LIVE: it may be last night's, shown again. */
    @Test fun liveIsSaidOnceSomebodyKnows() {
        start(); val wait = java.util.concurrent.CountDownLatch(1); val real = GameData.fetch; GameData.fetch = { u, n -> wait.await(12, java.util.concurrent.TimeUnit.SECONDS); real(u, n) }
        guide(nuggets to game); h.state.go(Tab.LIVE); h.state.sportsKick(); h.step(12_000) { texts().any { it == "ON NOW" } }
        assertTrue("${texts()}", texts().any { it == "ON NOW" }); assertTrue("${texts()}", texts().none { it == "LIVE" }); wait.countDown(); h.step(20_000) { texts().any { it == "LIVE" } }; assertTrue("${texts()}", texts().any { it == "LIVE" })
    }
}
