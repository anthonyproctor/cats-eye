package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.27: Continue Watching on the home screen's Play Next row. */
class WatchNextPlanTest {
    private val movies = mapOf(
        "m1" to Movie("m1", "Paper Harbor (2026)", "http://img/p1.jpg", null, "c1", 0, "mkv"),
        "m9" to Movie("m9", "Grown Up Only (2025)", "http://img/p9.jpg", null, "adult", 0, "mkv"),
    )
    private val shows = mapOf("s8" to Show("s8", "Selling Sunset (2019)", "http://img/cover.jpg", "http://img/wide.jpg", null, null, null, "c2", 0))
    private fun plan(points: List<ResumePoint>, max: Int = WatchNextPlan.MAX) =
        WatchNextPlan.plan(points, movies::get, shows::get, { it == "adult" }, "kelsey", max)

    @Test fun moviesAndShowsInOrderWithTheirArt() {
        val out = plan(listOf(
            ResumePoint.upNext("e6", "s8", "S10:E6", 3_000),
            ResumePoint('m', "m1", null, 600_000, 6_000_000, 2_000),
        ))
        assertEquals(listOf("s:s8", "m:m1"), out.map { it.key })
        val sh = out[0]
        assertEquals("Selling Sunset", sh.title); assertEquals(10, sh.season); assertEquals(6, sh.episode)
        assertTrue(sh.next); assertTrue(sh.wide); assertEquals("http://img/wide.jpg", sh.art)
        val mv = out[1]
        assertFalse(mv.next); assertFalse(mv.wide); assertEquals(600_000, mv.positionMs); assertEquals("Paper Harbor", mv.title)
    }

    @Test fun adultTitlesAndUnknownOnesNeverShow() {
        val out = plan(listOf(ResumePoint('m', "m9", null, 600_000, 6_000_000, 2_000), ResumePoint('m', "gone", null, 600_000, 6_000_000, 1_000)))
        assertTrue(out.isEmpty())
    }

    @Test fun capped() {
        val pts = (1..20).map { ResumePoint('m', "m1", null, 600_000L + it, 6_000_000, it.toLong()) }
        assertEquals(3, plan(pts, max = 3).size)
    }

    @Test fun linksRoundTripAndForeignOnesAreRefused() {
        val t = WatchNextPlan.parse(WatchNextPlan.uri('s', "s 8&x", "e6", "kelsey"))!!
        assertEquals('s', t.kind); assertEquals("s 8&x", t.id); assertEquals("e6", t.episodeId); assertEquals("kelsey", t.profileId)
        assertEquals('m', WatchNextPlan.parse(WatchNextPlan.uri('m', "m1", null, "p"))!!.kind)
        assertNull(WatchNextPlan.parse("https://evil.example/play?k=m&id=1"))
        assertNull(WatchNextPlan.parse("catseye://play?k=x&id=1"))
        assertNull(WatchNextPlan.parse("catseye://play?k=m"))
        assertNull(WatchNextPlan.parse("catseye://play?k=m&id=" + "a".repeat(80)))
        assertNull(WatchNextPlan.parse(null))
    }

    @Test fun diffWritesOnlyWhatChangedAndRespectsRemovals() {
        val want = plan(listOf(ResumePoint.upNext("e6", "s8", "S10:E6", 3_000), ResumePoint('m', "m1", null, 600_000, 6_000_000, 2_000)))
        // s8 already there and visible: updated. m1 was removed by the viewer at 2_000 and not watched since: left alone.
        // An old movie no longer in Continue Watching: deleted.
        val d = WatchNextPlan.diff(want, mapOf("s:s8" to Triple(11L, 1_000L, true), "m:m1" to Triple(12L, 2_000L, false), "m:old" to Triple(13L, 500L, true)))
        assertEquals(listOf(11L), d.update.map { it.first })
        assertTrue(d.insert.isEmpty())
        assertEquals(listOf(13L), d.delete)
        // Watched again after the removal: the old row goes and a fresh one is added.
        val again = WatchNextPlan.diff(want, mapOf("m:m1" to Triple(12L, 1_000L, false)))
        assertEquals(listOf(12L), again.delete)
        assertEquals(setOf("m:m1", "s:s8"), again.insert.map { it.key }.toSet())
    }
}
