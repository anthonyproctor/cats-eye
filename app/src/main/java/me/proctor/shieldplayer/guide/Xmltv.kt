package me.proctor.shieldplayer.guide

import java.io.Reader
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Receives programmes as they stream out of an XMLTV file. */
fun interface XmltvSink {
    fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?)
    /** 1.14: with the programme's first <category>. Sinks that don't care keep the five-argument form. */
    fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?, category: String?) = programme(channel, start, stop, title, desc)
}

object Xmltv {
    /**
     * XMLTV time: "yyyyMMddHHmmss +hhmm". Seconds, minutes and the offset are optional; the offset may
     * be "+hh:mm", "Z" or missing (missing means UTC). Returns epoch seconds, or null if unreadable.
     */
    fun parseTime(raw: String?): Long? {
        if (raw == null) return null
        val s = raw.trim()
        var i = 0
        while (i < s.length && i < 14 && s[i].isDigit()) i++
        if (i < 12) return null
        val d = s.substring(0, i).padEnd(14, '0')
        val dt = try {
            LocalDateTime.of(
                d.substring(0, 4).toInt(), d.substring(4, 6).toInt(), d.substring(6, 8).toInt(),
                d.substring(8, 10).toInt(), d.substring(10, 12).toInt(), d.substring(12, 14).toInt(),
            )
        } catch (e: Exception) {
            return null
        }
        val rest = s.substring(i).trim()
        val offsetSec = when {
            rest.isEmpty() || rest.equals("Z", true) || rest.equals("UTC", true) || rest.equals("GMT", true) -> 0
            rest[0] == '+' || rest[0] == '-' -> {
                val digits = rest.substring(1).filter { it.isDigit() }
                if (digits.length < 2) return null
                val hh = digits.substring(0, 2).toInt()
                val mm = if (digits.length >= 4) digits.substring(2, 4).toInt() else 0
                if (hh > 18 || mm > 59 || hh * 3600 + mm * 60 > 18 * 3600) return null // ZoneOffset's range (threat M8)
                (hh * 3600 + mm * 60) * (if (rest[0] == '-') -1 else 1)
            }
            else -> return null
        }
        return dt.toEpochSecond(ZoneOffset.ofTotalSeconds(offsetSec))
    }

    /**
     * Streams [reader] and calls [sink] for each complete programme (channel, start, title required).
     * A missing or bad stop is passed as 0; the builder fills it from the next programme.
     * Returns the number of programme elements seen.
     */
    const val MAX_TITLE = 300
    const val MAX_CATEGORY = 60
    const val MAX_PROGRAMME_S = 24L * 3600

    /** What a parse saw: the <tv> root (an empty guide only counts with one) and programme elements. */
    class Stats {
        var sawRoot = false; var sawEnd = false; var programmes = 0
        /** Whether a download may replace the guide on hand (M2): a <tv> that opened but never closed was cut off,
         *  however much it held; without any <tv>, only a download that kept programmes counts. */
        fun usable(kept: Int): Boolean = if (sawRoot) sawEnd else kept > 0
    }

    fun parse(reader: Reader, sink: XmltvSink, stats: Stats? = null, channels: ((id: String, names: List<String>, icon: String?) -> Unit)? = null): Int {
        val p = XmlPull(reader)
        var inChannel = false
        var chId = ""
        val chNames = ArrayList<String>()
        var chIcon: String? = null
        var inName = false
        val nameSb = StringBuilder()
        var seen = 0
        var inProgramme = false
        var channel = ""
        var start: Long? = null
        var stop = 0L
        var title: String? = null
        var desc: String? = null
        var category: String? = null
        var icon: String? = null
        var field: String? = null
        val sb = StringBuilder()
        while (true) {
            when (p.next()) {
                XmlPull.Ev.START -> when {
                    p.name == "tv" -> stats?.sawRoot = true
                    channels != null && p.name == "channel" -> { inChannel = true; chId = p.attrs["id"]?.trim().orEmpty(); chNames.clear(); chIcon = null }
                    inChannel && p.name == "display-name" -> { inName = true; nameSb.setLength(0) }
                    inChannel && p.name == "icon" && chIcon == null -> chIcon = p.attrs["src"]?.trim()?.takeIf { it.startsWith("https://") }
                    p.name == "programme" -> {
                        inProgramme = true
                        seen++
                        channel = p.attrs["channel"]?.trim().orEmpty()
                        start = parseTime(p.attrs["start"])
                        stop = parseTime(p.attrs["stop"]) ?: 0L
                        title = null
                        desc = null
                        category = null
                        icon = null
                        field = null
                    }
                    inProgramme && p.name == "icon" && icon == null -> icon = p.attrs["src"]?.trim()?.takeIf { (it.startsWith("http") || it.startsWith("asset:///")) && it.length <= 2_000 && GuideIcons.MARK_CHAR !in it }
                    inProgramme && field == null &&
                        ((p.name == "title" && title == null) || (p.name == "desc" && desc == null) || (p.name == "category" && category == null)) -> {
                        field = p.name
                        sb.setLength(0)
                    }
                }
                XmlPull.Ev.TEXT -> {
                    if (field != null && sb.length < 8_192) sb.append(p.text)
                    if (inName && nameSb.length < 200) nameSb.append(p.text)
                }
                XmlPull.Ev.END -> when {
                    p.name == "tv" -> stats?.sawEnd = true
                    inName && p.name == "display-name" -> { inName = false; nameSb.toString().trim().take(200).takeIf { it.isNotEmpty() && chNames.size < 8 }?.let { chNames += it } }
                    inChannel && p.name == "channel" -> { inChannel = false; if (chId.isNotEmpty()) channels?.invoke(chId.take(200), chNames.toList(), chIcon) }
                    field != null && p.name == field -> {
                        // \u0001 marks programme art in the description file (GuideIcons); never let text forge it.
                        val v = sb.toString().replace(GuideIcons.MARK_CHAR, ' ').trim()
                        when (field) { "title" -> title = v; "category" -> category = v.take(MAX_CATEGORY).ifEmpty { null }; else -> desc = v.ifEmpty { null } }
                        field = null
                    }
                    p.name == "programme" -> {
                        val st = start
                        val t = title
                        val tooLong = stop > 0 && st != null && (stop - st > MAX_PROGRAMME_S || stop < st)
                        if (inProgramme && st != null && channel.isNotEmpty() && !t.isNullOrEmpty() && !tooLong) {
                            sink.programme(channel, st, stop, t.take(MAX_TITLE), GuideIcons.pack(icon, desc), category)
                        }
                        inProgramme = false
                    }
                }
                XmlPull.Ev.EOF -> { stats?.programmes = seen; return seen }
            }
        }
    }
}


/**
 * Programme art (XMLTV <icon src>) rides in front of the description in the description file, so the
 * compact in-memory guide doesn't grow: "\u0001<url>\u0001<description>".
 */
object GuideIcons {
    private const val MARK = '\u0001'
    const val MARK_CHAR = MARK
    fun pack(icon: String?, desc: String?): String? = if (icon.isNullOrEmpty()) desc else "$MARK$icon$MARK${desc.orEmpty()}"
    fun icon(raw: String?): String? = raw?.takeIf { it.startsWith(MARK) }?.substring(1)?.substringBefore(MARK)
    fun desc(raw: String?): String? = if (raw?.startsWith(MARK) == true) raw.substring(1).substringAfter(MARK).ifEmpty { null } else raw
}
