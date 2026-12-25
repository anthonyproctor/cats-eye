package me.proctor.shieldplayer

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A tiny HTTP server for "Sign in with your phone". It listens on the TV's Wi-Fi or Ethernet address only
 * (never all interfaces), serves one form at /s/<token>, and takes one POST. It never logs anything:
 * no request lines, no bodies. [onCredentials] runs on the server thread and returns a future that
 * completes with null on success or a short error to show on the phone.
 */
class PhoneSignInServer(
    val link: PhoneLink,
    private val kind: Kind = Kind.SIGN_IN,
    /** 1.45: answers for [Kind.FAVORITES] (it has more than one page); [onSubmit] isn't used for it. */
    private val list: ListPages? = null,
    private val onSubmit: (Map<String, String>) -> CompletableFuture<String?>,
) {
    /** Which form the phone gets: the TV sign-in, or the OpenSubtitles details from Settings. */
    enum class Kind { SIGN_IN, SUBTITLES, FAVORITES }

    /** 1.45: Bring your favorites. Runs on the server's thread. */
    interface ListPages {
        /** The page as it is now: the box to type in, or the list to check. */
        fun page(): String
        /** One sent form. Null: show [page] again at the same address (so a refresh never sends twice). */
        fun submit(fields: Map<String, String>): String?
    }

    private fun form(error: String? = null) = when (kind) {
        Kind.SIGN_IN -> formPage(error)
        Kind.SUBTITLES -> subtitlesPage(error)
        Kind.FAVORITES -> list?.page() ?: page("Not found", "", null)
    }
    private val maxBody get() = if (kind == Kind.FAVORITES) PhoneLink.MAX_LIST_BODY else PhoneLink.MAX_BODY
    private var socket: ServerSocket? = null
    @Volatile private var running = false
    var url: String? = null
        private set
    /** The short form to type by hand, shown beside the QR (1.38, D9). Same session and limits as [url]. */
    var shortUrl: String? = null
        private set

    /** Starts on the LAN address. Returns false if the TV has no LAN address (then the QR option is hidden). */
    fun start(): Boolean = start(lanAddress())

    /** [start] on a given address (tests use loopback). */
    internal fun start(addr: InetAddress?): Boolean {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("phone-sign-in")) return false
        if (addr == null) return false
        var ss: ServerSocket? = null
        for (port in listOf(8765, 8766, 8767, 0)) {
            val cand = ServerSocket()
            if (runCatching { cand.reuseAddress = true; cand.bind(InetSocketAddress(addr, port), 8) }.isSuccess) { ss = cand; break }
            runCatching { cand.close() }
        }
        if (ss == null) return false
        socket = ss
        running = true
        url = "http://${addr.hostAddress}:${ss.localPort}/s/${link.token}"
        shortUrl = "http://${addr.hostAddress}:${ss.localPort}/s/${link.shortCode}"
        thread(name = "phone-sign-in", isDaemon = true) {
            while (running) {
                val c = runCatching { ss.accept() }.getOrNull() ?: break
                // Home network only, checked before anything is read; a small pool, extra connections closed.
                if (!me.proctor.shieldplayer.sync.HubNet.allowed(c.inetAddress)) { runCatching { c.close() }; continue }
                waiting.add(c)
            }
        }
        return true
    }

    /** A browser's spare connection waits here, not on a worker, and leaves without an answer ([me.proctor.shieldplayer.sync.WaitingRoom]). */
    private val waiting = me.proctor.shieldplayer.sync.WaitingRoom { c ->
        try { pool.execute { runCatching { c.use { handle(it) } } } }
        catch (e: java.util.concurrent.RejectedExecutionException) { runCatching { c.close() } }
    }
    private val pool = java.util.concurrent.ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, java.util.concurrent.ArrayBlockingQueue(16)).apply { allowCoreThreadTimeOut(true) }

    /**
     * Stops taking requests. A request already in hand finishes its answer: a successful sign-in moves the TV off the
     * sign-in screen (which stops this server) before the phone's POST is answered, and interrupting it then told the
     * phone "The TV didn't answer" although the TV had signed in (found in the 1.38 emulator smoke). Each request is
     * bounded anyway (10 s to read, 60 s for the TV's answer).
     */
    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
        waiting.clear()
        pool.shutdown()
    }

    private fun handle(c: Socket) {
        c.soTimeout = 250
        val until = System.currentTimeMillis() + 10_000 // the whole request, headers and body, within 10 s
        val input = BufferedInputStream(c.getInputStream())
        val head = me.proctor.shieldplayer.sync.MiniHttp.readHead(input, until, 8192)?.plus("\r\n\r\n") ?: return respond(c, 400, page("Bad request", "", null))
        val host = Regex("(?im)^host:\\s*(\\S+)\\s*$").find(head)?.groupValues?.get(1)
        if (!me.proctor.shieldplayer.sync.HubNet.hostOk(host)) return respond(c, 421, page("Wrong address", "Scan the code on your TV again.", null))
        val requestLine = head.lineSequence().firstOrNull().orEmpty().split(' ')
        if (requestLine.size < 3) return respond(c, 400, page("Bad request", "", null))
        val method = requestLine[0]
        val path = requestLine[1]
        when (link.check(c.inetAddress, path)) {
            PhoneLink.Verdict.FORBIDDEN -> return respond(c, 403, page("Not allowed", "This page only works on your home network.", null))
            PhoneLink.Verdict.TOO_MANY -> return respond(c, 429, page("Slow down", "Too many tries. Wait a minute.", null))
            PhoneLink.Verdict.GONE -> return respond(c, 410, if (kind == Kind.FAVORITES) BringPages.closed(link.used) else page("This code has expired", "Use the new code on your TV.", null))
            PhoneLink.Verdict.NOT_FOUND -> return respond(c, 404, page("Not found", "Scan the code on your TV again.", null))
            PhoneLink.Verdict.OK -> {}
        }
        when (method) {
            "GET" -> respond(c, 200, form())
            "POST" -> {
                val len = Regex("(?im)^content-length:\\s*(\\d+)\\s*$").find(head)?.groupValues?.get(1)?.toIntOrNull()
                if (len == null || len > maxBody) return respond(c, 413, page("Too long", if (kind == Kind.FAVORITES) "Send at most ${BringNames.MAX_NAMES} channels and ${BringTitles.MAX_TITLES} movies and shows at a time." else "", null))
                val body = ByteArray(len)
                var n = 0
                while (n < len) {
                    if (System.currentTimeMillis() > until) return
                    val r = try { input.read(body, n, len - n) } catch (e: java.net.SocketTimeoutException) { continue }
                    if (r < 0) break; n += r
                }
                val text = String(body, 0, n, Charsets.UTF_8)
                if (kind == Kind.FAVORITES) {
                    val f = PhoneLink.parseList(text) ?: return respond(c, 400, page("Bad request", "", null))
                    val html = runCatching { list?.submit(f) }.getOrElse { page("Something went wrong", "Go back and try again.", false) }
                    return if (html == null) respond(c, 303, "", path.substringBefore('?').takeIf { it.startsWith("/s/") }) else respond(c, 200, html)
                }
                val fields: Map<String, String> = if (kind == Kind.SIGN_IN) {
                    val f = PhoneLink.parseForm(text) ?: return respond(c, 200, form("Enter the server address."))
                    mapOf("server" to f.server, "username" to f.username, "password" to f.password)
                } else {
                    PhoneLink.parseFields(text, setOf("apikey", "os_username", "os_password"))
                        ?: return respond(c, 200, form("Fill in at least one field."))
                }
                if (!link.consume()) return respond(c, 410, page("This code has expired", "Use the new code on your TV.", null))
                val err = runCatching { onSubmit(fields).get(60, TimeUnit.SECONDS) }.getOrElse { "The TV didn't answer. Check the TV." }
                if (err == null) respond(c, 200, page(if (kind == Kind.SIGN_IN) "Signed in on your TV" else "Saved on your TV", "You can put your phone away.", true))
                else respond(c, 200, page("Couldn't sign in", "$err Scan the new code on your TV to try again.", false))
            }
            else -> respond(c, 405, page("Not allowed", "", null))
        }
    }


    private fun respond(c: Socket, code: Int, html: String, location: String? = null) {
        val body = html.toByteArray(Charsets.UTF_8)
        val reason = mapOf(200 to "OK", 303 to "See Other", 400 to "Bad Request", 403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed",
            410 to "Gone", 413 to "Payload Too Large", 421 to "Misdirected Request", 429 to "Too Many Requests")[code] ?: "OK"
        val headers = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            (if (location != null) "Location: $location\r\n" else "") +
            "Cache-Control: no-store\r\n" +
            "Referrer-Policy: no-referrer\r\n" +
            "X-Frame-Options: DENY\r\n" +
            "X-Content-Type-Options: nosniff\r\n" +
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'\r\n" +
            "Connection: close\r\n\r\n"
        val out = c.getOutputStream()
        out.write(headers.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    companion object {
        /** The TV's address on Wi-Fi or Ethernet (IPv4, private range). Never loopback, never mobile data. */
        fun lanAddress(): InetAddress? {
            val ifaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
                .filter { runCatching { it.isUp && !it.isLoopback && !it.isVirtual }.getOrDefault(false) }
            fun pick(list: List<NetworkInterface>) = list.flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            return pick(ifaces.filter { it.name.startsWith("wlan") || it.name.startsWith("eth") }) ?: pick(ifaces)
        }

        internal const val STYLE = """
:root{color-scheme:light dark;--bg:#0f1422;--fg:#f3f5fa;--muted:#a9b1c6;--field:#1b2236;--line:#33405f;--accent:#8fb4ff;--onaccent:#0b1020}
@media (prefers-color-scheme: light){:root{--bg:#f4f6fb;--fg:#141824;--muted:#556079;--field:#fff;--line:#c9d1e4;--accent:#2f5fd0;--onaccent:#fff}}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--fg);font:17px/1.45 -apple-system,system-ui,sans-serif}
main{max-width:460px;margin:0 auto;padding:28px 16px 40px}h1{font-size:26px;margin:0 0 6px}p{margin:0 0 18px;color:var(--muted)}
label{display:block;font-weight:600;margin:16px 0 6px}input{width:100%;font-size:18px;padding:14px;border-radius:12px;border:1px solid var(--line);background:var(--field);color:var(--fg)}
button{width:100%;margin-top:24px;font-size:18px;font-weight:700;padding:16px;border:0;border-radius:14px;background:var(--accent);color:var(--onaccent)}
.note{margin-top:22px;font-size:14px}.err{color:#ff8a80;font-weight:600}.ok{font-size:44px;margin-bottom:8px}
"""

        fun formPage(error: String? = null): String = """<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Cats Eye sign in</title><style>$STYLE</style></head>
<body><main><h1>Sign in to Cats Eye</h1><p>Use the details from your TV provider. They go straight to your TV.</p>
${if (error != null) "<p class=\"err\">${PhoneLink.escapeHtml(error)}</p>" else ""}
<form method="post" autocomplete="on">
<label for="server">Server</label>
<input id="server" name="server" type="url" inputmode="url" autocomplete="url" autocapitalize="none" autocorrect="off" spellcheck="false" placeholder="http://host:8080" required>
<label for="username">Username</label>
<input id="username" name="username" type="text" autocomplete="username" autocapitalize="none" autocorrect="off" spellcheck="false" required>
<label for="password">Password</label>
<input id="password" name="password" type="password" autocomplete="current-password" required>
<button type="submit">Sign in</button>
</form>
<p class="note">This page talks only to your TV over your home network. Nothing goes to the internet, and this link works once, for 5 minutes.</p>
</main></body></html>"""

        fun subtitlesPage(error: String? = null): String = """<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Cats Eye subtitles</title><style>$STYLE</style></head>
<body><main><h1>OpenSubtitles for Cats Eye</h1><p>Fill in what you want to change. Empty fields keep what the TV has.</p>
${if (error != null) "<p class=\"err\">${PhoneLink.escapeHtml(error)}</p>" else ""}
<form method="post" autocomplete="on">
<label for="apikey">API key</label>
<input id="apikey" name="apikey" type="text" autocapitalize="none" autocorrect="off" spellcheck="false" autocomplete="off">
<label for="os_username">OpenSubtitles username (optional)</label>
<input id="os_username" name="os_username" type="text" autocomplete="username" autocapitalize="none" autocorrect="off" spellcheck="false">
<label for="os_password">OpenSubtitles password (optional)</label>
<input id="os_password" name="os_password" type="password" autocomplete="current-password">
<button type="submit">Save on TV</button>
</form>
<p class="note">This page talks only to your TV over your home network. The login lets the TV download subtitles; it's kept only on the TV. This link works once, for 5 minutes.</p>
</main></body></html>"""

        fun page(title: String, body: String, ok: Boolean?): String = """<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Cats Eye</title><style>$STYLE</style></head>
<body><main>${when (ok) { true -> "<div class=\"ok\">&#10003;</div>"; false -> "<div class=\"ok err\">!</div>"; null -> "" }}
<h1>${PhoneLink.escapeHtml(title)}</h1><p>${PhoneLink.escapeHtml(body)}</p></main></body></html>"""
    }
}
