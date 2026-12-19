package me.proctor.shieldplayer.sync

import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * The setup page's door: the TV shows a short address and an 8-digit code; the laptop types the code once and gets a
 * 30-minute session cookie. The code is single use (a fresh one appears after it's used), lasts 5 minutes, and the
 * whole setup session closes after [MAX_WRONG] wrong codes. Times come from [clock] so tests can move time.
 */
class SetupAuth(private val clock: () -> Long = System::currentTimeMillis, private val rnd: SecureRandom = SecureRandom()) {
    companion object {
        const val CODE_MS = 5 * 60_000L
        const val SESSION_MS = 30 * 60_000L
        const val MAX_WRONG = 10
        const val COOKIE = "ce_setup"
        fun pretty(code: String) = code.take(4) + " " + code.drop(4)
    }

    @Volatile var code: String = newCode(); private set
    private var codeAt = clock()
    private var wrong = 0
    private val sessions = HashMap<String, Long>()
    /** True after too many wrong codes: the TV should close the setup page. */
    @Volatile var locked = false; private set

    private fun newCode() = (0 until 8).joinToString("") { rnd.nextInt(10).toString() }

    /** The code the TV shows; refreshed when it expires. */
    @Synchronized fun currentCode(): String {
        if (clock() - codeAt > CODE_MS) { code = newCode(); codeAt = clock() }
        return code
    }

    sealed interface Result { data class Ok(val session: String) : Result; data object Wrong : Result; data object Expired : Result; data object Locked : Result }

    @Synchronized fun tryCode(input: String): Result {
        if (locked) return Result.Locked
        val typed = input.filter { it.isDigit() }
        if (clock() - codeAt > CODE_MS) { code = newCode(); codeAt = clock(); return Result.Expired }
        if (!java.security.MessageDigest.isEqual(typed.toByteArray(), code.toByteArray())) {
            if (++wrong >= MAX_WRONG) locked = true
            return if (locked) Result.Locked else Result.Wrong
        }
        // Single use: the next laptop gets a new code.
        code = newCode(); codeAt = clock()
        val s = ByteArray(24).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        sessions[s] = clock() + SESSION_MS
        return Result.Ok(s)
    }

    /** The session from a Cookie header, if valid and not expired. */
    @Synchronized fun sessionValid(cookieHeader: String?): Boolean {
        val s = cookieHeader?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$COOKIE=") }?.substringAfter('=') ?: return false
        val until = sessions[s] ?: return false
        if (clock() > until) { sessions.remove(s); return false }
        return true
    }

    fun setCookie(session: String) = "$COOKIE=$session; Max-Age=${SESSION_MS / 1000}; Path=/; HttpOnly; SameSite=Strict"
}

/**
 * A minimal mDNS responder so laptops can open http://catseye.local:<port>. Answers A queries for [host] with this
 * device's LAN address. Android's NSD can announce services but not a host name, hence this. Multicast only works on
 * the home network; the plain IP address is always shown as a fallback.
 */
class MiniMdns(private val host: String, private val address: Inet4Address) {
    @Volatile private var socket: MulticastSocket? = null

    fun start(): Boolean = runCatching {
        me.proctor.shieldplayer.preview.NetGate.check("mdns-name")
        val group = InetAddress.getByName("224.0.0.251")
        val s = MulticastSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(5353)) }
        val nif = NetworkInterface.getByInetAddress(address)
        if (nif != null) s.joinGroup(InetSocketAddress(group, 5353), nif) else @Suppress("DEPRECATION") s.joinGroup(group)
        socket = s
        Thread({
            val buf = ByteArray(1500)
            while (socket === s) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { s.receive(p) }.onFailure { return@Thread }
                val answer = respond(buf.copyOf(p.length), host, address) ?: continue
                runCatching { s.send(DatagramPacket(answer, answer.size, group, 5353)) }
            }
        }, "catseye-mdns").apply { isDaemon = true }.start()
        true
    }.getOrDefault(false)

    fun stop() { socket?.let { socket = null; runCatching { it.close() } } }

    companion object {
        /** "Living Room" -> "living-room". */
        fun slug(name: String) = name.lowercase().map { if (it.isLetterOrDigit()) it else '-' }.joinToString("").replace(Regex("-+"), "-").trim('-').take(30)

        /** catseye.local, or catseye-<room>.local when several Cats Eye devices share the network and this isn't the hub. */
        fun hostFor(room: String?, isHub: Boolean, otherDevices: Int) =
            if (isHub || otherDevices == 0 || room.isNullOrBlank() || slug(room).isEmpty()) "catseye.local" else "catseye-${slug(room)}.local"

        private fun readName(msg: ByteArray, start: Int): Pair<String, Int>? {
            var i = start; val parts = ArrayList<String>(); var end = -1; var hops = 0
            while (i < msg.size) {
                val len = msg[i].toInt() and 0xFF
                when {
                    len == 0 -> { if (end < 0) end = i + 1; return parts.joinToString(".") to end }
                    len and 0xC0 == 0xC0 -> { if (i + 1 >= msg.size || ++hops > 10) return null; if (end < 0) end = i + 2; i = ((len and 0x3F) shl 8) or (msg[i + 1].toInt() and 0xFF) }
                    else -> { if (i + 1 + len > msg.size) return null; parts += String(msg, i + 1, len, Charsets.US_ASCII); i += 1 + len }
                }
            }
            return null
        }

        /** Builds a response if [query] asks for [host] (A or ANY). Pure, for tests. */
        fun respond(query: ByteArray, host: String, address: Inet4Address): ByteArray? {
            if (query.size < 12) return null
            val flags = ((query[2].toInt() and 0xFF) shl 8) or (query[3].toInt() and 0xFF)
            if (flags and 0x8000 != 0) return null // a response, not a query
            val qd = ((query[4].toInt() and 0xFF) shl 8) or (query[5].toInt() and 0xFF)
            var i = 12
            repeat(qd) {
                val (name, next) = readName(query, i) ?: return null
                if (next + 4 > query.size) return null
                val type = ((query[next].toInt() and 0xFF) shl 8) or (query[next + 1].toInt() and 0xFF)
                i = next + 4
                if (name.equals(host.trimEnd('.'), true) && (type == 1 || type == 255)) return answer(host, address)
            }
            return null
        }

        fun answer(host: String, address: Inet4Address): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            out.write(byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 0)) // id 0, authoritative response, 1 answer
            host.trimEnd('.').split('.').forEach { l -> out.write(l.length); out.write(l.toByteArray(Charsets.US_ASCII)) }
            out.write(0)
            out.write(byteArrayOf(0, 1, 0x80.toByte(), 1, 0, 0, 0, 120, 0, 4)) // A, IN with cache-flush, TTL 120, 4 bytes
            out.write(address.address)
            return out.toByteArray()
        }

        /** Parses an A answer back (for tests). */
        fun parseAnswer(msg: ByteArray): Pair<String, String>? {
            val (name, next) = readName(msg, 12) ?: return null
            val ip = msg.copyOfRange(next + 10, next + 14)
            return name to InetAddress.getByAddress(ip).hostAddress!!
        }
    }
}
