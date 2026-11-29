package me.proctor.shieldplayer

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * The whole catalog (live, movies, series, categories) as one compact binary file, so the app opens
 * instantly from disk and refreshes in the background. Holds no credentials and no stream URLs.
 */
object CatalogCache {
    private const val MAGIC = 0x53504331 // "SPC1"
    private const val VERSION = 3 // 2: channels carry archiveDays; 3: movies and shows carry tmdb

    fun write(file: File, data: LibraryData, savedAtMs: Long) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        DataOutputStream(BufferedOutputStream(tmp.outputStream(), 128 * 1024)).use { o ->
            o.writeInt(MAGIC); o.writeInt(VERSION); o.writeLong(savedAtMs)
            o.writeInt(data.live.size)
            for (g in data.live) {
                o.str(g.category.id); o.str(g.category.name)
                o.writeInt(g.channels.size)
                for (c in g.channels) {
                    o.str(c.streamId); o.str(c.name); o.str(c.categoryId); o.writeInt(c.number ?: Int.MIN_VALUE)
                    o.opt(c.logo); o.opt(c.epgId); o.writeInt(c.archiveDays)
                }
            }
            o.cats(data.movieCats)
            o.writeInt(data.movies.size)
            for (m in data.movies) {
                o.str(m.id); o.str(m.name); o.opt(m.poster); o.writeDouble(m.rating ?: -1.0); o.str(m.categoryId); o.writeLong(m.added); o.str(m.ext); o.opt(m.tmdb)
            }
            o.cats(data.showCats)
            o.writeInt(data.shows.size)
            for (s in data.shows) {
                o.str(s.id); o.str(s.name); o.opt(s.cover); o.opt(s.backdrop); o.opt(s.plot); o.opt(s.genre)
                o.writeDouble(s.rating ?: -1.0); o.str(s.categoryId); o.writeLong(s.updated); o.opt(s.tmdb)
            }
        }
        file.delete()
        if (!tmp.renameTo(file)) throw java.io.IOException("catalog cache rename failed")
    }

    /** The cached catalog and when it was saved, or null if missing, old format or damaged. */
    fun read(file: File): Pair<LibraryData, Long>? {
        if (!file.exists()) return null
        return try {
            DataInputStream(BufferedInputStream(file.inputStream(), 128 * 1024)).use { i ->
                if (i.readInt() != MAGIC || i.readInt() != VERSION) return null
                val saved = i.readLong()
                val live = List(i.readInt()) {
                    val cat = Category(i.str(), i.str())
                    val ch = List(i.readInt()) {
                        Channel(i.str(), i.str(), i.str(), i.readInt().takeIf { it != Int.MIN_VALUE }, i.opt(), i.opt(), i.readInt())
                    }
                    CategoryGroup(cat, ch)
                }
                val movieCats = i.cats()
                val movies = List(i.readInt()) {
                    Movie(i.str(), i.str(), i.opt(), i.readDouble().takeIf { it >= 0 }, i.str(), i.readLong(), i.str(), i.opt())
                }
                val showCats = i.cats()
                val shows = List(i.readInt()) {
                    Show(i.str(), i.str(), i.opt(), i.opt(), i.opt(), i.opt(), i.readDouble().takeIf { it >= 0 }, i.str(), i.readLong(), i.opt())
                }
                LibraryData(live, movieCats, movies, showCats, shows) to saved
            }
        } catch (e: Exception) {
            null
        }
    }

    // Length-prefixed UTF-8 (writeUTF caps at 64 KB, plots can be long).
    private fun DataOutputStream.str(s: String) { val b = s.toByteArray(Charsets.UTF_8); writeInt(b.size); write(b) }
    private fun DataOutputStream.opt(s: String?) { if (s == null) writeInt(-1) else str(s) }
    private fun DataOutputStream.cats(c: List<Category>) { writeInt(c.size); c.forEach { str(it.id); str(it.name) } }
    private fun DataInputStream.str(): String { val n = readInt(); val b = ByteArray(n); readFully(b); return String(b, Charsets.UTF_8) }
    private fun DataInputStream.opt(): String? { val n = readInt(); if (n < 0) return null; val b = ByteArray(n); readFully(b); return String(b, Charsets.UTF_8) }
    private fun DataInputStream.cats(): List<Category> = List(readInt()) { Category(str(), str()) }
}
