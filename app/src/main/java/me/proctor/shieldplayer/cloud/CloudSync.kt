package me.proctor.shieldplayer.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.proctor.shieldplayer.ErrorLog
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Record
import me.proctor.shieldplayer.sync.RecordStore
import me.proctor.shieldplayer.sync.SyncClient
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** What Settings says about Google Drive (build spec, section 8). [OFF], [CODE] and [CHOOSING] are the screens' own. */
enum class CloudState { OFF, CODE, CHOOSING, SAVING, ON, WAITING, SIGN_IN, FULL, GONE, OTHER_HOME, UPDATE, TOO_BIG,
    /** Deleting the copy stopped halfway. */
    DELETING;
    /** Google isn't asked anything until somebody here has done something about it. */
    val stopped get() = this == OFF || this == CODE || this == CHOOSING || this == SIGN_IN || this == GONE || this == OTHER_HOME || this == UPDATE || this == DELETING
}

/**
 * 1.51: Google Drive on this TV, from the moment a household turned it on until it's turned off. [CloudRun] knows how;
 * [CloudPace] knows when; this puts them beside the store and the hub sync, and says how it's going ([status]).
 *
 * There isn't one while Drive is off, and then the store, the clock and the hub sync have nobody to tell.
 *
 * Nothing at home waits for Google. The hub's sync and the store call in here ([changed], [hub]) and get an answer from this
 * TV's own memory. One thing at a time talks to Google ([busy]); joining a hub needs that same turn, so it takes it: a
 * call under way is left behind at once ([Line]) and tried again later.
 *
 * Read from flash only when first needed ([run]): a few seconds after Home is drawn, or before that when the hub has something new.
 */
class CloudSync(
    private val store: RecordStore,
    private val clock: TrustedClock,
    private val pace: CloudPace,
    private val kept: Kept,
    private val app: String,
    private val host: Host,
    /** Where the copy is. The function it's given takes the time in each good answer, and how long that answer took. */
    drive: ((Long, Long) -> Unit) -> CloudStore,
) {
    /** The rest of the app, as this sees it. None of these may block, but for [keepStore], which writes to flash. */
    interface Host {
        /** The hub this TV is joined to, or its own; null without one. */
        val hubId: String?
        /** Something waits for the hub. */
        fun wakeSync()
        /** The lists changed under the app: it reads them again. */
        fun listsChanged()
        /** Somebody deleted the copy on another TV: this one is to be turned off. Not to be done on this thread. */
        fun copyDeleted() {}
        /** The store is on flash when this returns. */
        fun keepStore()
        /** An error's kind or a fixed word, never what a message says. */
        fun log(what: String) = what.let { ErrorLog.add("cloud", it) }
    }

    /** What's remembered between runs: the index, and the rest ([CloudBook]). On the TV that's [OnFlash]. */
    interface Kept {
        fun load(index: CloudIndex)
        /** What changed in it since the last time. */
        fun save(index: CloudIndex)
        fun book(): String?
        fun book(json: String)
    }
    class OnFlash(private val dir: File) : Kept {
        private val file = CloudIndexFile(dir)
        private val state = File(dir, "state.json")
        override fun load(index: CloudIndex) = file.load(index)
        override fun save(index: CloudIndex) = file.flush(index)
        override fun book() = if (state.isFile) state.readText() else null
        override fun book(json: String) {
            dir.mkdirs()
            val tmp = File(dir, "state.json.tmp")
            FileOutputStream(tmp).use { it.write(json.toByteArray()); it.fd.sync() }
            if (!tmp.renameTo(state)) throw java.io.IOException("not kept")
        }
    }

    data class Status(val state: CloudState, /** When all was last read and saved; 0 never. */ val lastOk: Long = 0)
    /** How [turnOn] went. Nothing was sent, except with [ON]. */
    enum class On { ON, /** The folder has a home already, belongs to another account than before, or this TV has been on another household's hub: ask who is who first. */ ASK_WHO, GONE, UPDATE }

    private val said = MutableStateFlow(Status(CloudState.OFF))
    val status: StateFlow<Status> get() = said

    private val line = Line(drive { t, took -> learn(t, TrustedClock.From.GOOGLE, took) })
    private val guard = CoroutineExceptionHandler { _, e -> host.log(e.javaClass.simpleName) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + guard)
    /** Held by whoever does something that must not overlap: a check, a send, turning on or off, or a hub join. */
    private val busy = ReentrantLock()
    internal val index = CloudIndex()
    internal var book = CloudBook(); private set
    private val lists = Lists()

    // ---------------------------------------------------------------- the clock

    private val clockTurn = Any()
    @Volatile private var closed = false
    /** Not once it's off: an answer still on its way mustn't teach the clock then. */
    private fun learn(t: Long, from: TrustedClock.From, took: Long) = synchronized(clockTurn) { if (!closed) clock.learn(t, from, took) }

    // ---------------------------------------------------------------- the store

    private val gate = Any()
    @Volatile private var ready = false
    private val early = ArrayList<Pair<Record, Boolean>>()

    /** For [RecordStore.onChanged]: inside the store's lock, so nothing here waits for anything that could want the store. */
    fun changed(records: List<Record>, local: Boolean) = quietly {
        if (closed) return@quietly
        for (r in records) if (ready || !tooEarly(r, local)) loaded!!.changed(r, local)
        soon()
    }

    /** Before the rest is read from flash: remembered with the two clocks as they are now, and looked at then. */
    private fun tooEarly(r: Record, local: Boolean): Boolean = synchronized(gate) {
        if (ready) return false
        if (r.origin == store.deviceId && !lists.writing) clock.hold(r, local)
        early += r to local
        true
    }

    /** True on a thread that's writing to the store for the engine: that's nobody using the TV, and the hub is told by [after]. */
    val writing: Boolean get() = lists.writing

    /** The store as the engine sees it, and whether what it wrote matters to anybody. */
    private inner class Lists : CloudLists {
        private val s = StoreLists(store)
        private val mine = ThreadLocal<Boolean>()
        val writing get() = mine.get() == true
        /** Something to show changed; and something waits for the hub that nobody else will tell it about. */
        val shown = AtomicBoolean(); val wrote = AtomicBoolean()
        private inline fun <T> writes(f: () -> T): T { val was = mine.get(); mine.set(true); try { return f() } finally { if (was == null) mine.remove() else mine.set(was) } }

        override fun get(key: String) = s.get(key)
        override fun all() = s.all()
        override fun still(r: Record, f: () -> Unit) = s.still(r, f)
        override fun waitingForHub() = s.waitingForHub()
        override fun merge(records: List<Record>, forHub: Boolean) = writes { s.merge(records, forHub); shown.set(true); wrote.set(true) }
        override fun replace(old: Record, new: Record, forHub: Boolean) = writes { s.replace(old, new, forHub).also { if (it) { shown.set(true); wrote.set(true) } } }
        override fun change(key: String, change: (Record?) -> Pair<String?, Long>?) = writes {
            s.change(key) { have -> change(have)?.also { (v, _) -> wrote.set(true); if (codes(v) != codes(have?.value)) shown.set(true) } }
        }
        /** What's at [key] stays, and loses to anything the copy has of it. */
        fun givesWay(key: String) { s.get(key)?.takeIf { !it.deleted }?.let { r -> writes { s.replace(r, r.copy(ts = minOf(r.ts, me.proctor.shieldplayer.sync.Teams.LONG_AGO)), forHub = false) } } }
        /** The marks beside a list are nothing to look at. */
        private fun codes(v: String?) = Json.parseObj(v)?.get("codes")
    }

    // ---------------------------------------------------------------- reading and saving what's remembered

    private val loading = Any()
    /** There, but still being compared with the store: only [changed] may use it. */
    @Volatile private var loaded: CloudRun? = null
    @Volatile private var opened: CloudRun? = null
    /** The engine, read from flash the first time. Never call it holding the store's lock. */
    internal fun run(): CloudRun = opened ?: synchronized(loading) {
        opened ?: run {
            kept.load(index)
            book = CloudBook.from(kept.book())
            val r = CloudRun(line, lists, index, book, clock, app, store.deviceId, { host.hubId != null }, ::keep, host::log)
            // First of all who is who: a join may have been cut off.
            r.finishMove(); waitsForWho = offHere() && (book.apart || otherHub())
            if (!waitsForWho) r.lookForLoss()
            loaded = r
            while (true) {
                val some = synchronized(gate) { early.toList().also { early.clear(); if (it.isEmpty()) ready = true } }
                if (some.isEmpty()) break
                for ((x, local) in some) r.changed(x, local)
            }
            if (!waitsForWho) r.compare()
            opened = r
            if (said.value.state != CloudState.OFF) say(if (book.deleting) CloudState.DELETING else if (book.gone) CloudState.GONE else if (book.apart) CloudState.OTHER_HOME else said.value.state)
            r
        }
    }

    /**
     * Drive was off here and this TV has been on another hub since, where people get other ids. Beside the store the index would find everything of theirs missing. It isn't
     * looked at before somebody has said who is who ([turnOn]).
     */
    private var waitsForWho = false
    private fun offHere() = !book.connected && book.boundAccount.isNotEmpty()

    private var written = ""; private var writtenAt = 0L
    /** [CloudRun]'s own: the index, then the book. Flash is left alone when only the times of the last check moved, but for once in a while. */
    private fun keep() {
        if (closed) return
        kept.save(index)
        val now = book.toJson(); val matters = now.replace(TIMES, "")
        if (matters == written && System.nanoTime() / 1_000_000 - writtenAt < TIMES_MS) return
        kept.book(now)
        written = matters; writtenAt = System.nanoTime() / 1_000_000
    }

    @Volatile private var soon: Job? = null
    /** Runs its argument a moment from now, or not at all if it's called again before that. Tests do it at once, or when they choose. */
    internal var later: (() -> Unit) -> Unit = { f -> soon?.cancel(); soon = scope.launch { delay(SAVE_MS); f() } }
    /** A moment after a change, as the store's own save. */
    private fun soon() {
        if (!ready || closed) return
        later { if (!closed) { val r = run(); r.settle(); r.save(); after() } }
    }

    /** What the engine did to the store is passed on: to the screen, the hub and Google. */
    private fun after() {
        if (lists.shown.getAndSet(false)) host.listsChanged()
        if (lists.wrote.getAndSet(false) && host.hubId != null && store.dirtyCount() > 0) host.wakeSync()
        if (waits()) pace.changed()
    }
    /** Something is to be sent, and may be. */
    private fun waits() = book.lost == 0L && (index.waiting() > 0 || clock.holding)

    // ---------------------------------------------------------------- beside the hub sync

    /** Nothing that goes wrong for Drive goes wrong for the hub sync, a join, or a press. */
    private inline fun quietly(f: () -> Unit) { try { f() } catch (e: Exception) { host.log(e.javaClass.simpleName) } catch (e: OutOfMemoryError) { host.log(e.javaClass.simpleName) } }

    val hub: SyncClient.Cloud = object : SyncClient.Cloud {
        /** A sync since the start has gone over every list. */
        @Volatile private var all = false

        override fun askFirst(waiting: List<Record>) = !closed && waiting.isNotEmpty() && (clock.sure() == null || waiting.any(::isList))

        override fun answered(hubNow: Long, took: Long) = quietly {
            learn(hubNow, TrustedClock.From.HUB, took)
            if (clock.holding && !closed) run().settle()
        }

        override fun synced(hubNow: Long, took: Long, sent: List<Record>, back: List<Record>, asked: Boolean): Boolean {
            if (closed) return false
            quietly {
                learn(hubNow, TrustedClock.From.HUB, took)
                if (opened != null || asked || sent.isNotEmpty() || back.isNotEmpty()) {
                    val r = run()
                    r.hubSays(back)
                    // Also a list this TV changed again while the answer was on its way: it kept its own, and would send that over the hub's.
                    r.hubOffers(if (asked) back else back.filter { isList(it) && store.get(it.key) != it })
                    if (!asked) {
                        r.hubHas(theHubHas(sent, back))
                        r.settle()
                    }
                    if (back.isNotEmpty() || sent.isNotEmpty()) soon()
                }
            }
            return kotlin.math.abs(clock.now() - hubNow) <= TrustedClock.SLACK_MS + took
        }

        /** The episode lists as they are after the sync, all read in one go, less those still waiting. Only those it was about, after the first time. */
        private fun theHubHas(sent: List<Record>, back: List<Record>): List<Record> {
            val keys = if (all) (sent + back).filter(::isList).map { it.key }.distinct() else null
            val (r, waiting) = synchronized(store) { (keys?.mapNotNull(store::get) ?: store.live("p/")) to store.dirtyRecords() }
            all = true
            val not = waiting.mapTo(HashSet()) { it.key }
            return r.filter { it.key !in not && isList(it) }
        }

        override fun joinStarts() {
            if (closed) return
            takeTurn()
            quietly { all = false; run().joinStarts(); otherHome() }
        }
        override fun beforeRename(moved: Map<String, String>) { if (busy.isHeldByCurrentThread) quietly { run().beforeRename(moved) } }
        override fun afterRename(remote: List<Record>) { if (busy.isHeldByCurrentThread) quietly { run().afterRename(remote) } }
        override fun joinEnds() {
            if (!busy.isHeldByCurrentThread) return
            // The store first: a book that says the renaming is done, beside a store from before it, would take this TV's people for gone.
            try { quietly { host.keepStore() }; quietly { run().joined() } } finally { busy.unlock() }
        }
    }
    private fun isList(r: Record) = CloudKind.of(r.key) == CloudKind.MARKS

    /** What the engine changed in the store during a hub sync or a join, once that's over. */
    fun hubDone() = quietly { if (!closed && opened != null) after() }

    /** The hub this TV is on is moving to [now] (it proved itself with this TV's own key), or this TV becomes the hub: the same home. To be said before [Host.hubId] is that hub, or a check in between would take it for somebody else's. */
    fun hubMoved(now: String) = quietly { if (closed) return@quietly; val r = run(); if (book.boundHub != now && book.nextHub != now) { book.nextHub = now; r.save() } }

    /**
     * This TV joined another hub than the one its Google copy belongs to (or its first): maybe another household's. Nothing goes
     * either way until somebody here has said so, also when it leaves that hub again: its lists are in this TV's by then.
     */
    private fun otherHome(): Boolean {
        val h = host.hubId
        if (h != null && h == book.nextHub) { book.boundHub = h; book.nextHub = "" }
        if (h != null && h != book.boundHub && !book.apart) { book.apart = true; run().save() }
        if (book.apart) say(CloudState.OTHER_HOME)
        return book.apart
    }

    /** Since it was last on, this TV has joined, left or changed a hub. While Drive is off nobody notes that, and it may have been another household's. */
    private fun otherHub() = book.boundAccount.isNotEmpty() && host.hubId.orEmpty().let { it != book.boundHub && it != book.nextHub }

    /** The hub [id] isn't the one this TV's copy belongs to, and nobody has said it's all one household. Reads flash the first time. */
    fun anotherHome(id: String?): Boolean { run(); return book.apart || id != null && id != book.boundHub && id != book.nextHub }

    /** "It's one household": the hub this TV is on now and its Google copy belong together. (The other answer is [turnOff] without sending.) */
    fun sameHousehold() {
        val r = run(); book.boundHub = host.hubId.orEmpty(); book.nextHub = ""; book.apart = false; r.save()
        if (said.value.state == CloudState.OTHER_HOME) say(if (book.gone) CloudState.GONE else CloudState.SAVING)
        pace.now()
    }

    // ---------------------------------------------------------------- on and off

    /**
     * Somebody here turned Drive on and has signed in. Blocks, for Google. [who]: the answer to who is who; null when nobody has
     * been asked. [again]: start over after the copy was deleted. The caller has already set [RecordStore.onChanged].
     */
    fun turnOn(who: People?, again: Boolean = false, stopped: () -> Boolean = { false }): On = busy.withLock {
        val r = run()
        val was = said.value
        // What [CloudRun.connect] does to the book is for the account it was tried with. When that isn't this TV's own, nothing of it may stay.
        val before = book.toJson(); val own = book.boundAccount
        var account: String? = null
        fun stranger() = own.isNotEmpty() && account != own
        fun undo() { if (stranger()) { book.read(before); r.save() }; said.value = was }
        try {
            account = fingerprint(line.account().id)
            if (who == null && (book.apart || otherHub() || (book.boundAccount != account && (book.boundAccount.isNotEmpty() || line.list().any { it.name == CloudFiles.HOME })))) return On.ASK_WHO
            say(CloudState.SAVING)
            // Who and where go into the book in the same save as "connected": closed right after it, the app would send what somebody chose to keep here.
            val ready = {
                if (stopped()) throw CloudError.Offline()
                if (who != null || !r.second) {
                    // "Me is Sam": from here on it's the Sam in the copy, by that name and color, however new this TV's "Me" is. (On a hub, the hub says who people are.)
                    who?.let { w -> if (host.hubId == null) for ((l, c) in w.same) if (book.people.same[l] != c) lists.givesWay("profile/$l"); book.people = w }
                    book.boundAccount = account!!; book.boundHub = host.hubId.orEmpty(); book.nextHub = ""; book.apart = false
                }
            }
            when (r.connect(host.hubId, again, ready)) {
                CloudRun.Result.OK -> {}
                CloudRun.Result.GONE -> { if (stranger()) undo() else say(CloudState.GONE); return On.GONE }
                else -> { if (stranger()) undo() else say(CloudState.UPDATE); return On.UPDATE }
            }
            // Another TV made the household's copy in the same moment. There may be a Sam on both, and only somebody here can say.
            if (who == null && r.second) { book.signedOut(); r.save(); said.value = was; return On.ASK_WHO }
            if (waitsForWho) { waitsForWho = false; r.lookForLoss() }
            if (who != null) r.decided(who) else r.compare()
            r.save(); after(); pace.now()
            On.ON
        } catch (e: Exception) { line.takeCut(); undo(); throw e
        } catch (e: OutOfMemoryError) { line.takeCut(); undo(); host.log(e.javaClass.simpleName); throw CloudError.NoMemory() }
    }

    /** From here on it runs by itself. After a restart, or [turnOn]. */
    fun start() { begin(); scope.launch { loop() } }
    /** [start], for a test that takes each [step] itself. */
    internal fun begin() { pace.fresh(); pace.wake = { wake.trySend(Unit) }; if (said.value.state == CloudState.OFF) say(CloudState.ON) }

    /** Off on this TV: what waits is sent if Google answers ([send]), and this TV keeps its lists. Blocks. The caller forgets the sign-in. */
    fun turnOff(send: Boolean = true) {
        takeTurn()
        val enough = scope.launch { delay(OFF_MS); line.cut() } // somebody is waiting on the TV
        try { try { run().turnOff(send && !otherHome()) } finally { close() } } finally { enough.cancel(); busy.unlock() }
        said.value = Status(CloudState.OFF)
    }

    /** Whoever turned it on just now made the copy: nothing was in that account. */
    val madeCopy: Boolean get() = opened?.made == true

    /** [CloudRun.deleteCopy], holding everybody else off. Blocks. The caller turns Drive off here afterwards. */
    fun deleteCopy(mark: Boolean = true) {
        takeTurn()
        try { run().deleteCopy(mark) } catch (e: CloudError) { line.takeCut(); if (book.deleting) say(CloudState.DELETING); throw e
        } catch (e: OutOfMemoryError) { host.log(e.javaClass.simpleName); if (book.deleting) say(CloudState.DELETING); throw CloudError.NoMemory() } finally { busy.unlock() }
    }

    /** Whoever is waiting for an answer from Google right now stops waiting: it counts as no answer. */
    fun dontWait() { line.cut(); line.uncut() }

    /** Stops, without a word to anybody. The clock is the TV's own again, also when Drive was never on and Google was only asked something. */
    fun close() { synchronized(clockTurn) { closed = true; clock.reset() }; pace.wake = null; scope.cancel(); line.close() }

    /** For the time of [f] nobody gets an answer from Google: whoever is waiting for one stops, so [f] can have their turn. */
    fun <T> hurry(f: () -> T): T { line.cut(); try { return f() } finally { line.uncut() } }
    /** [busy], without waiting for an answer from Google that somebody else is waiting for. */
    private fun takeTurn() = hurry { busy.lock() }

    // ---------------------------------------------------------------- one thing after another

    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Does what's due now, if anything. How long until something may be ([CloudPace.NEVER]: until something happens); 0 when it did something. */
    internal fun step(): Long {
        val n = pace.next()
        if (n.what == null) return n.waitMs
        return try { if (turn(n.what)) 0 else CloudPace.NEVER } catch (e: CancellationException) { throw e } catch (e: Exception) { wrong(e) } catch (e: OutOfMemoryError) { wrong(e) }
    }
    /** Nothing Google said: this TV's own trouble. It's tried again like any other, and Settings doesn't go on saying all is well. */
    private fun wrong(e: Throwable): Long { host.log(e.javaClass.simpleName); if (pace.failed() >= 2 && !said.value.state.stopped) say(CloudState.WAITING); return 0 }

    private suspend fun loop() {
        while (!closed) {
            val n = step()
            if (n > 0) if (n == CloudPace.NEVER) wake.receive() else withTimeoutOrNull(n) { wake.receive() }
        }
    }

    /** One check or one send. False: nothing more until somebody does something. */
    private fun turn(what: CloudPace.Do): Boolean = busy.withLock {
        if (closed) return false
        val r = run()
        if (book.deleting) { say(CloudState.DELETING); return false }
        if (otherHome() || said.value.state.stopped) return false
        try {
            val save = pace.mayWrite()
            val end = if (what == CloudPace.Do.CHECK) r.check(quiet = !pace.isPlaying, save = save) else r.send()
            when (end) {
                CloudRun.Result.OK -> if (clock.sure() == null) { if (pace.failed() >= 2) say(CloudState.WAITING) } // Google answered, but not what time it is
                    else { pace.done(what, waits(), save); if (save) say(CloudState.ON) }
                CloudRun.Result.TOO_BIG -> { pace.done(what, false); say(CloudState.TOO_BIG) }
                CloudRun.Result.GONE -> { say(CloudState.GONE); if (r.deletedThere) host.copyDeleted() }
                CloudRun.Result.UPDATE -> say(CloudState.UPDATE)
                CloudRun.Result.NOT_CONNECTED -> say(CloudState.GONE)
            }
            if (r.more) pace.more()
        } catch (e: CloudError) {
            if (line.takeCut()) pace.cutShort() else {
                host.log(e.kind)
                when (e) {
                    is CloudError.SignInEnded -> say(CloudState.SIGN_IN)
                    is CloudError.Full -> { pace.noWrites(); say(CloudState.FULL) }
                    // One miss is nothing to talk about.
                    else -> if (pace.failed(when (e) { is CloudError.Offline -> e.waitMs; is CloudError.SlowDown -> e.waitMs; is CloudError.Blocked -> 60 * 60_000L; else -> 0 }) >= 2) say(CloudState.WAITING)
                }
            }
            r.save() // what a check that was cut off had already read stays read
        }
        after()
        return !said.value.state.stopped
    }

    private fun say(s: CloudState) { val n = Status(s, if (ready) book.lastOk else 0); if (said.value != n) said.value = n }

    /**
     * Google's calls, one at a time, on a thread of their own. When something at home needs the turn ([cut] to [uncut]), whoever waits
     * for an answer stops waiting at once, as if there were no network. The call itself ends when it ends, and the
     * next one waits for that, so an old file never lands on top of a newer one.
     */
    internal class Line(private val to: CloudStore) : CloudStore {
        private val thread = ThreadPoolExecutor(1, 1, 2, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "google-drive").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }
        private var now: CompletableFuture<*>? = null
        private var wasCut = false
        private var cuts = 0
        @Synchronized fun cut() { cuts++; if (now?.completeExceptionally(CloudError.Offline()) == true) wasCut = true }
        @Synchronized fun uncut() { cuts-- }
        /** Whether the last call that failed did so for [cut]. */
        @Synchronized fun takeCut() = wasCut.also { wasCut = false }
        fun close() { cut(); thread.shutdown() }

        private fun <T> call(f: () -> T): T {
            val r = CompletableFuture<T>()
            synchronized(this) {
                if (cuts > 0) { wasCut = true; throw CloudError.Offline() }
                wasCut = false; now = r
                thread.execute { if (!r.isDone) try { r.complete(f()) } catch (e: Throwable) { r.completeExceptionally(e) } }
            }
            try { return r.get() } catch (e: ExecutionException) { throw e.cause ?: e } catch (e: InterruptedException) { throw CloudError.Offline() }
        }
        override fun list() = call { to.list() }
        override fun read(id: String, maxBytes: Int) = call { to.read(id, maxBytes) }
        override fun newIds(n: Int) = call { to.newIds(n) }
        override fun create(id: String, name: String, body: ByteArray) = call { to.create(id, name, body) }
        override fun update(id: String, body: ByteArray) = call { to.update(id, body) }
        override fun delete(id: String) = call { to.delete(id) }
        override fun account() = call { to.account() }
    }

    companion object {
        private const val SAVE_MS = 400L
        /**
         * A hub join is about to rename people ([moved]; [lived]: who was here as it began) while Drive is off here. Who they are in the copy goes along, as it does while it's on; without that this TV, back on, reads its
         * own renaming as them having deleted everything, and says so to every other TV.
         */
        fun movedWhileOff(kept: Kept, moved: Map<String, String>, lists: CloudLists, lived: Set<String>) {
            val book = CloudBook.from(kept.book()); if (book.boundAccount.isEmpty()) return
            val index = CloudIndex().also(kept::load)
            if (book.moving.isNotEmpty() || book.livedBefore.isNotEmpty()) book.finishMove(lists, index) // an earlier one that was cut off
            val real = moved.filter { (a, b) -> a != b }
            book.peopleBefore = book.people; book.moving = real; book.livedBefore = lived
            book.people = book.people.moved(real) { c -> index.get("profile/$c")?.dead == false }
            kept.book(book.toJson())
        }
        /** That join is over. Left out when the app was closed in the middle: then the next start does it ([CloudBook.finishMove]). */
        fun joinedWhileOff(kept: Kept, lists: CloudLists) {
            val book = CloudBook.from(kept.book()); if (book.moving.isEmpty() && book.livedBefore.isEmpty()) return
            book.finishMove(lists, CloudIndex().also(kept::load)); kept.book(book.toJson())
        }
        /** How an account is remembered: enough to know it again. */
        fun fingerprint(accountId: String) = CloudFiles.sha(accountId).take(16)
        /** The longest turning off tries to send what waits. */
        const val OFF_MS = 15_000L
        private const val TIMES_MS = 15 * 60_000L
        private val TIMES = Regex("\"lastOk\":\\d+,|(?<=\"heard\":)[1-9]\\d*")
    }
}
