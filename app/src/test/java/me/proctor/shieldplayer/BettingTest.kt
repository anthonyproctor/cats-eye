package me.proctor.shieldplayer

import android.content.Context
import me.proctor.shieldplayer.game.Betting
import me.proctor.shieldplayer.game.CompanionTab
import me.proctor.shieldplayer.game.FullFocus
import me.proctor.shieldplayer.game.FullSide
import me.proctor.shieldplayer.game.StripPage
import me.proctor.shieldplayer.sync.HubCore
import me.proctor.shieldplayer.sync.HubTransport
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.SyncManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

/** 1.46: Betting on this TV: who starts with what, and what each choice shows and asks for. Everything here is made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BettingTest {
    private val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
    private val settings get() = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** One process per install, as on a TV: the sync manager is a singleton and would keep the test before's settings. */
    @org.junit.Before @org.junit.After fun newProcess() { SyncManager::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null) }

    @Test fun aNewInstallStartsOffAndTheGuideMayAskOnce() {
        assertEquals("nothing decided yet reads as Off", Betting.OFF, Prefs.betting(ctx))
        Prefs.decideFreshStart(ctx, { false }) { false }
        assertEquals(Betting.OFF, Prefs.betting(ctx)); assertTrue(Prefs.bettingAsk(ctx)); assertFalse(Prefs.keepsTeamsBefore146(ctx))
        // It signs in; the next start doesn't take it for an older install.
        Prefs.save(ctx, Credentials("http://tv.example", "u", "p")); Prefs.setFirstRunDone(ctx)
        Prefs.decideFreshStart(ctx, { false }) { true }
        assertEquals(Betting.OFF, Prefs.betting(ctx)); assertFalse(Prefs.keepsTeamsBefore146(ctx))
        Prefs.setBetting(ctx, Betting.LINES)
        assertEquals(Betting.LINES, Prefs.betting(ctx)); assertFalse("picked anywhere: never asked", Prefs.bettingAsk(ctx))
    }

    /** 1.45's settings as it left them, then 1.46's first start. */
    @Test fun anUpdateFrom145KeepsLinesWithNoQuestion() {
        settings.edit().putBoolean("looks_legacy", false).putInt("sessions", 4).putBoolean("first_run_done", true).putBoolean("favorites_asked", true).commit()
        Prefs.save(ctx, Credentials("http://tv.example", "u", "p"))
        Prefs.decideFreshStart(ctx, { false }) { Prefs.load(ctx) != null }
        assertEquals(Betting.LINES, Prefs.betting(ctx)); assertFalse(Prefs.bettingAsk(ctx)); assertFalse("its own TV: no built-in teams", Prefs.keepsTeamsBefore146(ctx))
        // Turned off, then another start: still off.
        Prefs.setBetting(ctx, Betting.OFF); Prefs.decideFreshStart(ctx, { false }) { true }
        assertEquals(Betting.OFF, Prefs.betting(ctx))
    }

    /** The app's own start on 1.45's settings, and on an empty TV: betting, teams and the guide. */
    @Test fun theAppsStartTellsThemApart() {
        fun start(): AppState {
            val a = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
            return AppState(a.applicationContext, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.Job())).also { it.start() }
        }
        val teams = me.proctor.shieldplayer.sync.Teams
        try {
            val fresh = start()
            assertEquals(Screen.FirstRun, fresh.screen); assertEquals(Betting.OFF, fresh.betting)
            assertEquals(emptyList<String>(), teams.selected(fresh.sync.store)); assertTrue(Prefs.bettingAsk(ctx))
            // 1.45 as it left a TV that was signed out after it was set up: no new keys, the guide finished, no teams record.
            fun as145() { settings.edit().clear().putBoolean("looks_legacy", false).putInt("sessions", 4).putBoolean("first_run_done", true).commit() }
            val hubMode = ctx.getSharedPreferences("sync", Context.MODE_PRIVATE)
            // On a home hub whose household never picked any: the built-in list stays.
            as145(); newProcess(); hubMode.edit().putString("mode", "CLIENT").putString("hub_url", "http://192.0.2.1:8765").commit()
            val hub = start()
            assertEquals(SyncManager.Mode.CLIENT, hub.sync.mode); assertEquals(Betting.LINES, hub.betting)
            assertEquals(teams.BEFORE_146, teams.selected(hub.sync.store)); assertTrue(hub.comingUpRow()?.cards != listOf(AppState.ADD_TEAMS))
            // A TV of its own.
            as145(); newProcess(); hubMode.edit().clear().commit()
            val old = start()
            assertEquals("no guide", Screen.Login, old.screen); assertEquals(Betting.LINES, old.betting); assertFalse(Prefs.bettingAsk(ctx))
            assertEquals("never picked any: none now", emptyList<String>(), teams.selected(old.sync.store))
            assertEquals("Coming Up says how", listOf(AppState.ADD_TEAMS), old.comingUpRow()?.cards)
            // The same TV with one team changed in 1.45: exactly what it saved.
            val picked = teams.BEFORE_146 - "nba.mil" + "nfl.kc"
            teams.save(old.sync.store, picked); as145()
            val chose = start()
            assertEquals(picked, teams.selected(chose.sync.store)); assertTrue(chose.comingUpRow()?.cards != listOf(AppState.ADD_TEAMS))
            // Emptied on purpose is a choice too: no card.
            teams.save(chose.sync.store, emptyList()); assertEquals(null, chose.comingUpRow())
        } finally { teams.starting = emptyList() }
    }

    /** A house on a hub that never picked teams: an updated TV saves the built-in list for the house once, and never over anyone's choice. */
    @Test fun anUpdatedTvSavesTheHousesTeamsOnce() {
        val teams = me.proctor.shieldplayer.sync.Teams
        fun hub(n: Int) = HubCore("hubT$n", "Cats Eye hub", ByteArray(32) { n.toByte() })
        fun via(h: HubCore) = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) }
        class Other(h: HubCore) { val store = me.proctor.shieldplayer.sync.RecordStore("other${h.hashCode()}"); val c = me.proctor.shieldplayer.sync.SyncClient(store, via(h), null).apply { pair(h.currentCode(), "Other") } }
        /** This TV on [h], as it is right after the 1.46 update. */
        fun updated(h: HubCore): SyncManager {
            newProcess(); val s = SyncManager.get(ctx); s.transportFor = { via(h) }
            s.pair("http://192.168.1.36:8765", h.currentCode(), "Bedroom"); assertEquals(SyncManager.Mode.CLIENT, s.mode)
            settings.edit().putBoolean("teams_before_146", true).commit()
            return s
        }
        fun clean() { ctx.getSharedPreferences("sync", Context.MODE_PRIVATE).edit().clear().commit(); java.io.File(ctx.filesDir, "sync").deleteRecursively() }
        try {
            // The hub can't be reached: nothing is written and it waits.
            val h = hub(11); val other = Other(h); val s = updated(h); teams.starting = teams.BEFORE_146
            assertEquals(null, teams.stored(s.store))
            s.transportFor = { HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") } }
            s.syncNow(); assertEquals(null, teams.stored(s.store)); assertTrue(Prefs.keepsTeamsBefore146(ctx)); assertEquals("still followed here", teams.BEFORE_146, teams.selected(s.store))
            // It answers: saved for the house, once, and a TV new to it has the same.
            s.transportFor = { via(h) }; assertTrue(s.syncNow()); s.syncNow(); s.syncNow()
            assertFalse("settled", Prefs.keepsTeamsBefore146(ctx)); teams.starting = emptyList()
            other.c.sync(); assertEquals(teams.BEFORE_146, teams.selected(other.store)); assertEquals(teams.BEFORE_146, teams.selected(s.store))
            // One more team there is one more, not a list of one; and this TV never writes the old list again.
            teams.save(other.store, teams.selected(other.store) + "nfl.kc"); other.c.sync(); s.syncNow(); s.syncNow()
            assertEquals(teams.BEFORE_146 + "nfl.kc", teams.selected(s.store))
            // A house that picked, or emptied its list, before this TV was updated.
            var n = 20
            for (chosen in listOf(listOf("nfl.kc"), emptyList())) {
                clean(); val x = hub(++n); val o = Other(x); teams.save(o.store, chosen); o.c.sync()
                val tv = updated(x); tv.syncNow(); tv.syncNow(); o.c.sync()
                assertEquals("$chosen here", chosen, teams.stored(tv.store)); assertEquals("$chosen there", chosen, teams.stored(o.store)); assertFalse(Prefs.keepsTeamsBefore146(ctx))
            }
            // Picked on another TV between this one's look and its save: the pick wins everywhere.
            clean(); val y = hub(30); val o = Other(y); val tv = updated(y)
            assertFalse(teams.adopt(tv.store)); teams.save(o.store, listOf("nhl.dal")); o.c.sync(); tv.syncNow(); tv.syncNow(); o.c.sync()
            assertEquals(listOf("nhl.dal"), teams.stored(tv.store)); assertEquals(listOf("nhl.dal"), teams.stored(o.store))
            // A TV of its own, or a new install, never writes any.
            clean(); val z = hub(31); val fresh = updated(z); settings.edit().putBoolean("teams_before_146", false).commit(); fresh.syncNow(); fresh.syncNow(); assertEquals(null, teams.stored(fresh.store))
        } finally { teams.starting = emptyList() }
    }

    @Test fun aChoiceFromANewerVersionReadsAsOff() {
        settings.edit().putString("betting", "MY_BETS").commit()
        assertEquals(Betting.OFF, Prefs.betting(ctx))
    }

    /** A new TV that joins a home hub: its own choice (Off), and the hub is never asked for bets until it's turned on. */
    @Test fun aNewTvOnAHomeHubIsOffAndAsksForNoBets() {
        val sync = SyncManager.get(ctx)
        val h = HubCore("hubBET", "Cats Eye hub", ByteArray(32) { 5 }).apply {
            writeSecrets(Json.obj("logins" to listOf(mapOf("id" to "L1", "label" to "Main", "server" to "demo-public", "username" to "demo", "password" to "made-up"))))
        }
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        sync.transportFor = { HubTransport { m, p, b, hd -> asked += p; h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) } }
        Prefs.decideFreshStart(ctx, { false }) { sync.mode != SyncManager.Mode.NONE }
        sync.pair("http://192.168.1.81:8765", h.currentCode(), "Bedroom")
        assertEquals(SyncManager.Mode.CLIENT, sync.mode)
        Prefs.decideFreshStart(ctx, { false }) { true }
        assertEquals("joining doesn't turn it on", Betting.OFF, Prefs.betting(ctx))
        sync.feed("bets"); sync.feed("fantasy")
        assertFalse("bets never asked for: $asked", "/v1/feeds/bets" in asked); assertTrue("fantasy still is", "/v1/feeds/fantasy" in asked)
        sync.syncNow()
        assertTrue("this TV's own choice, not in the shared records", sync.store.live("").none { "betting" in it.key })
        Prefs.setBetting(ctx, Betting.LINES); sync.feed("bets")
        assertTrue("/v1/feeds/bets" in asked)
    }

    @Test fun offLeavesNoBettingAnywhereTheKeysCanReach() {
        val off = Betting.OFF; val on = Betting.LINES
        assertEquals(listOf(CompanionTab.STATS, CompanionTab.PLAYS, CompanionTab.BOX, CompanionTab.OPTIONS), CompanionTab.of(false, off))
        assertEquals("one row of four", 1, CompanionTab.rows(CompanionTab.of(false, off)).size)
        assertEquals(listOf(listOf(CompanionTab.STATS, CompanionTab.PLAYS), listOf(CompanionTab.FANTASY, CompanionTab.BOX, CompanionTab.OPTIONS)), CompanionTab.rows(CompanionTab.of(true, off)))
        assertEquals("as in 1.45", CompanionTab.entries.toList(), CompanionTab.of(true, on))
        assertEquals("as in 1.45", listOf(3, 2), CompanionTab.rows(CompanionTab.of(false, on)).map { it.size })
        assertEquals(listOf(StripPage.MATCHUP), StripPage.pages(off))
        assertEquals("a kept Lines page shows as Matchup", StripPage.MATCHUP, StripPage.LINES.on(StripPage.pages(off))); assertEquals(StripPage.LINES, StripPage.LINES.on(StripPage.pages(on)))
        assertEquals(StripPage.MATCHUP, StripPage.MATCHUP.step(1, StripPage.pages(off)))
        assertEquals(FullSide.FANTASY, FullSide.STATS.next(true, off)); assertEquals(FullSide.STATS, FullSide.FANTASY.next(true, off))
        // Nothing but stats to show: the top bar's Show isn't there, and Right stops before it.
        val n = FullFocus.Action.count(FullSide.views(false, off).size)
        var s = FullFocus.S(FullFocus.Zone.TOP); repeat(9) { s = FullFocus.press(s, FullFocus.Key.RIGHT, 0, 0, n).first }
        assertEquals(FullFocus.Action.GAMES, FullFocus.Action.entries[s.action])
        assertEquals(FullFocus.Action.entries.size, FullFocus.Action.count(FullSide.views(false, on).size))
    }
}
