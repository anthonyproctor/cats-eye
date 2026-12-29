package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.ErrorKind
import me.proctor.shieldplayer.Friendly
import me.proctor.shieldplayer.LibraryData
import me.proctor.shieldplayer.PinHash
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SyncStatus
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.sync.Profile
import me.proctor.shieldplayer.sync.Profiles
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
import java.util.concurrent.ConcurrentHashMap

/**
 * 1.49.2 (living room, 12/28): the app opened, a name was picked, and Home said "Nothing here yet." for about 9 s until its rows came.
 * A page says it's loading while it is, and that it's empty only once it has looked. Made-up catalog. Shots go to previews/emptypage.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
abstract class EmptyPages {
    protected lateinit var h: ShotHarness
    protected val held: MutableSet<String> = ConcurrentHashMap.newKeySet()
    protected fun hold(what: String) { val end = System.currentTimeMillis() + 60_000; while (what in held && System.currentTimeMillis() < end) Thread.sleep(5) }
    /** The people on this TV outlive a test here: one, with no PIN, for the next. */
    @After fun done() {
        held.clear(); if (!::h.isInitialized) return
        val ps = Profiles(h.state.sync.store); ps.list().drop(1).forEach { ps.delete(it.id) }; ps.list().first().let { ps.setPin(it.id, ""); h.state.sync.currentProfile = it.id }; h.close()
    }
    protected fun rowsDrawn() = UiProbe.boxes.keys.any { it.startsWith("row:") }
    protected fun tap(text: String) {
        fun words(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.children.flatMap(::words)
        fun hit() = h.nodes().filter { n -> n.config.getOrNull(SemanticsActions.OnClick) != null && words(n).any { it == text || it.startsWith("$text,") || it.startsWith("$text ") } }.minByOrNull { words(it).size }
        h.step(5_000) { hit() != null }; (hit() ?: error("no $text: ${h.nodes().filter { it.config.getOrNull(SemanticsActions.OnClick) != null }.map(::words)}")).config[SemanticsActions.OnClick].action!!.invoke(); h.step(300)
    }
    protected val empties = listOf("Nothing here yet", "No movies on", "No shows on", "show up here")
    protected fun says(s: String) = h.texts().any { s in it }
    protected fun empty() = h.texts().any { t -> empties.any { it in t } }
    protected fun shot(name: String) { h.dirOverride = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("emptypage"); h.shot(name, settleMs = 300) }
    /** Until [ok], looking at every frame that nothing calls the page empty. */
    protected fun neverEmpty(ms: Long, ok: () -> Boolean = { false }) { h.step(ms) { assertFalse("${h.texts()}", empty()); ok() } }
}

/** From the name being picked to the first rows, with every step slow. */
class PickedNameTest : EmptyPages() {
    /** The app opened again on a TV that has signed in before, with two people; the first is the one in use. */
    private fun open(pin: Boolean): Pair<Profile, Profile> {
        h = ShotHarness(); val ps = Profiles(h.state.sync.store); val me = h.state.profile!!; val alex = h.state.addProfile("Alex")
        ps.rename(me.id, "Sam"); if (pin) for (p in listOf(me, alex)) ps.setPin(p.id, PinHash.hash("1111", p.id))
        val dir = File(h.activity.filesDir, "catalog"); h.settle(20_000) { dir.listFiles().orEmpty().any { it.name.endsWith(".bin") } }; h.settle(1_000); h.close()
        h = ShotHarness(saved = true) { s -> s.setPerformance("full"); s.beforeWork = ::hold } // Full: Light builds its rows on the spot, and keeps none
        h.step(20_000) { h.state.screen is Screen.Profiles && says("Who's watching") }; assertTrue("${h.state.screen} ${h.texts()}", says("Who's watching"))
        return h.state.profiles.let { l -> l.first { it.id == me.id } to l.first { it.id == alex.id } }
    }

    private fun coldStart(other: Boolean, pin: Boolean, early: Boolean) {
        val what = "${if (other) "another" else "the same"} person, ${if (pin) "PIN" else "no PIN"}, ${if (early) "before" else "after"} the catalog is ready"
        held += listOf("profile", "rows"); if (early) held += "session"
        val (sam, alex) = open(pin); val p = if (other) alex else sam; val line = "Loading ${p.name}'s Home…"
        if (!early) h.step(3_000)
        UiProbe.boxes.clear()
        if (pin) { tap("Profile: ${p.name}"); assertTrue("$what: ${h.texts()}", says("PIN")); repeat(4) { tap("1") } } else h.state.chooseProfile(p)
        if (early) {
            neverEmpty(1_500); assertTrue("$what, held: ${h.texts()}", says(line)); assertTrue(h.state.screen is Screen.Profiles)
            if (other && !pin) shot("picked_early"); held -= "session"
        }
        if (other) { // 1.50: the person already in use has their lists, whenever they're picked
            neverEmpty(20_000) { h.state.screen == Screen.Browse(Tab.HOME) }; neverEmpty(1_000); assertTrue("$what, their lists: ${h.texts()}", says(line)); if (other && !pin && early) shot("their_lists")
            held -= "profile"; neverEmpty(20_000) { !h.state.profileLoading }; neverEmpty(2_000); assertTrue("$what, the first rows: ${h.texts()}", says(line)); assertFalse("$what: ${UiProbe.boxes.keys}", rowsDrawn())
        }
        held.clear(); neverEmpty(30_000) { rowsDrawn() && !says("Loading") }
        assertTrue("$what: ${h.texts()}", rowsDrawn() && !says("Loading")); assertEquals(p.id, h.state.profile?.id); neverEmpty(1_000)
        if (other && !pin && early) shot("home_filled")
    }
    @Test fun pickedEarlyTheSamePerson() = coldStart(other = false, pin = false, early = true)
    @Test fun pickedEarlyAnotherPerson() = coldStart(other = true, pin = false, early = true)
    @Test fun pickedEarlyWithAPin() = coldStart(other = false, pin = true, early = true)
    @Test fun pickedLateTheSamePerson() = coldStart(other = false, pin = false, early = false)
    @Test fun pickedLateAnotherPersonWithAPin() = coldStart(other = true, pin = true, early = false)

    /** Back while it waits: a different name can be picked. */
    @Test fun backPicksAgain() {
        held += "session"; val (sam, alex) = open(pin = false); h.state.chooseProfile(sam); h.step(600); assertTrue(says("Loading Sam's Home…"))
        h.press(KeyEvent.KEYCODE_BACK); h.step(600); assertTrue("${h.texts()}", says("Who's watching")); h.state.chooseProfile(alex); held.clear(); h.step(30_000) { h.state.screen == Screen.Browse(Tab.HOME) && !h.state.profileLoading }
        assertEquals(alex.id, h.state.profile?.id)
    }

    /** 1.50: the names come back with one of them highlighted, so the remote has somewhere to start. */
    @Test fun backHighlightsAName() {
        fun lit() = h.nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.firstOrNull { it.startsWith("Profile: ") }
        held += "session"; val (sam, _) = open(pin = false); h.leaveTouchMode(); h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.step(600)
        if (!says("Loading Sam's Home…")) { h.state.chooseProfile(sam); h.step(600) }
        h.press(KeyEvent.KEYCODE_BACK); h.step(600); assertTrue("${h.texts()}", says("Who's watching"))
        assertTrue("a name has the highlight: ${lit()}", lit()?.startsWith("Profile: Sam") == true)
    }

    /** 1.50: the person already in use, picked once the catalog is ready: nothing is built again, unless something changed while the names were up. */
    @Test fun theSamePersonIsNotBuiltTwice() {
        val (sam, _) = open(pin = false); h.step(3_000); val built = java.util.concurrent.atomic.AtomicInteger()
        h.state.beforeWork = { if (it == "profile") built.incrementAndGet() }
        h.state.chooseProfile(sam); assertEquals(Screen.Browse(Tab.HOME), h.state.screen); assertFalse(h.state.profileLoading)
        h.step(30_000) { rowsDrawn() }; assertTrue(rowsDrawn()); assertEquals("built again", 0, built.get())

        // The hub's copy arrives while the names are up; picked before the app has taken it in.
        h.state.screen = Screen.Profiles; h.step(600)
        val ch = h.state.library.live.first().channels.first { it.streamId !in h.state.favorites }
        val other = me.proctor.shieldplayer.sync.RecordStore("other-tv"); other.merge(h.state.sync.store.all())
        me.proctor.shieldplayer.sync.ProfileLibrary(other, sam.id, me.proctor.shieldplayer.sync.CatalogView(h.state.library.live.flatMap { it.channels }, h.state.library.movies, h.state.library.shows), h.state.channelEditsKey()!!).toggleFavorite(ch)
        val new = other.dirtyRecords(); assertTrue(new.isNotEmpty())
        h.state.sync.store.applySync("hub", emptyList(), new, 1)
        h.state.chooseProfile(sam); h.step(20_000) { !h.state.profileLoading && ch.streamId in h.state.favorites }
        assertTrue("the synced favorite is there", ch.streamId in h.state.favorites); assertEquals(1, built.get())
        // A sync that brought nothing isn't a change.
        h.state.screen = Screen.Profiles; h.step(600); h.state.sync.store.applySync("hub", emptyList(), emptyList(), 2)
        h.state.chooseProfile(sam); h.step(500); assertEquals(1, built.get())
    }
}

class EmptyPageTest : EmptyPages() {
    private fun library(l: LibraryData) { AppState::class.java.getDeclaredMethod("applyLibrary", LibraryData::class.java).apply { isAccessible = true }.invoke(h.state, l) }
    private fun sync(s: SyncStatus) { AppState::class.java.getDeclaredMethod("setSyncStatus", SyncStatus::class.java).apply { isAccessible = true }.invoke(h.state, s) }
    private val none = LibraryData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    /** A person with no lists, on an account with nothing in it yet. */
    private fun bare(): LibraryData { h = ShotHarness(); h.ready(); val full = h.state.library; h.state.chooseProfile(h.state.addProfile("Alex")); h.step(20_000) { !h.state.profileLoading }; h.step(500); me.proctor.shieldplayer.sync.Teams.save(h.state.sync.store, emptyList()) /* no Coming Up: Live is just Leagues */; library(none); h.state.go(Tab.SPORTS); h.step(400); return full }
    private val words = mapOf(Tab.HOME to ("Loading" to "Movies and shows you start, and your favorites, show up here."), Tab.MOVIES to ("Loading movies…" to "No movies on this account."),
        Tab.SHOWS to ("Loading shows…" to "No shows on this account."), Tab.LIVE to ("Loading live TV…" to "Pick a channel in the Guide. Your favorites show up here."))

    @Test fun eachTabLoadsThenIsEmptyThenFills() {
        val full = bare()
        for ((tab, w) in words) {
            library(none); sync(SyncStatus.Updating); h.state.go(tab); neverEmpty(2_500); assertTrue("$tab: ${h.texts()}", says(w.first)); assertTrue("$tab: focus on the tabs", UiProbe.values["bar-has"] == "true" || tab == Tab.LIVE); shot("${tab.name.lowercase()}_loading")
            sync(SyncStatus.Updated(0)); h.step(25_000) { says(w.second) }; assertTrue("$tab: ${h.texts()}", says(w.second)); assertFalse("$tab", says(w.first)); shot("${tab.name.lowercase()}_empty")
            // Asked again behind it: it has said it's empty, and doesn't flicker.
            sync(SyncStatus.Updating); h.step(1_500) { assertFalse("$tab went back to loading", says(w.first)); false }
            UiProbe.boxes.clear(); library(full); sync(SyncStatus.Updated(0)); h.step(20_000) { rowsDrawn() && !empty() }; h.step(500); assertTrue("$tab: ${h.texts()}", rowsDrawn() && !empty() && !says(w.first))
            h.state.go(Tab.SPORTS); h.step(400)
        }
    }

    @Test fun aFailedLoadEndsTheSpinnerAndSaysWhy() {
        bare(); for ((tab, w) in words) {
            sync(SyncStatus.Updating); h.state.go(tab); h.step(2_000); assertTrue("$tab: ${h.texts()}", says(w.first))
            sync(SyncStatus.Failed(Friendly(ErrorKind.entries.first(), "Can't reach your provider", "It may be down for a moment.")))
            h.step(25_000) { says("Can't reach your provider") }; assertTrue("$tab: ${h.texts()}", says("Can't reach your provider") && !says(w.first) && !empty()); if (tab == Tab.MOVIES) shot("movies_failed")
            h.state.go(Tab.SPORTS); h.step(400)
        }
    }

    /** One thing ends as the next begins: one spinner, no words between; and it never blinks on for less than half a second. */
    @Test fun noFlash() {
        bare(); sync(SyncStatus.Updating); h.state.go(Tab.MOVIES); h.step(1_500); assertTrue(says("Loading movies…"))
        repeat(4) { sync(SyncStatus.Idle); h.step(200) { assertTrue("gap $it: ${h.texts()}", says("Loading movies…")); false }; sync(SyncStatus.Updating); h.step(300) { assertTrue(says("Loading movies…")); false } }
        // Nothing on its way as it opens: a blank moment, then the words, no spinner at all.
        sync(SyncStatus.Idle); h.step(10_000) { says("No movies on") }; h.state.go(Tab.SPORTS); h.step(800); h.state.go(Tab.MOVIES)
        h.step(10_000) { assertFalse("${h.texts()}", says("Loading movies…")); says("No movies on") }; assertTrue(says("No movies on"))
    }
}
