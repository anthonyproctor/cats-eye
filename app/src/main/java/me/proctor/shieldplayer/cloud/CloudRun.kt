package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Record
import me.proctor.shieldplayer.sync.RecordStore
import java.util.concurrent.ConcurrentHashMap

/** What this TV remembers about the household's copy between runs. No token and no email. */
class CloudBook {
    /** This TV's name in the copy: made at sign-in, nothing to do with the device's id. */
    var slot = ""
    var home = ""
    var homeFile = ""
    /** The ids of this TV's two files, asked for before they're made; and whether each is known to be there. */
    var fullId = ""; var newId = ""
    var fullMade = false; var newMade = false
    /** The full file was written, and the small one still holds what it had. */
    var newStale = false
    var connected = false
    /** The copy was deleted, or started over by somebody. Nothing is sent until a person here says so. */
    var gone = false
    var gen = 0L
    var lastFull = 0L
    var lastOk = 0L
    /** When this TV last had a good sync with the hub; 0 since joining one. */
    var heard = 0L
    // These change during a check while the store's timer saves the book, so none of them minds being read meanwhile.
    /** File id to the fingerprint last read. */
    val read = ConcurrentHashMap<String, String>()
    /** Files to look at again at this time, changed or not: something in them was stamped ahead. */
    val later = ConcurrentHashMap<String, Long>()
    /** Home files already looked at: id to (fingerprint, home, on). */
    val homes = ConcurrentHashMap<String, Triple<String, String, Boolean>>()
    val waitingFor: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile var people = People()
    /** [TrustedClock.save]. */
    var held: Map<String, List<Long>> = emptyMap()
    /** Joining a hub is giving these people new ids, and hasn't finished; [peopleBefore] is who was who until then. */
    var moving: Map<String, String> = emptyMap()
    var peopleBefore = People()
    /** The hub this TV's lists belong to, or "" while it has none; and the account, as a fingerprint. Both outlive turning off. */
    var boundHub = ""
    var boundAccount = ""
    /** This TV has been on another household's hub since: nothing goes either way until somebody here says it's all one. */
    var apart = false
    /** On its way to another hub that is the same home: [boundHub] once this TV is there. */
    var nextHub = ""
    /** Since when this TV's store has been without things it had (0: it hasn't): nothing is written before its own files have been read back. */
    var lost = 0L
    /** When Drive was turned off on this TV; 0 while it's on. A store drops its delete marks after 30 days ([CloudRun.lookForLoss]). */
    var offAt = 0L
    /** Somebody here is deleting the copy, and it hasn't all gone yet. */
    var deleting = false
    /** Who was here when a join began, until it's finished. */
    var livedBefore: Set<String> = emptySet()

    /**
     * A join that ended, or was cut off by the app closing. Whether the renaming happened is what the store says: the person goes in the same step as their things
     * ([me.proctor.shieldplayer.sync.RecordStore.rename]).
     */
    fun finishMove(lists: CloudLists, index: CloudIndex) {
        val done = moving.filterKeys { lists.get("profile/$it")?.deleted != false }
        if (done.size < moving.size) people = if (done.isEmpty()) peopleBefore else peopleBefore.moved(done) { c -> index.get("profile/$c")?.dead == false }
        // Somebody the join dropped (an empty "Me") wasn't deleted by anybody.
        val lost = livedBefore - lists.people() - moving.keys
        if (lost.isNotEmpty()) people = People(people.same - lost, people.undecided - lost, people.left + lost)
        moving = emptyMap(); peopleBefore = People(); livedBefore = emptySet()
    }

    /** Turned off on this TV. Its name and files in the copy stay its own, so turning it on again leaves no second set behind. */
    fun signedOut() { connected = false; gone = false; home = ""; homeFile = ""; read.clear(); later.clear(); waitingFor.clear(); heard = 0; held = emptyMap(); lost = 0 }

    fun toJson(): String = toJson(people)
    private fun toJson(who: People): String = Json.obj("slot" to slot, "home" to home, "homeFile" to homeFile, "fullId" to fullId, "newId" to newId, "fullMade" to fullMade, "newMade" to newMade, "newStale" to newStale,
        "connected" to connected, "gone" to gone, "gen" to gen, "lastFull" to lastFull, "lastOk" to lastOk, "heard" to heard, "read" to read, "homes" to homes.mapValues { listOf(it.value.first, it.value.second, it.value.third) },
        "waitingFor" to waitingFor, "later" to later, "people" to who.same, "undecided" to who.undecided, "left" to who.left,
        "moving" to moving, "before" to peopleBefore.same, "beforeUndecided" to peopleBefore.undecided, "beforeLeft" to peopleBefore.left, "lived" to livedBefore, "held" to held,
        "boundHub" to boundHub, "boundAccount" to boundAccount, "apart" to apart, "nextHub" to nextHub, "lost" to lost, "offAt" to offAt, "deleting" to deleting)

    /** All of it as [json] says ([toJson]). */
    fun read(json: String?) {
            val m = Json.parseObj(json) ?: return
            read.clear(); later.clear(); homes.clear(); waitingFor.clear()
            slot = Json.s(m, "slot").orEmpty(); home = Json.s(m, "home").orEmpty(); homeFile = Json.s(m, "homeFile").orEmpty(); boundHub = Json.s(m, "boundHub").orEmpty(); boundAccount = Json.s(m, "boundAccount").orEmpty(); apart = m["apart"] == true; nextHub = Json.s(m, "nextHub").orEmpty(); lost = Json.l(m, "lost") ?: 0; offAt = Json.l(m, "offAt") ?: 0; deleting = m["deleting"] == true; fullId = Json.s(m, "fullId").orEmpty(); newId = Json.s(m, "newId").orEmpty()
            fullMade = m["fullMade"] == true; newMade = m["newMade"] == true; newStale = m["newStale"] == true; connected = m["connected"] == true; gone = m["gone"] == true
            gen = Json.l(m, "gen") ?: 0; lastFull = Json.l(m, "lastFull") ?: 0; lastOk = Json.l(m, "lastOk") ?: 0; heard = Json.l(m, "heard") ?: 0
            fun texts(k: String) = (m[k] as? Map<*, *>)?.entries?.associate { it.key as String to it.value as String }.orEmpty()
            fun list(k: String) = (m[k] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
            read += texts("read"); waitingFor += list("waitingFor"); 
            (m["later"] as? Map<*, *>)?.forEach { (a, v) -> (v as? Number)?.let { later[a as String] = it.toLong() } }
            people = People(texts("people"), list("undecided").toSet(), list("left").toSet())
            moving = texts("moving"); peopleBefore = People(texts("before"), list("beforeUndecided").toSet(), list("beforeLeft").toSet()); livedBefore = list("lived").toSet()
            held = (m["held"] as? Map<*, *>)?.entries?.associate { (k, v) -> k as String to (v as? List<*>)?.mapNotNull { (it as? Number)?.toLong() }.orEmpty() }.orEmpty()
            (m["homes"] as? Map<*, *>)?.forEach { (k, v) -> (v as? List<*>)?.let { homes[k as String] = Triple(it[0] as String, it[1] as String, it[2] == true) } }
    }
    companion object { fun from(json: String?) = CloudBook().apply { read(json) } }
}

/** This TV's lists, as the engine sees them. */
interface CloudLists {
    fun get(key: String): Record?
    fun all(): List<Record>
    /** [forHub]: also to be passed to the hub. */
    fun merge(records: List<Record>, forHub: Boolean)
    /** Reads [key] and writes what [change] makes of it, a value (null: deleted) and its time (nothing: leave it), with nothing able to come in between. */
    fun change(key: String, change: (Record?) -> Pair<String?, Long>?)
    /** Puts [new] where exactly [old] is, even with an earlier time. False when something else is there by now. */
    fun replace(old: Record, new: Record, forHub: Boolean): Boolean
    /** [f], if the store still holds exactly [r], with nothing able to come in between. */
    fun still(r: Record, f: () -> Unit)
    /** Changes the hub hasn't had yet. */
    fun waitingForHub(): Int
    /** The ids of the people here. */
    fun people(): Set<String> = all().filter { !it.deleted && it.key.startsWith("profile/") }.map { it.key.removePrefix("profile/") }.toSet()
}

class StoreLists(private val store: RecordStore) : CloudLists {
    override fun get(key: String) = store.get(key)
    override fun all() = store.all()
    override fun merge(records: List<Record>, forHub: Boolean) { store.merge(records, markDirty = forHub) }
    override fun change(key: String, change: (Record?) -> Pair<String?, Long>?) = synchronized(store) { change(store.get(key))?.let { (v, at) -> store.put(key, v, at) }; Unit }
    override fun replace(old: Record, new: Record, forHub: Boolean) = synchronized(store) {
        if (store.get(old.key) != old) false else { store.forget(old.key); store.merge(listOf(new), markDirty = forHub); true }
    }
    override fun still(r: Record, f: () -> Unit) = synchronized(store) { if (store.get(r.key) == r) f() }
    override fun waitingForHub() = store.dirtyCount()
}

/**
 * 1.50: one check, one save. What happens, in what order, and what's crossed off when; no threads, no timers, no screen
 * (that's CloudSync, later). Only one of [connect], [check] and [send] may run at a time; [changed] and [hubHas] may be
 * called at any moment, from the store's own listener too. Problems come out as a [CloudError], with everything not yet
 * confirmed still waiting. [keep] writes the index to flash and then the book, in that
 * order: a book that says a file was read, beside an index that doesn't know what was in it, would lose what was.
 *
 * Locks, always in this order: the store's, then the clock's or the index's. Nothing here asks the store for anything while
 * holding either of those.
 */
class CloudRun(
    private val cloud: CloudStore,
    private val lists: CloudLists,
    private val index: CloudIndex,
    private val book: CloudBook,
    private val time: TrustedClock,
    private val app: String,
    private val deviceId: String,
    private val hub: () -> Boolean,
    private val keep: () -> Unit,
    private val log: (String) -> Unit = { me.proctor.shieldplayer.ErrorLog.add("cloud", it) },
    private val random: () -> String = { ByteArray(8).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { b -> "%02x".format(b) } },
) {
    enum class Result {
        /** All read, and what was waiting is saved. */
        OK,
        /** The copy was deleted or started over. */
        GONE,
        /** Another TV writes in a way this version can't read. */
        UPDATE,
        NOT_CONNECTED,
        /** This TV's lists don't fit in what another TV would accept. */
        TOO_BIG,
    }

    private val redo = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private val undead = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    @Volatile private var lookAgain = false
    /** The last check left items for the next one, because a hub takes only so many at once. */
    @Volatile var more = false; private set
    /** A hub join is under way: the store is being rearranged, and none of that is anybody's doing. */
    @Volatile private var joining = false
    private var movedLists: List<Record> = emptyList()
    private fun clock() = time.now()
    init { time.restore(book.held) }

    /** Everything remembered, on flash. Also to be called a moment after [changed], as the store is saved. */
    fun save() = synchronized(saving) { book.held = time.save(); keep() }
    private val saving = Any()
    /** On the thread that's writing a list from the marks: its time is the marks', not the clock's. */
    private val writing = ThreadLocal<Boolean>()

    // ---------------------------------------------------------------- this TV's changes

    /**
     * The store holds [r] now; [local]: somebody or something on this TV just wrote it, rather than a hub or a file. Cheap,
     * and never calls the store, so its listener may call this.
     */
    fun changed(r: Record, local: Boolean) {
        if (joining) return // looked at all together when it's done
        val waits = r.origin == deviceId && time.hold(r, local && writing.get() != true)
        val k = book.people.cloudKey(r.key) ?: return
        if (waits) { // it comes again once the time is known
            if (local && CloudKind.of(k) == CloudKind.MARKS) index.pressed(k, codes(r.value))
            return
        }
        // The hub deleted somebody this TV never had: another TV's old id, most likely, given up when it joined. If the copy
        // knows that person, that isn't a reason to delete them there.
        val c = CloudKind.person(k)
        if (r.deleted && !local && c != null && r.origin != deviceId && index.get(k) == null && index.get("profile/$c") == null) return
        when (CloudKind.of(k)) {
            null -> return
            CloudKind.MARKS -> if (if (r.origin == deviceId) index.listHere(k, codes(r.value), r.ts) else atHub(k, r, true)) redo += k
            else -> {
                val x = CloudFiles.clean(r.copy(key = k)) ?: return
                if (index.noted(x, r.origin == deviceId) == CloudIndex.Noted.LOSES) { if (index.get(k)?.dead == true) undead += k else lookAgain = true }
            }
        }
    }

    /**
     * The hub's episode lists, asked for before this TV's changed ones are sent (see [CloudIndex.listAtHub]). Only needed
     * when one of them is waiting for the hub. Not from inside the store.
     */
    fun hubOffers(records: List<Record>) {
        if (joining) return
        for (r in records) { val k = book.people.cloudKey(r.key) ?: continue; if (CloudKind.of(k) == CloudKind.MARKS && r.origin != deviceId) { atHub(k, r, false); redo += k } }
        settle()
    }

    private fun atHub(k: String, r: Record, taken: Boolean): Boolean {
        val m = Json.parseObj(r.value); val now = clock()
        val told = CloudFiles.marks(m?.get("marks") as? Map<*, *>).filterValues { it.t <= now + CloudMerge.AHEAD_MS }
        return index.listAtHub(k, codes(r.value), told, m?.get("all") != null, r.ts, taken, now, book.heard)
    }

    /** A hub sync went well: the hub now has these, as the store holds them. Leave out what's still waiting for it. */
    fun hubHas(records: List<Record>) {
        if (joining) return
        for (r in records) { val k = book.people.cloudKey(r.key) ?: continue; if (CloudKind.of(k) == CloudKind.MARKS) index.hubHas(k, codes(r.value)) }
        book.heard = clock()
    }

    /**
     * What a hub handed over ([back], before or after the store took it in). Somebody locked here for want of their PIN
     * ("set") is the hub's to say: its record takes the place of this TV's, however old it is. Never the other way round.
     */
    fun hubSays(back: List<Record>) {
        for (r in back) if (CloudKind.of(r.key) == CloudKind.PROFILE && !CloudMerge.locked(r)) lists.get(r.key)?.let { if (CloudMerge.locked(it)) lists.replace(it, r, forHub = false) }
    }

    // ---------------------------------------------------------------- joining a hub

    /** Before a join touches the store. From here to [joined] what happens there isn't taken for anybody's doing. */
    fun joinStarts() { joining = true; book.heard = 0; book.livedBefore = live(); movedLists = emptyList(); save() }

    /** The join has matched people ([moved]: this TV's id to the household's) and is about to rename them. */
    fun beforeRename(moved: Map<String, String>) {
        val from = moved.filter { (a, b) -> a != b }
        movedLists = lists.all().filter { !it.deleted && it.key.startsWith("p/") && CloudKind.person(it.key) in from }
        book.peopleBefore = book.people; book.moving = from
        book.people = book.people.moved(from) { c -> index.get("profile/$c")?.dead == false }
        save() // before the store changes: if the app dies halfway, the next start knows these were renamed
    }

    /**
     * They're renamed, and the hub's records ([remote]) aren't merged yet. Renaming stamped every item with this moment, so an
     * old place in a movie would beat yesterday's: each gets its own time back first.
     */
    fun afterRename(remote: List<Record>) {
        for (r in movedLists) {
            val k = CloudKind.withPerson(r.key, book.moving.getValue(CloudKind.person(r.key)!!))
            val now = lists.get(k) ?: continue
            if (now.value == r.value && now.origin == deviceId && now.ts > r.ts) lists.replace(now, r.copy(key = k), forHub = true)
        }
        movedLists = emptyList()
        hubSays(remote)
    }

    /** Always, however the join ended (a question still open, a failure, done). */
    fun joined() {
        if (!joining) return
        joining = false
        compare()
        save()
    }
    private fun live() = lists.people()
    /** [CloudBook.finishMove]. */
    fun finishMove() = book.finishMove(lists, index)

    // ---------------------------------------------------------------- putting right

    /**
     * At a start, before anything written since is looked at: whether the store still has what the index knows it had. If not (its file was damaged, or a second's worth
     * went with a crash), this TV's own files in the copy are the only place where some of it still is.
     */
    fun lookForLoss() {
        fun gone(k: String) = book.people.localKey(k)?.let { lists.get(it) == null } == true
        val missing = index.keys().any { k -> index.get(k)?.dead == false && !(CloudKind.of(k) == CloudKind.PROFILE && hub()) && gone(k) } || index.markKeys().any { index.showed(it) && gone(it) }
        if (!missing) return
        if (longOff() && !asGoodAsEmpty()) { deletedMeanwhile(::gone); return }
        if (book.lost == 0L) book.lost = maxOf(clock(), 1)
        index.storeLost(lists.all().mapNotNull { book.people.cloudKey(it.key) }.toSet())
    }

    /** Drive was off here for longer than the store keeps a delete mark: what's missing may simply have been deleted, and nothing says so any more. */
    private fun longOff() = book.offAt != 0L && clock() - book.offAt > STORE_KEEPS_MS
    /** Nobody deletes nearly everything by hand: a store with less than a tenth of what the index knows was lost, whenever that was. */
    private fun asGoodAsEmpty(): Boolean {
        val known = index.keys().count { index.get(it)?.dead == false } + index.markKeys().count(index::showed)
        return lists.all().count { !it.deleted && CloudKind.of(it.key) != null } * 10 < known
    }
    /**
     * Deleted here while Drive was off, as far as anybody can say. Dated just after that, so whatever was changed anywhere since still wins,
     * and passed on like any other delete.
     */
    private fun deletedMeanwhile(gone: (String) -> Boolean) {
        val at = book.offAt + 1
        for (k in index.keys()) { val e = index.get(k) ?: continue; if (!e.dead && !(CloudKind.of(k) == CloudKind.PROFILE && hub()) && gone(k)) index.noted(Record(k, null, maxOf(at, e.t + 1), deviceId)) }
        for (k in index.markKeys()) if (index.showed(k) && gone(k)) index.listHere(k, emptySet(), at)
    }

    /** Once after each start: the store beside the index, which puts right whatever a crash left between the two. */
    fun compare() {
        finishMove()
        val all = lists.all()
        for (r in all) lists.still(r) { changed(r, false) }
        val have = all.associateBy { it.key }
        for (k in index.keys()) {
            val e = index.get(k) ?: continue
            if (e.dead || CloudKind.of(k) == CloudKind.PROFILE && hub()) continue
            val lk = book.people.localKey(k) ?: continue
            if (have[lk] == null) lookAgain = true
        }
        redo += index.markKeys()
        settle()
    }

    /** What [changed] couldn't do from inside the store: times put right, lists written again from the marks, old deletes put back. */
    fun settle() {
        if (joining) return
        if (time.due) for ((old, new) in time.settle(lists::get)) {
            if (old != new && !lists.replace(old, new, hub())) continue // changed again meanwhile, and that came by itself
            lists.still(new) { time.done(new); changed(new, false) } // or a later press would be taken for the older one
        }
        for (k in take(undead)) {
            val e = index.get(k) ?: continue
            val lk = book.people.localKey(k) ?: continue
            if (e.dead && CloudKind.of(k) == CloudKind.ITEM) lists.merge(listOf(Record(lk, null, e.t, e.o)), hub())
        }
        if (time.sure() == null) return // before the time is known this TV's own changes are held, and the marks don't have them
        for (k in take(redo)) {
            val lk = book.people.localKey(k) ?: continue
            if (time.isHeld(lk)) { redo += k; continue }
            // To the hub a few at a time, as with everything from a file. The rest follow after its next good sync.
            if (hub() && lists.waitingForHub() >= CloudMerge.HUB_ROOM) { redo += k; continue }
            val person = lists.get("profile/" + CloudKind.person(lk))
            if (person == null && book.lost != 0L) { redo += k; continue } // they may come back
            if (person?.deleted != false) continue // nobody here by that name
            writing.set(true)
            try { lists.change(lk) { have ->
                // The hub drops anything over 16,384 without a word, so it's never offered more than this.
                val w = index.render(k, codes(have?.value), CloudFiles.marks(Json.parseObj(have?.value)?.get("marks") as? Map<*, *>), have?.ts ?: 0, MAX_LIST, have?.deleted == false)
                if (w != null && w.value == null && !w.gone) log("cloud list too long")
                w?.takeIf { it.value != null || it.gone }?.let { it.value to it.at }
            } } finally { writing.remove() }
        }
    }
    private fun take(s: MutableSet<String>) = synchronized(s) { s.toList().also { s.clear() } }
    private fun codes(value: String?): Set<String> = (Json.parseObj(value)?.get("codes") as? List<*>)?.mapNotNullTo(LinkedHashSet()) { it as? String }.orEmpty()

    // ---------------------------------------------------------------- connecting

    /**
     * Finds the household's copy, or makes one. [again]: somebody here chose to start over after a delete. Two TVs doing
     * this in the same second agree on the home made first. Nothing of anybody's is sent by this. [ready] is what goes into the book in the same save as
     * [CloudBook.connected]; when it throws, a home made just now is taken away again.
     */
    fun connect(hubId: String?, again: Boolean = false, ready: () -> Unit = {}): Result {
        made = false; second = false
        if (book.slot.isEmpty()) book.slot = random()
        val items = cloud.list()
        look(items, over = again)?.let { return it }
        // Turned on again: this TV's own files are used again if they're still there.
        if (items.none { it.id == book.fullId }) { book.fullId = ""; book.newId = ""; book.fullMade = false; book.newMade = false }
        else if (items.none { it.id == book.newId }) book.newMade = false
        var on = homes(items)
        if (on.isEmpty()) {
            if (items.any { book.homes[it.id]?.third == false } && !again) { book.gone = true; save(); return Result.GONE }
            if (book.homeFile.isEmpty() || book.connected || again) { book.homeFile = cloud.newIds(1).single(); book.home = random() }
            book.connected = false
            save() // the id first: a try that timed out is finished by the next one, never made twice
            val new = cloud.create(book.homeFile, CloudFiles.HOME, CloudFiles.home(CloudFiles.Home(book.home, true, clock(), CloudFiles.hubMark(hubId))))
            val now = cloud.list(); look(now, over = again)?.let { return it }
            book.homes[new.id] = Triple(new.md5.orEmpty(), book.home, true) // the listing may not have it yet
            on = homes((now + new).distinctBy { it.id })
            for (old in items) if (book.homes[old.id]?.third == false) cloud.delete(old.id)
            val first = on.first()
            if (first.id != new.id) { cloud.delete(new.id); second = true } else made = true
        }
        try { ready() } catch (e: Exception) {
            // Cancelled with the copy only just made: nobody finds an empty one in their Drive.
            if (made) { made = false; val id = on.first().id; runCatching { cloud.delete(id) }.onSuccess { book.homes.remove(id); book.homeFile = ""; book.home = ""; save() } }
            throw e
        }
        follow(on.first())
        book.connected = true; book.gone = false; book.offAt = 0; book.deleting = false
        index.sendAll()
        save()
        return Result.OK
    }

    /** The last [connect] made the household's copy: there was none. */
    var made = false; private set
    /** The last [connect] made one too, and another TV's was there a moment before: this TV follows that one. */
    var second = false; private set
    /** Somebody deleted the copy on purpose, on another TV: it left word. (Emptied in Google itself, there's no word.) */
    val deletedThere: Boolean get() = book.gone && book.homes[book.homeFile]?.third == false

    /**
     * 1.51: the whole copy is taken away, for every TV. First the home file says so ([mark]), so that no TV fills it again whatever happens next; then every other
     * file goes, until the folder shows none. A failure halfway leaves [CloudBook.deleting], and the same call finishes it. Without [mark] (what this TV
     * has just saved in the wrong account) nothing at all is left.
     */
    fun deleteCopy(mark: Boolean = true) {
        var items = cloud.list()
        val home = if (!mark) null else items.filter { it.name == CloudFiles.HOME }.let { l -> l.firstOrNull { it.id == book.homeFile } ?: l.minWithOrNull(compareBy({ it.created }, { it.id })) }
        // Remembered first: the note can land and its answer not, and this TV would take its own delete for somebody else's and leave the rest there.
        book.deleting = true; save()
        if (home != null) {
            val id = book.homes[home.id]?.second?.ifEmpty { null } ?: book.home.ifEmpty { random() }
            val note = CloudFiles.home(CloudFiles.Home(id, false, clock(), null))
            try { cloud.update(home.id, note) } catch (e: CloudError.Full) {
                // Not even room for the note: this TV's own files make some.
                for (f in items) if (CloudFiles.slotIn(f.name) == book.slot) cloud.delete(f.id)
                cloud.update(home.id, note)
            }
        }
        // A listing can be a step behind. A file that's asked away twice is gone, whatever the list says.
        val asked = HashMap<String, Int>()
        for (round in 1..4) {
            val left = items.filter { it.id != home?.id && (asked[it.id] ?: 0) < 2 }
            if (left.isEmpty()) break
            for (f in left) { cloud.delete(f.id); asked.merge(f.id, 1, Int::plus) }
            items = cloud.list()
        }
        if (items.any { it.id != home?.id && it.id !in asked }) throw CloudError.Broken() // another TV is still writing: the next try has it
        if (!mark) { book.boundAccount = ""; book.people = People() } // it was never theirs: the next account isn't "another one than before"
        book.deleting = false; book.offAt = clock(); book.signedOut(); save()
    }

    private fun follow(home: CloudStore.Item) {
        val h = book.homes.getValue(home.id).second
        if (book.home != h || book.homeFile != home.id || !book.connected) { book.read.clear(); book.lastFull = 0; index.sendAll() }
        book.home = h; book.homeFile = home.id
    }

    /**
     * Reads the home files not looked at yet. Null when all is well. One that can't be read stops everything if it could be
     * this home's own; another one is only never chosen. [over]: somebody is starting over, which replaces it.
     */
    private fun look(items: List<CloudStore.Item>, over: Boolean = false): Result? {
        val files = items.filter { it.name == CloudFiles.HOME }.take(CloudFiles.MAX_FILES)
        book.homes.keys.retainAll(files.map { it.id }.toSet())
        for (f in files) {
            if (f.md5 != null && book.homes[f.id]?.first == f.md5) continue
            val b = try { cloud.read(f.id, MAX_HOME) } catch (e: CloudError.Missing) { continue }
            if (f.md5 != null && GoogleDrive.md5(b) != f.md5) throw CloudError.Offline() // an old answer: not to be decided on
            when (val r = CloudFiles.readHome(b)) {
                is CloudFiles.Read.Ok -> book.homes[f.id] = Triple(f.md5.orEmpty(), r.value.home, r.value.on)
                is CloudFiles.Read.TooNew -> return Result.UPDATE
                is CloudFiles.Read.Skip -> { log("home file " + r.why); if (!over && (f.id == book.homeFile || !book.connected)) throw CloudError.Broken(); book.homes[f.id] = Triple(f.md5.orEmpty(), "", false) }
            }
        }
        return null
    }

    /** The homes that are on, the one made first at the front. */
    private fun homes(items: List<CloudStore.Item>) = items.filter { book.homes[it.id]?.third == true }.sortedWith(compareBy({ it.created }, { it.id }))

    /** Looked at in every listing, before anything is written. Null: carry on. */
    private fun stillOurs(items: List<CloudStore.Item>): Result? {
        look(items)?.let { return it }
        val mine = book.homes[book.homeFile]
        if (mine == null) {
            // Not listed. A listing can be a step behind, so the file itself is asked before anything is given up.
            val h = try { (CloudFiles.readHome(cloud.read(book.homeFile, MAX_HOME)) as? CloudFiles.Read.Ok)?.value } catch (e: CloudError.Missing) { null }
            return if (h != null && h.on && h.home == book.home) null else gone()
        }
        if (!mine.third || mine.second != book.home) return gone()
        // Two TVs connected in the same second and each made a home: everybody follows the first.
        val first = homes(items).first()
        if (first.id != book.homeFile) { val old = book.homeFile; follow(first); save(); cloud.delete(old) }
        return null
    }
    private fun gone(): Result { book.gone = true; save(); return Result.GONE }

    // ---------------------------------------------------------------- a check

    /**
     * Reads what the other TVs changed, then saves what's waiting here. [quiet]: nothing is playing, so the full file may be
     * written too. [save]: false while Google's storage is full, when only reading makes sense.
     */
    fun check(quiet: Boolean = true, save: Boolean = true): Result {
        if (!book.connected) return Result.NOT_CONNECTED
        if (book.gone) return Result.GONE
        val items = cloud.list()
        settle() // that answer said what time it is, if nothing had yet
        stillOurs(items)?.let { return it }
        if (save) missed(items)
        read(items)?.let { return it }
        redo += index.stopWaiting(clock() - WAIT_MS)
        if (!save) { save(); return Result.OK }
        if (quiet) sweep(items)
        return write(quiet)
    }

    /**
     * One of this TV's two files isn't in the listing. That can be a step behind, so the file itself is asked. If the owner put it in the bin, the full one is
     * written again at the next quiet moment, with everything in it: the small one alone tells a new TV next to nothing.
     */
    private fun missed(items: List<CloudStore.Item>) {
        fun gone(made: Boolean, id: String) = made && items.none { it.id == id } && try { cloud.read(id, 1); false } catch (e: CloudError.Missing) { true } catch (e: CloudError.Broken) { false } // more than a byte: it's there
        val full = gone(book.fullMade, book.fullId); val new = gone(book.newMade, book.newId)
        if (!full && !new) return
        val fresh = cloud.newIds(2)
        if (full) { book.fullId = fresh[0]; book.fullMade = false }
        if (new) { book.newId = fresh[1]; book.newMade = false }
        book.lastFull = 0; save()
    }

    /** Files nobody reads any more (a TV sold, reset, or signed in again under another name) make room, well after they're ignored. */
    private fun sweep(items: List<CloudStore.Item>) {
        val now = time.sure() ?: return
        for (f in items) if (CloudFiles.slotIn(f.name)?.let { it != book.slot } == true && now - f.modified > SILENT_MS + 30 * DAY_MS) cloud.delete(f.id)
    }

    /**
     * Google Drive turned off on this TV. What's waiting is sent, if Google can be reached. Then this TV forgets the copy, and
     * keeps its lists. [send]: false when they may not go there any more (this TV joined another household).
     */
    fun turnOff(send: Boolean = true) {
        try {
            if (send && book.connected && !book.gone) { val items = cloud.list(); settle(); if (stillOurs(items) == null) { write(false) } }
        } catch (e: CloudError) { log(e.kind) } finally { if (book.connected || book.offAt == 0L) book.offAt = clock(); book.signedOut(); time.reset(); save() }
    }

    /** Somebody at the TV has said who is who. */
    fun decided(people: People) { book.people = people; book.read.clear(); compare(); save() }

    /** While something plays: only the small file, and nothing is read. */
    fun send(): Result {
        if (!book.connected) return Result.NOT_CONNECTED
        if (book.gone) return Result.GONE
        settle()
        if (index.waiting() == 0 && !time.holding) return Result.OK
        val items = cloud.list()
        settle()
        stillOurs(items)?.let { return it }
        return write(false)
    }

    private fun read(items: List<CloudStore.Item>): Result? {
        settle()
        more = false
        val lost = book.lost != 0L
        fun mine(f: CloudStore.Item) = CloudFiles.slotIn(f.name) == book.slot
        if (lookAgain) { lookAgain = false; book.read.clear() }
        // Somebody whose lists were waiting is here now.
        if (book.waitingFor.any { c -> book.people.local(c)?.let { lists.get("profile/$it") }?.deleted == false }) { book.waitingFor.clear(); book.read.clear() }
        val now = clock()
        val files = items.filter { f -> CloudFiles.slotIn(f.name)?.let { it != book.slot } == true && f.id != book.fullId && f.id != book.newId && now - f.modified <= SILENT_MS }.sortedByDescending { it.modified }
            .let { others -> if (lost) items.filter(::mine) + others else others }
        val wait = HashSet<String>()
        if (files.size > CloudFiles.MAX_FILES) log("cloud files over the limit")
        val merge = CloudMerge(index, lists::get, book.people, hub(), now) { lists.all().filter { !it.deleted && it.key.startsWith("profile/") }.map { Json.s(Json.parseObj(it.value), "name").orEmpty() } }
        val done = LinkedHashMap<String, String>()
        for (f in files.take(CloudFiles.MAX_FILES)) {
            if (f.md5 != null && !(lost && mine(f)) && book.read[f.id] == f.md5 && now < (book.later[f.id] ?: Long.MAX_VALUE)) continue
            val b = try { cloud.read(f.id, CloudFiles.MAX_PACKED) } catch (e: CloudError.Missing) { continue
            } catch (e: CloudError.Broken) { log("cloud file too big"); f.md5?.let { done[f.id] = it }; continue }
            // The download has to be the version that was listed; if not, the next check looks again.
            if (f.md5 != null && GoogleDrive.md5(b) != f.md5) continue
            when (val r = CloudFiles.readTv(b)) {
                is CloudFiles.Read.TooNew -> return Result.UPDATE
                is CloudFiles.Read.Skip -> log("cloud file " + r.why)
                is CloudFiles.Read.Ok -> if (r.value.home == book.home && r.value.slot == CloudFiles.slotIn(f.name)) {
                    merge.add(f.id, r.value)
                    if (lost && mine(f)) wait += (r.value.records.map { it.key } + r.value.marks.keys).mapNotNull { CloudKind.person(it) }
                }
            }
            f.md5?.let { done[f.id] = it }
        }
        if (done.isEmpty() && files.none { it.md5 == null }) { if (lost && files.none(::mine)) found(); book.read.keys.retainAll(items.map { it.id }.toSet()); return null }
        val p = merge.plan(if (hub()) (CloudMerge.HUB_ROOM - lists.waitingForHub()).coerceAtLeast(0) else Int.MAX_VALUE)
        more = p.more
        // The index first: if the app dies between the two, the compare at the next start finds what the store is missing.
        p.saw.forEach(index::saw)
        for ((k, m) in p.marks) { if (index.sawMarks(k, m)) redo += k }
        if (p.merge.isNotEmpty()) lists.merge(p.merge, hub())
        // All of this TV's own were read, and nothing in them waits: for room at the hub, or for a person. (A person who doesn't come in a day isn't waited for.)
        if (lost && files.filter(::mine).all { it.id in done && it.id !in p.unread } && (p.waitingFor.none { it in wait } || now - book.lost > DAY_MS)) found()
        settle()
        for ((k, v) in done) { if (k !in p.unread) book.read[k] = v; p.later[k]?.let { book.later[k] = it } ?: book.later.remove(k) }
        book.read.keys.retainAll(items.map { it.id }.toSet()); book.later.keys.retainAll(book.read.keys)
        book.waitingFor += p.waitingFor
        save()
        return null
    }

    /** What was lost is back, as far as it can be: every list is written from its marks again, and this TV may write its files. */
    private fun found() { book.lost = 0; redo += index.markKeys() }

    // ---------------------------------------------------------------- saving

    private fun write(quiet: Boolean): Result {
        settle()
        if (book.lost != 0L) { save(); return Result.OK } // an emptier file would take the place of the only one that has it all
        if (time.sure() == null) return Result.OK // not a word before the time is known; it all still waits
        index.gc(clock())
        val now = clock()
        val full = quiet && (!book.fullMade || book.lastFull == 0L || index.sinceFull() > FOLD_AT || now - book.lastFull > FOLD_MS)
        if (index.waiting() == 0 && !full && !(quiet && book.newStale)) { book.lastOk = now; save(); return Result.OK }
        if (book.fullId.isEmpty() || book.newId.isEmpty()) { val ids = cloud.newIds(2); book.fullId = ids[0]; book.newId = ids[1]; book.fullMade = false; book.newMade = false; save() }
        var tooBig = false
        if (full) {
            val b = index.batch(true)
            val body = body(b, now, shrink = true)
            // Too much for another TV to accept: said, and the small file still carries what changed since the last full one.
            if (body == null) { log("cloud file too big to send"); tooBig = true }
            else { put(true, body); index.sent(b, full = true); book.lastFull = now; book.newStale = true; save() }
        }
        if (tooBig && index.waiting() == 0) { save(); return Result.TOO_BIG }
        // After a full file the small one is written nearly empty. Cut off in between, items are simply in both.
        if (!full || tooBig || book.newMade || index.waiting() > 0) {
            val b = index.batch(false)
            val body = body(b, now, shrink = false)
            if (body == null) { if (!tooBig) log("cloud file too big to send"); save(); return Result.TOO_BIG }
            put(false, body)
            index.sent(b, full = false)
        }
        if (tooBig) { save(); return Result.TOO_BIG }
        book.newStale = false
        book.lastOk = now; save()
        return Result.OK
    }

    private fun put(full: Boolean, body: ByteArray) {
        val name = CloudFiles.name(book.slot, full)
        fun made() = if (full) book.fullMade else book.newMade
        fun mark(on: Boolean) { if (full) book.fullMade = on else book.newMade = on }
        fun id() = if (full) book.fullId else book.newId
        var it: CloudStore.Item? = null
        if (made()) try { it = cloud.update(id(), body) } catch (e: CloudError.Missing) {
            // This TV's file was taken away while the home is still there: made again, under a new id, with everything in it.
            mark(false); val fresh = cloud.newIds(1).single(); if (full) book.fullId = fresh else book.newId = fresh; book.lastFull = 0; save()
        }
        val item = it ?: try { cloud.create(id(), name, body) } catch (e: CloudError.Missing) {
            // Made by a try whose answer never came, and in the owner's bin since.
            val fresh = cloud.newIds(1).single(); if (full) book.fullId = fresh else book.newId = fresh; save(); cloud.create(fresh, name, body)
        }
        if (item.md5 != null && item.md5 != GoogleDrive.md5(body)) throw CloudError.Broken() // not what was sent: it stays waiting
        mark(true)
    }

    /**
     * The file for [b], with values from the store. [shrink]: when it's more than another TV would accept, history that trims
     * itself anyway is left out. Never a delete mark of anything else: without it the item could come back.
     */
    private fun body(b: CloudIndex.Batch, now: Long, shrink: Boolean): ByteArray? {
        val records = ArrayList<Record>(b.entries.size)
        for ((k, e) in b.entries) {
            if (e.dead) { records += Record(k, null, e.t, e.o); continue }
            // Only the value the index means, with the index's time (a hub may have moved its own copy's by a little). One the
            // store no longer has is in the file it came from.
            val r = book.people.localKey(k)?.let(lists::get)?.let { CloudFiles.clean(it.copy(key = k)) } ?: continue
            // A person is always in it (where a hub decides about them, as the hub has them): their lists are no use without.
            if (CloudIndex.hash(r) == e.h) records += r.copy(ts = e.t, origin = e.o) else if (CloudKind.of(k) == CloudKind.PROFILE && !r.deleted) records += r
        }
        book.gen++
        fun make(r: List<Record>) = CloudFiles.tv(CloudFiles.Tv(book.home, book.slot, book.gen, now, app, r, b.marks))
        make(records)?.let { return it }
        if (!shrink) return null
        make(records.filterNot { CloudKind.isHistory(it.key) })?.let { log("cloud file trimmed"); return it }
        return null
    }

    companion object {
        private const val DAY_MS = 86_400_000L
        /** A TV not heard from for this long is ignored until it writes again. */
        const val SILENT_MS = 180 * DAY_MS
        const val FOLD_AT = 200
        const val FOLD_MS = 7 * DAY_MS
        const val MAX_LIST = 16_000
        /** Long enough for a TV that's on to have sent its marks, and this one to have read them. */
        const val WAIT_MS = 60 * 60_000L
        private const val MAX_HOME = 4_096
        /** [me.proctor.shieldplayer.sync.RecordStore.gc]. */
        private const val STORE_KEEPS_MS = 30 * DAY_MS
    }
}
