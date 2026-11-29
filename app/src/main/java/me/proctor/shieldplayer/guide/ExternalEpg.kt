package me.proctor.shieldplayer.guide

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import me.proctor.shieldplayer.Channel
import java.io.File

/**
 * An external XMLTV guide (1.12 network part). It fills channels the provider's guide doesn't cover and gives
 * logos to channels that have none. The address is kept like a login (threat-1.12 M4): in the Keystore vault on
 * this device only, never synced, logged or shown; Settings shows the host.
 */
object ExternalEpg {
    private const val VAULT_KEY = "epg_url"

    fun url(ctx: Context): String? = runCatching { me.proctor.shieldplayer.sync.LocalVault(ctx).get(VAULT_KEY) }.getOrNull()?.takeIf { it.isNotBlank() }
    fun setUrl(ctx: Context, url: String?) = me.proctor.shieldplayer.sync.LocalVault(ctx).put(VAULT_KEY, url?.trim()?.takeIf { it.isNotEmpty() })

    /** Null when fine, else what to fix. http works but anyone on the path can change it, so Settings says so. */
    fun check(input: String): String? {
        val s = input.trim()
        if (s.length > 2_000) return "That address is too long"
        val u = runCatching { java.net.URL(s) }.getOrNull() ?: return "Enter a full address starting with https://"
        if (u.protocol != "https" && u.protocol != "http") return "Enter a full address starting with https://"
        if (u.host.isNullOrEmpty()) return "Enter a full address starting with https://"
        return null
    }

    /**
     * How names are compared: lowercase letters and digits only, without a short country prefix ("US: ", "UK | ")
     * or quality words (HD, FHD, UHD, 4K, SD). Names are cut to 200 characters; no pattern is built from them.
     */
    fun normalize(name: String): String {
        var s = name.take(200).lowercase()
        val sep = s.indexOfFirst { it == ':' || it == '|' }
        if (sep in 1..3 && s.substring(0, sep).trim().all { it.isLetter() }) s = s.substring(sep + 1)
        val words = s.split(' ', '-', '_', '.', '(', ')', '[', ']').filter { it.isNotEmpty() && it !in QUALITY }
        return words.joinToString("").filter { it.isLetterOrDigit() }
    }
    private val QUALITY = setOf("hd", "fhd", "uhd", "4k", "sd", "hevc", "h265", "raw", "backup")

    /** Matches feed channels to ours, one at a time as the feed's <channel> elements stream past. */
    class Matcher(channels: List<Channel>) {
        private val byEpg = HashMap<String, MutableList<String>>()
        private val byName = HashMap<String, MutableList<String>>()
        /** stream id to the feed's channel key. */
        val map = HashMap<String, String>()
        /** stream id to a logo from the feed (https only). */
        val logos = HashMap<String, String>()
        val wanted = HashSet<String>()

        init {
            channels.forEach { c ->
                EpgKey.of(c.epgId)?.let { byEpg.getOrPut(it) { ArrayList() } += c.streamId }
                normalize(c.name).takeIf { it.length >= 2 }?.let { byName.getOrPut(it) { ArrayList() } += c.streamId }
            }
        }

        fun channel(id: String, names: List<String>, icon: String?) {
            val key = EpgKey.of(id) ?: return
            val hits = LinkedHashSet<String>()
            byEpg[key]?.let { hits += it }
            names.forEach { n -> byName[normalize(n)]?.let { hits += it } }
            for (sid in hits) {
                if (map.size >= MAX_MATCHED) break
                if (sid !in map) { map[sid] = key; wanted += key }
                if (icon != null && sid !in logos && icon.startsWith("https://") && icon.length <= 2_000) logos[sid] = icon
            }
        }
    }
    const val MAX_MATCHED = 20_000

    // ------------------------------------------------------------ the map file (stream id, key, logo)

    fun writeMap(dir: File, m: Matcher) {
        val tmp = File(dir, "map.tsv.tmp")
        tmp.bufferedWriter().use { w ->
            for ((sid, key) in m.map) w.append(clean(sid)).append('\t').append(clean(key)).append('\t').append(clean(m.logos[sid] ?: "")).append('\n')
            for ((sid, logo) in m.logos) if (sid !in m.map) w.append(clean(sid)).append('\t').append('\t').append(clean(logo)).append('\n')
        }
        if (!tmp.renameTo(File(dir, "map.tsv"))) tmp.delete()
    }
    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

    fun readMap(dir: File): Pair<Map<String, String>, Map<String, String>> {
        val f = File(dir, "map.tsv")
        if (!f.isFile || f.length() > 8L shl 20) return emptyMap<String, String>() to emptyMap()
        val keys = HashMap<String, String>(); val logos = HashMap<String, String>()
        f.forEachLine { line ->
            val p = line.split('\t')
            if (p.size >= 3) { if (p[1].isNotEmpty()) keys[p[0]] = p[1]; if (p[2].startsWith("https://")) logos[p[0]] = p[2] }
        }
        return keys to logos
    }
}

/** Filled logos by stream id, read by [me.proctor.shieldplayer.ui.ChannelArt] for channels with no logo. */
object LogoFill {
    val logos = mutableStateMapOf<String, String>()
    fun forChannel(c: Channel): String? = if (c.logo.isNullOrBlank()) ImageRules.strict(logos[c.streamId]) else null
}
