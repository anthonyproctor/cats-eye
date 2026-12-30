package me.proctor.shieldplayer.cloud

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import me.proctor.shieldplayer.MiniJson
import me.proctor.shieldplayer.sync.Json
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Google's sign-in and Drive addresses on this machine, answering as Google's pages say they do (read 12/28/2026:
 * identity/protocols/oauth2/limited-input-device and workspace/drive/api/guides/handle-errors), so the real request
 * code runs without a request ever leaving the Mac. [say] queues answers ahead of the ordinary ones.
 */
class FakeGoogle : AutoCloseable {
    class Asked(val method: String, val path: String, val query: Map<String, String>, val form: Map<String, String>, val headers: Map<String, String>, val body: ByteArray)
    class Say(val status: Int, val body: String, val type: String = "application/json; charset=UTF-8", val headers: Map<String, String> = emptyMap(), val cutTo: Int? = null)
    class Kept(val id: String, val name: String, var body: ByteArray, var modified: Long, val created: Long, /** What the app called it, whatever it's called now. */ var tag: String? = name, var parent: String? = null, val folder: Boolean = false) {
        var before: ByteArray? = null; var binned = false; /** False: somebody else shared it. */ var mine = true
    }

    val asked = java.util.Collections.synchronizedList(ArrayList<Asked>())
    /** Answers to give first, by "code", "token", "list", "read", "create", "update", "delete", "about", "ids", "look". */
    private val queue = ConcurrentHashMap<String, ArrayDeque<Say>>()
    fun say(what: String, vararg s: Say) { queue.getOrPut(what) { ArrayDeque() }.addAll(s) }

    /** Every file, and apart from them the folders. */
    val files = LinkedHashMap<String, Kept>(); val folders = LinkedHashMap<String, Kept>()
    var access = "access-1"; var refresh = "refresh-PLANTED-1"; var scope = GoogleSignIn.SCOPE
    var userCode = "GQVQ-JKEC"
    /** The person has pressed Allow. */
    var allowed = true
    var pageSize = 100
    /** Names the account. */
    var permission = "0123456789"
    /** Called before each answer, off the lock, with the kind of call. */
    @Volatile var slow: (String) -> Unit = {}
    /** The next this many listings, or downloads, show a file as it was before its last change. */
    var oldLists = 0; var oldReads = 0
    var date: String? = null
    /** These calls do their work, and then the answer is lost. */
    @Volatile var loseAnswers: String? = null
    private var ids = 0

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex -> if (ex.requestURI.path.endsWith("/about")) slow("about"); runCatching { answer(ex) }.onFailure { println("fake google: ${it.javaClass.simpleName} ${it.message}") }; ex.close() }
        executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        start()
    }
    val url = "http://127.0.0.1:${server.address.port}"
    override fun close() = server.stop(0)

    private fun pairs(s: String?) = s.orEmpty().split('&').filter { '=' in it }.associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    private fun answer(ex: HttpExchange) = synchronized(this) {
        val body = ex.requestBody.readBytes()
        val h = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }
        val path = ex.requestURI.path
        val a = Asked(h["x-http-method-override"] ?: ex.requestMethod, path, pairs(ex.requestURI.rawQuery), if (h["content-type"]?.startsWith("application/x-www-form") == true) pairs(String(body)) else emptyMap(), h, body)
        asked += a
        val what = when {
            path == "/device/code" -> "code"; path == "/token" -> "token"
            path.endsWith("/generateIds") -> "ids"; path == "/drive/v3/about" -> "about"
            path == "/drive/v3/files" && a.method == "POST" -> "mkdir"; path == "/drive/v3/files" && "mimeType = " in a.query["q"].orEmpty() -> "folders"; path == "/drive/v3/files" -> "list"; path == "/upload/drive/v3/files" -> "create"
            path.startsWith("/upload/drive/v3/files/") -> "update"
            a.method == "DELETE" -> "delete"; a.query["alt"] == "media" -> "read"
            else -> "look"
        }
        val planned = queue[what]?.removeFirstOrNull()
        if (planned != null) return@synchronized send(ex, planned)
        if (what != "code" && what != "token" && h["authorization"] != "Bearer $access") return@synchronized send(ex, UNAUTHORIZED)
        when (what) {
            "code" -> send(ex, Say(200, Json.obj("device_code" to "device-PLANTED", "user_code" to userCode, "verification_url" to "https://www.google.com/device", "expires_in" to 1800, "interval" to 5)))
            "token" -> send(ex, when {
                a.form["client_id"] != ID || a.form["client_secret"] != SECRET -> Say(401, """{"error":"invalid_client","error_description":"The OAuth client was not found."}""")
                a.form["grant_type"] == "refresh_token" -> if (a.form["refresh_token"] != refresh) INVALID_GRANT else Say(200, Json.obj("access_token" to access, "expires_in" to 3920, "scope" to scope, "token_type" to "Bearer"))
                !allowed -> PENDING
                else -> Say(200, Json.obj("access_token" to access, "expires_in" to 3920, "scope" to scope, "token_type" to "Bearer", "refresh_token" to refresh))
            })
            "ids" -> send(ex, Say(200, Json.obj("kind" to "drive#generatedIds", "space" to "drive", "ids" to List((a.query["count"] ?: "1").toInt()) { "id_${++ids}" })))
            "about" -> send(ex, Say(200, """{"user":{"emailAddress":"samandriley@example.com","permissionId":"$permission"}}"""))
            "list" -> {
                val from = a.query["pageToken"]?.toInt() ?: 0
                val old = oldLists > 0; if (old) oldLists--
                check("trashed = false" in a.query["q"].orEmpty() && "'me' in owners" in a.query["q"].orEmpty()) { "all of it" }
                // Google lists this app's folder beside its files.
                val shown = (files.values + folders.values).filter { !it.binned && it.mine }; val page = shown.drop(from).take(pageSize)
                send(ex, Say(200, Json.obj(listOf("files" to page.map { Json.Raw(item(it, old)) }) + if (from + pageSize < shown.size) listOf("nextPageToken" to "${from + pageSize}") else emptyList())))
            }
            "folders" -> send(ex, Say(200, Json.obj("files" to folders.values.filter { !it.binned && it.mine }.map { Json.Raw(item(it)) })))
            "mkdir" -> { val m = MiniJson.parse(String(body)) as Map<*, *>; val id = "folder_${++ids}"; folders[id] = Kept(id, m["name"] as String, ByteArray(0), NOW, NOW, (m["appProperties"] as? Map<*, *>)?.get("catseye") as? String, folder = true); send(ex, Say(200, item(folders.getValue(id)))) }
            "look" -> files[path.substringAfterLast('/')].let { send(ex, if (it == null) MISSING else Say(200, item(it))) }
            "read" -> files[path.substringAfterLast('/')].let { f ->
                if (f == null) send(ex, MISSING) else { val old = oldReads > 0; if (old) oldReads--; raw(ex, 200, if (old) f.before ?: f.body else f.body, "application/gzip") }
            }
            "create" -> {
                // multipart/related: a JSON part, then the bytes.
                val cut = "--" + h.getValue("content-type").substringAfter("boundary=")
                val text = String(body, Charsets.ISO_8859_1)
                val parts = text.split(cut)
                check(parts.size == 4 && parts[3] == "--\r\n") { "bad multipart" }
                val meta = MiniJson.parse(String(parts[1].substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1))) as Map<*, *>
                val parent = (meta["parents"] as? List<*>)?.single() as String?; check(parent != "appDataFolder") { "the hidden folder is refused to TVs" }
                val id = meta["id"] as String
                if (parent != null && folders[parent] == null) send(ex, MISSING) else if (id in files) send(ex, CONFLICT) else {
                    files[id] = Kept(id, meta["name"] as String, parts[2].substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1), NOW, NOW, (meta["appProperties"] as? Map<*, *>)?.get("catseye") as? String, parent)
                    send(ex, if (loseAnswers == what) Say(503, "", "text/plain") else Say(200, item(files.getValue(id))))
                }
            }
            "update" -> files[path.substringAfterLast('/')].let { f ->
                check(a.method == "PATCH" && a.query["uploadType"] == "media")
                if (f == null) send(ex, MISSING) else { f.before = f.body; f.body = body; f.modified += 1000; send(ex, Say(200, item(f))) }
            }
            "delete" -> if (files.remove(path.substringAfterLast('/')) == null) send(ex, MISSING) else { ex.sendResponseHeaders(204, -1) }
        }
    }

    private fun item(f: Kept, old: Boolean = false): String {
        val b = if (old) f.before ?: f.body else f.body
        return Json.obj("id" to f.id, "name" to f.name, "md5Checksum" to GoogleDrive.md5(b), "size" to b.size.toString(), "modifiedTime" to Instant.ofEpochMilli(f.modified).toString(), "createdTime" to Instant.ofEpochMilli(f.created).toString(),
            "mimeType" to if (f.folder) "application/vnd.google-apps.folder" else "application/gzip", "trashed" to f.binned, "ownedByMe" to f.mine, "appProperties" to f.tag?.let { mapOf("catseye" to it) })
    }

    private fun send(ex: HttpExchange, s: Say) {
        s.headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
        val b = s.body.toByteArray()
        if (s.cutTo != null) { // says how long it is, then stops early
            ex.responseHeaders.add("Content-Type", s.type); ex.sendResponseHeaders(s.status, b.size.toLong()); ex.responseBody.write(b, 0, s.cutTo); ex.responseBody.flush(); ex.close()
        } else raw(ex, s.status, b, s.type)
    }

    private fun raw(ex: HttpExchange, status: Int, b: ByteArray, type: String) {
        ex.responseHeaders.add("Content-Type", type)
        date?.let { ex.responseHeaders.set("Date", it) }
        ex.sendResponseHeaders(status, if (b.isEmpty()) -1 else b.size.toLong())
        if (b.isNotEmpty()) ex.responseBody.write(b)
    }

    companion object {
        const val NOW = 1_798_480_000_000L
        // Made up, and not in the shape of real ones.
        const val ID = "made-up-app-id"; const val SECRET = "made-up-PLANTED-secret"
        val PENDING = Say(428, """{"error":"authorization_pending","error_description":"Precondition Required"}""")
        val SLOW_DOWN = Say(403, """{"error":"slow_down","error_description":"Forbidden"}""")
        val DENIED = Say(403, """{"error":"access_denied","error_description":"Forbidden"}""")
        val INVALID_GRANT = Say(400, """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}""")
        fun error(status: Int, reason: String, text: String = "private words from Google") = Say(status, """{"error":{"errors":[{"domain":"global","reason":"$reason","message":"$text"}],"code":$status,"message":"$text"}}""")
        val UNAUTHORIZED = error(401, "authError"); val MISSING = error(404, "notFound"); val CONFLICT = error(409, "fileIdInUse")
        val FULL = error(403, "storageQuotaExceeded")
        val HOTEL = Say(200, "<html><body>Welcome! Sign in to our Wi-Fi</body></html>", "text/html")
    }
}

class MemoryVault : CloudVault {
    val kept = LinkedHashMap<String, String>()
    var works = true
    override fun get(name: String) = kept[name]
    override fun put(name: String, value: String): Boolean { if (works) kept[name] = value; return works }
    override fun forget(name: String) { kept.remove(name) }
}
