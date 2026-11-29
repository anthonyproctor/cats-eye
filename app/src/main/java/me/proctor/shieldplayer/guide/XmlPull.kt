package me.proctor.shieldplayer.guide

import java.io.Reader

/**
 * Minimal streaming XML reader, enough for XMLTV: elements, attributes, text, CDATA, entities,
 * comments, processing instructions and a simple DOCTYPE. It never holds more than one text node
 * (capped) in memory, so a file of tens of MB streams through in constant space.
 *
 * Safety (threat-1.12 M1): no DTD processing and no entity expansion beyond the five predefined and numeric
 * references; names are cut at [MAX_NAME], attribute values at [MAX_ATTR_VALUE], at most [MAX_ATTRS] per element,
 * and elements deeper than [MAX_DEPTH] are skipped. A bad character reference becomes U+FFFD, never an exception.
 */
class XmlPull(private val reader: Reader, private val maxText: Int = 8_192) {
    companion object {
        const val MAX_NAME = 128
        const val MAX_ATTRS = 32
        const val MAX_ATTR_VALUE = 8_192
        const val MAX_DEPTH = 32
    }
    private var depth = 0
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
                    depth--
                    if (depth >= MAX_DEPTH) continue // the end of a skipped deep element
                    return Ev.END
                }
                else -> {
                    name = readName()
                    attrs.clear()
                    val selfClosing = readAttributes()
                    if (depth >= MAX_DEPTH) { if (!selfClosing) depth++; continue } // too deep: skip it
                    if (selfClosing) pendingEnd = name else depth++
                    return Ev.START
                }
            }
        }
    }

    private fun isNameEnd(c: Int) = c < 0 || c == '>'.code || c == '/'.code || c == '='.code || Character.isWhitespace(c)

    private fun readName(): String {
        val sb = StringBuilder(16)
        while (!isNameEnd(peek())) { val c = read(); if (sb.length < MAX_NAME) sb.append(c.toChar()) }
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
                    // Every attribute counts toward MAX_ATTRS, bare ones (no '=') included (H3, final-1.13).
                    if (peek() != '='.code) { if (attrs.size < MAX_ATTRS || key in attrs) attrs[key] = ""; continue }
                    read()
                    skipWs()
                    val quote = read()
                    if (quote != '"'.code && quote != '\''.code) continue
                    val sb = StringBuilder()
                    val sink = StringBuilder()
                    while (true) {
                        val ch = read()
                        if (ch < 0 || ch == quote) break
                        val out = if (sb.length < MAX_ATTR_VALUE) sb else sink.also { it.setLength(0) }
                        if (ch == '&'.code) appendEntity(out) else out.append(ch.toChar())
                    }
                    if (sb.length > MAX_ATTR_VALUE) sb.setLength(MAX_ATTR_VALUE)
                    if (attrs.size < MAX_ATTRS || key in attrs) attrs[key] = sb.toString()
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
            e.startsWith("#x") || e.startsWith("#X") -> out.appendCodePoint(safeCodePoint(e.substring(2).toIntOrNull(16)))
            e.startsWith("#") -> out.appendCodePoint(safeCodePoint(e.substring(1).toIntOrNull()))
            else -> out.append('&').append(e).append(';')
        }
    }

    /** 0x1 to 0x10FFFF and not a surrogate; anything else (or unreadable) is U+FFFD. */
    private fun safeCodePoint(cp: Int?): Int = if (cp == null || cp < 1 || cp > 0x10FFFF || cp in 0xD800..0xDFFF) 0xFFFD else cp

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
