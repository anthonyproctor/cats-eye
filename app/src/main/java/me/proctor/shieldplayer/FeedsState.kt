package me.proctor.shieldplayer

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * The app's view of duplicate feeds (1.15): which list entries stand for several feeds, the viewer's picks, and what
 * each feed has shown. Lives on [AppState]; the player asks it which feed to play and tells it what it saw.
 */
class FeedsState(private val ctx: Context) {
    /** Groups with more than one feed, by the stream id of the entry lists show. */
    var groups: Map<String, FeedGroup> = emptyMap(); private set
    private var memberToHead: Map<String, String> = emptyMap()
    private var store: FeedStore? = null
    private var storeAccount: String? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Bumped when a record or pick changes, so badges and pickers recompose. */
    var version by mutableIntStateOf(0); private set

    /** A "Test feeds" run asked for from a list: the player starts it for this entry once it opens. */
    var pendingTest: String? = null

    fun useAccount(account: String?) {
        if (account == storeAccount) return
        storeAccount = account
        store = account?.let { a -> runCatching { FeedStore(ctx, a) }.getOrNull() }
        version++
    }

    /** A worked-out collapse: [compute] runs on any thread (living room review #12), [adopt] on the main one. */
    class Collapsed(val out: List<CategoryGroup>, val groups: Map<String, FeedGroup>, val memberToHead: Map<String, String>)

    fun compute(sections: List<CategoryGroup>): Collapsed {
        if (!PicturePrefs.groupFeeds(ctx)) return Collapsed(sections, emptyMap(), emptyMap())
        val (out, multi) = runCatching { FeedGrouping.collapse(sections) }.getOrElse { return Collapsed(sections, groups, memberToHead) }
        return Collapsed(out, multi, multi.flatMap { (head, g) -> g.members.map { it.streamId to head } }.toMap())
    }

    fun adopt(c: Collapsed): List<CategoryGroup> { groups = c.groups; memberToHead = c.memberToHead; return c.out }

    /** Collapses duplicates (when the setting is on) and remembers the groups. */
    fun collapse(sections: List<CategoryGroup>): List<CategoryGroup> = adopt(compute(sections))

    /** The group a list entry (or any of its feeds) belongs to, when it has more than one feed. */
    fun groupOf(streamId: String): FeedGroup? = groups[streamId] ?: memberToHead[streamId]?.let { groups[it] }

    fun record(streamId: String): FeedRecord? = store?.record(streamId)
    fun pick(group: FeedGroup): String? = store?.pick(group.key)

    fun badge(streamId: String): String? = record(streamId)?.badge

    /** The feed to play for a list entry: the viewer's pick, else the best known, else the entry itself. */
    fun feedFor(ch: Channel): Channel {
        val g = groupOf(ch.streamId) ?: return ch
        return FeedRanking.choose(g, pick(g)) { record(it) }
    }

    fun ranked(g: FeedGroup): List<Channel> = FeedRanking.rank(g.members) { record(it) }

    fun setPick(g: FeedGroup, streamId: String?) { store?.setPick(g.key, streamId); version++ }

    /** Folds one watch of [streamId] into its record. Call off the main thread: it may write a preference. */
    fun note(streamId: String, height: Int, fps: Float, codec: String?, bps: Long, stalls: Int, watchSec: Int) {
        val s = store ?: return
        if (height <= 0 && stalls == 0) return // nothing seen worth keeping
        val old = s.record(streamId) ?: FeedRecord()
        s.put(streamId, old.plus(height, fps, codec, bps, stalls, watchSec, System.currentTimeMillis() / 1000))
        main.post { version++ }
    }

    /**
     * 1.16.2 (review M8): saves an ended watch on the app's own background thread. The player used to launch the
     * save on its composition's scope, which is already cancelled when the screen closes, so a normal Back (the
     * last, usually longest, watch of a channel) was never saved.
     */
    fun save(w: FeedWatch, nowMs: Long) = WatchSaver.save(w, nowMs) { note(w.streamId, w.height, w.fps, w.codec, w.bps, w.stalls, w.watchSec(nowMs)) }
}

/** One background thread for feed records, alive with the process, never tied to a screen. */
object WatchSaver {
    @Volatile internal var executor: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "feed-records").apply { isDaemon = true } }

    /** True when the watch was worth keeping and the save was queued. */
    fun save(w: FeedWatch, nowMs: Long, write: () -> Unit): Boolean {
        if (!w.worthKeeping(nowMs)) return false
        executor.execute { runCatching(write) }
        return true
    }
}

/**
 * One stretch of watching one feed: what it showed and how often it stalled. Ended (and saved) when the viewer
 * moves on. A feed that never started counts as one stall, so a dead feed ranks last.
 */
class FeedWatch(val streamId: String) {
    var readyAtMs = -1L; private set
    var stalls = 0; private set
    var height = 0; private set
    var fps = 0f; private set
    var codec: String? = null; private set
    var bps = 0L; private set
    private var quietUntilMs = 0L

    fun ready(nowMs: Long) { if (readyAtMs < 0) readyAtMs = nowMs }
    /** A rebuffer while playing. Ignored before the first picture and just after a seek the viewer made. */
    fun rebuffer(nowMs: Long) { if (readyAtMs >= 0 && nowMs >= quietUntilMs) stalls++ }
    fun seeked(nowMs: Long) { quietUntilMs = nowMs + 5_000 }
    fun failed() { stalls++ }
    fun sample(h: Int, f: Float, c: String?, b: Long) {
        if (h > 0) height = h
        if (f > 0) fps = f
        if (c != null) codec = c
        if (b > 0) bps = b
    }
    fun watchSec(nowMs: Long) = if (readyAtMs < 0) 0 else ((nowMs - readyAtMs) / 1000).toInt()
    /** Worth saving: a few seconds of picture, or any trouble. */
    fun worthKeeping(nowMs: Long) = stalls > 0 || (height > 0 && watchSec(nowMs) >= 3)
}
