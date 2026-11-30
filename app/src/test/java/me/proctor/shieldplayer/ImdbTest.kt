package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream

/** A fake ratings file shaped like IMDb's title.ratings.tsv.gz. Made-up ids. */
class ImdbTest {
    private fun gz(text: String): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray()
    private val fixture = buildString {
        append("tconst\taverageRating\tnumVotes\n")
        for (i in 1..20_000) append("tt%07d\t%.1f\t%d\n".format(i, 1.0 + (i % 90) / 10.0, i * 3))
        append("tt9999999\tnot-a-number\t5\n")
        append("garbage\n")
    }

    @Test fun streamsAGzipAndKeepsOnlyKnownIds() {
        val known = setOf("tt0000042", "tt0012345", "tt0019999", "tt7654321" /* not in the file */)
        val r = Imdb.lines(ByteArrayInputStream(gz(fixture)), Long.MAX_VALUE, { false }).use { Imdb.parse(it.lineSequence(), known) }
        assertEquals(setOf("tt0000042", "tt0012345", "tt0019999"), r.keys)
        assertEquals(Imdb.Rating(5.2, 126), r["tt0000042"])
        assertEquals("5.2", r.getValue("tt0000042").label)
    }

    @Test fun badRowsAndWrongHeadersAreSkipped() {
        assertTrue(Imdb.parse(sequenceOf("a\tb\tc", "tt0000001\t8.0\t10"), setOf("tt0000001")).isEmpty())
        assertTrue(Imdb.parse(emptySequence(), setOf("tt0000001")).isEmpty())
        val r = Imdb.parse(sequenceOf("tconst\taverageRating\tnumVotes", "tt0000001\t11.5\t10", "tt0000002\t7.5\t-1", "tt0000003\t7.5", "tt0000004\t6.4\t9"),
            setOf("tt0000001", "tt0000002", "tt0000003", "tt0000004"))
        assertEquals(setOf("tt0000004"), r.keys)
        assertTrue(Imdb.parse(sequenceOf("tconst\taverageRating\tnumVotes", "tt0000001\t8.0\t1"), emptySet()).isEmpty())
    }

    @Test fun capsStopAnOversizedDownload() {
        val bytes = gz(fixture)
        // A gzip bomb: tiny compressed, huge expanded. The decompressed cap stops it.
        val bomb = gz("tconst\taverageRating\tnumVotes\n" + "x".repeat(199) .let { line -> (1..10_000).joinToString("\n") { line } })
        assertTrue(bomb.size < 100_000)
        val big = CappedStream(java.util.zip.GZIPInputStream(ByteArrayInputStream(bomb)), cap = 1_000_000, deadline = Long.MAX_VALUE)
        assertTrue(runCatching { big.bufferedReader().use { Imdb.parse(it.lineSequence(), setOf("tt0000001")) } }.exceptionOrNull() is IOException)
        // The deadline and the idle stop both end it.
        var now = 0L
        assertTrue(runCatching { Imdb.lines(ByteArrayInputStream(bytes), deadline = 5, stop = { false }, now = { now.also { now += 10 } }).use { Imdb.parse(it.lineSequence(), setOf("tt0000001")) } }.exceptionOrNull() is IOException)
        assertTrue(runCatching { Imdb.lines(ByteArrayInputStream(bytes), Long.MAX_VALUE, stop = { true }).use { Imdb.parse(it.lineSequence(), setOf("tt0000001")) } }.exceptionOrNull() is IOException)
        assertTrue(Imdb.GZ_CAP in 8L * 1024 * 1024..32L * 1024 * 1024)
    }

    @Test fun knownIdsAreBoundedAndChecked() {
        val k = LinkedHashMap<String, String>()
        assertTrue(Imdb.addKnown(k, "m:1", "tt0000001"))
        assertFalse(Imdb.addKnown(k, "m:1", "tt0000001")) // no change, no write
        assertFalse(Imdb.addKnown(k, "m:2", "nm0000001")) // a person, not a title
        assertFalse(Imdb.addKnown(k, "m:3", "tt12"))
        assertFalse(Imdb.addKnown(k, "m:4", "tt0000001; DROP"))
        for (i in 1..Imdb.MAX_KNOWN + 50) Imdb.addKnown(k, "m:x$i", "tt%07d".format(i))
        assertEquals(Imdb.MAX_KNOWN, k.size)
        assertFalse("m:1" in k) // oldest dropped first
        val back = Imdb.decodeKnown(Imdb.encodeKnown(k))
        assertEquals(k, back)
        assertEquals(mapOf("tt0000001" to Imdb.Rating(8.4, 12)), Imdb.decodeRatings(Imdb.encodeRatings(mapOf("tt0000001" to Imdb.Rating(8.4, 12)))))
        assertTrue(Imdb.decodeRatings("bad\nnm1\t1\t1\ntt0000001\t0.5\t3\n").isEmpty())
    }

    @Test fun refreshRules() {
        val now = 20_000_000_000L
        assertFalse(Imdb.due(null, 0, known = 0, now = now)) // nothing known: nothing to fetch
        assertTrue(Imdb.due(null, 0, 1, now))
        assertFalse(Imdb.due(now - Imdb.DAY_MS * 3, 0, 10, now))
        assertTrue(Imdb.due(now - Services.WEEK_MS, 0, 10, now))
        assertFalse(Imdb.due(now - Imdb.DAY_MS / 2, Imdb.EARLY_AFTER, 10, now)) // early, but at most daily
        assertTrue(Imdb.due(now - Imdb.DAY_MS, Imdb.EARLY_AFTER, 10, now))
        assertFalse(Imdb.due(now - Imdb.DAY_MS, Imdb.EARLY_AFTER - 1, 10, now))
        assertTrue(Imdb.due(now + 2 * Imdb.DAY_MS, 0, 10, now)) // clock went back
    }

    @Test fun redirectsStayOnTheDatasetHost() {
        assertEquals("https://datasets.imdbws.com/title.ratings.tsv.gz", SameHost.target(Imdb.URL_, "/title.ratings.tsv.gz", Imdb.HOST).toString())
        listOf("https://evil.example/x.gz", "http://datasets.imdbws.com/x.gz", "https://datasets.imdbws.com.evil.example/x", "https://u@datasets.imdbws.com/x", null)
            .forEach { assertNull(it ?: "null", SameHost.target(Imdb.URL_, it, Imdb.HOST)) }
    }

    @Test fun imdbIdComesFromTheTmdbCallsAlreadyMade() {
        val movie = Tmdb.parse("""{"id":5,"title":"Fake","imdb_id":"tt0123456"}""", tv = false)!!
        assertEquals("tt0123456", movie.imdbId)
        val show = Tmdb.parse("""{"id":6,"name":"Fake Show","external_ids":{"imdb_id":"tt7654321","tvdb_id":1}}""", tv = true)!!
        assertEquals("tt7654321", show.imdbId)
        assertNull(Tmdb.parse("""{"id":7,"title":"Bad","imdb_id":"javascript:x"}""", tv = false)!!.imdbId)
    }
}
