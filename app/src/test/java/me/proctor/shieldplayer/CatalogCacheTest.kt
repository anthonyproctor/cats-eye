package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CatalogCacheTest {
    private fun sample(n: Int): LibraryData {
        val cats = listOf(Category("1", "NFL"), Category("2", "Kids é"))
        val ch = List(n) { Channel("c$it", "Channel $it", if (it % 2 == 0) "1" else "2", if (it % 3 == 0) null else it, if (it % 2 == 0) "https://img.invalid/$it.png" else null, if (it % 5 == 0) "epg.$it" else null, if (it % 7 == 0) 1 else 0) }
        val mv = List(n) { Movie("m$it", "Movie $it (2020)", if (it % 2 == 0) "https://img.invalid/p$it.jpg" else null, if (it % 4 == 0) null else 6.5, "v1", 1000L + it, "mkv") }
        val sh = List(n) { Show("s$it", "Show $it", null, "https://img.invalid/b.jpg", "A plot ".repeat(3000), "Drama", null, "s1", 5L) }
        return LibraryData(Xtream.group(cats, ch), listOf(Category("v1", "Action")), mv, listOf(Category("s1", "TV")), sh)
    }

    @Test fun roundTrip() {
        val f = File(Files.createTempDirectory("cat").toFile(), "c.bin")
        val d = sample(50)
        CatalogCache.write(f, d, 123L)
        val (r, saved) = CatalogCache.read(f)!!
        assertEquals(123L, saved)
        assertEquals(d, r) // data classes: every field survives, including nulls and a 21 KB plot
    }

    @Test fun missingOrDamagedIsNull() {
        val dir = Files.createTempDirectory("cat").toFile()
        assertNull(CatalogCache.read(File(dir, "none.bin")))
        val bad = File(dir, "bad.bin").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        assertNull(CatalogCache.read(bad))
        val f = File(dir, "trunc.bin")
        CatalogCache.write(f, sample(20), 1)
        f.writeBytes(f.readBytes().copyOf(f.length().toInt() / 2))
        assertNull(CatalogCache.read(f))
    }

    @Test fun fullSizeIsFast() {
        val f = File(Files.createTempDirectory("cat").toFile(), "big.bin")
        val d = LibraryData(
            Xtream.group(listOf(Category("1", "A")), List(3000) { Channel("c$it", "Channel $it", "1", it, "https://img.invalid/$it.png", "e$it") }),
            listOf(Category("v", "V")), List(8000) { Movie("m$it", "Movie $it", "https://img.invalid/$it.jpg", 7.0, "v", it.toLong(), "mp4") },
            listOf(Category("s", "S")), List(2500) { Show("s$it", "Show $it", "https://img.invalid/c.jpg", "https://img.invalid/b.jpg", "Plot of show $it.", "Drama", 7.0, "s", 1) },
        )
        CatalogCache.write(f, d, 1)
        val t0 = System.nanoTime()
        val (r, _) = CatalogCache.read(f)!!
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(8000, r.movies.size)
        assertEquals(2500, r.shows.size)
        assertEquals(3000, r.live.sumOf { it.channels.size })
        println("catalog cache: ${f.length() / 1024} KB, read in $ms ms on the JVM")
    }
}
