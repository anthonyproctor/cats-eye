package me.proctor.shieldplayer

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import java.io.File
import java.io.FileDescriptor
import java.io.PrintWriter
import java.util.concurrent.Executors

/**
 * 1.22: the private problem log (spec "1.22: problem log"). Crashes, stalls and rebuffers, audio and video failures,
 * display mode switches and the HDMI audio drop that comes with them, each with the screen, the title or channel name,
 * the codec and format, the display mode and the app version. It stays on this TV: a capped ring file in app storage
 * ([MAX_ENTRIES] entries or [MAX_BYTES]), never uploaded. Read it with `tools/problem_log.py --serial <serial>` (it runs
 * `dumpsys activity provider` against [ProblemLogProvider]) or Settings > Advanced > Playback problems. Every entry also
 * goes to logcat under the tag [TAG].
 *
 * Privacy: titles and channel names only. Details pass through [ErrorLog.redact] (no URLs, addresses, tokens or
 * key=value secrets) and are cut to [MAX_DETAIL] characters.
 */
object ProblemLog {
    const val TAG = "CatsEyeProblem"
    const val MAX_ENTRIES = 500
    const val MAX_BYTES = 1_000_000L
    const val MAX_DETAIL = 200
    const val FILE = "problems/problems.log"

    /** What kind of problem: the list in Settings shows these words. */
    enum class Kind(val label: String) {
        CRASH("Crash"), STALL("Stall"), REBUFFER("Rebuffer"), AUDIO("Audio"), VIDEO("Video"), DISPLAY("Display"),
        PLAYER("Player error"), START("Start"),
        /** 1.22.2: a tab switch or a screen opening, with the time from the key to the new screen's first frame. */
        NAVIGATION("Navigation"),
    }

    /** 1.22.2: at most this many Navigation entries are kept (the newest), so they never push real problems out. */
    const val NAV_KEEP = 150

    /** One line in the log. Every field is plain text (no URLs, logins or tokens). */
    data class Entry(
        val at: Long, val kind: Kind, val what: String, val screen: String = "", val title: String = "",
        val format: String = "", val mode: String = "", val version: String = "",
    ) {
        fun encode(): String = me.proctor.shieldplayer.sync.Json.obj(listOf("at" to at, "kind" to kind.name, "what" to what, "screen" to screen, "title" to title,
            "format" to format, "mode" to mode, "v" to version))

        /** One readable line: "2026-12-01 09:56:31  Audio  AudioTrack error -32  ·  Blade Runner 2099 S1:E1 ...". */
        fun line(): String {
            val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(at))
            return listOf(time, kind.label, what, title, screen, format, mode, version).filter { it.isNotBlank() }.joinToString("  ·  ")
        }

        companion object {
            fun decode(s: String): Entry? = runCatching {
                val o = MiniJson.parse(s) as? Map<*, *> ?: return null
                fun str(k: String) = o[k] as? String ?: ""
                Entry((o["at"] as Number).toLong(), Kind.valueOf(str("kind")), str("what"), str("screen"), str("title"), str("format"), str("mode"), str("v"))
            }.getOrNull()
        }
    }

    /** What is on screen now, filled in by the screens and players (all plain names, never addresses). */
    object Now {
        @Volatile var screen = ""
        @Volatile var title = ""
        @Volatile var format = ""
        /** The display mode, read when an entry is made (MainActivity sets it). */
        @Volatile var mode: () -> String = { "" }
    }

    /** Pure: drops an entry identical (kind, what, title) to the last one within [WINDOW_MS]. */
    object Repeats {
        const val WINDOW_MS = 5_000L
        private var last: Entry? = null
        @Synchronized fun fresh(e: Entry): Boolean {
            val l = last
            last = e
            return !(l != null && l.kind == e.kind && l.what == e.what && l.title == e.title && e.at - l.at in 0..WINDOW_MS)
        }
    }

    @Volatile private var dir: File? = null
    @Volatile var version = ""
        private set
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "problem-log").apply { isDaemon = true } }
    private var count = -1 // entries in the file, counted once on the writer thread

    /** Once, at app start. Also installs the crash hook, which writes the crash before the app goes. */
    fun init(ctx: Context) {
        if (dir != null) return
        dir = ctx.filesDir
        version = BuildConfig.VERSION_NAME
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { appendNow(entry(Kind.CRASH, crashLine(e, t.name))) }
            // Review 1.22 A-N5: Android always installs a handler; if there were none, the app still dies as it should.
            prev?.uncaughtException(t, e) ?: run { android.os.Process.killProcess(android.os.Process.myPid()); kotlin.system.exitProcess(10) }
        }
    }

    /** "IllegalStateException at ui.BrowseKt.foo:123 (main)": the class and our first frame, never the message. */
    fun crashLine(e: Throwable, thread: String): String {
        val root = generateSequence(e) { it.cause }.last()
        val ours = (root.stackTrace + e.stackTrace).firstOrNull { it.className.startsWith("me.proctor.shieldplayer") }
        val where = ours?.let { " at " + it.className.removePrefix("me.proctor.shieldplayer.") + "." + it.methodName + ":" + it.lineNumber } ?: ""
        return e.javaClass.simpleName + (if (root !== e) " (cause " + root.javaClass.simpleName + ")" else "") + where + " ($thread)"
    }

    fun entry(kind: Kind, what: String, title: String? = null, format: String? = null, at: Long = System.currentTimeMillis(), mode: String? = null) = Entry(
        at, kind, clean(what), clean(Now.screen, 40), clean(title ?: Now.title, 120), clean(format ?: Now.format, 120), clean(mode ?: runCatching { Now.mode() }.getOrDefault(""), 48), version)

    internal fun clean(s: String, max: Int = MAX_DETAIL) = ErrorLog.redact(s.replace('\n', ' ').replace('\r', ' ')).take(max)

    /** Adds an entry: logcat at once, the file off the main thread. */
    fun add(kind: Kind, what: String, title: String? = null, format: String? = null, mode: String? = null) {
        val e = entry(kind, what, title, format, mode = mode)
        // Review 1.22 A-N7: the same problem again within a few seconds (HDMI caps flapping) is written once.
        // Review 1.22.2 A-N13: a Navigation line never resets the repeat filter for real problems.
        if (kind != Kind.NAVIGATION && !Repeats.fresh(e)) return
        runCatching { android.util.Log.i(TAG, e.line()) }
        if (dir == null) return
        runCatching { io.execute { runCatching { appendNow(e) } } }
    }

    private fun file(): File? = dir?.let { File(it, FILE) }

    @Synchronized private fun appendNow(e: Entry) {
        val f = file() ?: return
        f.parentFile?.mkdirs()
        if (count < 0) count = if (f.exists()) f.useLines { l -> l.count { it.isNotBlank() } } else 0
        f.appendText(e.encode() + "\n")
        count++
        if (count > MAX_ENTRIES || f.length() > MAX_BYTES) count = trim(f)
    }

    /** Keeps the newest entries inside both caps (to 90% of each, so it doesn't rewrite on every add). Returns the count. */
    internal fun trim(f: File, maxEntries: Int = MAX_ENTRIES, maxBytes: Long = MAX_BYTES): Int {
        val keep = keepNewest(capNavigation(f.readLines().filter { it.isNotBlank() }), (maxEntries * 9) / 10, (maxBytes * 9) / 10)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(keep.joinToString("") { it + "\n" })
        if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
        return keep.size
    }

    /** Pure: [lines] with only the newest [keep] Navigation entries (every other entry kept, order kept). */
    fun capNavigation(lines: List<String>, keep: Int = NAV_KEEP): List<String> {
        val isNav = lines.map { Entry.decode(it)?.kind == Kind.NAVIGATION }
        var navLeft = isNav.count { it } - keep
        if (navLeft <= 0) return lines
        return lines.filterIndexed { i, _ -> if (isNav[i] && navLeft > 0) { navLeft--; false } else true }
    }

    /** Pure: the newest lines (the end of [lines]) that fit in [maxEntries] and [maxBytes]. */
    fun keepNewest(lines: List<String>, maxEntries: Int, maxBytes: Long): List<String> {
        val out = ArrayList<String>()
        var bytes = 0L
        for (l in lines.asReversed()) {
            val b = l.toByteArray().size + 1L
            if (out.size >= maxEntries || bytes + b > maxBytes) break
            out += l; bytes += b
        }
        return out.asReversed()
    }

    /** Every entry, oldest first (waits for pending writes). Off the main thread. */
    fun all(): List<Entry> {
        runCatching { io.submit { }.get(2, java.util.concurrent.TimeUnit.SECONDS) }
        return synchronized(this) { file()?.takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { Entry.decode(it) } }
    }

    /** "Clear" in Settings. */
    fun clear() { runCatching { io.submit { synchronized(this) { file()?.delete(); count = 0 } }.get(2, java.util.concurrent.TimeUnit.SECONDS) } }

    /** The display mode in a few characters: "3840x2160 @ 23.976". */
    fun modeLabel(a: android.app.Activity?): String = runCatching {
        @Suppress("DEPRECATION")
        val d = (if (android.os.Build.VERSION.SDK_INT >= 30) a?.display else a?.windowManager?.defaultDisplay) ?: return ""
        val m = d.mode
        "${m.physicalWidth}x${m.physicalHeight} @ " + FrameRates.label(m.refreshRate).removeSuffix(" Hz")
    }.getOrDefault("")
}

/**
 * Lets `adb shell dumpsys activity provider me.proctor.shieldplayer/.ProblemLogProvider` print the problem log. Not
 * exported: no app can query it; dumpsys runs as the system and needs the DUMP permission, which only the shell and
 * the system hold. It answers no queries and stores nothing of its own.
 */
class ProblemLogProvider : ContentProvider() {
    companion object { const val DUMP_ARG = "catseye-problems" }
    override fun onCreate(): Boolean { context?.let { ProblemLog.init(it) }; return true }
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int = 0

    override fun dump(fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {
        // Review 1.22 A-S5: only when asked for by name (tools/problem_log.py passes [DUMP_ARG]). A bug report's dumpsys
        // of every provider gets nothing, so viewing history never rides along in one.
        if (args?.contains(DUMP_ARG) != true) { writer.println("Cats Eye problem log: ask with $DUMP_ARG"); return }
        val all = ProblemLog.all()
        writer.println("CATSEYE-PROBLEMS-BEGIN ${all.size}")
        all.forEach { writer.println(it.encode()) }
        writer.println("CATSEYE-PROBLEMS-END")
        writer.flush()
    }
}
