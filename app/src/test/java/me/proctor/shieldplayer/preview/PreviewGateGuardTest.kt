package me.proctor.shieldplayer.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.37 second opinion, the generic guard (rebuilt after the 1.37 re-check, R2): every call that leaves state in the
 * system past this process (a service, an alarm, a permission prompt, a notification or its channel, a job, a web page
 * load, an Android Keystore key) must sit behind an early-return preview gate, so the next one added is caught here
 * instead of by a reviewer.
 *
 * How it reads the code (every non-test source set of every module):
 * - Comments are removed and string contents blanked first, so a comment never counts as a gate and a "//" inside a
 *   string never hides a call.
 * - A call is matched by its method name, whatever the receiver is called.
 * - A gate is an early exit: `if (Preview.active) return|throw`, `if (!NetGate.allowed(..)) return|throw`,
 *   `if (!hubAllowed(..)) return|throw`, `if (refuseInPreview()) { ..; return }`, or `NetGate.check(..)`. It must come
 *   before the call, in a block that also holds the call (a gate on another branch doesn't count), and inside the same
 *   function, init block or property initializer.
 * - A call outside any Kotlin function, init block or property initializer fails (Java methods included: there are no
 *   such calls in Java today, and a new one should be looked at).
 * An exemption needs its reason in [EXEMPT].
 */
class PreviewGateGuardTest {
    companion object {
        private const val M = """startService|startForegroundService|bindService|requestPermissions|setWindow|setExact\w*|setAndAllowWhileIdle|setRepeating|setInexactRepeating|setAlarmClock|registerService|discoverServices|resolveService|createNotificationChannel\w*|startForeground|loadUrl|loadData\w*|postUrl|registerForActivityResult"""
        /** Calls by name, any receiver (not their own declarations). */
        val CALLS = Regex("""(?<![\w$])($M)\s*\(""")
        /** notify with arguments (Object.notify() has none), and AlarmManager.set by its first argument. */
        val CALLS_ARGS = Regex("""(?<![\w$])notify\s*\(\s*[^)\s]|(?<![\w$])set\s*\(\s*(?:android\.app\.)?AlarmManager\.""")
        /**
         * Second re-check S4: AlarmManager.set(type, at, pi) whatever its first argument looks like. A `.set(` with exactly
         * three top-level arguments on a lower-case receiver (a variable, `am.set`) or on a call's result
         * (`getSystemService(..).set`). Upper-case receivers are objects of this app (`WatchPolicy.set(ctx, id, on)`),
         * except a name holding "Alarm".
         */
        fun alarmSets(s: String): List<Int> = Regex("""(?:(\w+|\))\s*\??\.\s*|(?<![\w$.]))set\s*\(""").findAll(s).mapNotNull { m ->
            // Review 1.39 L7: an implicit receiver too (`with(am) { set(t, at, pi) }`): a bare set( with three arguments.
            val recv = m.groupValues[1]
            if (recv.isNotEmpty() && recv != ")" && recv[0].isUpperCase() && "Alarm" !in recv) return@mapNotNull null
            if (recv.isEmpty() && Regex("""\bfun\s+(?:[\w.<>]+\.)?$""").containsMatchIn(s.substring(maxOf(0, m.range.first - 40), m.range.first))) return@mapNotNull null
            // A bare set( in a file that declares its own fun set( is that function (Features.kt's parser).
            if (recv.isEmpty() && Regex("""\bfun\s+set\s*\(""").containsMatchIn(s)) return@mapNotNull null
            var k = m.range.last + 1; var depth = 1; var commas = 0; var nonBlank = false
            while (k < s.length && depth > 0) {
                when (s[k]) { '(', '[', '{' -> depth++; ')', ']', '}' -> depth--; ',' -> if (depth == 1) commas++ }
                if (depth > 0 && !s[k].isWhitespace()) nonBlank = true
                k++
            }
            if (nonBlank && commas == 2) m.range.first + m.value.indexOf("set") else null
        }.toList()
        /** Types and names whose use is the side effect: a job, WorkManager, anything in the Android Keystore (an in-memory
         *  KeyGenerator or KeyPairGenerator from the default provider is fine; the Keystore needs its name or its spec). */
        val TOKENS = Regex("""(?<![\w$])(JobScheduler|WorkManager|KeyGenParameterSpec)(?![\w$])|"AndroidKeyStore"""")
        /** java.nio sockets get past NetGate's socket lock: none may exist (NetGate's doc). */
        val NIO = Regex("""(?<![\w$])(SocketChannel|DatagramChannel|AsynchronousSocketChannel|ServerSocketChannel)(?![\w$])""")
        private const val Q = """(?:[\w.]+\.)?"""
        private const val EXIT = """\s*(?:\{[^{}]*?)?\b(?:return|throw)\b"""
        val GATES = listOf(
            Regex("""\bif\s*\(\s*${Q}Preview\.active\s*\)$EXIT"""),
            Regex("""\bif\s*\(\s*!\s*$Q(?:NetGate\.allowed|hubAllowed)\s*\([^()]*\)\s*\)$EXIT"""),
            Regex("""\bif\s*\(\s*refuseInPreview\s*\(\s*\)\s*\)$EXIT"""),
            Regex("""(?<![\w$.])${Q}NetGate\.check\s*\("""),
        )
        /** file:function -> why it may run in preview. */
        val EXEMPT = mapOf(
            "ReminderAlarm.kt:deferWhilePreview" to "review N6: re-arms the real reminder alarm, untouched, while a preview runs",
        )
        /** String contents kept through blanking (they decide a match). */
        private val KEEP = setOf("about:blank", "AndroidKeyStore")
        private val ABOUT_BLANK = Regex("""^loadUrl\s*\(\s*"about:blank"\s*\)""")

        /** [text] with comments turned to spaces and string contents blanked (same length, same line breaks). */
        fun strip(text: String): String {
            val o = StringBuilder(text.length)
            var i = 0
            fun blank(c: Char) = if (c == '\n') '\n' else ' '
            while (i < text.length) {
                val c = text[i]
                when {
                    text.startsWith("//", i) -> { while (i < text.length && text[i] != '\n') { o.append(' '); i++ } }
                    text.startsWith("/*", i) -> {
                        var depth = 0
                        while (i < text.length) {
                            if (text.startsWith("/*", i)) { depth++; o.append("  "); i += 2 }
                            else if (text.startsWith("*/", i)) { depth--; o.append("  "); i += 2; if (depth == 0) break }
                            else { o.append(blank(text[i])); i++ }
                        }
                    }
                    text.startsWith("\"\"\"", i) -> {
                        val end = text.indexOf("\"\"\"", i + 3).let { if (it < 0) text.length else it }
                        o.append("\"\"\""); text.substring(i + 3, end).forEach { o.append(blank(it)) }
                        if (end < text.length) o.append("\"\"\"")
                        i = minOf(text.length, end + 3)
                    }
                    c == '"' || c == '\'' -> {
                        var j = i + 1
                        while (j < text.length && text[j] != c && text[j] != '\n') j += if (text[j] == '\\') 2 else 1
                        j = minOf(j, text.length)
                        val body = text.substring(i + 1, j)
                        o.append(c)
                        if (body in KEEP) o.append(body) else body.forEach { o.append(blank(it)) }
                        if (j < text.length) o.append(text[j])
                        i = j + 1
                    }
                    else -> { o.append(c); i++ }
                }
            }
            return o.toString()
        }

        /** Matching '}' for each '{' (by position). */
        private fun braces(s: String): Map<Int, Int> {
            val out = HashMap<Int, Int>(); val st = ArrayDeque<Int>()
            s.forEachIndexed { i, c -> if (c == '{') st.addLast(i) else if (c == '}' && st.isNotEmpty()) out[st.removeLast()] = i }
            return out
        }

        private class Scope(val name: String, val from: Int, val to: Int)

        /** Functions, init blocks and property initializers, with their ranges. */
        private fun scopes(s: String, br: Map<Int, Int>): List<Scope> {
            val out = mutableListOf<Scope>()
            fun endOfLine(i: Int) = s.indexOf('\n', i).let { if (it < 0) s.length else it }
            /** From [i] to the end of the statement: the line, stretched over any block opened on it. */
            fun stmtEnd(i: Int): Int {
                var e = endOfLine(i); var k = i
                while (k < e) { if (s[k] == '{') { val m = br[k] ?: return s.length; if (m > e) e = endOfLine(m); k = m }; k++ }
                return e
            }
            Regex("""\bfun\b[^(]*?(\w+)\s*\(""").findAll(s).forEach { m ->
                var k = m.range.last; var depth = 0
                while (k < s.length) { if (s[k] == '(') depth++ else if (s[k] == ')') { depth--; if (depth == 0) break }; k++ }
                while (k < s.length && s[k] != '{' && s[k] != '=' && s[k] != '\n') k++
                if (k < s.length && s[k] == '\n') { // the body may start on the next line
                    while (k < s.length && s[k].isWhitespace()) k++
                }
                if (k >= s.length) return@forEach
                when (s[k]) {
                    '{' -> out += Scope(m.groupValues[1], m.range.first, br[k] ?: s.length)
                    '=' -> out += Scope(m.groupValues[1], m.range.first, stmtEnd(k))
                }
            }
            Regex("""\binit\s*\{""").findAll(s).forEach { m -> out += Scope("init", m.range.first, br[m.range.last] ?: s.length) }
            val inFun = out.toList()
            Regex("""\b(?:val|var)\s+(\w+)""").findAll(s).forEach { m ->
                if (inFun.none { m.range.first in it.from..it.to }) out += Scope(m.groupValues[1], m.range.first, stmtEnd(m.range.last))
            }
            return out
        }

        /** Ungated call sites in one file: "File.kt:line function: text". */
        fun ungated(name: String, text: String): List<String> {
            val s = strip(text)
            val br = braces(s)
            val sc = scopes(s, br)
            val gates = GATES.flatMap { g -> g.findAll(s).map { it.range.first } }.sorted()
            val calls = ((CALLS.findAll(s) + CALLS_ARGS.findAll(s) + TOKENS.findAll(s)).map { it.range.first } + alarmSets(s)).toSortedSet()
            val lines = text.lines()
            fun lineOf(i: Int) = s.substring(0, i).count { it == '\n' }
            /** The innermost block holding [i]: (open, close), or the whole file. */
            fun block(i: Int): Pair<Int, Int> = br.filter { (a, b) -> a < i && i < b }.minByOrNull { (a, b) -> b - a }?.toPair() ?: (-1 to s.length)
            val out = mutableListOf<String>()
            for (c in calls) {
                val ln = lineOf(c)
                val lineText = s.substring(s.lastIndexOf('\n', c - 1) + 1).substringBefore('\n').trimStart()
                if (lineText.startsWith("import ") || lineText.startsWith("package ")) continue
                if (Regex("""\bfun\s+(?:[\w.<>]+\.)?$""").containsMatchIn(s.substring(maxOf(0, c - 80), c))) continue // its own declaration
                if (ABOUT_BLANK.containsMatchIn(s.substring(c, minOf(s.length, c + 40)))) continue
                val inside = sc.filter { c in it.from..it.to }
                val scope = inside.minByOrNull { it.to - it.from }
                val where = "$name:${ln + 1} ${scope?.name ?: "(outside any function)"}: ${lines.getOrElse(ln) { "" }.trim()}"
                if (scope == null) { out += where; continue }
                if ("$name:${scope.name}" in EXEMPT) continue
                val outer = inside.maxByOrNull { it.to - it.from }!!
                val ok = gates.any { g -> g in outer.from until c && block(g).let { (a, b) -> c in (a + 1) until b } }
                if (!ok) out += where
            }
            return out
        }

        fun root(): File {
            var d: File? = File("").absoluteFile
            while (d != null && !File(d, "settings.gradle.kts").isFile) d = d.parentFile
            return d ?: error("no settings.gradle.kts above ${File("").absolutePath}")
        }

        /** Every non-test source set of every module (main, debug, release, ffmpeg-decoder ...). */
        fun sources(): List<File> = root().walkTopDown()
            .onEnter { it.name !in setOf("build", ".git", ".gradle", "test", "androidTest", "node_modules") }
            .filter { it.isFile && it.extension in setOf("kt", "java") && "/src/" in it.path }.toList()
    }

    @Test fun everySystemStateCallIsPreviewGated() {
        val files = sources()
        assertTrue("found the sources (${files.size})", files.size > 50)
        assertTrue("every source set: ${files.map { it.path.substringAfter("/src/").substringBefore('/') }.toSet()}",
            files.any { "/app/src/release/" in it.path } && files.any { "/ffmpeg-decoder/src/" in it.path } && files.any { "/app/src/debug/" in it.path })
        val bad = files.flatMap { ungated(it.name, it.readText()) }
        assertEquals("ungated in preview (gate it with an early return, or add it to EXEMPT with the reason):\n" + bad.joinToString("\n"), emptyList<String>(), bad)
        // The inventory is real: the known gated sites are seen (so a broken regex can't pass by matching nothing).
        val seen = files.filter { f -> strip(f.readText()).let { CALLS.containsMatchIn(it) || CALLS_ARGS.containsMatchIn(it) || TOKENS.containsMatchIn(it) || alarmSets(it).isNotEmpty() } }.map { it.name }.toSet()
        for (f in listOf("ReminderAlarm.kt", "SyncManager.kt", "HubService.kt", "TrailerHost.kt", "LocalVault.kt")) assertTrue("$f in the inventory ($seen)", f in seen)
    }

    @Test fun noNioSocketsAnywhere() {
        val bad = sources().flatMap { f -> strip(f.readText()).lines().mapIndexedNotNull { i, l -> if (NIO.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }
        assertEquals("java.nio sockets get past the preview socket lock", emptyList<String>(), bad)
    }

    private fun caught(src: String) = ungated("X.kt", src.trimIndent())

    @Test fun theGuardCatchesANewUngatedCall() {
        val bad = caught("""
            fun startSomething(ctx: Context) {
                ctx.startForegroundService(Intent(ctx, X::class.java))
            }
            fun gated(ctx: Context) {
                if (Preview.active) return
                ctx.startService(Intent(ctx, X::class.java))
            }
            fun ask(a: Activity) { a.requestPermissions(arrayOf("p"), 1) }
            fun alarm(am: AlarmManager) { am.setExactAndAllowWhileIdle(0, 0L, pi) }
        """)
        assertEquals(bad.toString(), 3, bad.size)
        assertTrue(bad[0], bad[0].startsWith("X.kt:2 startSomething"))
        assertTrue(bad.any { "ask" in it } && bad.any { "alarm" in it })
    }

    @Test fun theReCheckBypassesAreCaught() { // review-1.37-recheck R2, one by one
        fun one(src: String) = assertEquals("should be caught once:\n$src", 1, caught(src).size)
        one("""
            fun a(ctx: Context) {
                // no need for Preview.active here, if (Preview.active) return
                ctx.startForegroundService(i)
            }""") // 1. a comment isn't a gate
        one("""
            fun a(ctx: Context) {
                if (!Preview.active) return
                ctx.startService(i)
            }""") // 2. an inverted gate
        one("""
            fun a(ctx: Context) {
                log(Preview.active); val r = NetGate.refusals
                ctx.startService(i)
            }""") // 2. a mention isn't a gate
        one("""
            fun a(ctx: Context, x: Boolean) {
                if (x) { if (Preview.active) return }
                ctx.startService(i)
            }""") // 2. a gate on another branch
        one("""
            fun gated() { if (Preview.active) return }
            fun a(ctx: Context) { ctx.startService(i) }""") // 2. a gate in another function
        one("""fun a(notificationManager: NotificationManager) { notificationManager.notify(1, n) }""") // 3. any receiver
        one("""fun a(c: Context) { NotificationManagerCompat.from(c).notify(1, n) }""")
        one("""fun a(alarmManager: AlarmManager) { alarmManager.set(AlarmManager.RTC, 0L, pi) }""")
        one("""fun a(am: AlarmManager) { am.setAlarmClock(info, pi) }""")
        one("""fun a(nm: NotificationManager) { nm.createNotificationChannels(list) }""")
        one("""fun a(nm: NotificationManager) { nm.createNotificationChannelGroup(g) }""")
        one("""fun a(w: WebView) { w.loadData(html, "text/html", null) }""")
        one("""fun a(w: WebView) { w.postUrl(u, b) }""")
        one("""fun a() { val l = registerForActivityResult(ActivityResultContracts.RequestPermission()) { } }""")
        one("""fun a(c: Context) { c.getSystemService(JobScheduler::class.java).schedule(job) }""")
        one("""fun a() { val g = KeyGenerator.getInstance("AES", "AndroidKeyStore") }""")
        one("""fun a() { val spec = KeyGenParameterSpec.Builder("alias", 3) }""")
        one("""fun a() { val ks = KeyStore.getInstance("AndroidKeyStore") }""")
        one("""
            class X(ctx: Context) {
                init { ctx.startService(i) }
            }""") // 4. an init block
        one("""
            object X {
                fun gated() { if (Preview.active) return }
                val go = { c: Context -> c.startService(i) }
            }""") // 4. a property lambda isn't credited to the function above it
        one("""fun a(ctx: Context) { foo("http://x"); ctx.startService(i) }""") // 5. "//" in a string
        one("""fun a(ctx: Context) { val s = "if (Preview.active) return"; ctx.startService(i) }""") // a gate in a string
    }

    @Test fun theSecondReCheckGapsAreCaught() { // review-1.37-recheck, second re-check S4
        fun one(src: String) = assertEquals("should be caught once:\n$src", 1, caught(src).size)
        one("""fun a(nsd: NsdManager) { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }""")
        one("""fun a(nsd: NsdManager) { nsd.discoverServices("_x._tcp", NsdManager.PROTOCOL_DNS_SD, l) }""")
        one("""fun a(nsd: NsdManager) { nsd.resolveService(info, l) }""")
        one("""fun a(am: AlarmManager, type: Int) { am.set(type, at, pi) }""")
        one("""fun a(am: AlarmManager) { am.set(0, at, pi) }""")
        one("""fun a(am: AlarmManager?) { am?.set(TYPE, at, pi) }""")
        one("""fun a(c: Context) { c.getSystemService(AlarmManager::class.java).set(t, at, pi) }""")
        one("""fun a(am: AlarmManager) { with(am) { set(t, at, pi) } }""") // review 1.39 L7: an implicit receiver
        // Not alarms: an object of this app with three arguments, a two-argument set, and a gated alarm.
        assertEquals(0, caught("""fun a(c: Context) { WatchPolicy.set(c, id, true); m.set(k, v) }""").size)
        assertEquals(0, caught("""
            fun a(am: AlarmManager) {
                if (Preview.active) return
                am.set(type, at, pi)
            }""").size)
        assertEquals(0, caught("""
            fun discover() {
                if (!NetGate.allowed("nsd")) return
                val l = object : Listener { override fun found(i: Info) { nsd.resolveService(i, r) } }
                nsd.discoverServices(T, P, l)
            }""").size)
    }

    @Test fun realGatesPass() {
        assertEquals(emptyList<String>(), caught("""
            fun a(ctx: Context) {
                if (me.proctor.shieldplayer.preview.Preview.active) return // a comment after is fine
                ctx.startService(i)
            }
            fun b(w: WebView) {
                if (!me.proctor.shieldplayer.preview.NetGate.allowed("trailer")) { failed(); return }
                w.loadDataWithBaseURL("https://x", h, "text/html", "utf-8", null)
            }
            override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
                if (refuseInPreview()) { stopSelf(startId); return START_NOT_STICKY }
                startForeground(1, n)
                return START_STICKY
            }
            private fun k(): SecretKey? = runCatching {
                if (Preview.active) throw IllegalStateException("preview")
                KeyGenerator.getInstance("AES", "AndroidKeyStore")
            }.getOrNull()
            fun c(ctx: Context) {
                if (!hubAllowed("x")) return
                scope.launch { ctx.startForegroundService(i) }
            }
            fun d(w: WebView) { w.loadUrl("about:blank") }
            fun e(ctx: Context) { NetGate.check("x"); ctx.bindService(i, conn, 0) }
        """))
    }
}
