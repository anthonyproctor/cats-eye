package me.proctor.shieldplayer.cloud

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.proctor.shieldplayer.ErrorLog
import me.proctor.shieldplayer.PinHash
import me.proctor.shieldplayer.sync.Profile
import me.proctor.shieldplayer.sync.Profiles
import me.proctor.shieldplayer.sync.SyncManager

/**
 * 1.51: Google Drive turned on, off and deleted by somebody at the TV: which screen is up ([step]), and what each press does. The screens are ui/CloudUi.kt, the words
 * [CloudCopy], and the work [SyncManager]'s (cloudOn, cloudOff, cloudDelete).
 *
 * **Nothing is kept or sent before it's decided.** A sign-in lives in memory ([Seat]) until whose account it is and who is who have been answered; leaving at any
 * point before that leaves nothing behind. Everything that asks Google runs off the main thread, and a press never waits for it: what was left
 * behind ends by itself and changes nothing any more ([Go]).
 */
class CloudSetup(private val sync: SyncManager, private val scope: CoroutineScope, private val host: Host) {
    interface Host {
        fun toast(text: String)
        /** The people or their PINs changed. */
        fun changed()
        /** In the set-up guide: the people of the copy are on this TV. */
        fun arrived()
        /** In the set-up guide: type a name instead. */
        fun typeName()
    }

    sealed interface Step {
        /** One of these people's PINs first. */
        data class Pin(val people: List<Profile>) : Step
        data class Intro(val names: List<String>) : Step
        /** Something is going on. [button]: what a press (or Back) does about it. */
        data class Busy(val text: String, val sub: String?, val button: String) : Step
        data class Code(val code: GoogleSignIn.Code) : Step
        /** It didn't work out: what, why, and the way on ([again]). */
        class Trouble(val title: String, val body: String, val again: String?, val go: () -> Unit) : Step
        data class Found(val email: String?, val names: List<String>) : Step
        data class Nothing(val email: String?) : Step
        data class Who(val name: String, val favorites: Int, val there: List<String>, val options: List<CopyPerson>) : Step
        data class Whose(val email: String?, val people: List<Profile>, val picked: Set<String> = emptySet(), val told: Boolean = false) : Step
        /** This TV is on another hub than when Drive was last on: maybe another household's. */
        data class OtherHome(val names: List<String>) : Step
        data object WasDeleted : Step
        data object Newer : Step
        /** [again]: the PIN is typed a second time. [wrong]: the two weren't the same. */
        data class MakePin(val person: Profile, val again: Boolean = false, val wrong: Boolean = false, /** Tells two tries apart. */ val n: Int = 0) : Step
        data class Locked(val person: Profile) : Step
        data class Connected(val email: String?, val names: List<String>, /** Nothing was in that account before. */ val made: Boolean) : Step
        data object AskOff : Step
        data object AskDelete : Step
        data object Deleted : Step
    }

    /** The screen that's up; null: none. */
    var step by mutableStateOf<Step?>(null); private set
    /** "Step 3 of 5", over the screens of the set-up guide. */
    var stepLine: String? = null; private set
    private val guide get() = stepLine != null

    /** One go at something. Once [stopped], whatever it still brings is dropped. */
    private class Go { @Volatile var stopped = false }
    private var go = Go()

    /** A sign-in that isn't this TV's yet: its lasting token is only in memory. */
    private class Seat {
        private val kept = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val http = CloudBuild.http()
        val signIn = GoogleSignIn(CloudBuild.id, CloudBuild.secret, http, object : CloudVault {
            override fun get(name: String) = kept[name]
            override fun put(name: String, value: String): Boolean { kept[name] = value; return true }
            override fun forget(name: String) { kept.remove(name) }
        }, android.os.SystemClock::elapsedRealtime)
        val drive: CloudStore = GoogleDrive(signIn, http)
        var email: String? = null
        fun keepIn(v: CloudVault): Boolean = v.put(GoogleSignIn.REFRESH, kept[GoogleSignIn.REFRESH] ?: return false)
    }
    private var seat: Seat? = null
    /** Whose PIN this sign-in is for; null: it's to turn Drive on. */
    private var pinOf: Profile? = null
    /** Somebody has already said to start over after a delete. */
    private var over = false
    /** Somebody has said that the hub this TV is on now is the same household. */
    private var sameHome = false
    private var who: WhoIsWho? = null
    private val answers = LinkedHashMap<String, String?>()
    private var there = emptyList<CopyPerson>()
    /** Locked people still to be asked for a PIN. */
    private val locked = ArrayDeque<Profile>()
    private var firstPin = ""
    private var made = false

    private fun people() = Profiles(sync.store).list()
    private fun names() = people().map { it.name }
    val on: Boolean get() = CloudBuild.on && !me.proctor.shieldplayer.preview.Preview.active

    // ---------------------------------------------------------------- the ways in

    fun setUp() = begin { needPin { step = Step.Intro(names()) } }
    fun connectAgain() = begin { over = true; needPin { newCode() } }
    fun signInAgain() = begin { newCode() }
    /** A person whose PIN this TV doesn't know, on "Who's watching?" or in Settings. */
    fun locked(p: Profile) = begin { pinOf = p; step = Step.Locked(p) }
    fun askOff() = begin { step = Step.AskOff }
    fun askDelete() = begin { needPin { step = Step.AskDelete } }
    /** The set-up guide's "Get them from Google Drive". */
    fun fromGuide(line: String) = begin { stepLine = line; newCode() }

    private fun begin(f: () -> Unit) {
        if (!on) return
        leave(); f()
    }
    private var afterPin: (() -> Unit)? = null
    /** When anybody here has a PIN this TV can check, one of them says it's all right. */
    private fun needPin(f: () -> Unit) {
        val l = people().filter { it.pin.isNotEmpty() && it.pin != CloudFiles.PIN_SET }
        if (l.isEmpty()) f() else { afterPin = f; step = Step.Pin(l) }
    }
    /** False: that's nobody's PIN. */
    fun pin(typed: String): Boolean {
        val s = step as? Step.Pin ?: return false
        if (s.people.none { PinHash.hash(typed, it.id) == it.pin }) return false
        val f = afterPin; afterPin = null; f?.invoke()
        return true
    }

    /** All of it is over, and forgotten. */
    private fun leave() {
        go.stopped = true; go = Go()
        step = null; stepLine = null; seat = null; pinOf = null; over = false; sameHome = false; who = null; answers.clear(); there = emptyList(); locked.clear(); firstPin = ""; made = false; afterPin = null
    }

    /** Back, on whatever is up: always the quiet answer, one step. */
    fun back() {
        when (val s = step) {
            null -> {}
            is Step.Busy -> stop()
            is Step.Who -> if (answers.isEmpty()) step = Step.Found(seat?.email, there.map { it.name }) else { answers.remove(answers.keys.last()); ask() }
            is Step.MakePin -> if (s.again) { firstPin = ""; step = Step.MakePin(s.person, n = s.n + 1) } else pinLater()
            is Step.Connected -> done()
            else -> leave()
        }
    }

    // ---------------------------------------------------------------- work

    /** Runs [f] with the work done off the main thread; whatever goes wrong becomes a screen, with [again] as the way on. */
    private fun work(again: () -> Unit, title: String = "", f: suspend (Go) -> Unit) {
        go.stopped = true; val g = Go().also { go = it }
        scope.launch {
            val e = try { f(g); return@launch } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: CloudError) { e
            } catch (e: OutOfMemoryError) { CloudError.NoMemory() } catch (e: Exception) { ErrorLog.add("cloud", e.javaClass.simpleName); CloudError.Broken() }
            ErrorLog.add("cloud", e.kind)
            if (!g.stopped) step = Step.Trouble(title.ifEmpty { CloudCopy.problem(e) }, if (title.isEmpty()) CloudCopy.NOTHING_CONNECTED else CloudCopy.problem(e), CloudCopy.TRY_AGAIN, again)
        }
    }
    private suspend fun <T> io(f: () -> T): T = withContext(Dispatchers.IO) { f() }

    private var onStop: (() -> Unit)? = null
    /** The button of a [Step.Busy]. */
    fun stop() { val f = onStop; onStop = null; if (f != null) f() else leave() }

    fun newCode() {
        val s = Seat().also { seat = it }
        who = null; there = emptyList(); answers.clear(); sameHome = false // whoever the last account had is nobody in this one
        onStop = null; step = Step.Busy(CloudCopy.ASKING, null, CloudCopy.CANCEL)
        work(::newCode) { g ->
            val c = io { s.signIn.start() }
            if (g.stopped) return@work
            step = Step.Code(c)
            val o = io { s.signIn.await(c) { g.stopped } }
            if (g.stopped) return@work
            if (o == GoogleSignIn.Outcome.DONE) signedIn(s, g) else CloudCopy.ended(o).let { (t, b) -> step = Step.Trouble(t, b, CloudCopy.NEW_CODE, ::newCode) }
        }
    }

    /** Whose account it is, and what's in it. Nothing has been kept yet. */
    private suspend fun signedIn(s: Seat, g: Go) {
        step = Step.Busy(CloudCopy.LOOKING, null, CloudCopy.CANCEL)
        val (account, mem) = io { s.drive.account() to sync.cloudMemory() }
        if (g.stopped) return
        s.email = account.email
        val mine = CloudSync.fingerprint(account.id) == mem.account
        pinOf?.let { p -> step = if (mine) Step.MakePin(p) else Step.Trouble(CloudCopy.PIN_WRONG_ACCOUNT, CloudCopy.PIN_WRONG_BODY, CloudCopy.NEW_CODE, ::newCode); return }
        if (mine && !mem.apart && !guide) return save(s, null, over)
        // Its lists would mix with this home's hub. (A TV that has only left a hub has nobody's to mix with: just who is who.)
        if (mine && mem.apart && sync.onHub && !sameHome) { step = Step.OtherHome(names()); return }
        val copy = io { CloudPeek.lookWell(s.drive, sync.store::now, { g.stopped }) { for (i in 1..20) if (!g.stopped) Thread.sleep(250) } } ?: return
        if (g.stopped) return
        val here = people()
        there = copy.people; answers.clear()
        when (copy.home) {
            CloudPeek.Home.NEWER -> step = Step.Newer
            CloudPeek.Home.ON -> {
                who = WhoIsWho(here.map { p -> val l = sync.store.live("p/${p.id}/"); WhoIsWho.Here(p.id, p.name, l.count { "/fav/" in it.key }, l.size) }, copy.people, if (mine) mem.people else People(), sync.mode != SyncManager.Mode.NONE)
                if (copy.people.isEmpty()) save(s, who!!.people(answers), false) else step = Step.Found(s.email, copy.people.map { it.name })
            }
            else -> {
                over = over || copy.home == CloudPeek.Home.DELETED && sync.cloudStartsOver
                if (guide) step = Step.Nothing(s.email)
                // Another account than before: only whoever is picked goes there.
                else if (mem.account.isNotEmpty() && !mine) step = Step.Whose(s.email, here)
                else if (copy.home == CloudPeek.Home.DELETED && !over) step = Step.WasDeleted
                else save(s, if (copy.home == CloudPeek.Home.NONE && !mem.apart) null else People(), copy.home == CloudPeek.Home.DELETED)
            }
        }
    }

    // ---------------------------------------------------------------- answers

    /** "Yes, it's the same household". */
    fun sameHousehold() { val s = seat ?: return leave(); sameHome = true; onStop = null; work(::sameHousehold) { g -> signedIn(s, g) } }

    /** "Yes, use them", and then whoever here isn't known by name. */
    fun useThem() { answers.clear(); ask() }
    private fun ask() {
        val w = who ?: return leave()
        val h = w.next(answers)
        if (h != null) step = Step.Who(h.name, h.favorites, there.map { it.name }, w.options(answers)) else later(w.people(answers), false)
    }
    /** The one being asked about is [person] in the copy; null: someone else. */
    fun isWho(person: String?) { val w = who ?: return; val h = w.next(answers) ?: return; answers[h.id] = person; ask() }

    fun pick(id: String) { (step as? Step.Whose)?.let { s -> step = s.copy(picked = if (id in s.picked) s.picked - id else s.picked + id, told = false) } }
    fun picked() {
        val s = step as? Step.Whose ?: return
        if (s.picked.isEmpty()) { step = s.copy(told = true); return }
        later(People(left = s.people.map { it.id }.toSet() - s.picked), true)
    }
    fun startNew() { over = true; later(People(), true) }
    private fun later(p: People, again: Boolean) { val s = seat ?: return leave(); work({ later(p, again) }) { save(s, p, again) } }

    // ---------------------------------------------------------------- on

    /** Everything is answered: the sign-in is kept, Drive goes on, and the first save is waited for. "Connected" is only said after that. */
    private suspend fun save(s: Seat, p: People?, again: Boolean) {
        val g = go
        val dropped = who?.dropped.orEmpty()
        onStop = { leave(); sync.cloud?.dontWait() }
        step = Step.Busy(CloudCopy.saving(names().ifEmpty { there.map { it.name } }), null, CloudCopy.CANCEL)
        val r = io {
            if (g.stopped) return@io null
            val v = sync.cloudVault
            // Whatever comes of it but ON, the sign-in that was there before is there again, or none.
            val token = v.get(GoogleSignIn.REFRESH)
            fun back() { if (token != null) v.put(GoogleSignIn.REFRESH, token) else v.forget(GoogleSignIn.REFRESH) }
            if (!s.keepIn(v)) { back(); throw CloudError.Broken() }
            try { sync.cloudOn(p, again) { g.stopped }.also { if (it == CloudSync.On.ON) sync.cloudEmail = s.email else back() } } catch (e: Throwable) { back(); throw e }
        }
        if (g.stopped) return
        when (r) {
            null -> CloudCopy.ended(GoogleSignIn.Outcome.NOT_AVAILABLE).let { (t, b) -> step = Step.Trouble(t, b, null) {} }
            CloudSync.On.GONE -> step = Step.WasDeleted
            CloudSync.On.UPDATE -> step = Step.Newer
            // Somebody else's copy appeared since it was looked at: looked at again.
            CloudSync.On.ASK_WHO -> signedIn(s, g)
            CloudSync.On.ON -> {
                val c = sync.cloud ?: return leave()
                made = c.madeCopy
                onStop = { val inGuide = guide; leave(); if (!inGuide) host.toast(CloudCopy.STARTED) }
                (step as? Step.Busy)?.let { step = it.copy(sub = CloudCopy.SAVING_NOTE, button = CloudCopy.CLOSE) }
                sync.cloudPace.first()
                val st = withTimeoutOrNull(SAVE_MS) { c.status.first { it.state != CloudState.SAVING } }
                if (g.stopped) return
                if (st?.state != CloudState.ON) { step = Step.Trouble(CloudCopy.problem(CloudError.Offline()).takeIf { st == null || st.state == CloudState.WAITING } ?: CloudLine.of(st, 0, null, names()).text, CloudCopy.STARTED, null) {}; return }
                arrived(dropped)
            }
        }
    }

    private fun arrived(dropped: Set<String>) {
        locked.addAll(people().filter { it.pin == CloudFiles.PIN_SET })
        // The empty "Me" of a new TV goes, as when it joins a hub; but never the only one anybody can open.
        if (people().any { it.id !in dropped && it.pin != CloudFiles.PIN_SET }) for (id in dropped) if (sync.store.live("p/$id/").isEmpty()) sync.store.forget("profile/$id")
        host.changed()
        nextPin()
    }

    private fun nextPin() {
        firstPin = ""
        val p = locked.removeFirstOrNull()
        if (p != null) { step = Step.MakePin(p); return }
        if (pinOf != null) return leave()
        if (guide) { leave(); host.arrived() } else step = Step.Connected(seat?.email, names(), made)
    }
    fun pinLater() = nextPin()
    /** Four digits of a new PIN. Twice the same: it's made. */
    fun newPin(typed: String) {
        val s = step as? Step.MakePin ?: return
        if (!PinHash.isValidPin(typed)) return
        if (!s.again) { firstPin = typed; step = Step.MakePin(s.person, again = true, n = s.n + 1); return }
        if (typed != firstPin) { firstPin = ""; step = Step.MakePin(s.person, wrong = true, n = s.n + 1); return }
        Profiles(sync.store).setPin(s.person.id, PinHash.hash(typed, s.person.id))
        host.changed()
        if (pinOf != null) host.toast(CloudCopy.PIN_MADE)
        nextPin()
    }

    fun done() = leave()
    fun typeName() { leave(); host.typeName() }

    /** "Not my account", right after this TV made a copy there: all of it is taken out again, and the next code is for the right one. */
    fun notMine() {
        onStop = { sync.cloud?.dontWait() }
        step = Step.Busy(CloudCopy.UNDOING, null, CloudCopy.STOP)
        work(::notMine, CloudCopy.NOT_UNDONE) { g -> io { sync.cloudDelete(mark = false) }; if (!g.stopped) newCode() }
    }

    // ---------------------------------------------------------------- off

    fun turnOff() {
        onStop = { sync.cloud?.dontWait() }
        step = Step.Busy(CloudCopy.TURNING_OFF, CloudCopy.TURNING_OFF_BODY, CloudCopy.DONT_WAIT)
        work(::turnOff) { g -> io { sync.cloudOff() }; if (!g.stopped) { leave(); host.toast(CloudCopy.OFF_HERE) } }
    }

    /** "Leave it off", after the copy was deleted or started over: nothing is sent. */
    fun leaveOff() = begin { work(::leaveOff) { io { sync.cloudOff(send = false) }; host.toast(CloudCopy.OFF_HERE) } }

    fun delete() {
        onStop = { sync.cloud?.dontWait() }
        step = Step.Busy(CloudCopy.DELETING_NOW, null, CloudCopy.STOP)
        work(::delete, CloudCopy.NOT_DELETED) { g -> io { sync.cloudDelete() }; if (!g.stopped) step = Step.Deleted }
    }
    /** Settings' Try again, after a delete that stopped halfway. It was asked and answered then. */
    fun deleteAgain() = begin { needPin { delete() } }

    private companion object { const val SAVE_MS = 90_000L }
}
