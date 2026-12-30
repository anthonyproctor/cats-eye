package me.proctor.shieldplayer.cloud

import java.util.Random

/** What can go wrong at one call. */
enum class Fault { OFFLINE, SLOW, CUT, TIMED_OUT_AFTER, OLD_LIST, OLD_READ, FULL, SIGNED_OUT, SLOW_DOWN, HOTEL, DAMAGED }

/** The household's folder, in memory. Real fingerprints, made-up time. */
class FakeFolder(val now: () -> Long, seed: Long = 1) {
    class F(val id: String, val name: String, var body: ByteArray, var modified: Long, val created: Long) { var before: ByteArray? = null; var beforeAt = 0L; /** The owner put it in the bin. */ var binned = false }
    val files = LinkedHashMap<String, F>()
    private val r = Random(seed)
    var writes = 0
    /** Every byte ever sent here. */
    val sent = ArrayList<Pair<String, ByteArray>>()
    fun id() = "id" + "%08x".format(r.nextInt())
    /** The owner pressed "delete hidden app data". */
    fun emptied() = files.clear()
    /** Something in the folder this app didn't write. */
    fun stray(name: String, body: ByteArray) { val i = id(); files[i] = F(i, name, body, now(), now()) }
}

/** One TV's way to [folder]. [fault] is asked before every call. */
class FakeDrive(private val own: FakeFolder) : CloudStore {
    /** Signed in to another account, whose folder this is; and that account's id. */
    var elsewhere: FakeFolder? = null; var id = "1"
    private val folder get() = elsewhere ?: own
    /** Files a listing leaves out, though they're there. */
    var hide: (String) -> Boolean = { false }
    var fault: (what: String) -> Fault? = { null }
    var calls = 0
    /** The time in each good answer. */
    var onTime: (Long) -> Unit = {}
    val asked = ArrayList<String>()
    private fun item(f: FakeFolder.F, old: Boolean = false): CloudStore.Item {
        val b = if (old) f.before ?: f.body else f.body
        return CloudStore.Item(f.id, f.name, GoogleDrive.md5(b), b.size.toLong(), if (old && f.before != null) f.beforeAt else f.modified, f.created)
    }
    private fun <T> call(what: String, write: Boolean, f: (Fault?) -> T): T {
        calls++; asked += what
        val x = fault(what)
        when (x) {
            Fault.OFFLINE, Fault.HOTEL -> throw CloudError.Offline()
            Fault.SIGNED_OUT -> throw CloudError.SignInEnded()
            Fault.SLOW_DOWN -> throw CloudError.SlowDown(60_000)
            Fault.FULL -> if (write) throw CloudError.Full()
            else -> Unit
        }
        val r = f(x)
        if (x == Fault.TIMED_OUT_AFTER) throw CloudError.Offline()
        onTime(folder.now())
        return r
    }
    override fun list() = call("list", false) { x -> folder.files.values.filter { !it.binned && !hide(it.name) }.filter { x != Fault.OLD_LIST || it.before != null || it.created != it.modified }.map { item(it, x == Fault.OLD_LIST) } }
    override fun read(id: String, maxBytes: Int): ByteArray = call("read", false) { x ->
        val f = folder.files[id]?.takeIf { !it.binned } ?: throw CloudError.Missing()
        val b = if (x == Fault.OLD_READ) f.before ?: f.body else f.body
        if (b.size > maxBytes) throw CloudError.Broken()
        when (x) { Fault.CUT -> b.copyOf(b.size / 2); Fault.DAMAGED -> b.clone().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }; else -> b.clone() }
    }
    override fun newIds(n: Int) = call("ids", false) { List(n) { folder.id() } }
    override fun create(id: String, name: String, body: ByteArray): CloudStore.Item = call("create", true) {
        val there = folder.files[id]
        if (there != null) { if (!there.body.contentEquals(body)) put(there, body) } else { folder.files[id] = FakeFolder.F(id, name, body.clone(), folder.now(), folder.now()); folder.writes++; folder.sent += name to body }
        item(folder.files.getValue(id))
    }
    private fun put(f: FakeFolder.F, body: ByteArray) { f.before = f.body; f.beforeAt = f.modified; f.body = body.clone(); f.modified = maxOf(folder.now(), f.modified + 1); folder.writes++; folder.sent += f.name to body }
    override fun update(id: String, body: ByteArray): CloudStore.Item = call("update", true) { val f = folder.files[id]?.takeIf { !it.binned } ?: throw CloudError.Missing(); put(f, body); item(f) }
    override fun delete(id: String) = call("delete", true) { folder.files.remove(id); Unit }
    override fun account() = call("about", false) { CloudStore.Account("samandriley@example.com", id) }
}
