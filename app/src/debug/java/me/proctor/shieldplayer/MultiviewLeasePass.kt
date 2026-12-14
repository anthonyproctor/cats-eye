package me.proctor.shieldplayer

import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import me.proctor.shieldplayer.sync.Multiview
import me.proctor.shieldplayer.sync.MultiviewSession
import me.proctor.shieldplayer.sync.SyncManager
import java.util.concurrent.atomic.AtomicReference

/**
 * DEBUG BUILDS ONLY (app/src/debug, never in a release APK; no menu or launcher entry). A bare two-tile player for the
 * 1.35 lease pass, before the 1.36 screens exist: tile A takes a `live` lease as the player does, tile B asks for a
 * `multiview` lease through [MultiviewSession] (decoder probe first, the hub's countdown while it waits), and every way
 * out releases both. Started only from adb (the activity is guarded by DUMP, a signature|privileged|development
 * permission the shell holds and an ordinary app can't get by asking; see docs/design/threat-1.35.md):
 *
 *   adb -s SERIAL shell am start -n me.proctor.shieldplayer/.MultiviewLeasePassActivity \
 *       [--es an "NAME PART"] [--es bn "NAME PART"] [--es a STREAM_ID] [--es b STREAM_ID] [--ez skip_probe true]
 *
 * Keys: OK opens tile B (it opens on its own 3 s after tile A plays), Back closes tile B, a second Back leaves.
 * Logcat tag CatsEyeLeasePass: states only (tile, lease state, seconds, channel names). Never a URL, login or lease id.
 */
@UnstableApi
class MultiviewLeasePassActivity : ComponentActivity() {
    private val tag = "CatsEyeLeasePass"
    private lateinit var sync: SyncManager
    private val tiles = arrayOfNulls<TileView>(2)
    private var session: MultiviewSession? = null
    private var creds: Credentials? = null
    private var chans: List<Channel> = emptyList()
    private var autoOpened = false

    private inner class TileView(val name: String) {
        val slot = AtomicReference<StreamSlot?>(null)
        val view = PlayerView(this@MultiviewLeasePassActivity).apply { useController = false; setBackgroundColor(Color.BLACK) }
        val label = TextView(this@MultiviewLeasePassActivity).apply { textSize = 20f; setTextColor(Color.WHITE); setPadding(16, 8, 16, 8) }
        val player: ExoPlayer = run {
            val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
            val gated = GatedDataSource.Factory(DefaultDataSource.Factory(this@MultiviewLeasePassActivity, http), { slot.get() }, Any())
            ExoPlayer.Builder(this@MultiviewLeasePassActivity).setMediaSourceFactory(DefaultMediaSourceFactory(gated)).build().also { p ->
                p.playWhenReady = true
                view.player = p
            }
        }
        fun say(text: String) { runOnUiThread { label.text = "$name: $text" }; Log.i(tag, "$name: $text") }
        fun play(c: Credentials, ch: Channel, s: StreamSlot) {
            slot.getAndSet(s)?.release()
            val demo = DemoMode.streamUri(this@MultiviewLeasePassActivity, c, ch.streamId)
            player.repeatMode = if (demo != null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            player.setMediaItem(MediaItem.Builder().setUri(demo ?: Xtream.streamUrl(c, ch.streamId, "ts")).setMimeType(MimeTypes.VIDEO_MP2T).build())
            player.prepare()
            say("playing ${ch.name}")
        }
        fun stop(why: String) { player.stop(); slot.getAndSet(null)?.release(); say(why) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sync = SyncManager.get(this).also { it.start() }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.BLACK); gravity = Gravity.CENTER_VERTICAL }
        for (i in 0..1) {
            val t = TileView(if (i == 0) "Tile A" else "Tile B").also { tiles[i] = it }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(t.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { setMargins(10, 10, 10, 0) })
            col.addView(t.label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(col, LinearLayout.LayoutParams(0, (resources.displayMetrics.heightPixels * 0.62).toInt(), 1f))
        }
        setContentView(FrameLayout(this).apply { setBackgroundColor(Color.BLACK); addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)) })
        // Back closes tile B (or cancels its wait); a second Back leaves. (Back arrives through the dispatcher on
        // Android 13+, not as a key event.)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val s = session
                if (s != null && (s.b != null || s.bState is MultiviewSession.BState.Waiting)) {
                    tiles[1]!!.player.stop(); s.closeB(); tiles[1]!!.stop("closed (Back): login released")
                } else finish()
            }
        })
        tiles[0]!!.player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && !autoOpened) { autoOpened = true; tiles[0]!!.view.postDelayed({ openB() }, 3_000) }
            }
        })
        lifecycleScope.launch {
            merge(sync.leaseRevoked.map { it.handle to "moved to ${it.by}" }, sync.leaseLost.map { it to "lease lost" }).collect { (handle, why) ->
                val s = session ?: return@collect
                val wasB = s.b?.leaseId == handle
                val c = s.onGone(handle) ?: return@collect
                Log.i(tag, "collapse: tile ${c.tile} ($why), last=${c.last}")
                if (wasB) tiles[1]!!.stop("stopped: $why. Back to one game.") else tiles[0]!!.stop("stopped: $why" + if (c.last) "" else ". Tile B is the one game now.")
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val c = Prefs.load(this) ?: run { tiles[0]!!.say("sign in to Cats Eye first"); return }
        creds = c
        chans = channels(c)
        if (chans.size < 2) { tiles[0]!!.say("needs two live channels (got ${chans.size})"); return }
        val s = MultiviewSession(lifecycleScope,
            acquireB = { tileA, onWait -> val f = formatA; sync.acquireMultiview(c, tileA, probe = { probe(f) }, onWait = onWait) },
            release = sync::release, bindSlot = sync::bindSlot, setRole = sync::setTileRole)
        session = s
        autoOpened = false
        tiles[0]!!.say("asking for a lease")
        lifecycleScope.launch {
            when (val a = sync.acquire(c, Multiview.LIVE)) {
                is SyncManager.Access.Ok -> {
                    if (session !== s) { sync.release(a.leaseId); return@launch } // left the screen while it asked
                    val slot = StreamSlot("tile-a")
                    sync.bindSlot(a.leaseId, slot)
                    s.adoptA(a.leaseId, slot)
                    tiles[0]!!.play(a.creds, chans[0], slot)
                    if (a.leaseId == null) tiles[0]!!.say("playing ${chans[0].name} on this TV's own login (no hub lease: tile B will refuse)")
                }
                is SyncManager.Access.Busy -> tiles[0]!!.say("busy: ${a.message}")
            }
        }
    }

    /** Tile A's video format, read on the main thread (the player's thread) when tile B is opened. */
    @Volatile private var formatA: DecoderProbe.Format? = null

    /** Runs off the main thread, inside the multiview acquire, before any lease is asked for. */
    private fun probe(f: DecoderProbe.Format?): Boolean {
        if (intent.getBooleanExtra("skip_probe", false)) { Log.i(tag, "decoder probe skipped (debug extra)"); return true }
        val a = DecoderProbe.probe(f, DecoderProbe.Device)
        Log.i(tag, "decoder probe for ${f?.mime} ${f?.width}x${f?.height}: $a")
        return a is DecoderProbe.Answer.Ok
    }

    private fun openB() {
        val s = session ?: return
        val c = creds ?: return
        if (s.a == null || s.b != null) return
        formatA = tiles[0]!!.player.videoFormat?.let { DecoderProbe.Format(it.sampleMimeType ?: "", it.width, it.height) }
        s.openB { st ->
            when (st) {
                MultiviewSession.BState.Idle -> Unit
                is MultiviewSession.BState.Waiting -> tiles[1]!!.say(if (st.waitS == null) "Starting…" else "Starting… waiting for the other TV to stop (${st.waitS} s)")
                is MultiviewSession.BState.Playing -> runOnUiThread { s.b?.let { tiles[1]!!.play(st.creds, chans[1], it.slot) } }
                is MultiviewSession.BState.Failed -> tiles[1]!!.say("not started: ${st.message ?: "cancelled"}")
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_UP) return super.dispatchKeyEvent(event)
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { openB(); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        // Home, the TV sleeping, or leaving: tile B's ask is cancelled and both logins go back. Never picture in picture.
        tiles.forEach { it?.player?.stop() }
        session?.onStop(); session = null
        tiles.forEach { it?.slot?.getAndSet(null)?.release() }
        Log.i(tag, "ON_STOP: both tiles stopped and released; slots held now ${StreamSlot.heldNow()}")
        super.onStop()
    }

    override fun onDestroy() { tiles.forEach { it?.player?.release() }; super.onDestroy() }

    /** The two channels: stream ids (a, b), else name parts (an, bn), else the first two live channels. */
    private fun channels(c: Credentials): List<Channel> {
        val all = runCatching {
            CatalogCache.read(java.io.File(filesDir, "catalog/${LibraryStore.accountKey(c.server, c.username)}.bin"))?.first?.live?.flatMap { it.channels }
        }.getOrNull().orEmpty()
        fun pick(idKey: String, nameKey: String, fallback: Int): Channel? {
            intent.getStringExtra(idKey)?.let { id -> return all.firstOrNull { it.streamId == id } ?: all.firstOrNull()?.copy(streamId = id, name = "stream $id") }
            intent.getStringExtra(nameKey)?.let { n -> all.firstOrNull { it.name.contains(n, ignoreCase = true) }?.let { return it } }
            return all.getOrNull(fallback)
        }
        return listOfNotNull(pick("a", "an", 0), pick("b", "bn", 1))
    }
}
