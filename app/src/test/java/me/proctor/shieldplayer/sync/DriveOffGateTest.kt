package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.security.SecureRandom

/**
 * 1.51, the gate for everything about Google Drive: with Drive off, a TV sends its hub what 1.50.0 sent, byte for byte. The
 * requests in sync-1.50.txt were recorded with 1.50.0's own code (one clock, one row of nonces), before the first line of
 * the hooks was written: each request's method, address, time, nonce, signature (which covers the body), size and hash, and
 * what the TV's store held afterwards.
 *
 * Never record it again to make this pass. (It was made with CATSEYE_RECORD_150=1.)
 *
 * One thing is different on purpose: a join that renames somebody. 1.50.0 left a delete mark under every old key and sent it, and such marks took the person off every TV once
 * this one went back to its first hub ([me.proctor.shieldplayer.cloud.ThereAndBackTest]). They aren't there any more. So in those two scenarios, from the renaming on, each request
 * (and the store) is held against the record with those marks put back where 1.50.0 had them ([Rig.as150], [Rig.held150]): marks, and nothing else, are the difference, to the byte.
 */
class DriveOffGateTest {
    /** How the TV is put together: as 1.50 did, or as the app does now with Drive off. */
    interface Build { fun store(clock: () -> Long): RecordStore; fun client(s: RecordStore, t: HubTransport, c: DeviceCreds?, clock: () -> Long): SyncClient }
    object Plain : Build {
        override fun store(clock: () -> Long) = RecordStore(TV, clock)
        override fun client(s: RecordStore, t: HubTransport, c: DeviceCreds?, clock: () -> Long) = SyncClient(s, t, c, clock)
    }

    /** 1.51, as SyncManager puts them together while Drive is off: one clock that nobody teaches, and nobody to tell. */
    object Now : Build {
        private var c = me.proctor.shieldplayer.cloud.TrustedClock({ 0 }, { 0 })
        override fun store(clock: () -> Long): RecordStore { c = me.proctor.shieldplayer.cloud.TrustedClock(clock, { clock() / 2 }); return RecordStore(TV, c::now) }
        override fun client(s: RecordStore, t: HubTransport, c: DeviceCreds?, clock: () -> Long) = SyncClient(s, t, c, this.c::now)
    }
    /** Drive was on, with a clock put right by an hour, and turned off again: as if it never had been. */
    object WasOn : Build {
        private var c = me.proctor.shieldplayer.cloud.TrustedClock({ 0 }, { 0 }); private var last: me.proctor.shieldplayer.cloud.CloudSync? = null
        override fun store(clock: () -> Long): RecordStore {
            val k = me.proctor.shieldplayer.cloud.TrustedClock(clock, { clock() / 2 }); c = k; val s = RecordStore(TV, k::now); lateinit var learn: (Long, Long) -> Unit
            val memory = object : me.proctor.shieldplayer.cloud.CloudSync.Kept { override fun load(index: me.proctor.shieldplayer.cloud.CloudIndex) {}; override fun save(index: me.proctor.shieldplayer.cloud.CloudIndex) {}; override fun book(): String? = null; override fun book(json: String) {} }
            val folder = me.proctor.shieldplayer.cloud.FakeFolder({ clock() }); val drive = me.proctor.shieldplayer.cloud.FakeDrive(folder)
            val x = me.proctor.shieldplayer.cloud.CloudSync(s, k, me.proctor.shieldplayer.cloud.CloudPace({ 0 }), memory, "t", object : me.proctor.shieldplayer.cloud.CloudSync.Host { override val hubId: String? = "hubGATE"; override fun wakeSync() {}; override fun listsChanged() {}; override fun keepStore() {}; override fun log(what: String) {} }) { f -> learn = f; drive.onTime = { f(it + 3_600_000, 0) }; drive }
            s.onChanged = x::changed; check(x.turnOn(null) == me.proctor.shieldplayer.cloud.CloudSync.On.ON); check(k.now() - clock() > 3_000_000) { "the clock was put right while it was on" }; check(folder.writes > 0)
            x.turnOff(); s.onChanged = null; learn(clock() + 7_200_000, 0); x.hub.synced(clock() + 7_200_000, 0, emptyList(), emptyList(), false) // answers that were still on their way
            last = x; return s
        }
        override fun client(s: RecordStore, t: HubTransport, c: DeviceCreds?, clock: () -> Long) = SyncClient(s, t, c, this.c::now).also { it.cloud = last!!.hub } // a client made just before it was turned off
    }

    /** Somebody signed in, was asked who is who, and pressed Cancel: Google had already said what time it is. */
    object Asked : Build {
        private var c = me.proctor.shieldplayer.cloud.TrustedClock({ 0 }, { 0 })
        override fun store(clock: () -> Long): RecordStore {
            val k = me.proctor.shieldplayer.cloud.TrustedClock(clock, { clock() / 2 }); c = k; val s = RecordStore(TV, k::now)
            val memory = object : me.proctor.shieldplayer.cloud.CloudSync.Kept { override fun load(index: me.proctor.shieldplayer.cloud.CloudIndex) {}; override fun save(index: me.proctor.shieldplayer.cloud.CloudIndex) {}; override fun book(): String? = null; override fun book(json: String) {} }
            val folder = me.proctor.shieldplayer.cloud.FakeFolder({ clock() }); folder.stray(me.proctor.shieldplayer.cloud.CloudFiles.HOME, me.proctor.shieldplayer.cloud.CloudFiles.home(me.proctor.shieldplayer.cloud.CloudFiles.Home("9".repeat(16), true, 1, null)))
            val x = me.proctor.shieldplayer.cloud.CloudSync(s, k, me.proctor.shieldplayer.cloud.CloudPace({ 0 }), memory, "t", object : me.proctor.shieldplayer.cloud.CloudSync.Host { override val hubId: String? = "hubGATE"; override fun wakeSync() {}; override fun listsChanged() {}; override fun keepStore() {}; override fun log(what: String) {} }) { f -> me.proctor.shieldplayer.cloud.FakeDrive(folder).also { it.onTime = { t -> f(t + 3_600_000, 0) } } }
            s.onChanged = x::changed; check(x.turnOn(null) == me.proctor.shieldplayer.cloud.CloudSync.On.ASK_WHO); check(k.now() - clock() > 3_000_000); s.onChanged = null; x.close() // SyncManager.detachCloud
            return s
        }
        override fun client(s: RecordStore, t: HubTransport, c: DeviceCreds?, clock: () -> Long) = SyncClient(s, t, c, this.c::now)
    }

    private class Row : SecureRandom() { private var n = 0L; override fun nextBytes(b: ByteArray) { n++; for (i in b.indices) b[i] = (n shr (8 * (b.size - 1 - i)).coerceAtMost(63)).toByte() } }

    private class Rig(val build: Build, val off: Long = 0) {
        var t = 1_800_000_000_000L
        val out = ArrayList<String>()
        val hub = HubCore("hubGATE", "Hub", ByteArray(32) { 9 }, { t })
        private val contact = HubContact({ "192.168.1.9" }, { t })
        private val nonces = Row()
        val creds = DeviceCreds(TV, "5e".repeat(32), "hubGATE", hub.signPub, hub.boxPub)
        val store = build.store { t + off }
        init { check(hub.importFrom(Json.obj("hub_id" to "before", "records" to emptyList<Any>()), mapOf("devices" to listOf(mapOf("id" to TV, "key" to Hsc1.sha256Hex(creds.secret), "role" to "device"))))) }

        /** What this version really sent, in bytes. */
        val sizes = ArrayList<Int>()
        /** The marks 1.50.0's renaming left, by key; and what waited, and what was here, just before it, in order. */
        var marks: Map<String, Record> = emptyMap(); private set
        private var waited = emptyList<String>(); private var here = emptyList<String>()
        private fun renaming(moved: Map<String, String>) {
            val real = moved.filter { (a, b) -> a != b }.keys; if (real.isEmpty()) return
            check(marks.isEmpty()) { "one renaming in a scenario" }
            val all = store.all(); waited = store.dirtyRecords().map { it.key }; here = all.map { it.key }
            marks = all.filter { r -> !r.deleted && real.any { r.key == "profile/$it" || r.key.startsWith("p/$it/") } }.associate { it.key to Record(it.key, null, maxOf(t + off, it.ts + 1), TV) }
        }
        /** The keys of [order] first, each a mark or what's in [now], then the rest of [now]. */
        private fun withMarks(order: List<String>, now: List<Record>): String {
            val left = LinkedHashMap<String, Record>(); now.forEach { check(it.key !in marks) { "${it.key} has no business here" }; left[it.key] = it }
            return (order.mapNotNull { marks[it] ?: left.remove(it) } + left.values).joinToString(",", "[", "]") { Json.recordToJson(it) }
        }
        /** A sync as 1.50.0 sent it. The hub counts each mark too, so later ones start that much further on. */
        private fun as150(b: String): String {
            if (marks.isEmpty()) return b
            val m = Json.parseObj(b)!!; check(m.keys == setOf("now", "cursor", "changes")) { "${m.keys}" }; val cursor = Json.l(m, "cursor")!!; val changes = Json.recordsFrom(m["changes"])
            return Json.obj("now" to Json.l(m, "now")!!, "cursor" to if (cursor == 0L) 0L else cursor + marks.size, "changes" to Json.Raw(if (cursor == 0L) withMarks(waited, changes) else changes.joinToString(",", "[", "]") { Json.recordToJson(it) }))
        }
        private fun held150(): String = if (marks.isEmpty()) store.toJson() else Json.obj("device" to TV, "cursors" to mapOf("hubGATE" to store.cursorFor("hubGATE") + marks.size), "dirty" to store.dirtyRecords().map { it.key }, "records" to Json.Raw(withMarks(here, store.all())))

        /** A new client for each sync, as SyncManager makes them. */
        fun client(): SyncClient = build.client(store, { m, p, b, h ->
            val ts = h["X-CE-Ts"]; val nonce = h["X-CE-Nonce"]; val b150 = if (p == "/v1/sync") as150(b) else b; val bytes = b150.toByteArray(Charsets.UTF_8); sizes += b.toByteArray(Charsets.UTF_8).size
            val sig = if (b150 == b) h["X-CE-Sig"] else HubSig.requestSig(creds.key, m, p, ts!!, nonce!!, bytes)
            out += "$m $p $ts $nonce $sig ${bytes.size} ${Hsc1.sha256Hex(b150).take(16)}"
            t += 40
            hub.handle(m, p, h.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9"))
        }, creds, { t + off }).apply {
            SyncClient::class.java.getDeclaredField("random").apply { isAccessible = true }.set(this, nonces)
            onRename = { moved, _ -> renaming(moved) }
            contact = object : SyncClient.Contact {
                override fun needsProof() = this@Rig.contact.needsProof("hub"); override fun proved() = this@Rig.contact.proved("hub"); override fun lost() = this@Rig.contact.lost("hub"); override fun refused(code: String?) = true
            }
        }
        fun sync() { client().sync(); held() }
        fun held() { out += "store ${Hsc1.sha256Hex(held150()).take(16)} waiting ${store.dirtyCount()}" }
        fun given(o: RecordStore) { check(hub.importFrom(Json.obj("hub_id" to "before", "records" to Json.Raw(o.all().joinToString(",", "[", "]") { Json.recordToJson(it) })), emptyMap<String, Any>())) }
        /** Another TV of the household writes to the hub. */
        fun elsewhere(k: String, v: String?) { val o = RecordStore("othertv", { t }); o.put(k, v); given(o) }
    }

    private fun lists(s: RecordStore, who: String = SAM) {
        s.put("profile/$who", Json.obj("name" to "Sam", "pin" to "HASH", "order" to 1L, "color" to null, "avatar" to "fox"))
        for (i in 1..12) s.put("p/$who/fav/e:ch$i", Json.obj("name" to "Channel $i \u00e9", "epg" to "ch$i"))
        for (i in 1..20) s.put("p/$who/resume/m:t$i", Json.obj("kind" to "m", "pos" to i * 60_000L, "dur" to 7_200_000L, "label" to null))
        for (i in 1..15) { s.put("p/$who/watched/s:t$i", Json.obj("codes" to (1..i).map { "s01e%02d".format(it) })); s.put("p/$who/seen/s:t$i", Json.obj("codes" to (1..20).map { "s01e%02d".format(it) })) }
        s.put("cfg/teams", "{\"teams\":[\"den\"]}"); s.delete("p/$who/fav/e:ch3")
    }

    private fun scenarios(b: Build): Map<String, List<String>> = linkedMapOf(
        "start" to Rig(b).apply {
            lists(store); val kept = store.toJson(); store.load(kept)
            client().apply { prove() }; sync(); t += 60_000; store.load(store.toJson()); client().prove(); sync()
        }.out,
        "one change" to Rig(b).apply { lists(store); sync(); t += 60_000; store.put("p/$SAM/watched/s:t1", "{\"codes\":[\"s01e01\",\"s01e02\"]}"); sync(); t += 60_000; store.put("p/$SAM/fav/e:new", "{}"); sync(); store.delete("p/$SAM/fav/e:new"); sync() }.out,
        "a color for somebody with a PIN" to Rig(b).apply { lists(store); sync(); t += 60_000; Profiles(store).setColor(SAM, 0xFF3AAE7A); Profiles(store).setAvatar(SAM, "owl"); Profiles(store).rename(SAM, "Samuel"); sync() }.out,
        "300 changes" to Rig(b).apply { lists(store); sync(); t += 60_000; for (i in 1..300) { t += 7; store.put(if (i % 3 == 0) "p/$SAM/watched/s:u$i" else "p/$SAM/movies/m:t$i", if (i % 3 == 0) Json.obj("codes" to (1..i % 20).map { "s01e%02d".format(it) }) else Json.obj("title" to "Movie $i", "year" to 2020L)) }; sync(); sync() }.out,
        "3,000 waiting" to Rig(b).apply { for (i in 1..3_000) store.put("p/$SAM/movies/m:t$i", Json.obj("title" to "Movie $i", "note" to "x".repeat(150))); sync(); sync() }.out,
        "a join with a rename" to Rig(b).apply {
            val other = RecordStore("othertv", { t - 86_400_000 }); lists(other, HOME); given(other); lists(store); store.put("profile/0000000000me", Json.obj("name" to "Me", "pin" to "")); t += 60_000
            out += "asked ${client().join { null }}"; held(); sync(); sync()
            assertEquals("everything of Sam's, and Sam", 1 + 11 + 20 + 15 + 15, marks.size); assertEquals("17,474 with 1.50.0: less by the marks", 12_221, sizes[2])
        }.out,
        "a join with a question" to Rig(b).apply {
            val other = RecordStore("othertv", { t - 86_400_000 }); lists(other, HOME); given(other); store.put("profile/$SAM", Json.obj("name" to "Guest", "pin" to "")); store.put("p/$SAM/fav/n:x", "{}"); t += 60_000
            out += "asked ${client().join { null }}"; held(); out += "asked ${client().join { mapOf(SAM to HOME) }}"; held(); sync(); assertEquals(setOf("profile/$SAM", "p/$SAM/fav/n:x"), marks.keys)
        }.out,
    ) + listOf(3_600_000L, -3_600_000L, 90_000L).associate { off -> "bad_time, off by $off" to Rig(b, off).apply {
        lists(store); val c = client(); c.sync(); held(); store.put("p/$SAM/fav/e:two", "{}"); c.sync(); held(); t += 60_000; store.put("p/$SAM/fav/e:three", "{}"); sync(); sync() }.out } + mapOf(
        "a quiet week" to Rig(b).apply {
            lists(store); sync()
            for (i in 1..7 * 96) { t += 15 * 60_000; if (i % 200 == 0) elsewhere("p/$SAM/fav/e:far$i", "{}"); if (i % 96 == 0) store.gc(); if (i % 31 == 0) store.load(store.toJson()); client().sync() }
            held()
        }.out)

    private val file = listOf(File("src/test/resources/sync-1.50.txt"), File("app/src/test/resources/sync-1.50.txt")).let { l -> l.firstOrNull { it.parentFile.isDirectory } ?: l[0] }
    private fun text(b: Build) = scenarios(b).entries.joinToString("\n") { (k, v) -> "== $k\n" + v.joinToString("\n") } + "\n"

    /** [was] and [now] by scenario, so a failure names the first request that's different. */
    private fun same(what: String, was: String, now: String) {
        val a = was.lines(); val b = now.lines(); val i = a.indices.firstOrNull { a[it] != b.getOrNull(it) } ?: if (b.size > a.size) a.size else -1
        if (i >= 0) { val s = a.take(i + 1).lastOrNull { it.startsWith("== ") }; assertEquals("$what, in \"$s\", line ${i + 1}", a.getOrNull(i), b.getOrNull(i)) }
        assertEquals(was, now)
    }

    @Test fun theSameBytesAs150() {
        val now = text(Plain)
        if (System.getenv("CATSEYE_RECORD_150") == "1") { file.writeText(now); return }
        val was = file.readText(); val n = was.lines().count { it.startsWith("POST") || it.startsWith("GET") }
        println("the gate: $n requests recorded with 1.50.0"); assertTrue("$n", n > 700)
        same("plain", was, now)
        same("as the app is now, Drive off", was, text(Now))
        same("Drive turned on, used and off again", was, text(WasOn))
        same("Drive asked who is who, and cancelled", was, text(Asked))
    }

    companion object { const val TV = "ga7e0000ga7e0000"; const val SAM = "5a5a5a5a5a5a"; const val HOME = "0000000000aa" }
}
