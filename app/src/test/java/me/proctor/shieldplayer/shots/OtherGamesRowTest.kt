package me.proctor.shieldplayer.shots

import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import me.proctor.shieldplayer.Channel
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.proctor.shieldplayer.game.ExtraBoard
import me.proctor.shieldplayer.game.ExtraScores
import me.proctor.shieldplayer.game.Game
import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.game.GameZap
import me.proctor.shieldplayer.game.NflChannels
import me.proctor.shieldplayer.ui.UiProbe
import java.io.File
import me.proctor.shieldplayer.game.GameStop
import me.proctor.shieldplayer.game.League
import me.proctor.shieldplayer.ui.OtherGamesRow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The living room, 12/27: one Other games card showed its score and the others didn't. The row is drawn for real; made-up games and channels. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class OtherGamesRowTest {
    private val t0 = 1_798_000_000_000L
    @Volatile private var now = t0
    private lateinit var a: ComponentActivity

    @After fun done() { GameData.reset() }

    private fun settle(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(10) }; shadowOf(Looper.getMainLooper()).idle() }
    /** Waits for what a test is about to assert, however busy the Mac is; the assert after it still decides. */
    private fun until(capMs: Long = 30_000, ok: () -> Boolean): Boolean { val end = System.currentTimeMillis() + capMs; while (!ok()) { if (System.currentTimeMillis() > end) return false; settle(100) }; return true }
    private fun find(v: android.view.View): RootForTest? = v as? RootForTest ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
    private fun nodes(): List<SemanticsNode> { val out = ArrayList<SemanticsNode>(); fun add(n: SemanticsNode) { out += n; n.children.forEach(::add) }; add(find(a.window.decorView)!!.semanticsOwner.unmergedRootSemanticsNode); return out }
    /** The cards on screen, as TalkBack reads them. */
    private fun cards() = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() }.filter { it.contains(" at ") }
    /** A press that moves focus, and the wait for it to land. */
    private fun move(k: Int) { val was = focused(); press(k); until(10_000) { focused().let { it.isNotEmpty() && it != was } } }
    private fun press(k: Int) { a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, k)); a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, k)); settle(200) }

    private fun board(score: Int = 7) = (1..8).joinToString(",", """{"events":[""", "]}") { i ->
        """{"id":"90$i","date":"2026-12-06T18:00Z","status":{"type":{"state":"in","shortDetail":"5:00 - 2nd"},"displayClock":"5:00","period":2},"competitions":[{"competitors":[{"homeAway":"home","score":"$score","team":{"id":"1$i","abbreviation":"H$i"}},{"homeAway":"away","score":"3","team":{"id":"2$i","abbreviation":"A$i"}}]}]}""" }

    private fun stopsOf(games: List<Game>) = games.map { GameStop(it, Channel("c${it.id}", "Demo Sports ${it.id}", "c", null), setOf("c${it.id}"), false) }
    /** Focus is asked for 20 times in the row's first second. On a loaded Mac the first layout can come after that, so the row is opened again. */
    private fun show(ring: () -> List<GameStop>, on: String, tries: Int = 4, delayMs: (GameStop) -> Long = { 30_000 }) {
        for (n in 1..tries) {
            UiProbe.on = true; UiProbe.boxes.clear(); UiProbe.focused.clear()
            a = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            a.setContent { Box(Modifier.fillMaxSize().background(Color(0xFF245A30))) { OtherGamesRow(ring(), true, on, { GameZap.shownScore(it, delayMs(it)) }, { GameZap.nextScoreAt(it, delayMs(it)) }, { picked += it.key }, {}) } }
            if (until(if (n == tries) 15_000 else 6_000) { focused().isNotEmpty() }) break
            println("no focus on try $n of $tries")
        }
        settle(900)
    }
    private val picked = ArrayList<String>()
    private fun focused() = UiProbe.focused.filterValues { it }.keys.toList()
    private val scored = Regex("[AH]\\d \\d")

    @Test fun everyCardFillsInWhenItsScoreIsDue() {
        GameData.reset(); GameData.clock = { now }; GameData.fetch = { _, _ -> board() }
        val stops = stopsOf(GameData.scoreboard(League.NFL)!!)
        show({ stops }, "c901")
        println("OPENED   " + cards())
        assertEquals("every waiting card says the same", setOf("Score soon"), cards().map { it.split(", ")[1] }.toSet())
        assertTrue("no score early", cards().none { scored.containsMatchIn(it) })
        now = t0 + 29_000; settle(5_500)
        assertTrue("no score a second early", cards().none { scored.containsMatchIn(it) })
        now = t0 + 31_000; until { cards().isNotEmpty() && cards().all { scored.containsMatchIn(it) } }
        println("AT 31 s  " + cards())
        assertEquals("cards with no score 31 s after the row opened", emptyList<String>(), cards().filter { !scored.containsMatchIn(it) })
        // The next score waits its 30 s too, then shows with nothing pressed and no new list.
        GameData.fetch = { _, _ -> board(14) }; now = t0 + 60_000; GameData.scoreboard(League.NFL); settle(5_500)
        assertTrue(cards().toString(), cards().all { " 7, " in it })
        now = t0 + 91_000; until { cards().all { " 14, " in it } }
        assertTrue(cards().toString(), cards().all { " 14, " in it })
    }

    @Test fun aRefreshNeverMovesTheRowOrLosesFocus() {
        GameData.reset(); GameData.clock = { now }; GameData.fetch = { _, _ -> board() }
        val all = stopsOf(GameData.scoreboard(League.NFL)!!)
        var ring by mutableStateOf(all)
        show({ ring }, "c903")
        assertEquals("on the game playing now", listOf("og:nfl:903"), focused())
        move(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals(listOf("og:nfl:904"), focused())
        val was = cards()
        ring = all.reversed(); settle(600)
        assertEquals(listOf("og:nfl:904"), focused()); assertEquals("every card stayed put", was, cards())
        ring = all.filter { it.key != "nfl:904" }; until { focused() == listOf("og:nfl:905") } // that game ended
        assertEquals("the card now in its place", listOf("og:nfl:905"), focused())
        ring = emptyList(); until { focused() == listOf("og:none") }
        assertEquals("nothing on: the message holds focus", listOf("og:none"), focused())
        // Robolectric leaves the new row unmeasured until something asks for a layout; a TV draws the next frame.
        ring = all.take(4);  settle(40); (find(a.window.decorView) as android.view.View).requestLayout(); until { focused() == listOf("og:nfl:903") }
        assertEquals("the game on now, not an old place", listOf("og:nfl:903"), focused())
    }

    @Test fun okTunesTheCardInFocusAfterTheRowWasReordered() {
        GameData.reset(); GameData.clock = { now }; GameData.fetch = { _, _ -> board() }
        val all = stopsOf(GameData.scoreboard(League.NFL)!!)
        val rz = GameStop(null, Channel("rz", "DEMO NFL RED ZONE", "c", null), setOf("rz"), false, nfl = NflChannels.Kind.REDZONE, title = "NFL RedZone", label = "NFL", sport = "football")
        var ring by mutableStateOf(listOf(rz) + all)
        show({ ring }, "c906")
        press(KeyEvent.KEYCODE_DPAD_CENTER); assertEquals("opened beside RedZone", listOf("nfl:906"), picked)
        ring = listOf(rz) + all.reversed(); settle(600)
        move(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_CENTER); move(KeyEvent.KEYCODE_DPAD_LEFT); move(KeyEvent.KEYCODE_DPAD_LEFT); press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("held in place, and OK is the card in focus", listOf("nfl:906", "nfl:901", "nfl:redzone"), picked)
    }

    /**
     * Due 7.5 s after the row opens: its 5 s looks come at 5 and 10 s, so only the wake can show it on time. (Compose's delays run on
     * real time here.) A busy Mac can be late, never early: up to three goes, and without the wake every one is 2.5 s late.
     */
    @Test fun aScoreShowsTheMomentItIsDue() {
        val late = ArrayList<Long>()
        while (late.size < 3 && late.none { it in 0..1_500 }) {
            GameData.reset(); GameData.fetch = { _, _ -> board() }
            val at = System.currentTimeMillis(); val stops = stopsOf(GameData.scoreboard(League.NFL)!!); var opened = 0L
            show({ stops }, "c901", tries = 1) { if (opened == 0L) opened = System.currentTimeMillis(); opened + 7_500 - at }
            val due = opened + 7_500; if (System.currentTimeMillis() > due - 500) { late += Long.MAX_VALUE; continue } // too slow opening to tell
            var first = 0L
            while (first == 0L && System.currentTimeMillis() < due + 5_000) { settle(30); if (cards().any { scored.containsMatchIn(it) }) first = System.currentTimeMillis() }
            assertTrue("never shown", first > 0); println("clock shown ${first - due} ms after it was due"); assertTrue("${first - due} ms: early", first >= due)
            assertTrue("all together", cards().all { scored.containsMatchIn(it) }); late += first - due
        }
        assertTrue("$late ms", late.any { it in 0..1_500 })
    }

    /** What the living room would show: his team, RedZone, NFL Network, NFL games (one still waiting), then other sports. */
    @Test fun theRowInAPicture() {
        GameData.reset(); GameData.clock = { now }; ExtraScores.reset(); ExtraScores.clock = { now }
        fun ev(id: Int, a: String, h: String, sa: Int, sh: Int, d: String, p: Int, state: String = "in") = """{"id":"$id","date":"2026-12-06T18:00Z","status":{"type":{"state":"$state","shortDetail":"$d"},"displayClock":"5:00","period":$p},"competitions":[{"competitors":[{"homeAway":"home","score":"$sh","team":{"id":"1$id","abbreviation":"$h","displayName":"$h Town"}},{"homeAway":"away","score":"$sa","team":{"id":"2$id","abbreviation":"$a","displayName":"$a City"}}]}]}"""
        GameData.fetch = { u, _ -> if ("football/nfl" in u) """{"events":[${ev(1, "NE", "NYJ", 10, 14, "Halftime", 2)},${ev(2, "DEN", "KC", 21, 20, "2:11 - 4th", 4)},${ev(3, "TB", "ATL", 13, 3, "End Quarter 5", 5)}]}""" else """{"events":[${ev(4, "LAL", "DEN", 101, 99, "3:20 - 4th", 4)}]}""" }
        ExtraScores.fetch = { u, parse -> parse((if ("soccer" in u) """{"events":[${ev(7, "ARS", "CRY", 1, 0, "38'", 1)}]}""" else """{"events":[${ev(8, "TNST", "MRSH", 101, 99, "4:02 - 2nd", 2)}]}""").reader()) }
        val nfl = GameData.scoreboard(League.NFL)!!; val nba = GameData.scoreboard(League.NBA)!!
        val soccer = ExtraBoard.entries.forEach(ExtraScores::refresh).let { ExtraScores.peek(ExtraBoard.SOCCER)!!.single().f }; val mbb = ExtraScores.peek(ExtraBoard.COLLEGE_BASKETBALL)!!.single().f
        fun ch(n: String) = Channel(n, n, "c", null)
        fun g(x: Game, c: String, mine: Boolean = false) = GameStop(x, ch(c), setOf(c), mine)
        val ring = listOf(g(nfl[1], "DEMO SPORTS WEST HD", true),
            GameStop(null, ch("DEMO NFL RED ZONE"), emptySet(), false, nfl = NflChannels.Kind.REDZONE, title = "NFL RedZone", label = "NFL", sport = "football"),
            GameStop(null, ch("DEMO NFL NETWORK HD"), emptySet(), false, nfl = NflChannels.Kind.NETWORK, title = "NFL Network", label = "NFL", sport = "football"),
            g(nfl[0], "DEMO ONE HD"), g(nfl[2], "DEMO TWO HD"), g(nba[0], "DEMO HOOPS"),
            GameStop(null, ch("DEMO FC HD"), emptySet(), false, fixture = soccer, title = "Arsenal v Palace", label = "Soccer", sport = "soccer"),
            GameStop(null, ch("DEMO CAMPUS NETWORK"), emptySet(), true, fixture = mbb, title = "TNST at MRSH", label = "NCAAM", sport = "basketball"),
            GameStop(null, ch("DEMO TENNIS"), emptySet(), false, title = "Northwood United Wanderers v Southport Athletic Rovers", label = "Rugby", sport = "rugby"),
            GameStop(null, ch("DEMO FIGHTS"), emptySet(), false, title = "UFC 399", label = "MMA", sport = "mma"))
        now = t0 + 31_000
        val dir = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile!!.resolve("othergames").apply { mkdirs() }
        fun pic(n: String) = a.window.decorView.captureRoboImage(File(dir, "$n.png").absolutePath)
        // One channel is set 60 s behind, so its card still waits.
        show({ ring }, "DEMO ONE HD") { if (it.channel.name == "DEMO TWO HD") 60_000 else 30_000 }
        settle(600); pic("row_nfl"); println(cards())
        for (k in listOf("nfl:redzone", "nfl:network", "nfl:1")) { val b = UiProbe.boxes["og:$k"]!!; assertTrue("$k in view as the row opens: $b", b.left >= 0f && b.right <= 1920f) }
        assertEquals(listOf("og:nfl:1"), focused())
        repeat(6) { move(KeyEvent.KEYCODE_DPAD_RIGHT) }; settle(600); pic("row_other_sports")
        assertEquals(1, focused().size)
        for ((k, b) in UiProbe.boxes.filterKeys { it.startsWith("og:") }) assertEquals("$k: one height, 92 dp", 184f, b.height, 1f)
        now = t0; show({ ring }, "DEMO ONE HD"); settle(600); pic("row_waiting")
        ExtraScores.reset()
    }
}
