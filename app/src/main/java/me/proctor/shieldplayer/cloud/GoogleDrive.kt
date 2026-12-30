package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import java.security.MessageDigest
import java.time.Instant

/**
 * [CloudStore] in the person's own Google Drive. Google lets this app see only the files it made there itself; the owner sees them all, in a folder named "Cats Eye".
 *
 * The files are known by a mark of the app's ([MARK]), never by where they are or what they're called now: the owner may move or rename them, and two TVs may make the
 * folder in the same second. One in the bin is gone. One without the mark, or that somebody else owns, isn't there.
 */
class GoogleDrive(private val signIn: GoogleSignIn, private val http: GoogleHttp) : CloudStore {
    private fun call(what: String, method: String, path: String, body: ByteArray? = null, type: String? = null, max: Int = GoogleHttp.SMALL): GoogleAnswer {
        val t = signIn.token()
        var a = http.drive(what, method, path, t, body, type, max)
        if (a.status == 401) { // it ran out early: one new token, one more try
            signIn.refused(t)
            a = http.drive(what, method, path, signIn.token(), body, type, max)
            if (a.status == 401) throw CloudError.SignInEnded()
        }
        return a
    }

    override fun list(): List<CloudStore.Item> {
        val out = ArrayList<CloudStore.Item>()
        val seen = HashSet<String>()
        var page: String? = null
        repeat(MAX_PAGES) {
            val a = call("list", "GET", "/drive/v3/files?spaces=drive&q=${GoogleHttp.enc(MINE)}&fields=${GoogleHttp.enc("nextPageToken,files($FIELDS)")}&pageSize=100" + (page?.let { "&pageToken=" + GoogleHttp.enc(it) } ?: ""))
            val m = good(a)
            (m["files"] as? List<*> ?: throw CloudError.Broken()).forEach { f -> (f as? Map<*, *>)?.takeIf(::ours)?.let { out += item(it) } }
            page = Json.s(m, "nextPageToken") ?: return out.distinctBy { it.id }.also { l -> listed = l.mapTo(HashSet()) { it.id } }
            if (!seen.add(page)) throw CloudError.Broken()
        }
        throw CloudError.Broken()
    }

    /** What the last listing had. */
    @Volatile private var listed: Set<String> = emptySet()

    override fun read(id: String, maxBytes: Int): ByteArray {
        // Drive hands out a file that's in the bin as if nothing had happened. The listing knows better, and what isn't in it is asked about first.
        if (id !in listed) look(id)
        val a = call("read", "GET", "/drive/v3/files/${safe(id)}?alt=media", max = maxBytes)
        if (!a.ok) throw refusal(a)
        if (a.webPage) throw CloudError.Offline()
        return a.body
    }

    override fun newIds(n: Int): List<String> {
        val m = good(call("ids", "GET", "/drive/v3/files/generateIds?space=drive&count=$n"))
        val ids = (m["ids"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
        if (ids.size < n || ids.any { !ID.matches(it) }) throw CloudError.Broken()
        return ids.take(n)
    }

    private fun look(id: String): CloudStore.Item = good(call("look", "GET", "/drive/v3/files/${safe(id)}?fields=${GoogleHttp.enc(FIELDS)}")).let { if (ours(it)) item(it) else throw CloudError.Missing() }

    private var folder: String? = null
    /** The "Cats Eye" folder, made if there's none. It's only there for the owner to look at: without one a file goes beside their own, and nothing here ever looks for a file by it. */
    private fun folder(): String? = folder ?: try {
        val there = (good(call("folders", "GET", "/drive/v3/files?spaces=drive&q=${GoogleHttp.enc("$MINE and mimeType = '$FOLDER'")}&fields=${GoogleHttp.enc("files($FIELDS)")}"))["files"] as? List<*>)
            ?.mapNotNull { f -> (f as? Map<*, *>)?.takeIf { marked(it) && Json.s(it, "mimeType") == FOLDER }?.let(::item) }?.minWithOrNull(compareBy({ it.created }, { it.id }))
        (there ?: item(good(call("mkdir", "POST", "/drive/v3/files?fields=${GoogleHttp.enc(FIELDS)}", Json.obj("name" to "Cats Eye", "mimeType" to FOLDER, "appProperties" to mapOf(MARK to "folder")).toByteArray(), "application/json; charset=UTF-8")))).id
    } catch (e: CloudError.SignInEnded) { throw e } catch (e: CloudError) { null }.also { folder = it }

    override fun create(id: String, name: String, body: ByteArray): CloudStore.Item {
        val f = folder()
        return try { create(id, name, body, f) } catch (e: CloudError.Missing) {
            if (f == null) throw e
            folder = null; create(id, name, body, null) // that folder went away since
        }
    }
    private fun create(id: String, name: String, body: ByteArray, folder: String?): CloudStore.Item {
        val cut = "catseye" + MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
        val head = "--$cut\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" +
            Json.obj(listOfNotNull("id" to safe(id), "name" to name, "appProperties" to mapOf(MARK to name), folder?.let { "parents" to listOf(it) })) + "\r\n--$cut\r\nContent-Type: ${type(body)}\r\n\r\n"
        val a = call("create", "POST", "/upload/drive/v3/files?uploadType=multipart&fields=${GoogleHttp.enc(FIELDS)}",
            head.toByteArray() + body + "\r\n--$cut--\r\n".toByteArray(), "multipart/related; boundary=$cut")
        if (a.status != 409) return item(good(a))
        // An earlier try got through after all. What's there may be from before a later change.
        val there = look(id)
        return if (there.md5 == md5(body)) there else update(id, body)
    }

    override fun update(id: String, body: ByteArray): CloudStore.Item =
        good(call("update", "PATCH", "/upload/drive/v3/files/${safe(id)}?uploadType=media&fields=${GoogleHttp.enc(FIELDS)}", body, type(body)))
            .let { if (ours(it)) item(it) else throw CloudError.Missing() } // written into the bin, where nobody reads it

    override fun delete(id: String) {
        val a = call("delete", "DELETE", "/drive/v3/files/${safe(id)}")
        if (!a.ok && a.status != 404) throw refusal(a)
    }

    override fun account(): CloudStore.Account {
        val u = good(call("about", "GET", "/drive/v3/about?fields=${GoogleHttp.enc("user(emailAddress,permissionId)")}"))["user"] as? Map<*, *>
        return CloudStore.Account(Json.s(u, "emailAddress"), Json.s(u, "permissionId") ?: throw CloudError.Broken())
    }

    private fun good(a: GoogleAnswer): Map<*, *> = if (!a.ok) throw refusal(a) else a.json ?: throw CloudError.Offline()

    private fun refusal(a: GoogleAnswer): CloudError {
        val e = a.json?.get("error") as? Map<*, *>
        val why = (e?.get("errors") as? List<*>)?.mapNotNull { Json.s(it as? Map<*, *>, "reason") }.orEmpty()
        return when {
            a.status >= 500 || a.status in 300..399 || a.json == null -> if (a.status == 429) CloudError.SlowDown(a.retryAfterMs) else CloudError.Offline(a.retryAfterMs)
            a.status == 404 -> CloudError.Missing()
            "storageQuotaExceeded" in why -> CloudError.Full()
            a.status == 429 || why.any { it in SLOW } -> CloudError.SlowDown(a.retryAfterMs)
            a.status == 403 -> CloudError.Blocked()
            else -> CloudError.Broken()
        }
    }

    private fun marked(m: Map<*, *>) = Json.s(m["appProperties"] as? Map<*, *>, MARK) != null
    private fun ours(m: Map<*, *>) = marked(m) && Json.s(m, "mimeType") != FOLDER && m["trashed"] != true && m["ownedByMe"] != false

    private fun item(m: Map<*, *>?): CloudStore.Item {
        val id = Json.s(m, "id")?.takeIf { ID.matches(it) } ?: throw CloudError.Broken()
        return CloudStore.Item(id, Json.s(m?.get("appProperties") as? Map<*, *>, MARK).orEmpty().take(200), Json.s(m, "md5Checksum")?.lowercase(), Json.l(m, "size") ?: 0, at(m, "modifiedTime"), at(m, "createdTime"))
    }

    private fun at(m: Map<*, *>?, k: String): Long = Json.s(m, k)?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0

    companion object {
        private const val FIELDS = "id,mimeType,md5Checksum,size,modifiedTime,createdTime,trashed,ownedByMe,appProperties"
        /** The app's own mark on a file: what it is, whatever it's called by now. */
        private const val MARK = "catseye"
        private const val FOLDER = "application/vnd.google-apps.folder"
        /** What's in the bin isn't there any more, and what somebody else shared isn't this household's. */
        private const val MINE = "'me' in owners and trashed = false"
        private const val MAX_PAGES = 20
        private val SLOW = setOf("rateLimitExceeded", "userRateLimitExceeded", "dailyLimitExceeded", "sharingRateLimitExceeded")
        /** An id goes into an address, so it's never taken on trust. */
        private val ID = Regex("[A-Za-z0-9_-]{1,128}")
        private fun safe(id: String) = if (ID.matches(id)) id else throw CloudError.Broken()
        private fun type(body: ByteArray) = if (body.size > 1 && body[0] == 0x1f.toByte() && body[1] == 0x8b.toByte()) "application/gzip" else "application/json"
        fun md5(b: ByteArray): String = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }
    }
}
