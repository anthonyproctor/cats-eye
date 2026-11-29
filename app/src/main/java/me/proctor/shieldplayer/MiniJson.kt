package me.proctor.shieldplayer

/**
 * Tiny JSON reader so the parsing code runs the same in plain JVM unit tests
 * and on the device, with no extra libraries. Produces Map, List, String,
 * Double/Long, Boolean or null.
 */
object MiniJson {
    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipWs()
        val v = p.readValue()
        p.skipWs()
        if (p.i != text.length) throw IllegalArgumentException("Trailing data at ${p.i}")
        return v
    }

    /** Deeper nesting than this is refused cleanly (1.11 threat check: no stack overflow from crafted JSON). */
    const val MAX_DEPTH = 64

    private class Parser(val s: String) {
        var i = 0
        var depth = 0

        fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun readValue(): Any? {
            skipWs()
            if (i >= s.length) throw IllegalArgumentException("Unexpected end")
            return when (val c = s[i]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) readNumber() else throw IllegalArgumentException("Bad char at $i")
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("Bad literal at $i")
            i += word.length
            return v
        }

        private fun readObject(): Map<String, Any?> {
            if (++depth > MAX_DEPTH) throw IllegalArgumentException("Too deep")
            val m = LinkedHashMap<String, Any?>()
            i++
            skipWs()
            if (s[i] == '}') { i++; depth--; return m }
            while (true) {
                skipWs()
                val k = readString()
                skipWs()
                if (s[i] != ':') throw IllegalArgumentException("Expected : at $i")
                i++
                m[k] = readValue()
                skipWs()
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; depth--; return m }
                    else -> throw IllegalArgumentException("Expected , or } at $i")
                }
            }
        }

        private fun readArray(): List<Any?> {
            if (++depth > MAX_DEPTH) throw IllegalArgumentException("Too deep")
            val l = ArrayList<Any?>()
            i++
            skipWs()
            if (s[i] == ']') { i++; depth--; return l }
            while (true) {
                l.add(readValue())
                skipWs()
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; depth--; return l }
                    else -> throw IllegalArgumentException("Expected , or ] at $i")
                }
            }
        }

        private fun readString(): String {
            if (s[i] != '"') throw IllegalArgumentException("Expected string at $i")
            i++
            val sb = StringBuilder()
            while (true) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> throw IllegalArgumentException("Bad escape $e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun readNumber(): Any {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            val t = s.substring(start, i)
            return t.toLongOrNull() ?: t.toDouble()
        }
    }
}
