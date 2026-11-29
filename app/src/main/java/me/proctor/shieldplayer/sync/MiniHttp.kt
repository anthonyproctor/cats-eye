package me.proctor.shieldplayer.sync

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread

/** A minimal HTTP/1.1 server for the hub and the setup page. One request per connection. Never logs anything. */
class MiniHttp(private val maxBody: Int, private val handler: (Req) -> Resp) {
    data class Req(val method: String, val path: String, val headers: Map<String, String>, val body: String, val source: InetAddress)
    class Resp(val status: Int, val type: String, val body: ByteArray, val headers: List<Pair<String, String>> = emptyList()) {
        companion object {
            fun json(status: Int, json: String) = Resp(status, "application/json", json.toByteArray())
            fun html(status: Int, html: String, csp: String) = Resp(status, "text/html; charset=utf-8", html.toByteArray(),
                listOf("Content-Security-Policy" to csp, "X-Frame-Options" to "DENY", "Referrer-Policy" to "no-referrer"))
        }
    }

    private var socket: ServerSocket? = null
    @Volatile private var running = false
    val port get() = socket?.localPort ?: 0

    /** Binds [address] (null = all interfaces) on the first free port in [ports]. */
    fun start(address: InetAddress?, ports: List<Int>): Boolean {
        for (p in ports) {
            val s = ServerSocket()
            if (runCatching { s.reuseAddress = true; s.bind(if (address == null) InetSocketAddress(p) else InetSocketAddress(address, p), 16) }.isSuccess) {
                socket = s; running = true
                thread(name = "mini-http", isDaemon = true) {
                    while (running) {
                        val c = runCatching { s.accept() }.getOrNull() ?: break
                        thread(isDaemon = true) { runCatching { c.use { serve(it) } } }
                    }
                }
                return true
            }
            runCatching { s.close() }
        }
        return false
    }

    fun stop() { running = false; runCatching { socket?.close() }; socket = null }

    private fun serve(c: Socket) {
        c.soTimeout = 15_000
        val input = BufferedInputStream(c.getInputStream())
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (head.size() < 16_384) {
            val b = input.read(); if (b < 0) return
            head.write(b); last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
        }
        val lines = head.toString("ISO-8859-1").split("\r\n")
        val rl = lines.firstOrNull()?.split(' ') ?: return
        if (rl.size < 3) return
        val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val resp = if (len > maxBody) Resp.json(413, "{\"error\":\"too_large\"}") else {
            val body = ByteArray(len); var n = 0
            while (n < len) { val r = input.read(body, n, len - n); if (r < 0) break; n += r }
            runCatching { handler(Req(rl[0], rl[1], headers, String(body, 0, n, Charsets.UTF_8), c.inetAddress)) }
                .getOrElse { Resp.json(500, "{\"error\":\"server_error\"}") }
        }
        val out = c.getOutputStream()
        val sb = StringBuilder("HTTP/1.1 ${resp.status} ${if (resp.status < 400) "OK" else "Error"}\r\n")
        sb.append("Content-Type: ${resp.type}\r\nContent-Length: ${resp.body.size}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n")
        resp.headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1)); out.write(resp.body); out.flush()
    }
}

/** Device to hub over HTTP. [base] like "http://192.168.1.50:8765". */
class HttpTransport(@Volatile var base: String) : HubTransport {
    override fun call(method: String, path: String, body: String, token: String?): HubResponse {
        val c = URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 5_000; c.readTimeout = 15_000
            c.setRequestProperty("Content-Type", "application/json")
            token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (method != "GET") { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            return HubResponse(code, text)
        } catch (e: IOException) {
            throw e
        } finally { c.disconnect() }
    }
}
