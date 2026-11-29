package me.proctor.shieldplayer.guide

import java.io.Reader
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Receives programmes as they stream out of an XMLTV file. */
fun interface XmltvSink {
    fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?)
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
                if (hh > 18 || mm > 59) return null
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
    fun parse(reader: Reader, sink: XmltvSink): Int {
        val p = XmlPull(reader)
        var seen = 0
        var inProgramme = false
        var channel = ""
        var start: Long? = null
        var stop = 0L
        var title: String? = null
        var desc: String? = null
        var field: String? = null
        val sb = StringBuilder()
        while (true) {
            when (p.next()) {
                XmlPull.Ev.START -> when {
                    p.name == "programme" -> {
                        inProgramme = true
                        seen++
                        channel = p.attrs["channel"]?.trim().orEmpty()
                        start = parseTime(p.attrs["start"])
                        stop = parseTime(p.attrs["stop"]) ?: 0L
                        title = null
                        desc = null
                        field = null
                    }
                    inProgramme && field == null &&
                        ((p.name == "title" && title == null) || (p.name == "desc" && desc == null)) -> {
                        field = p.name
                        sb.setLength(0)
                    }
                }
                XmlPull.Ev.TEXT -> if (field != null && sb.length < 8_192) sb.append(p.text)
                XmlPull.Ev.END -> when {
                    field != null && p.name == field -> {
                        val v = sb.toString().trim()
                        if (field == "title") title = v else desc = v.ifEmpty { null }
                        field = null
                    }
                    p.name == "programme" -> {
                        val st = start
                        val t = title
                        if (inProgramme && st != null && channel.isNotEmpty() && !t.isNullOrEmpty()) {
                            sink.programme(channel, st, stop, t, desc)
                        }
                        inProgramme = false
                    }
                }
                XmlPull.Ev.EOF -> return seen
            }
        }
    }
}
