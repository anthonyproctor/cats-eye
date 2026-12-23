package me.proctor.shieldplayer.subs

/** One subtitle cue. Times in milliseconds. */
data class SrtCue(val startMs: Long, val endMs: Long, val text: String)

/**
 * SubRip parsing and writing. Tolerant of what real files contain: a UTF-8 byte order mark, CRLF or CR line
 * ends, missing or wrong cue numbers, '.' instead of ',' before milliseconds, 1 to 3 millisecond digits,
 * extra spaces, position tags after the times, and blank lines inside a cue's text.
 */
object Srt {
    private val timing = Regex("""^\s*(\d{1,3}):(\d{1,2}):(\d{1,2})[,.](\d{1,3})\s*-->\s*(\d{1,3}):(\d{1,2}):(\d{1,2})[,.](\d{1,3})""")

    private fun ms(h: String, m: String, s: String, f: String): Long {
        val frac = when (f.length) { 1 -> f.toLong() * 100; 2 -> f.toLong() * 10; else -> f.toLong() }
        return ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + frac
    }

    fun parse(raw: String): List<SrtCue> {
        val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val lines = text.split('\n')
        val out = ArrayList<SrtCue>()
        var i = 0
        while (i < lines.size) {
            val mt = timing.find(lines[i])
            if (mt == null) { i++; continue }
            val g = mt.groupValues
            val start = ms(g[1], g[2], g[3], g[4])
            val end = ms(g[5], g[6], g[7], g[8])
            i++
            val body = ArrayList<String>()
            // Text runs until the next timing line.
            while (i < lines.size && !timing.containsMatchIn(lines[i])) { body += lines[i]; i++ }
            // Drop the next cue's number (if a timing line follows it) and trailing blank lines.
            while (body.isNotEmpty() && body.last().isBlank()) body.removeAt(body.size - 1)
            if (i < lines.size && body.isNotEmpty() && body.last().trim().let { it.isNotEmpty() && it.all(Char::isDigit) }) body.removeAt(body.size - 1)
            while (body.isNotEmpty() && body.last().isBlank()) body.removeAt(body.size - 1)
            // Blank lines inside a cue collapse to one line break.
            val compact = body.fold(ArrayList<String>()) { acc, l -> if (l.isBlank() && (acc.isEmpty() || acc.last().isBlank())) acc else acc.apply { add(l) } }
            body.clear(); body.addAll(compact.filter { it.isNotBlank() })
            val t = body.joinToString("\n").trim()
            if (t.isNotEmpty() && end > start) out += SrtCue(start, end, t)
        }
        return out.sortedBy { it.startMs }
    }

    /** Moves every cue by [offsetMs] (positive = later). Cues pushed wholly before zero are dropped; partial ones are clipped. */
    fun shift(cues: List<SrtCue>, offsetMs: Long): List<SrtCue> = cues.mapNotNull { c ->
        val s = c.startMs + offsetMs
        val e = c.endMs + offsetMs
        if (e <= 0) null else SrtCue(maxOf(0, s), e, c.text)
    }

    private fun stamp(ms: Long): String {
        val h = ms / 3_600_000; val m = ms / 60_000 % 60; val s = ms / 1000 % 60; val f = ms % 1000
        return "%02d:%02d:%02d,%03d".format(h, m, s, f)
    }

    fun write(cues: List<SrtCue>): String = buildString {
        cues.forEachIndexed { n, c ->
            append(n + 1).append('\n')
            append(stamp(c.startMs)).append(" --> ").append(stamp(c.endMs)).append('\n')
            append(c.text).append("\n\n")
        }
    }
}
