package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.ChannelEditStore
import me.proctor.shieldplayer.FirstRun
import me.proctor.shieldplayer.PinHash
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Profiles
import me.proctor.shieldplayer.sync.SyncManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/*
 * 1.48: the TV always knows who's watching. One test per class: SyncManager is one per process.
 */

/** Joining a hub and matching "Me" to a household person: the TV goes on as that person, with everything "Me" had. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class MatchedProfileTest {
    @Test fun theTvFollowsTheMatch() {
        val h = ShotHarness(); val s = h.state; val sync = s.sync
        val house = TestHouse("Robin", "Sam").apply { attach(sync) }
        val me = s.profile!!.id; val robin = house.ids.getValue("Robin")
        val ch = s.surfLineup().first(); s.toggleFavorite(ch)
        val hidden = s.surfLineup().last(); s.hideChannel(hidden)
        assertTrue(s.isFavorite(ch.streamId))

        val ask = sync.pair(house.url, house.hub.currentCode(), "Bedroom") as SyncManager.PairResult.Ask
        s.joinAsk = ask; h.settle(500)
        s.answerJoin(mapOf(me to robin))
        h.settle(10_000) { s.profile?.id == robin }
        assertEquals("the person picked is the one watching", robin, s.profile?.id)
        assertEquals("Robin", s.profile?.name)
        assertEquals("and a restart keeps them", robin, sync.currentProfile)
        assertTrue("the favorite came along", s.isFavorite(ch.streamId))
        assertFalse("so did the hidden channel, kept on this TV only", s.isChannelVisible(hidden.streamId))
        assertEquals("nothing is asked again", Screen.Browse(Tab.HOME), s.screen); assertNull("a match needs no question", s.leftoverAsk)

        // Something written under the old id while the match was under way isn't lost either.
        sync.store.put("p/$me/movies/late", Json.obj("title" to "A Late One"))
        sync.sweepMoved()
        assertEquals(1, sync.store.live("p/$robin/movies/").size); assertEquals(0, sync.store.live("p/$me/").size)
        val add = s.surfLineup()[3]; s.toggleFavorite(add); s.refreshProfiles()
        assertTrue("new ones are Robin's", s.isFavorite(add.streamId))
    }
}

/** Matched to someone with a PIN: the match is no way round it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class MatchedToAPinTest {
    @Test fun thePinIsAskedFirst() {
        val h = ShotHarness(); val s = h.state
        val house = TestHouse("Robin", "Sam").apply { attach(s.sync) }
        val me = s.profile!!.id; val robin = house.ids.getValue("Robin")
        s.toggleFavorite(s.surfLineup().first())
        s.sync.pair(house.url, house.hub.currentCode(), "Bedroom")
        s.sync.finishJoin(null, mapOf(me to robin))
        Profiles(s.sync.store).setPin(robin, PinHash.hash("4815", robin))
        s.refreshProfiles(); h.settle(500)
        assertEquals(robin, s.sync.currentProfile)
        assertEquals(Screen.Profiles, s.screen)
        assertFalse("and Back is no way round it", s.canLeaveProfiles)
    }
}

/** The person in use is removed on another TV: "Who's watching?", not a Home that belongs to nobody. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class RemovedProfileTest {
    @Test fun whoIsWatchingOpensAndNothingMovesWithoutAdd() {
        val h = ShotHarness(); val s = h.state; val store = s.sync.store
        val sam = s.addProfile("Sam"); val gone = s.addProfile("Gone"); s.chooseProfile(gone); h.settle(8_000) { !s.profileLoading }
        val old = s.surfLineup()[0]; s.toggleFavorite(old)
        // Not in the middle of a game: it waits for the player to close.
        val lineup = s.surfLineup(); s.play("All", "x", lineup, 0); h.settle(300)
        Profiles(store).delete(gone.id); s.refreshProfiles(); h.settle(500)
        assertTrue("the game goes on", s.screen is Screen.Player)
        val added = lineup[1]; s.toggleFavorite(added)
        s.closePlayer(s.screen as Screen.Player, lineup[0]); h.settle(1_000)
        assertEquals(Screen.Profiles, s.screen)
        assertFalse(s.canLeaveProfiles)
        s.chooseProfile(sam); h.settle(8_000) { !s.profileLoading }
        assertEquals("Sam", s.profile?.name)
        // Asked, and nothing has moved: it may be somebody else's.
        assertEquals("Sam", s.leftoverAsk?.name)
        assertFalse("not Sam's without Add", s.isFavorite(added.streamId)); assertEquals(0, store.live("p/${sam.id}/fav/").size)
        assertEquals("kept where it is", 1, store.live("p/${gone.id}/fav/").size)
        // Somebody else picked before the answer: theirs is the question, and Sam got nothing.
        val me = s.profiles.first { it.name == "Me" }; s.chooseProfile(me); h.settle(8_000) { !s.profileLoading }
        assertEquals("Me", s.leftoverAsk?.name); assertEquals(0, store.live("p/${sam.id}/fav/").size)
        s.answerLeftovers(true); h.settle(500)
        assertTrue("Add: Me's now", s.isFavorite(added.streamId)); assertNull(s.leftoverAsk)
        assertFalse("the removed person's own list went with them", s.isFavorite(old.streamId))
        s.chooseProfile(sam); h.settle(8_000) { !s.profileLoading }
        assertFalse("and never Sam's", s.isFavorite(added.streamId)); assertNull("asked once", s.leftoverAsk)
    }
}

/** Upgrade: a TV 1.47 left on an id that's gone. It used to open as the first person in the list. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class DeadProfileUpgradeTest {
    @Test fun theNextStartAsks() {
        val h = ShotHarness(); val s = h.state; val store = s.sync.store
        val robin = s.addProfile("Robin")
        // What 1.47 left behind: "Me" matched and gone, the TV still on it, and a title added since.
        s.askProfileOnOpen = "never"
        val ghost = Profiles(store).add("Me2"); Profiles(store).delete(ghost.id)
        s.sync.currentProfile = ghost.id
        store.put("p/${ghost.id}/movies/x", Json.obj("title" to "Kept One"), System.currentTimeMillis() + 5)
        s.signIn("demo-public", "demo", "demo")
        h.settle(60_000) { s.screen is Screen.Profiles }
        assertEquals("asked, not guessed, even with \"never ask\"", Screen.Profiles, s.screen)
        // Turned off without picking: the next start asks again, and nobody has been let in as the first person.
        h.settle(3_000); s.screen = Screen.Browse(Tab.HOME); s.signIn("demo-public", "demo", "demo"); h.settle(3_000); h.settle(60_000) { s.screen is Screen.Profiles }
        assertEquals("asked until somebody is picked", Screen.Profiles, s.screen); h.settle(3_000)
        s.chooseProfile(s.profiles.first { it.id == robin.id }); h.settle(8_000) { s.profile?.id == robin.id && !s.profileLoading }
        assertEquals("Robin", s.leftoverAsk?.name)
        val b = me.proctor.shieldplayer.ui.UiProbe.boxes["leftovers"]; assertTrue("on screen: $b", b != null && b.width > 1_000f)
        h.shotAll("removed_person_question"); h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(500) // Leave them has focus
        assertNull(s.leftoverAsk); assertEquals("Robin got nothing", 0, store.live("p/${robin.id}/movies/").size)
        assertEquals("and it's still stored", 1, store.live("p/${ghost.id}/movies/").size)
        s.chooseProfile(s.profiles.first { it.id != robin.id }); h.settle(8_000) { !s.profileLoading }
        assertNull("not asked again", s.leftoverAsk); assertEquals(1, store.live("p/${ghost.id}/movies/").size)
        s.signIn("demo-public", "demo", "demo"); h.settle(3_000); h.settle(60_000) { s.screen is Screen.Browse }
        assertNull("nor at the next start", s.leftoverAsk); assertEquals(1, store.live("p/${ghost.id}/movies/").size)
    }
}

/** Nothing added under the removed profile (only watched, or added on another TV): no question. */
class LeftoversTest {
    private val dev = "this-tv"
    private fun store() = me.proctor.shieldplayer.sync.RecordStore(dev).apply { put("profile/old", null, 100); put("profile/sam", "{}", 1); put("profile/me", "{}", 1) }

    @Test fun onlyWhatThisTvAddedAfterwardsCounts() {
        val l = me.proctor.shieldplayer.sync.Leftovers
        val s = store(); assertEquals(0, l.added(s, dev, "old"))
        s.put("p/old/resume/x", "{}", 200); assertEquals("only watched", 0, l.added(s, dev, "old"))
        s.put("p/old/fav/before", "{}", 50); assertEquals("from before the removal", 0, l.added(s, dev, "old"))
        s.merge(listOf(me.proctor.shieldplayer.sync.Record("p/old/fav/other", "{}", 200, "other-tv"))); assertEquals("another TV's", 0, l.added(s, dev, "old"))
        s.put("p/old/fav/new", "{}", 200); assertEquals(1, l.added(s, dev, "old"))
        assertEquals("never a profile that's still there", 0, l.added(s.apply { put("p/me/fav/z", "{}", 300) }, dev, "me"))
        s.put("p/sam/resume/x", "{\"mine\":1}", 150)
        l.adopt(s, dev, "old", "sam")
        assertEquals(1, s.live("p/sam/fav/").size); assertEquals("me is untouched", 1, s.live("p/me/").size)
        assertEquals("Sam's own place wins", "{\"mine\":1}", s.get("p/sam/resume/x")!!.value); assertEquals("and the other is kept", 1, s.live("p/old/resume/").size)
    }
}

/** Back on "Who's watching?" goes to the screen that opened it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class ProfilesBackTest {
    @Test fun backGoesWhereItWasOpened() {
        val h = ShotHarness(); val s = h.state
        s.screen = Screen.Settings; h.settle(500)
        s.openProfiles(SettingsMenu.Section.HUB); h.settle(800)
        h.press(KeyEvent.KEYCODE_BACK); h.settle(500)
        assertEquals("back in Settings", Screen.Settings, s.screen)
        assertFalse("the app is still open", h.activity.isFinishing)
        // From Home's profile menu: Home again.
        s.go(Tab.MOVIES); h.settle(500); s.openProfiles(); h.settle(800)
        h.press(KeyEvent.KEYCODE_BACK); h.settle(500)
        assertEquals(Screen.Browse(Tab.MOVIES), s.screen)
        // Asked by the TV: there's nowhere to go back to.
        s.screen = Screen.Profiles; h.settle(300)
        assertFalse(s.canLeaveProfiles)
    }
}

/** Set-up guide > Add people: whoever is picked, the guide goes on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class GuideAddPeopleTest {
    @Test fun aPickReturnsToTheGuide() {
        val h = ShotHarness(); val s = h.state
        s.openGuide(moreTvs = false); h.settle(500)
        s.guide1.path = FirstRun.Path.ONLY_TV; s.guide1.step = FirstRun.Step.WHO
        s.guide1.awaitingProfiles = true; s.openProfiles(); h.settle(500)
        s.chooseProfile(s.addProfile("Sam"))
        h.settle(15_000) { s.screen is Screen.FirstRun && s.guide1.step != FirstRun.Step.WHO }
        assertEquals(Screen.FirstRun, s.screen)
        assertNotEquals("on to the next step", FirstRun.Step.WHO, s.guide1.step)
        assertEquals("Sam", s.profile?.name)
    }
}

/** Skip pressed while the person just picked is still loading: one step on, not two. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class GuideSkipWhileLoadingTest {
    @Test fun skipMovesOnce() {
        val h = ShotHarness(); val s = h.state
        me.proctor.shieldplayer.Prefs.setFavoritesAsked(h.activity)
        s.openGuide(moreTvs = false); h.settle(500)
        s.guide1.path = FirstRun.Path.ONLY_TV; s.guide1.step = FirstRun.Step.WHO
        s.guide1.awaitingProfiles = true; s.openProfiles(); h.settle(300)
        s.chooseProfile(s.addProfile("Sam")); s.guideNext(skip = true)
        h.settle(10_000) { !s.profileLoading }; h.settle(2_000)
        assertEquals(FirstRun.next(FirstRun.Path.ONLY_TV, s.guide1.facts, FirstRun.Step.WHO), s.guide1.step)
    }
}

/** "Use my home hub" on the sign-in screen: after the profile question the TV signs in. It stopped there, saying "Joined". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class JoinFromSignInTest {
    @Test fun theAnswerSignsIn() {
        val h = ShotHarness(); val s = h.state
        val house = TestHouse("Robin", "Sam").apply { attach(s.sync) }
        val me = s.profile!!.id
        s.toggleFavorite(s.surfLineup().first())
        s.signOut(); h.settle(3_000) { s.screen is Screen.Login }
        assertEquals(null, kotlinx.coroutines.runBlocking { s.joinHubFromSignIn(house.url, house.hub.currentCode()) })
        h.settle(500); assertTrue("the question is up", s.joinAsk != null)
        s.answerJoin(mapOf(me to house.ids.getValue("Sam")))
        h.settle(30_000) { s.creds != null && s.screen !is Screen.Login && s.screen !is Screen.Loading }
        assertTrue("signed in with the household's login", s.creds != null)
        assertEquals(house.ids["Sam"], s.sync.currentProfile)
    }
}

/** What's kept on one TV moves with a match, and never replaces what the other person already set there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MovedOnThisTvTest {
    @Test fun editsAndVolumesMove() {
        val ctx: android.content.Context = org.robolectric.RuntimeEnvironment.getApplication()
        val e = me.proctor.shieldplayer.ChannelEdits(hidden = setOf("1"), renamed = mapOf("2" to "Mine", "3" to "Three"), order = emptyMap(), groups = emptyList())
        ChannelEditStore.save(ctx, "acct/old", e)
        ChannelEditStore.save(ctx, "acct/new", e.copy(hidden = setOf("9"), renamed = mapOf("2" to "Theirs")))
        ChannelEditStore.moveProfile(ctx, "old", "new")
        val m = ChannelEditStore.load(ctx, "acct/new")
        assertEquals(setOf("1", "9"), m.hidden); assertEquals(mapOf("2" to "Theirs", "3" to "Three"), m.renamed)
        assertTrue(ChannelEditStore.load(ctx, "acct/old").isEmpty)
        val a = me.proctor.shieldplayer.AudioLevel
        a.setChannelDb(ctx, "old", "l:5", 3); a.setChannelDb(ctx, "old", "l:6", 3); a.setChannelDb(ctx, "new", "l:6", -3)
        a.moveProfile(ctx, "old", "new")
        assertEquals(3, a.channelDb(ctx, "new", "l:5")); assertEquals(-3, a.channelDb(ctx, "new", "l:6")); assertEquals(0, a.channelDb(ctx, "old", "l:5"))
    }
}
