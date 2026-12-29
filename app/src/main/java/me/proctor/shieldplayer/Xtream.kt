package me.proctor.shieldplayer

import java.net.URLEncoder

data class Credentials(val server: String, val username: String, val password: String)

data class Category(val id: String, val name: String)

data class Channel(
    val streamId: String,
    val name: String,
    val categoryId: String,
    val number: Int?,
    val logo: String? = null,
    val epgId: String? = null, // epg_channel_id: links the channel to XMLTV programmes
    val archiveDays: Int = 0,  // tv_archive=1 with tv_archive_duration (days): catch-up is available
)

/** What sign-in tells us about the account. */
data class AccountInfo(val maxConnections: Int, val activeConnections: Int = 0, val status: String? = null, val timeZone: String? = null, /** 1.50: the reply had a count of streams in use. */ val counted: Boolean = true)

data class CategoryGroup(val category: Category, val channels: List<Channel>)

/** [message] is safe to show on the TV. [detail] is a short technical hint shown only in debug builds. Neither holds credentials. */
class XtreamException(message: String, val detail: String? = null, val kind: ErrorKind = ErrorKind.UNKNOWN) : Exception(message)

/** Pure Xtream Codes helpers: URL building, JSON parsing, grouping, redaction. No Android APIs. */
object Xtream {
    const val UNCATEGORIZED_ID = "__none__"

    /** Accepts "host:8080", "http://host:8080/", or a pasted ".../player_api.php" and returns "http://host:8080". */
    fun normalizeServer(input: String): String {
        var s = input.trim()
        if (s.isEmpty()) throw XtreamException("Enter your server address.", kind = ErrorKind.BAD_ADDRESS)
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            s = "http://$s"
        }
        val q = s.indexOf('?')
        if (q >= 0) s = s.substring(0, q)
        s = s.trimEnd('/')
        if (s.endsWith("/player_api.php", ignoreCase = true)) s = s.dropLast("/player_api.php".length)
        if (s.endsWith("/get.php", ignoreCase = true)) s = s.dropLast("/get.php".length)
        return s.trimEnd('/')
    }

    private fun q(v: String) = URLEncoder.encode(v, "UTF-8")

    private fun seg(v: String) = URLEncoder.encode(v, "UTF-8").replace("+", "%20")

    fun apiUrl(c: Credentials, action: String? = null): String {
        val base = "${c.server}/player_api.php?username=${q(c.username)}&password=${q(c.password)}"
        return if (action == null) base else "$base&action=${q(action)}"
    }

    fun epgUrl(c: Credentials, streamId: String, limit: Int = 2): String =
        "${apiUrl(c, "get_short_epg")}&stream_id=${q(streamId)}&limit=$limit"

    fun streamUrl(c: Credentials, streamId: String, ext: String): String =
        "${c.server}/live/${seg(c.username)}/${seg(c.password)}/${seg(streamId)}.$ext"

    /** Login check. Throws XtreamException with a user-safe message (never contains credentials). */
    /** Validates the login reply. Unknown connection limits count as 1, the safe choice. */
    fun checkAuth(json: String): AccountInfo {
        val notXtream = "That doesn't look like an Xtream server. Check the address."
        val root = try { MiniJson.parse(json) } catch (e: Exception) {
            throw XtreamException(notXtream, "reply is not JSON", ErrorKind.NOT_XTREAM)
        }
        val obj = root as? Map<*, *> ?: throw XtreamException(notXtream, "reply is not an object", ErrorKind.NOT_XTREAM)
        val info = obj["user_info"] as? Map<*, *> ?: throw XtreamException(notXtream, "no user_info", ErrorKind.NOT_XTREAM)
        val auth = info["auth"]
        val ok = when (auth) {
            is Number -> auth.toLong() == 1L
            is String -> auth == "1"
            is Boolean -> auth
            else -> false
        }
        if (!ok) throw XtreamException(Errors.friendly(ErrorKind.BAD_LOGIN).title, "auth=0", ErrorKind.BAD_LOGIN)
        val status = info["status"] as? String
        if (status != null && !status.equals("Active", ignoreCase = true)) {
            throw XtreamException("This account is ${status.lowercase()}. Check with your provider.", "status=$status", ErrorKind.ACCOUNT_INACTIVE)
        }
        val max = str(info["max_connections"])?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 1
        val count = str(info["active_cons"])?.trim()?.toIntOrNull()
        val active = count?.coerceAtLeast(0) ?: 0
        val tz = ((obj["server_info"] as? Map<*, *>)?.get("timezone") as? String)?.trim()?.ifEmpty { null }
        return AccountInfo(max, active, status, tz, counted = count != null)
    }

    fun xmltvUrl(c: Credentials): String =
        "${c.server}/xmltv.php?username=${q(c.username)}&password=${q(c.password)}"

    private fun str(v: Any?): String? = when (v) {
        null -> null
        is String -> v
        is Long -> v.toString()
        is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        else -> v.toString()
    }

    private fun list(json: String, what: String): List<Map<*, *>> {
        val root = try { MiniJson.parse(json) } catch (e: Exception) {
            throw XtreamException("The channel list didn't load. Try again in a minute.", "$what reply is not JSON", ErrorKind.SERVER)
        }
        return when (root) {
            is List<*> -> root.filterIsInstance<Map<*, *>>()
            is Map<*, *> -> if (root.isEmpty()) emptyList() else throw XtreamException("The channel list didn't load. Try again in a minute.", "unexpected $what object")
            else -> throw XtreamException("The channel list didn't load. Try again in a minute.", "unexpected $what reply")
        }
    }

    fun parseCategories(json: String): List<Category> =
        list(json, "categories").mapNotNull { m ->
            val id = str(m["category_id"]) ?: return@mapNotNull null
            Category(id, str(m["category_name"])?.trim().orEmpty().ifEmpty { "Category $id" })
        }

    fun parseStreams(json: String): List<Channel> =
        list(json, "channels").mapNotNull { m ->
            val id = str(m["stream_id"])?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Channel(
                streamId = id,
                name = str(m["name"])?.trim().orEmpty().ifEmpty { "Channel $id" },
                categoryId = str(m["category_id"]) ?: UNCATEGORIZED_ID,
                number = str(m["num"])?.toIntOrNull(),
                logo = str(m["stream_icon"])?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) },
                epgId = str(m["epg_channel_id"])?.trim()?.takeIf { it.isNotEmpty() },
                archiveDays = if (str(m["tv_archive"])?.trim() == "1") (str(m["tv_archive_duration"])?.trim()?.toIntOrNull()?.coerceIn(0, 30) ?: 0) else 0,
            )
        }

    /** Groups channels under categories in server order; drops empty categories; unknown ids go to "Other". */
    fun group(allCategories: List<Category>, allChannels: List<Channel>): List<CategoryGroup> {
        // Duplicate ids would break list keys on the TV, so keep the first of each.
        val categories = allCategories.distinctBy { it.id }
        val channels = allChannels.distinctBy { it.categoryId to it.streamId }
        val byCat = channels.groupBy { it.categoryId }
        val known = categories.map { it.id }.toSet()
        val out = categories.mapNotNull { cat ->
            byCat[cat.id]?.let { CategoryGroup(cat, sortChannels(it)) }
        }.toMutableList()
        val orphans = channels.filter { it.categoryId !in known }
        if (orphans.isNotEmpty()) out.add(CategoryGroup(Category(UNCATEGORIZED_ID, "Other"), sortChannels(orphans)))
        return out
    }

    private fun sortChannels(l: List<Channel>) = l.sortedWith(compareBy({ it.number ?: Int.MAX_VALUE }))

    /** For logs: strips everything after the host so no user, password or stream id ever reaches Logcat. */
    fun redact(url: String?): String {
        if (url == null) return "<none>"
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return "<redacted>"
        val pathStart = url.indexOf('/', schemeEnd + 3)
        val hostPart = if (pathStart < 0) url.substringBefore('?') else url.substring(0, pathStart)
        val at = hostPart.indexOf('@', schemeEnd + 3)
        val clean = if (at >= 0) hostPart.substring(0, schemeEnd + 3) + hostPart.substring(at + 1) else hostPart
        return "$clean/<redacted>"
    }
}
