package me.proctor.shieldplayer.sync

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import me.proctor.shieldplayer.discardBody
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A minimal HTTP/1.1 server for the hub, the setup page, the report download and the phone sign-in. One request
 * per connection. The peer is checked before anything is read; a small fixed pool serves requests (extra
 * connections are closed, not queued forever); a whole request must arrive within [deadlineMs]; bodies are capped
 * per route by [cap]; the Host header must be an address or a .local name (421 otherwise, against DNS rebinding);
 * API bodies must be JSON (415) except [formPaths]. Never logs anything.
 */
class MiniHttp(
    /** The body cap for a request, decided from its head. A large cap only for a request whose head already
     *  carries valid credentials (a session cookie, a known device with a fresh time): never before sign-in (N-H2). */
    private val cap: (method: String, path: String, headers: Map<String, String>) -> Int,
    private val formPaths: Set<String> = emptySet(),
    private val ownName: () -> String? = { null },
    private val deadlineMs: Long = 10_000,
    workers: Int = 4,
    private val handler: (Req) -> Resp,
) {
    constructor(maxBody: Int, handler: (Req) -> Resp) : this({ _, _, _ -> maxBody }, handler = handler)

    data class Req(val method: String, val path: String, val headers: Map<String, String>, val body: String, val source: InetAddress)
    class Resp(val status: Int, val type: String, val body: ByteArray, val headers: List<Pair<String, String>> = emptyList()) {
        companion object {
            fun json(status: Int, json: String, headers: List<Pair<String, String>> = emptyList()) = Resp(status, "application/json", json.toByteArray(), headers)
            fun html(status: Int, html: String, csp: String) = Resp(status, "text/html; charset=utf-8", html.toByteArray(),
                listOf("Content-Security-Policy" to csp, "X-Frame-Options" to "DENY", "Referrer-Policy" to "no-referrer"))
        }
    }

    private var socket: ServerSocket? = null
    @Volatile private var running = false
    private val pool = ThreadPoolExecutor(workers, workers, 30, TimeUnit.SECONDS, ArrayBlockingQueue(workers * 4)).apply { allowCoreThreadTimeOut(true) }
    private val open: MutableSet<Socket> = Collections.synchronizedSet(HashSet())
    val port get() = socket?.localPort ?: 0

    /** Binds [address] (null = all interfaces) on the first free port in [ports]. */
    fun start(address: InetAddress?, ports: List<Int>): Boolean {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("hub-server")) return false
        for (p in ports) {
            val s = ServerSocket()
            if (runCatching { s.reuseAddress = true; s.bind(if (address == null) InetSocketAddress(p) else InetSocketAddress(address, p), 16) }.isSuccess) {
                socket = s; running = true
                thread(name = "mini-http", isDaemon = true) {
                    while (running) {
                        val c = runCatching { s.accept() }.getOrNull() ?: break
                        if (!HubNet.allowed(c.inetAddress)) { runCatching { c.close() }; continue } // before anything is read
                        open += c
                        waiting.add(c)
                    }
                }
                return true
            }
            runCatching { s.close() }
        }
        return false
    }

    private val waiting = WaitingRoom(deadlineMs, gone = { open -= it }) { c ->
        val said = System.currentTimeMillis()
        try { pool.execute { try { serve(c, said) } catch (_: Exception) {} finally { open -= c; finish(c) } } }
        catch (e: RejectedExecutionException) { open -= c; runCatching { c.close() } }
    }

    /** Stops listening and closes every open connection. */
    fun stop() {
        running = false
        runCatching { socket?.close() }; socket = null
        waiting.clear()
        synchronized(open) { open.forEach { runCatching { it.close() } }; open.clear() }
        pool.shutdownNow()
    }

    /** Sends FIN first and drains a little unread input, so the client always gets the answer (no reset). */
    private fun finish(c: Socket) {
        runCatching {
            c.shutdownOutput(); c.soTimeout = 100
            val buf = ByteArray(8192); var n = 0
            while (n < 65_536) { val r = c.getInputStream().read(buf); if (r < 0) break; n += r }
        }
        runCatching { c.close() }
    }

    /** The deadline runs from the first byte, so a connection that waited in the queue past it is simply dropped. */
    private fun serve(c: Socket, accepted: Long) {
        val until = accepted + deadlineMs
        if (System.currentTimeMillis() > until) return
        c.soTimeout = 250 // short reads, so the overall deadline is checked often
        val input = c.getInputStream()
        val head = readHead(input, until) ?: return
        val lines = head.split("\r\n")
        val rl = lines.firstOrNull()?.split(' ') ?: return
        if (rl.size != 3) return write(c, Resp.json(400, "{\"error\":\"bad_request\"}"))
        val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
        if (!HubNet.hostOk(headers["host"], ownName())) return write(c, Resp.json(421, "{\"error\":\"wrong_host\"}"))
        val cl = headers["content-length"]?.trim() ?: "0"
        if (!cl.matches(Regex("[0-9]{1,10}"))) return write(c, Resp.json(400, "{\"error\":\"bad_length\"}"))
        val len = cl.toLong()
        val path = rl[1].substringBefore('?')
        if (len > cap(rl[0], path, headers)) return write(c, Resp.json(413, "{\"error\":\"too_large\"}"))
        if (len > 0 && path !in formPaths && !(headers["content-type"] ?: "").lowercase().startsWith("application/json"))
            return write(c, Resp.json(415, "{\"error\":\"json_only\"}"))
        // Grows with what really arrives: a declared length allocates nothing up front (N-M6).
        val got = ByteArrayOutputStream(minOf(len, 8192L).toInt()); val buf = ByteArray(8192)
        while (got.size() < len) {
            if (System.currentTimeMillis() > until) return
            val r = try { input.read(buf, 0, minOf(buf.size.toLong(), len - got.size()).toInt()) } catch (e: SocketTimeoutException) { continue }
            if (r < 0) return
            got.write(buf, 0, r)
        }
        val resp = runCatching { handler(Req(rl[0], rl[1], headers, got.toString(Charsets.UTF_8.name()), c.inetAddress)) }
            .getOrElse { Resp.json(500, "{\"error\":\"server_error\"}") }
        write(c, resp)
    }

    private fun write(c: Socket, resp: Resp) {
        val out = c.getOutputStream()
        val sb = StringBuilder("HTTP/1.1 ${resp.status} ${if (resp.status < 400) "OK" else "Error"}\r\n")
        sb.append("Content-Type: ${resp.type}\r\nContent-Length: ${resp.body.size}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n")
        resp.headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1)); out.write(resp.body); out.flush()
    }

    companion object {
        /** Reads request headers (at most 16 KB) before [until]; null on a slow, short or oversized head. */
        fun readHead(input: InputStream, until: Long, max: Int = 16_384): String? {
            val head = ByteArrayOutputStream()
            var last4 = 0
            while (head.size() < max) {
                if (System.currentTimeMillis() > until) return null
                val b = try { input.read() } catch (e: SocketTimeoutException) { continue }
                if (b < 0) return null
                head.write(b); last4 = (last4 shl 8) or b
                if (last4 == 0x0D0A0D0A) return head.toString("ISO-8859-1").removeSuffix("\r\n\r\n")
            }
            return null
        }
    }
}

/**
 * Where a new connection waits until its first byte. Browsers open spare connections and say nothing on them until they're
 * needed: such a one takes no worker from a real request, and after [idleMs] it's closed without a word (anything written
 * on it would be read as the answer to the browser's next request). At most [max] wait; past that the oldest goes.
 */
class WaitingRoom(private val idleMs: Long = 10_000, private val max: Int = 32, private val gone: (Socket) -> Unit = {}, private val ready: (Socket) -> Unit) {
    private class Guest(val c: Socket, val until: Long)
    private val guests = ArrayDeque<Guest>()
    private var running = false
    private val lock = Object()

    private fun now() = System.nanoTime() / 1_000_000
    private fun close(c: Socket) { runCatching { c.close() }; gone(c) }

    fun add(c: Socket) {
        if (runCatching { c.getInputStream().available() }.getOrDefault(0) > 0) return ready(c)
        val out = synchronized(lock) {
            guests.addLast(Guest(c, now() + idleMs))
            if (!running) { running = true; thread(name = "http-waiting", isDaemon = true) { watch() } }
            if (guests.size > max) guests.removeFirst() else null
        }
        out?.let { close(it.c) }
    }

    /** Looks every 20 ms while anyone waits; ends with the last of them. */
    private fun watch() {
        while (true) {
            val here = synchronized(lock) { if (guests.isEmpty()) { running = false; return }; guests.toList() }
            for (g in here) {
                val n = runCatching { g.c.getInputStream().available() }.getOrDefault(-1)
                if (n == 0 && now() < g.until) continue
                if (!synchronized(lock) { guests.remove(g) }) continue // sent away meanwhile
                if (n > 0) runCatching { ready(g.c) } else close(g.c)
            }
            Thread.sleep(20)
        }
    }

    fun clear() = synchronized(lock) { guests.toList().also { guests.clear() } }.forEach { close(it.c) }
}

/** Device to hub over HTTP. [base] like "http://192.168.1.50:8765". Never follows redirects; answers are capped. */
class HttpTransport(@Volatile var base: String, private val maxAnswer: Int = 16 * 1024 * 1024) : HubTransport {
    override fun call(method: String, path: String, body: String, headers: Map<String, String>): HubResponse {
        me.proctor.shieldplayer.preview.NetGate.check("hub")
        val c = URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection
        var answered = false
        try {
            c.instanceFollowRedirects = false
            c.requestMethod = method
            val (connect, read) = timeoutsFor(path)
            c.connectTimeout = connect; c.readTimeout = read
            c.setRequestProperty("Content-Type", "application/json")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (method != "GET") { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) } }
            val code = c.responseCode
            answered = true
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { readCapped(it) }.orEmpty()
            return HubResponse(code, text, c.getHeaderField("X-CE-Sig"))
        } finally {
            // 1.18: a body left unread (a read that threw) is closed before disconnect (CloseGuard, review 1.17).
            if (answered) c.discardBody()
            c.disconnect()
        }
    }

    companion object {
        /**
         * 1.39 (living room, 12/18): a saved hub address that accepts the connection and then never answers (a jammed
         * forwarder) held every play for 15 s and then failed. Exactly three calls get short timeouts: hello and prove
         * (connect 3.5 s, read 4 s), and the lease a play waits on (connect 3.5 s, read 8 s: 1.39.1 F2, a Pi that
         * stalls a few seconds on a busy moment still answers it). Everything else, the lease's heartbeat, claim and
         * release included (1.39.1 F4), and long transfers like sync, keep 5 s and 15 s.
         */
        const val QUICK_CONNECT_MS = 3_500
        const val QUICK_READ_MS = 4_000
        const val LEASE_READ_MS = 8_000
        fun timeoutsFor(path: String): Pair<Int, Int> = when (path.substringBefore('?')) {
            "/v1/hello", "/v1/prove" -> QUICK_CONNECT_MS to QUICK_READ_MS
            "/v1/lease" -> QUICK_CONNECT_MS to LEASE_READ_MS
            else -> 5_000 to 15_000
        }
    }

    private fun readCapped(input: InputStream): String {
        val out = ByteArrayOutputStream(); val buf = ByteArray(16_384)
        while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > maxAnswer) throw IOException("answer too large") }
        return out.toString("UTF-8")
    }
}
