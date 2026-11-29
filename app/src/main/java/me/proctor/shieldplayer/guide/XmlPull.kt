package me.proctor.shieldplayer.guide

import java.io.Reader

/**
 * Minimal streaming XML reader, enough for XMLTV: elements, attributes, text, CDATA, entities,
 * comments, processing instructions and a simple DOCTYPE. It never holds more than one text node
 * (capped) in memory, so a file of tens of MB streams through in constant space.
 */
class XmlPull(private val reader: Reader, private val maxText: Int = 8_192) {
    enum class Ev { START, END, TEXT, EOF }

    var name: String = ""
        private set
    val attrs = HashMap<String, String>(8)
    val text = StringBuilder()

    private val buf = CharArray(64 * 1024)
    private var pos = 0
    private var lim = 0
    private var pendingEnd: String? = null

    private fun fill(): Boolean {
        if (pos < lim) return true
        val n = reader.read(buf, 0, buf.size)
        if (n <= 0) { lim = 0; pos = 0; return false }
        lim = n; pos = 0
        return true
    }

    private fun peek(): Int = if (fill()) buf[pos].code else -1
    private fun read(): Int = if (fill()) buf[pos++].code else -1

    fun next(): Ev {
        pendingEnd?.let { name = it; pendingEnd = null; return Ev.END }
        while (true) {
            val c = peek()
            if (c < 0) return Ev.EOF
            if (c != '<'.code) {
                readText()
                return Ev.TEXT
            }
            read() // '<'
            when (peek()) {
                '?'.code -> skipUntil("?>")
                '!'.code -> {
                    read()
                    when (peek()) {
                        '-'.code -> skipUntil("-->")
                        '['.code -> { // <![CDATA[
                            repeat(7) { read() }
                            text.setLength(0)
                            readUntil("]]>")
                            return Ev.TEXT
                        }
                        else -> skipDeclaration()
                    }
                }
                '/'.code -> {
                    read()
                    name = readName()
                    skipUntil(">")
                    return Ev.END
                }
                else -> {
                    name = readName()
                    attrs.clear()
                    if (readAttributes()) pendingEnd = name
                    return Ev.START
                }
            }
        }
    }

    private fun isNameEnd(c: Int) = c < 0 || c == '>'.code || c == '/'.code || c == '='.code || Character.isWhitespace(c)

    private fun readName(): String {
        val sb = StringBuilder(16)
        while (!isNameEnd(peek())) sb.append(read().toChar())
        return sb.toString()
    }

    private fun skipWs() { while (peek() >= 0 && Character.isWhitespace(peek())) read() }

    /** Returns true if the tag was self-closing. */
    private fun readAttributes(): Boolean {
        while (true) {
            skipWs()
            when (val c = peek()) {
                -1 -> return false
                '>'.code -> { read(); return false }
                '/'.code -> { read(); skipWs(); if (peek() == '>'.code) read(); return true }
                else -> {
                    val key = readName()
                    if (key.isEmpty()) { read(); continue } // stray character; skip it
                    skipWs()
                    if (peek() != '='.code) { attrs[key] = ""; continue }
                    read()
                    skipWs()
                    val quote = read()
                    if (quote != '"'.code && quote != '\''.code) continue
                    val sb = StringBuilder()
                    while (true) {
                        val ch = read()
                        if (ch < 0 || ch == quote) break
                        if (ch == '&'.code) appendEntity(sb) else sb.append(ch.toChar())
                    }
                    attrs[key] = sb.toString()
                    if (c < 0) return false
                }
            }
        }
    }

    private fun readText() {
        text.setLength(0)
        while (true) {
            val c = peek()
            if (c < 0 || c == '<'.code) return
            read()
            if (c == '&'.code) {
                if (text.length < maxText) appendEntity(text) else appendEntity(StringBuilder())
            } else if (text.length < maxText) {
                text.append(c.toChar())
            }
        }
    }

    private fun appendEntity(out: StringBuilder) {
        val sb = StringBuilder(8)
        while (sb.length < 10) {
            val c = peek()
            if (c < 0 || c == '<'.code) break
            read()
            if (c == ';'.code) break
            sb.append(c.toChar())
        }
        val e = sb.toString()
        when {
            e == "amp" -> out.append('&')
            e == "lt" -> out.append('<')
            e == "gt" -> out.append('>')
            e == "quot" -> out.append('"')
            e == "apos" -> out.append('\'')
            e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let { out.appendCodePoint(it) }
            e.startsWith("#") -> e.substring(1).toIntOrNull()?.let { out.appendCodePoint(it) }
            else -> out.append('&').append(e).append(';')
        }
    }

    private fun skipUntil(end: String) {
        var matched = 0
        while (true) {
            val c = read()
            if (c < 0) return
            matched = if (c == end[matched].code) matched + 1 else if (c == end[0].code) 1 else 0
            if (matched == end.length) return
        }
    }

    private fun readUntil(end: String) {
        var matched = 0
        while (true) {
            val c = read()
            if (c < 0) return
            if (text.length < maxText + end.length) text.append(c.toChar())
            matched = if (c == end[matched].code) matched + 1 else if (c == end[0].code) 1 else 0
            if (matched == end.length) {
                if (text.length >= end.length && text.endsWith(end)) text.setLength(text.length - end.length)
                if (text.length > maxText) text.setLength(maxText)
                return
            }
        }
    }

    private fun skipDeclaration() { // <!DOCTYPE ...> with an optional [internal subset]
        var depth = 0
        while (true) {
            val c = read()
            if (c < 0) return
            if (c == '['.code) depth++
            if (c == ']'.code) depth--
            if (c == '>'.code && depth <= 0) return
        }
    }
}
