package me.proctor.shieldplayer

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * The one place a provider stream connection is opened (1.16.2, review H1 and M1). Every player, a feed test and
 * the guide's preview reach the provider through a [GatedDataSource] tied to a [StreamSlot]. The slot is taken
 * with the login (the hub's lease, or this device's own login with no hub) and given back with it, so:
 *  - once a slot is released (the app left the screen, the player closed, the lease was lost), nothing on it can
 *    open a connection again: a late tune or a re-run effect gets an IOException instead of a stream;
 *  - only one user of a slot has connections open at a time. A second user waits briefly for the first to close
 *    (a hand over), and is refused if it doesn't, so a login never carries two streams from one slot.
 * One slot belongs to one login, so with a hub this is one connection per leased login. (1.17 cut pause and rewind
 * and Multiview, the other users this was built for; the rule stays for any second user.)
 */
class StreamSlot(val label: String) {
    private val lock = Object()
    @Volatile var held = true; private set
    private var owner: Any? = null
    private var open = 0

    class Refused(msg: String) : IOException(msg)

    /** 1.50: when a connection on it last closed (a channel change, a seek): the service may count that one for a while. 0: none has. */
    @Volatile var closedAt = 0L; private set

    /** Called before a connection opens. Throws [Refused] when the slot is gone or another user keeps it busy. */
    fun enter(user: Any, waitMs: Long = HANDOVER_MS, clock: () -> Long = System::currentTimeMillis) {
        synchronized(lock) {
            val until = clock() + waitMs
            while (true) {
                if (!held) throw Refused("stream slot released")
                if (owner == null || owner === user) { owner = user; open++; return }
                val left = until - clock()
                if (left <= 0) throw Refused("stream slot busy")
                try { lock.wait(left) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw Refused("interrupted") }
            }
        }
    }

    fun exit(user: Any) {
        synchronized(lock) {
            if (owner !== user || open == 0) return
            open--
            closedAt = System.currentTimeMillis()
            if (open == 0) { owner = null; lock.notifyAll() }
        }
    }

    init { HELD.incrementAndGet() }

    /** Gives the slot back: no connection may open on it after this. */
    fun release() { synchronized(lock) { if (held) HELD.decrementAndGet(); held = false; lock.notifyAll() } }

    /** For tests and diagnostics: how many connections are open, and for whom. */
    fun openCount(): Int = synchronized(lock) { open }
    fun ownerNow(): Any? = synchronized(lock) { owner }

    companion object {
        const val HANDOVER_MS = 2_500L
        private val HELD = java.util.concurrent.atomic.AtomicInteger()
        /** 1.17 (N2): slots taken and not yet given back, app-wide. Zero whenever the app is off screen. */
        fun heldNow(): Int = HELD.get()
    }
}

/** Wraps a provider data source so it opens only through [slot] (read when the connection opens). */
@UnstableApi
class GatedDataSource(private val inner: DataSource, private val slot: () -> StreamSlot?, private val user: Any, private val waitMs: Long = StreamSlot.HANDOVER_MS) : DataSource {
    private val entered = java.util.concurrent.atomic.AtomicReference<StreamSlot?>(null)

    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        // 1.37: preview plays only the bundled clips; anything with a network scheme is refused before it opens.
        if (dataSpec.uri.scheme?.lowercase()?.startsWith("http") == true) me.proctor.shieldplayer.preview.NetGate.check("player")
        enterSlot()
        return inner.open(dataSpec)
    }

    /** The gate itself, before the inner source opens (tests call it directly; a JVM test can't build a Uri). */
    internal fun enterSlot() {
        val s = slot() ?: throw StreamSlot.Refused("no stream slot")
        s.enter(user, waitMs)
        entered.set(s)
        // Released between the check and the open: give it back at once.
        if (!s.held) { leave(); throw StreamSlot.Refused("stream slot released") }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        // A slot released while reading ends the stream rather than letting it play on off screen.
        if (entered.get()?.held == false) throw StreamSlot.Refused("stream slot released")
        return inner.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = inner.uri
    override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

    override fun close() { try { inner.close() } finally { leave() } }

    private fun leave() { entered.getAndSet(null)?.exit(user) }

    class Factory(private val upstream: DataSource.Factory, private val slot: () -> StreamSlot?, private val user: Any = Any()) : DataSource.Factory {
        override fun createDataSource(): DataSource = GatedDataSource(upstream.createDataSource(), slot, user)
    }
}

/**
 * The live player's on-screen state for tuning (review H1). Once the app leaves the screen nothing may tune: the
 * tune effect, a lost-lease retry and the end of a feed test all ask [mayTune]. A feed test retunes to the best
 * feed only when Back stopped it, never when ON_STOP cancelled it.
 */
class LiveTuneGuard {
    companion object {
        /**
         * 1.48: a tune request for the channel already on (a reminder, say): whether it has to be started again. Playing or still
         * loading, it's left alone: no prepare, no seek. [broken]: an error is up, the stream moved, or there's no login held.
         * A player that's stopped, ended (the service closed the stream) or paused isn't playing, whatever the screen says.
         */
        fun startAgain(p: androidx.media3.common.Player, broken: Boolean): Boolean = broken || !p.playWhenReady ||
            p.playbackState == androidx.media3.common.Player.STATE_IDLE || p.playbackState == androidx.media3.common.Player.STATE_ENDED
    }

    @Volatile var stopped = false; private set
    @Volatile private var backStop = false

    fun onStop() { stopped = true; backStop = false }
    fun onStart() { stopped = false }
    fun mayTune(): Boolean = !stopped

    /** Back during Test feeds: the end of the test goes back to the best (or picked) feed. */
    fun stopTestByBack() { backStop = true }
    fun testStarted() { backStop = false }

    /** At the end of a test: retune only when it finished or Back stopped it, on the same channel, on screen. */
    fun retuneAfterTest(sameChannel: Boolean, finished: Boolean): Boolean = sameChannel && !stopped && (finished || backStop)
}
