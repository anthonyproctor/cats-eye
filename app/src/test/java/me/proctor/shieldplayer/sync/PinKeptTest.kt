package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import me.proctor.shieldplayer.cloud.BuiltIn
import me.proctor.shieldplayer.cloud.HomeHub
import me.proctor.shieldplayer.cloud.PythonHub

/** 1.51 ([Pins]): a PIN goes only when somebody takes it off. With Google Drive off, on both hubs, and beside TVs on 1.46 to 1.50. */
class PinKeptTest {
    private var t = 1_800_000_000_000L
    private val KID = "717171717171"

    /** What 1.46 to 1.50 write: the five parts they know, whatever else was there. */
    private class Old(private val s: RecordStore) {
        fun save(id: String, f: (Map<*, *>) -> Map<String, Any?>) { val m = s.value("profile/$id")!!; val n = m.mapKeys { it.key as String } + f(m); s.put("profile/$id", Json.obj(listOf("name", "pin", "order", "color", "avatar").map { it to n[it].let { v -> if (v is Number) v.toLong() else v } })) }
    }
    /** [old]: a store that behaves like 1.50's, which takes whatever comes. */
    private inner class Tv(val name: String, val hub: HomeHub, val old: Boolean = false, val off: Long = 0) {
        val store = RecordStore(name.padEnd(16, '0'), { t + off })
        private val wire = HubTransport { m, p, b, h -> hub.call(m, p, b, h) }
        private val creds = SyncClient(store, wire, null, { t + off }).also { it.pair(hub.code(), name) }.creds
        fun sync() {
            t += 1_000
            if (!old) { SyncClient(store, wire, creds, { t + off }).sync(); return }
            // An old app's store has no idea of any of this: what the hub says replaces what's here.
            val sent = store.dirtyRecords(); val m = SyncClient(store, wire, creds, { t + off }).signed("POST", "/v1/sync", { Json.obj("now" to t + off, "cursor" to 0, "changes" to Json.Raw(sent.joinToString(",", "[", "]") { Json.recordToJson(it) })) }).m
            val plain = RecordStore(store.deviceId, { t + off }); plain.load(Json.obj("records" to Json.Raw(Json.recordsFrom(m["changes"]).joinToString(",", "[", "]") { Json.recordToJson(it) }))); store.load(plain.toJson())
        }
        val people = Profiles(store); val before = Old(store)
        fun pin() = people.list().first { it.id == KID }.pin
        fun color() = people.list().first { it.id == KID }.color
    }

    private fun onBothHubs(f: (HomeHub) -> Unit) { f(BuiltIn({ t })); if (PythonHub.python != null) PythonHub({ t }).use(f) }
    private fun start(vararg tvs: Tv) { tvs[0].people.add("Riley", KID); repeat(2) { tvs.forEach { it.sync() } } }

    /** The fault itself: a TV that was off when the PIN was made changes the color. */
    @Test fun aColorChangeByATvThatDidntKnowThePinKeepsIt() = onBothHubs { hub ->
        for (old in listOf(false, true)) for (what in listOf("color", "name", "avatar")) {
            val a = Tv("a$old$what", hub); val b = Tv("b$old$what", hub, old); start(a, b); val name = "by an old TV $old, $what"
            t += 60_000; a.people.setPin(KID, "HASH"); a.sync()
            t += 60_000; val v = if (what == "color") 0xFF3AAE7AL else "x$old"; if (old) b.before.save(KID) { mapOf(what to v) } else when (what) { "color" -> b.people.setColor(KID, v as Long); "name" -> b.people.rename(KID, "x"); else -> b.people.setAvatar(KID, "x") }
            b.sync(); a.sync(); b.sync() // no more than that: a TV that knows puts it back at once
            assertEquals(name, listOf("HASH", "HASH"), listOf(a.pin(), b.pin())); if (what == "color") assertEquals("$name: and the change itself stays", listOf<Any?>(v, v), listOf(a.color(), b.color()))
            val at = a.store.get("profile/$KID"); repeat(3) { t += 60_000; a.sync(); b.sync() }; assertEquals("$name: at rest", at, a.store.get("profile/$KID")); assertEquals(0, a.store.dirtyCount() + b.store.dirtyCount())
            a.people.delete(KID); repeat(2) { a.sync(); b.sync() }
        }
    }

    @Test fun takingItOffTakesItOff_fromAnyTv() = onBothHubs { hub ->
        for (old in listOf(false, true)) {
            val a = Tv("c$old", hub); val b = Tv("d$old", hub, old); start(a, b); t += 60_000; a.people.setPin(KID, "HASH"); repeat(2) { a.sync(); b.sync() }; assertEquals("HASH", b.pin())
            t += 60_000; if (old) b.before.save(KID) { mapOf("pin" to "") } else b.people.setPin(KID, ""); repeat(2) { b.sync(); a.sync() }; assertEquals("taken off on the other TV, an old one: $old", listOf("", ""), listOf(a.pin(), b.pin()))
            // Made again, and changed.
            t += 60_000; if (old) b.before.save(KID) { mapOf("pin" to "TWO") } else b.people.setPin(KID, "TWO"); repeat(2) { b.sync(); a.sync() }; assertEquals(listOf("TWO", "TWO"), listOf(a.pin(), b.pin()))
            t += 60_000; a.people.setPin(KID, "THREE"); repeat(2) { a.sync(); b.sync() }; assertEquals(listOf("THREE", "THREE"), listOf(a.pin(), b.pin())); a.people.delete(KID); repeat(2) { a.sync(); b.sync() }
        }
    }

    /** What a TV that was off knew doesn't undo a later decision about the PIN either way. */
    @Test fun anOlderPinDoesntComeBack() = onBothHubs { hub ->
        for (then in listOf("TWO", "")) {
            val a = Tv("e$then", hub); val b = Tv("f$then", hub); start(a, b); t += 60_000; a.people.setPin(KID, "ONE"); repeat(2) { a.sync(); b.sync() }
            t += 60_000; a.people.setPin(KID, then); a.sync(); t += 60_000; b.people.setColor(KID, 0xFF000001); b.sync(); a.sync(); b.sync()
            assertEquals(listOf(then, then), listOf(a.pin(), b.pin())); assertEquals(0xFF000001, a.color()); a.people.delete(KID); repeat(2) { a.sync(); b.sync() }
        }
    }

    /** Clocks an hour off, either way: who took it off knew when it was made. */
    @Test fun wrongClocks() = onBothHubs { hub ->
        for (off in listOf(3_600_000L, -3_600_000L)) { val a = Tv("g$off", hub, off = off); val b = Tv("h$off", hub); start(a, b); t += 60_000; a.people.setPin(KID, "HASH"); repeat(2) { a.sync(); b.sync() }
            t += 60_000; b.people.setPin(KID, ""); repeat(2) { b.sync(); a.sync() }; assertEquals("$off", listOf("", ""), listOf(a.pin(), b.pin())); a.people.setPin(KID, "X"); repeat(2) { a.sync(); b.sync() }; assertEquals("$off", listOf("X", "X"), listOf(a.pin(), b.pin())); a.people.delete(KID); repeat(2) { a.sync(); b.sync() } }
    }

    /** `catseye profiles pin NAME off` keeps the rest of the record as it found it, "pinAt" too. */
    @Test fun theCommandLineTakesItOff() { val a = rec("HASH", 5, color = 1); assertNull(Pins.kept(a, rec("", 5, color = 1).copy(ts = 20))) }

    @Test fun theRule() {
        assertNull("nothing about a PIN", Pins.kept(rec("H", 5), rec("H", 5, color = 3))); assertNull(Pins.kept(rec("", null), rec("H", null))); assertNull("locked for Google Drive", Pins.kept(rec("set", null), rec("", null, color = 3)))
        assertNull("deleted", Pins.kept(rec("H", 5), Record("profile/x", null, 20, "o"))); assertEquals("an old app took it off, and now it says when", "", Json.s(Json.parseObj(Pins.kept(rec("H", 5), rec("", null))), "pin"))
        assertEquals("H", Json.s(Json.parseObj(Pins.kept(rec("H", 5), rec("", null, color = 3))), "pin")); assertEquals(3L, Json.l(Json.parseObj(Pins.kept(rec("H", 5), rec("", null, color = 3))), "color"))
        assertNull("a PIN from before 1.51 is as it was in 1.50: the later record wins", Pins.kept(rec("H", null), rec("", null, color = 3)))
        assertEquals("written exactly as the app writes a person", rec("H", 5, color = 3).value, Pins.kept(rec("H", 5), rec("", null, color = 3)))
        assertEquals("the same PIN, and an old app dropped when", rec("H", 5, color = 3).value, Pins.kept(rec("H", 5), rec("H", null, color = 3))); assertEquals(rec("", 5, color = 3).value, Pins.kept(rec("", 5), rec("", null, color = 3)))
    }
    private fun rec(pin: String, at: Long?, color: Long? = null) = RecordStore("x", { 10 }).let { s -> Profiles(s).save(Profile("x", "Riley", pin, 1, color, null, at)); s.get("profile/x")!! }

    // ---------------------------------------------------------------- a PIN somebody took off stays off (the independent review, 12/29/2026)

    private fun rounds(vararg x: Tv) = repeat(3) { x.forEach { it.sync() } }
    private val day = 86_400_000L

    /** [c] slept through it all. The hub only has the last record, so it sees "no PIN" and a new color in one step. */
    @Test fun aTvThatSleptThroughItDoesntBringItBack() = onBothHubs { hub ->
        for (way in listOf("all on 1.50, one updated since", "off on 1.51, a color on 1.50", "off on 1.51, a color on 1.51, a PIN from 1.50", "made on 1.51, off on 1.50, a color on 1.50")) {
            val n = way.hashCode().toString(16).take(6); val all = way.startsWith("all"); val a = Tv("p$n", hub, all); val b = Tv("q$n", hub, "a color on 1.51" !in way); val c = Tv("r$n", hub)
            a.people.add("Riley", KID); rounds(a, b, c); if (way.startsWith("made") || way.startsWith("off on 1.51, a color on 1.50")) a.people.setPin(KID, "H") else a.before.save(KID) { mapOf("pin" to "H") }; rounds(a, b, c); assertEquals("H", c.pin())
            t += day; if (all) a.before.save(KID) { mapOf("pin" to "") } else if (way.startsWith("made")) b.before.save(KID) { mapOf("pin" to "") } else a.people.setPin(KID, ""); rounds(a, b); t += day
            if (b.old) b.before.save(KID) { mapOf("color" to 5L) } else b.people.setColor(KID, 5); rounds(a, b); rounds(c, a, b)
            assertEquals(way, listOf("", "", ""), listOf(a, b, c).map { it.pin() }); assertEquals(listOf<Long?>(5, 5, 5), listOf(a, b, c).map { it.color() }); a.people.delete(KID); rounds(a, b, c)
        }
    }

    @Test fun anOldBackupDoesntBringItBack() {
        for (made in listOf(false, true)) { val s = RecordStore("x", { t }); val p = Profiles(s); s.put("profile/$KID", Json.obj("name" to "Riley", "pin" to "", "order" to 1L, "color" to null, "avatar" to null)); val o = Old(s)
            if (made) p.setPin(KID, "H") else o.save(KID) { mapOf("pin" to "H") }; val b = Backup.export(s); t += day; if (made) p.setPin(KID, "") else o.save(KID) { mapOf("pin" to "") }; t += 1_000; p.setColor(KID, 5); assertNull(Backup.importInto(s, Backup.read(b)) { null }); assertEquals("made on 1.51: $made", "", p.list()[0].pin) }
    }

    /** The PIN is from 1.50, so nothing says when it was made, and this TV's clock is behind the hub's. */
    @Test fun aSlowClockTakesItOffAndChangesIt() = onBothHubs { hub ->
        for (off in listOf(0L, -600_000L, -3_600_000L)) for (then in listOf("", "TWO")) for (made in listOf(false, true)) {
            val a = Tv("s$off$then$made", hub); val b = Tv("t$off$then$made", hub, off = off); a.people.add("Riley", KID); if (made) a.people.setPin(KID, "H") else a.before.save(KID) { mapOf("pin" to "H") }; rounds(a, b); t += 300_000
            b.people.setPin(KID, then); val at = Json.l(b.store.value("profile/$KID"), Pins.AT)!!; assertTrue("$at", at > a.store.get("profile/$KID")!!.ts); rounds(b, a); assertEquals("clock off by $off, made on 1.51: $made", listOf(then, then), listOf(a.pin(), b.pin())); a.people.delete(KID); rounds(a, b)
        }
    }

    /** OK on the picture that's there already isn't a change, so it says nothing about the PIN either. */
    @Test fun choosingWhatsThereAlreadyWritesNothing() = onBothHubs { hub ->
        val a = Tv("u", hub); val b = Tv("v", hub); a.people.add("Riley", KID); a.people.setAvatar(KID, "fox"); a.people.setColor(KID, 5); rounds(a, b); a.people.setPin(KID, "H"); a.sync(); t += 60_000
        val was = b.store.get("profile/$KID"); b.people.setAvatar(KID, "fox"); b.people.setColor(KID, 5); b.people.rename(KID, "Riley"); assertEquals(was, b.store.get("profile/$KID")); assertEquals(0, b.store.dirtyCount()); rounds(b, a); assertEquals(listOf("H", "H"), listOf(a.pin(), b.pin()))
    }

    /** Any mix of old and new, wrong clocks and naps: they always agree in the end, and soon. */
    @Test fun theyAlwaysAgree() {
        val r = java.util.Random(4); var most = 0
        for (i in 1..2_000) { val h = BuiltIn({ t }); val tv = listOf(Tv("a", h, r.nextBoolean(), (r.nextInt(3) - 1) * 600_000L), Tv("b", h, r.nextBoolean()), Tv("c", h)); tv[2].people.add("Riley", KID); rounds(*tv.toTypedArray())
            repeat(8) { t += r.nextInt(400_000); val x = tv[r.nextInt(3)]; when (r.nextInt(5)) { 0, 1 -> { val v = listOf("", "H1", "H2")[r.nextInt(3)]; if (x.old) x.before.save(KID) { mapOf("pin" to v) } else x.people.setPin(KID, v) }; 2 -> { val v = r.nextInt(3).toLong(); if (x.old) x.before.save(KID) { mapOf("color" to v) } else x.people.setColor(KID, v) }; else -> x.sync() } }
            var n = 0; do { tv.forEach { it.sync() }; n++ } while (n < 40 && !(tv.sumOf { it.store.dirtyCount() } == 0 && tv.map { it.store.get("profile/$KID") }.distinct().size == 1)); most = maxOf(most, n); assertTrue("run $i", n < 40) }
        println("2000 random mixes: all agree, after $most rounds at most")
    }

    /** Nobody's PIN record grew before somebody touched the PIN: an ordinary edit is written as 1.50 wrote it. */
    @Test fun anOrdinaryEditIsWrittenAsBefore() { val s = RecordStore("x", { 10 }); s.put("profile/x", Json.obj("name" to "Riley", "pin" to "H", "order" to 1L, "color" to null, "avatar" to null)); Profiles(s).setColor("x", 5); assertEquals("""{"name":"Riley","pin":"H","order":1,"color":5,"avatar":null}""", s.get("profile/x")!!.value) }
}
