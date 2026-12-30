package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.DeviceCreds
import me.proctor.shieldplayer.sync.Hsc1
import me.proctor.shieldplayer.sync.HubCore
import me.proctor.shieldplayer.sync.HubResponse
import me.proctor.shieldplayer.sync.HubTransport
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Record
import me.proctor.shieldplayer.sync.RecordStore
import me.proctor.shieldplayer.sync.SyncClient
import java.io.File
import java.net.InetAddress

const val MINUTE = 60_000L
const val HOUR = 60 * MINUTE
const val DAY = 24 * HOUR
const val SAM = "5a5a5a5a5a5a"
const val RILEY = "717171717171"

/** A hub in the made-up time: the one built into the app, or the one that's installed in homes. */
interface HomeHub {
    val id: String
    fun code(): String
    /** Takes in [records], and lets the TV [device] in with its key. */
    fun give(records: List<Record>, device: DeviceCreds?)
    /** What it forgets by itself, now. */
    fun gc()
    fun call(method: String, path: String, body: String, headers: Map<String, String>): HubResponse
}

class BuiltIn(now: () -> Long, override val id: String = "hubA") : HomeHub {
    val core = HubCore(id, "Hub", ByteArray(32) { it.toByte() }, now)
    override fun code() = core.currentCode()!!
    override fun gc() { core.gc() }
    override fun give(records: List<Record>, device: DeviceCreds?) { check(core.importFrom(given(records), mapOf("devices" to listOfNotNull(device?.let { mapOf("id" to it.deviceId, "key" to Hsc1.sha256Hex(it.secret), "role" to "device") })))) }
    override fun call(method: String, path: String, body: String, headers: Map<String, String>) = core.handle(method, path, headers.mapKeys { it.key.lowercase() }, body, InetAddress.getByName("192.168.1.20"))
}

/**
 * hub/catseye_hub.py itself, in a Python of its own, asked over its input and output so its time can be made up too. Everything
 * after the socket is the real thing: signatures, pairing, the merge, the database.
 */
class PythonHub(private val now: () -> Long, override val id: String = "hubA") : HomeHub, AutoCloseable {
    private val dir = java.nio.file.Files.createTempDirectory("hub").toFile()
    private val p = ProcessBuilder(python!!, "-u", "-c", """
import json, sys
sys.path.insert(0, sys.argv[1])
import catseye_hub as h
t = [int(sys.argv[4])]
hub = h.Hub(sys.argv[2] + "/hub.db", bytes(range(32)), clock=lambda: t[0], name="Hub")
hub.db.execute("PRAGMA synchronous=OFF")
hub.set_meta("hub_id", sys.argv[3])
hub = h.Hub(sys.argv[2] + "/hub.db", bytes(range(32)), clock=lambda: t[0], name="Hub")
for line in sys.stdin:
    q = json.loads(line); t[0] = q["t"]
    if q["m"] == "CODE":
        print(json.dumps({"s": 200, "b": hub.new_code(), "g": None})); continue
    if q["m"] == "GIVE":
        hub.import_from(json.loads(q["b"]), json.loads(q["p"])); print("{}"); continue
    if q["m"] == "GC":
        hub.gc(); print("{}"); continue
    st, obj, extra, data = hub.handle(q["m"], q["p"], q["h"], q["b"], "192.168.1.20")
    print(json.dumps({"s": st, "b": data.decode(), "g": extra.get("X-CE-Sig")}))
""", script.parentFile.absolutePath, dir.path, id, now().toString()).redirectError(File(dir, "err")).start()
    private val to = p.outputStream.bufferedWriter(); private val from = p.inputStream.bufferedReader()
    @Synchronized private fun ask(m: String, path: String, b: String, h: Map<String, String>): Map<*, *> {
        to.write(Json.obj("t" to now(), "m" to m, "p" to path, "b" to b, "h" to h) + "\n"); to.flush()
        return Json.parseObj(from.readLine() ?: error("the hub stopped: " + File(dir, "err").readText().takeLast(2_000)))!!
    }
    override fun give(records: List<Record>, device: DeviceCreds?) { ask("GIVE", Json.obj("devices" to listOfNotNull(device?.let { mapOf("id" to it.deviceId, "key" to Hsc1.sha256Hex(it.secret), "role" to "device") })), given(records), emptyMap()) }
    override fun gc() { ask("GC", "", "", emptyMap()) }
    override fun code() = Json.s(ask("CODE", "", "", emptyMap()), "b")!!
    override fun call(method: String, path: String, body: String, headers: Map<String, String>) = ask(method, path, body, headers.mapKeys { it.key.lowercase() }).let { HubResponse(Json.l(it, "s")!!.toInt(), Json.s(it, "b")!!, Json.s(it, "g")) }
    override fun close() { p.destroy(); p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); dir.deleteRecursively() }
    companion object {
        private val script = listOf(File("../hub/catseye_hub.py"), File("hub/catseye_hub.py")).first { it.isFile }
        val python: String? by lazy { listOf("/opt/homebrew/bin/python3", "python3", "/usr/bin/python3").firstOrNull { p -> runCatching { ProcessBuilder(p, "-c", "import cryptography").redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false) } }
    }
}

private fun given(records: List<Record>) = Json.obj("hub_id" to "before", "records" to Json.Raw(records.joinToString(",", "[", "]") { Json.recordToJson(it) }))

/** The app was killed, at that very line. Nothing in the app catches it. */
class Killed : Error()

/** Made-up TVs, one made-up time, a real store, a real hub, the app's own hub sync and Drive engine, and a made-up folder. */
class House(withHub: Boolean = true, seed: Long = 1, makeHub: (() -> Long) -> HomeHub = { BuiltIn(it) }) {
    var t = 1_798_500_000_000L
    val folder = FakeFolder({ t }, seed)
    val hub: HomeHub? = if (withHub) makeHub { t } else null
    val tvs = ArrayList<Tv>()
    fun tv(name: String, joined: Boolean = hub != null, drive: Boolean = true, skew: Long = 0) = Tv(this, name, joined, drive, skew).also { tvs += it }

    /** Everybody syncs with everything until nothing is left to pass on. */
    fun settle(rounds: Int = 6) = repeat(rounds) { t += MINUTE; tvs.forEach { it.hub() }; tvs.forEach { it.check() } }
}

/**
 * One TV. 1.51: the hooks are the app's own now: [SyncClient] and [CloudSync], put together as SyncManager does, but with a
 * made-up clock and nothing running by itself. What the app does a moment after a change happens at once here ([tidy]).
 */
class Tv(private val house: House, val name: String, var joined: Boolean, var hasDrive: Boolean, var skew: Long) {
    val id = CloudFiles.sha(name).take(16)
    var clock = newClock()
    var store = newStore()
    val drive = FakeDrive(house.folder)
    val logs = ArrayList<String>()
    /** The hub this TV is on (another one after moving house). */
    var on: HomeHub? = house.hub
    var creds: DeviceCreds? = null
        private set
    var sentToHub = 0
    var mostAtOnce = 0
    var asked = 0
    /** What a restart finds: the last save of each. */
    private var diskIndex: List<String> = emptyList(); private var diskBook: String? = null
    private val disk = object : CloudSync.Kept {
        override fun load(index: CloudIndex) = index.load(diskIndex.asSequence())
        override fun save(index: CloudIndex) { diskIndex = index.snapshot() }
        override fun book() = diskBook
        override fun book(json: String) { diskBook = json; onBook(json) }
    }
    var onBook: (String) -> Unit = {}
    /** The store as a join saved it, before it said it was done. */
    var flash: String? = null
    private var pending: (() -> Unit)? = null
    var sync = newSync()
    val run get() = sync.run()
    val index get() = sync.also { it.run() }.index
    val book get() = sync.also { it.run() }.book

    private fun newClock() = TrustedClock({ house.t + skew }, { house.t - 1_000_000 })
    private var dead = false; private var dieAt = -1; private var changes = 0
    /** Counts what's done to the store, so the app can be killed at any of it. */
    private fun newStore() = RecordStore(id, { clock.now() }, { if (++changes == dieAt) { dead = true; throw Killed() } })
    private fun newSync() = CloudSync(store, clock, CloudPace({ house.t }, { 0.0 }), disk, "1.50", object : CloudSync.Host {
        override val hubId get() = if (joined) creds?.hubId else null
        override fun wakeSync() {}
        override fun listsChanged() {}
        override fun keepStore() { flash = store.toJson() }
        override fun log(what: String) { logs += what }
    }) { onTime -> drive.onTime = { t -> onTime(t, 0) }; drive }.also { s -> s.later = { pending = it }; if (hasDrive) store.onChanged = s::changed }

    /** A new one for each sync, as SyncManager makes them. */
    private fun client(cloud: SyncClient.Cloud? = if (hasDrive) sync.hub else null) = SyncClient(store, HubTransport { m, p, b, h ->
        if (p == "/v1/sync") { asked++; house.t += 200; val n = (Json.parseObj(b)?.get("changes") as? List<*>).orEmpty().size; sentToHub += n; mostAtOnce = maxOf(mostAtOnce, n) }
        on!!.call(m, p, b, h)
    }, creds, { clock.now() }).also { it.cloud = cloud?.let(::inNoTime) }
    /** The moment after it was looked at whether the hub is to be asked first. */
    var onAsk: (() -> Unit)? = null
    /** The made-up time stands still while a hub answers; the real time that took says nothing about it. */
    private fun inNoTime(c: SyncClient.Cloud) = object : SyncClient.Cloud by c {
        override fun askFirst(waiting: List<Record>) = c.askFirst(waiting).also { onAsk?.invoke() }
        override fun answered(hubNow: Long, took: Long) = c.answered(hubNow, 0)
        override fun synced(hubNow: Long, took: Long, sent: List<Record>, back: List<Record>, asked: Boolean) = c.synced(hubNow, 0, sent, back, asked)
    }

    init { if (joined) pair() }
    private fun pair() { creds = client().also { it.pair(on!!.code(), name) }.creds }

    /** The store tells the engine itself now; this is where the tests used to do it. */
    fun notice(local: Boolean = false) { if (local) tidy() }
    /** What the app does 400 ms after a change. */
    private fun tidy() { var n = 0; while (true) { val f = pending ?: return; pending = null; f(); check(++n < 20) { "never at rest" } } }
    fun put(key: String, value: String?) { store.put(key, value); notice(true); tidy() }
    fun person(id: String, name: String, pin: String = "", color: Long? = null) = put("profile/$id", Json.obj("name" to name, "pin" to pin, "order" to 1L, "color" to color, "avatar" to null))
    fun fav(k: String, on: Boolean = true, who: String = SAM) = put("p/$who/fav/$k", if (on) "{\"name\":\"$k\",\"epg\":null}" else null)
    fun hasFav(k: String, who: String = SAM) = store.get("p/$who/fav/$k")?.deleted == false
    fun stop(movie: String, minutes: Int, who: String = SAM) = put("p/$who/resume/$movie", "{\"kind\":\"m\",\"pos\":${minutes * 60_000}}")
    fun minutes(movie: String, who: String = SAM) = Json.l(store.value("p/$who/resume/$movie"), "pos")?.let { it / 60_000 }
    fun watched(show: String = "s:t1", who: String = SAM): Set<String> = (store.value("p/$who/watched/$show")?.get("codes") as? List<*>)?.map { it as String }?.toSet().orEmpty()
    fun watch(e: String, on: Boolean = true, show: String = "s:t1", who: String = SAM) { val c = watched(show, who); val n = if (on) c + e else c - e; if (n != c) put("p/$who/watched/$show", Json.obj("codes" to n.sorted())) }

    /** One good sync with the hub, and one more round for as long as something waits, at most three (SyncManager.syncNow). */
    fun hub() {
        if (!joined) return
        for (i in 1..3) {
            house.t += 1_000 // a sync takes time; two changes never fall in one millisecond
            val c = client(); c.sync()
            if (c.creds != creds) { creds = c.creds; if (hasDrive) sync.hubMoved(creds!!.hubId) } // a hub with a new id that knows this TV's key
            sync.hubDone(); if (!hasDrive) return
            tidy()
            if (store.dirtyCount() == 0) return
        }
    }

    /**
     * SyncManager.finishJoin: pairs, and joins with the app's own [SyncClient.join]. [same]: the answers to who is who (names
     * decide the rest). [dieAt]: the app is killed at that change to the store; true when it lived.
     */
    fun join(same: Map<String, String>, dieAt: Int = -1, ask: Boolean = false, before: () -> Unit = {}): Boolean {
        joined = true; pair()
        flash = null; changes = 0; dead = false; this.dieAt = dieAt
        val real = sync.hub
        // The dead do nothing more: not even what's in a "finally".
        val c = client(if (!hasDrive) null else object : SyncClient.Cloud by real { override fun joinEnds() { if (!dead) real.joinEnds() } })
        c.renamed = moved; var told = false; c.onRename = { m, lived -> told = true; moved = moved + m.filter { (x, y) -> x != y }; if (!hasDrive) CloudSync.movedWhileOff(disk, m, StoreLists(store), lived) }
        try { before(); val left = c.join { if (ask) null else same }; check((left == null) != ask) { "asked $left" } } catch (e: Killed) { return false } finally { this.dieAt = -1 }
        changesInJoin = changes; if (told && !hasDrive) CloudSync.joinedWhileOff(disk, StoreLists(store)); remember(c.mapped); moved = moved.filterKeys { store.get("profile/$it")?.deleted != false }; sameHome()
        sync.hubDone(); tidy(); if (!ask) hub()
        return true
    }
    /** A join as 1.50.0 did it: the renaming left a delete mark, dated now, under every old key. */
    fun oldJoin(moved: Map<String, String>) {
        joined = true; pair(); val c = client(null); val remote = c.peek()
        for ((from, to) in moved) { store.rekey("p/$from/", "p/$to/"); store.delete("profile/$from") }
        store.merge(remote); store.markAllDirty(creds!!.hubId); remember(moved); hub()
    }
    /** Somebody said this hub and this copy are one household ([CloudSyncTest] has the question). */
    private fun sameHome() { if (hasDrive) { book.boundHub = (if (joined) creds?.hubId else null).orEmpty(); book.apart = false } }
    /** SyncManager's "moved_profiles": on flash, so it outlives a restart. */
    var moved: Map<String, String> = emptyMap()
    private fun remember(m: Map<String, String>) { val real = m.filter { (a, b) -> a != b }; if (real.isNotEmpty()) moved = moved - real.keys - real.values.toSet() + real }
    /** How often the last join changed the store. */
    var changesInJoin = 0

    /** On again through the app's own [CloudSync.turnOn], from what was kept. */
    fun again() { sync = newSync(); store.onChanged = sync::changed; sync.begin() }
    fun turnOff() { sync.turnOff(); hasDrive = false; store.onChanged = null }
    fun connect(again: Boolean = false): CloudRun.Result {
        if (store.onChanged == null) { sync = newSync(); store.onChanged = sync::changed } // on again: a new one, from what was kept
        val r = run.connect(if (joined) creds?.hubId else null, again); sameHome(); run.compare(); run.save(); tidy(); return r
    }
    fun check(quiet: Boolean = true): CloudRun.Result? { if (!hasDrive || !book.connected) return null; try { return run.check(quiet) } finally { tidy() } }

    /** The app killed and opened again: the store as [storeAs] left it, the index and the book as last saved, no idea of the time. */
    fun restart(storeAs: String = store.toJson()) {
        sync.close(); pending = null
        clock = newClock(); store = newStore().apply { load(storeAs) }
        sync = newSync(); if (hasDrive) { sync.run(); tidy() }
    }
    fun live(vararg kinds: String = arrayOf("fav", "movies", "resume")): Map<String, String?> = store.all().filter { r -> !r.deleted && kinds.any { "/$it/" in r.key } }.associate { it.key to it.value }.toSortedMap()
}
