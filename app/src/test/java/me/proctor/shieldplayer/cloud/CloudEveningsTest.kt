package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random

/**
 * Evenings at home: changes 1 to 120 s apart in different rooms, clocks up to 120 s off, two people (one with a PIN), a TV
 * away, one that joins the hub on the way, the app closed and opened, and one long list. What everybody ends up with is
 * held against what was really done last, item by item and episode by episode.
 */
class CloudEveningsTest {
    /** From the fifteenth change on. FULL: nobody can save. ENDED: one home TV's sign-in is over. OFF: turned off there, one time in two without Google hearing of it. FAILS: any fault at any call, one call in ten. */
    private enum class Trouble { NONE, FULL, ENDED, OFF, FAILS }
    private class Act(val t: Long, val tv: String, val on: Any?)
    private class End(val items: List<String>, val episodes: List<String>, val apart: Boolean, val pin: Boolean, val quiet: Boolean, val long: Boolean, val acts: Int, val close: Int)

    /** [close]: this near each other in two rooms, either may be last: the hub itself lets a clock be 2 s off, both ways. */
    private val close = 5_000L

    private fun play(seed: Long, allOnGoogle: Boolean, longList: Boolean, trouble: Trouble = Trouble.NONE, hub: (() -> Long) -> HomeHub = { BuiltIn(it) }, steps: Int = 80): End {
        val R = Random(seed); val h = House(seed = seed, makeHub = hub); try { return evening(h, R, seed, allOnGoogle, longList, trouble, steps) } finally { h.tvs.forEach { it.sync.close() }; (h.hub as? AutoCloseable)?.close() }
    }
    private fun evening(h: House, R: Random, seed: Long, allOnGoogle: Boolean, longList: Boolean, trouble: Trouble, steps: Int): End {
        fun off() = R.nextInt(240_001) - 120_000L
        val H1 = h.tv("H1", skew = off()); val H2 = h.tv("H2", drive = allOnGoogle, skew = off()); val W = h.tv("W", skew = off())
        val J = h.tv("J", joined = false, skew = off()); val all = listOf(H1, H2, W, J); val mine = "0000000000aa" // J's own id for Sam
        H1.person(SAM, "Sam"); H1.person(RILEY, "Riley", pin = "REALHASH"); if (longList) H1.put("p/$SAM/watched/s:long", Json.obj("codes" to (1..1_430).map { "s01e%04d".format(it) })); listOf(H1, H2, W).forEach { it.hub() }
        listOf(H1, H2, W).filter { it.hasDrive }.forEach { it.connect(); it.check() }
        J.person(mine, "Sam"); J.book.people = People(mapOf(mine to SAM)); J.connect(); J.check(); repeat(2) { h.t += MINUTE; all.forEach { it.hub() }; all.forEach { it.check() } }
        val done = HashMap<String, ArrayList<Act>>(); var away = false; val joinAt = 30 + R.nextInt(30)
        fun near(x: Tv) = x.joined && !(away && x === W)
        fun who(x: Tv, p: String) = if (x === J && !x.joined && p == SAM) mine else p
        repeat(steps) { step ->
            h.t += 1_000 + (R.nextInt(120) * 1_000L) + if (R.nextInt(12) == 0) HOUR * R.nextInt(30) else 0
            if (step == 15 && trouble != Trouble.NONE) (if (seed % 2 == 0L) H1 else H2).let { z ->
                when (trouble) {
                    Trouble.FULL -> all.forEach { it.drive.fault = { w -> if (w in setOf("create", "update", "delete")) Fault.FULL else null } }
                    Trouble.FAILS -> all.forEach { it.drive.fault = { if (R.nextInt(10) == 0) Fault.entries[R.nextInt(Fault.entries.size)] else null } }
                    Trouble.ENDED -> z.drive.fault = { Fault.SIGNED_OUT }
                    else -> { if (seed % 4 < 2) z.drive.fault = { Fault.OFFLINE }; z.turnOff() }
                }
            }
            if (step == 15) away = true; if (step == 60) away = false
            val x = all[R.nextInt(4)]
            if (step == joinAt) { try { J.check() } catch (e: CloudError) { }; J.join(mapOf(mine to SAM)) }
            if (R.nextInt(15) == 0) x.restart()
            // Without Google a TV keeps today's rule: one whole list, the later one. So it looks before it changes a list, as the spec asks.
            val p = if (R.nextInt(3) == 0 && (x !== J || J.store.get("profile/$RILEY")?.deleted == false)) RILEY else SAM; val me = who(x, p)
            if (R.nextInt(2) == 0) {
                val show = if (longList && p == SAM && R.nextInt(4) == 0) "s:long" else "s:t${R.nextInt(2)}"; val e = if (show == "s:long") "s02e%04d".format(R.nextInt(30)) else "s01e%02d".format(R.nextInt(8))
                if (!x.hasDrive || all.any { !it.hasDrive }) all.filter(::near).let { n -> repeat(2) { n.forEach { it.hub() } } }
                val on = R.nextInt(10) < 6; if ((e in x.watched(show, me)) != on) { x.watch(e, on, show, me); done.getOrPut("e/$p/$show/$e") { ArrayList() } += Act(h.t, x.name, on) }
                if (all.any { !it.hasDrive }) all.filter(::near).let { n -> repeat(2) { n.forEach { it.hub() } } }
            } else { val k = if (R.nextBoolean()) "fav/n:${R.nextInt(6)}" else "resume/m:${R.nextInt(4)}"; val v = if (R.nextInt(10) < 6) "{\"v\":$step}" else null; x.put("p/$me/$k", v); done.getOrPut("i/$p/$k") { ArrayList() } += Act(h.t, x.name, v) }
            if (near(x) && R.nextInt(10) < 9) x.hub()
            for (o in all) { if (near(o) && R.nextInt(2) == 0) o.hub(); if (R.nextInt(10) < 3) try { o.check(R.nextBoolean()) } catch (e: CloudError) { } }
        }
        if (trouble == Trouble.FAILS) all.forEach { it.drive.fault = { null } }
        fun look(o: Tv) { try { o.check() } catch (e: CloudError) { } }
        repeat(12) { h.t += 10 * MINUTE; all.forEach { it.hub() }; all.forEach(::look) }
        val w = h.folder.writes; repeat(4) { h.t += MINUTE; all.forEach { look(it); it.hub() } }
        fun last(a: List<Act>): Set<Any?> { val z = a.last(); return a.filter { it === z || (z.t - it.t <= close && it.tv != z.tv) }.map { it.on }.toSet() }
        val items = ArrayList<String>(); val episodes = ArrayList<String>()
        for ((k, a) in done) { val (kind, p, x, y) = k.split('/', limit = 4)
            for (tv in all) if (kind == "i") { if (tv.store.get("p/$p/$x/$y")?.value !in last(a)) items += "$k on ${tv.name}" }
                else if (x == "s:long") { if (tv.hasDrive && !(trouble == Trouble.ENDED && tv.drive.fault("list") != null) && trouble != Trouble.FULL && tv.index.marks("p/$p/watched/$x")[y]?.on !in last(a)) episodes += "$k on ${tv.name}" }
                else if ((y in tv.watched(x, p)) !in last(a)) episodes += "$k on ${tv.name}" }
        val short = all.map { tv -> listOf(SAM, RILEY).map { p -> listOf("s:t0", "s:t1").map { tv.watched(it, p) } } to tv.live("fav", "resume") }
        return End(items, episodes, short.toSet().size != 1, all.all { Json.s(it.store.value("profile/$RILEY"), "pin") == "REALHASH" }, h.folder.writes == w,
            all.none { (it.store.get("p/$SAM/watched/s:long")?.value?.length ?: 0) > 16_384 }, done.size, done.values.count { last(it).size > 1 })
    }

    private fun many(what: String, seeds: Iterable<Int>, allOnGoogle: Boolean, trouble: Trouble = Trouble.NONE, longEvery: Int = 10, hub: (() -> Long) -> HomeHub = { BuiltIn(it) }) {
        val r = seeds.associateWith { play(it.toLong(), allOnGoogle, it % longEvery == 0, trouble, hub) }
        println("$what: ${r.size} evenings, ${r.values.sumOf { it.acts }} items and episodes changed (${r.values.sumOf { it.close }} by two TVs within 5 s, where either counts); wrong at the end: items in ${r.values.count { it.items.isNotEmpty() }} runs of, episodes in ${r.values.count { it.episodes.isNotEmpty() }} runs of; ${r.values.count { it.apart }} disagree, ${r.values.count { !it.pin }} lost the PIN, ${r.values.count { !it.quiet }} still sending at rest, ${r.values.count { !it.long }} lists too long for the hub")
        fun bad(f: (End) -> Boolean) = r.filterValues(f).entries.take(4).map { "${it.key}: ${(it.value.items + it.value.episodes).take(3)}" }
        assertEquals("items", emptyList<String>(), bad { it.items.isNotEmpty() }); assertEquals("episodes", emptyList<String>(), bad { it.episodes.isNotEmpty() }); assertEquals("apart", emptyList<String>(), bad { it.apart })
        assertEquals("PIN", emptyList<String>(), bad { !it.pin }); assertEquals("rest", emptyList<String>(), bad { !it.quiet }); assertEquals("too long", emptyList<String>(), bad { !it.long })
    }

    // CATSEYE_EVENINGS="5000 2000" plays 2,000 others from 5,000 on.
    private val more = System.getenv("CATSEYE_EVENINGS")?.split(' ')?.map { it.toInt() }
    private fun seeds(from: Int) = more?.let { (a, n) -> (a + from) until (a + from + n) } ?: (from until from + 300)
    /** Evenings that once went wrong, found by playing thousands. */
    @Test fun theOnesThatWentWrong() { many("once wrong, all on Google", listOf(12, 13, 59, 84, 154, 162, 222, 50_100, 200_175, 502_224), true); many("once wrong, one without", listOf(1_007, 1_058, 1_064, 1_105, 1_118, 1_148, 21_815, 91_930, 502_224, 801_077, 801_171, 1_191, 1_044), false) }
    /** The hub that's installed in homes, on fewer evenings: each has a Python of its own. */
    @Test fun withTheInstalledHub() {
        org.junit.Assume.assumeTrue("no Python with cryptography here", PythonHub.python != null); val py = { now: () -> Long -> PythonHub(now) }
        many("the Python hub, all on Google", 20_001..20_025, true, hub = py); many("the Python hub, one without", 20_101..20_125, false, hub = py); many("the Python hub, Google failing", 20_201..20_215, true, Trouble.FAILS, hub = py)
    }
    @Test fun everyTvOnGoogle() = many("all on Google", seeds(1), true)
    @Test fun oneHomeTvWithoutGoogle() = many("one home TV without Google", seeds(1_001), false)
    @Test fun failingNowAndThen() = many("Google failing now and then", seeds(9_001), true, Trouble.FAILS)
    @Test fun storageFull() = many("storage full", seeds(3_001), true, Trouble.FULL)
    @Test fun oneSignInEnds() = many("one sign-in ends", seeds(5_001), true, Trouble.ENDED)
    @Test fun turnedOffOnOne() = many("turned off on one", seeds(7_001), true, Trouble.OFF)
}
