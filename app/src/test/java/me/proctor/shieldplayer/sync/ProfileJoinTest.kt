package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/**
 * 1.38: a TV joining a hub picks an existing household profile and never creates one silently (on 12/13 a joining
 * TV pushed its local "Me" into the household).
 */
class ProfileJoinTest {
    private class Clock(var t: Long = 1_800_000_000_000L) { fun now() = t }
    private val lan = InetAddress.getByName("192.168.1.20")
    private fun direct(h: HubCore) = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, lan) }
    private fun hubProfiles(h: HubCore) = ProfileMerge.profilesIn(h.allRecords()).map { it.name }.toSet()

    private fun household(c: Clock): HubCore {
        val h = HubCore("hubA", "Hub", ByteArray(32) { it.toByte() }, c::now)
        val d1 = RecordStore("dev1", c::now)
        Profiles(d1).add("Pat"); Profiles(d1).add("Robin")
        SyncClient(d1, direct(h), null, c::now).apply { pair(h.currentCode(), "Living room"); assertNull(join { null }) }
        return h
    }

    @Test fun anEmptyLocalProfileIsDroppedNotPushed() {
        val c = Clock(); val h = household(c)
        val d2 = RecordStore("dev2", c::now)
        val me = Profiles(d2).add("Me")                      // the profile a fresh TV makes at its first sign-in
        val s2 = SyncClient(d2, direct(h), null, c::now).apply { pair(h.currentCode(), "Bedroom") }
        assertNull(s2.join { null })
        s2.sync()
        assertEquals(setOf("Pat", "Robin"), hubProfiles(h))
        assertNull(d2.get("profile/${me.id}"))                  // gone with no tombstone: it never reached the hub
        assertNull(h.allRecords().firstOrNull { it.key == "profile/${me.id}" })
        assertEquals(setOf("Pat", "Robin"), Profiles(d2).list().map { it.name }.toSet())
    }

    @Test fun anEmptyProfileTheHubAlreadyKnewGetsATombstone() {
        val c = Clock(); val h = household(c)
        // It reached this hub once (another TV made it, then deleted it); this TV still has it live.
        val d1 = RecordStore("dev1b", c::now)
        val s1 = SyncClient(d1, direct(h), null, c::now).apply { pair(h.currentCode(), "Spare"); assertNull(join { null }) }
        Profiles(d1).add("Old", "0ldf0e1d"); s1.sync()
        c.t += 1000; Profiles(d1).delete("0ldf0e1d"); s1.sync()
        val d2 = RecordStore("dev2", c::now)
        val old = Profiles(d2).add("Old again", "0ldf0e1d")
        val s2 = SyncClient(d2, direct(h), null, c::now).apply { pair(h.currentCode(), "Bedroom") }
        assertNull(s2.join { null })
        assertTrue(d2.get("profile/${old.id}")?.deleted != false)
    }

    @Test fun decideLaterKeepsTheQuestionAndReopenBringsItBack() {
        val q = JoinQuestion()
        val ask = SyncManager.PairResult.Ask(ProfileMerge.Plan(emptyMap(), emptyList(), mapOf("a" to listOf("b"))), mapOf("a" to "Guest", "b" to "Pat"))
        q.asked(ask)
        assertEquals(ask, q.showing)
        q.decideLater()
        assertNull(q.showing)                                   // the prompt closes
        assertTrue(q.waiting)                                   // Settings says "Pick a profile to finish joining"
        q.reopen(ask)
        assertEquals(ask, q.showing)
        q.answered()
        assertNull(q.showing); assertTrue(!q.waiting)
    }

    @Test fun anUnmatchedProfileWithDataIsAskedAndOffersEveryHouseholdProfile() {
        val c = Clock(); val h = household(c)
        val d2 = RecordStore("dev2", c::now)
        val g = Profiles(d2).add("Guest")
        d2.put("p/${g.id}/movies/m.tmdb.5", "{\"title\":\"Five\"}")
        val s2 = SyncClient(d2, direct(h), null, c::now).apply { pair(h.currentCode(), "Bedroom") }
        val plan = s2.join { null }!!
        assertEquals(2, plan.ambiguous[g.id]!!.size)          // every household profile is a choice
        assertTrue(plan.fresh.isEmpty())
        assertEquals(setOf("Pat", "Robin"), hubProfiles(h))   // nothing created while asking
        val pat = ProfileMerge.profilesIn(h.allRecords()).first { it.name == "Pat" }.id
        assertNull(s2.join { mapOf(g.id to pat) })
        assertEquals(setOf("Pat", "Robin"), hubProfiles(h))
        assertNotNull(h.allRecords().firstOrNull { it.key == "p/$pat/movies/m.tmdb.5" && !it.deleted })
    }

    @Test fun anUnansweredQuestionDefaultsToNothingNew() {
        val c = Clock(); val h = household(c)
        val d2 = RecordStore("dev2", c::now)
        val g = Profiles(d2).add("Guest")
        d2.put("p/${g.id}/fav/c.x.", "{\"name\":\"X\"}")
        val s2 = SyncClient(d2, direct(h), null, c::now).apply { pair(h.currentCode(), "Bedroom") }
        assertNotNull(s2.join { emptyMap() })                 // a decider that answers nothing keeps it asking
        // (SyncManager also holds its sync loop while a join waits on its question: the join_pending flag.)
        assertEquals(setOf("Pat", "Robin"), hubProfiles(h))
        assertNotNull(d2.get("p/${g.id}/fav/c.x.")?.value)    // nor was anything lost
    }

    @Test fun newIsOnlyAnExplicitChoice() {
        val c = Clock(); val h = household(c)
        val d2 = RecordStore("dev2", c::now)
        val g = Profiles(d2).add("Guest")
        d2.put("p/${g.id}/fav/c.x.", "{\"name\":\"X\"}")
        val s2 = SyncClient(d2, direct(h), null, c::now).apply { pair(h.currentCode(), "Bedroom") }
        assertNull(s2.join { mapOf(g.id to "new") })
        assertEquals(setOf("Pat", "Robin", "Guest"), hubProfiles(h))
    }

    @Test fun theFirstTvOnAnEmptyHubStillSeedsIt() {
        val c = Clock()
        val h = HubCore("hubA", "Hub", ByteArray(32) { it.toByte() }, c::now)
        val d1 = RecordStore("dev1", c::now)
        Profiles(d1).add("Me")
        SyncClient(d1, direct(h), null, c::now).apply { pair(h.currentCode(), "Living room"); assertNull(join { null }) }
        assertEquals(setOf("Me"), hubProfiles(h))
    }
}
