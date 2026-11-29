package me.proctor.shieldplayer

import me.proctor.shieldplayer.ArtSource.Src
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** recheck-1.8.1 N-M7: provider art URLs can't read arbitrary local files. */
class ArtSourceTest {
    private val base = Files.createTempDirectory("artsrc").toFile().canonicalFile
    private val cache = File(base, "cache").apply { mkdirs() }
    private val files = File(base, "files").apply { mkdirs() }
    private val outside = File(base, "outside").apply { mkdirs() }
    private val roots = listOf(cache, files)

    @Test fun remoteOnlyHttpAndHttps() {
        assertEquals(Src.Remote("https://img.example.com/a.png"), ArtSource.resolve("https://img.example.com/a.png", roots))
        assertEquals(Src.Remote("http://img.example.com/a.png"), ArtSource.resolve("http://img.example.com/a.png", roots))
        for (u in listOf("ftp://x/a.png", "jar:file:///a.jar!/a.png", "content://x/a", "file:/etc/hosts", "javascript:1", "", "HTTPS:/x"))
            assertEquals(u, Src.Refused, ArtSource.resolve(u, roots))
    }

    @Test fun bundledAssetsOnly() {
        assertEquals(Src.Asset("demo_logos/news24.png"), ArtSource.resolve("asset:///demo_logos/news24.png", roots))
        assertEquals(Src.Refused, ArtSource.resolve("asset:///../../data/x", roots))
    }

    @Test fun fileUrlsOutsideTheAppAreRefused() {
        for (u in listOf("file:///dev/zero", "file:///etc/hosts", "file:///proc/self/environ"))
            assertEquals(u, Src.Refused, ArtSource.resolve(u, roots))
        val secret = File(outside, "secret.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertEquals(Src.Refused, ArtSource.resolve("file://${secret.path}", roots))
        // A path that walks out of the cache with "..", even though the file exists.
        assertEquals(Src.Refused, ArtSource.resolve("file://${cache.path}/../outside/secret.png", roots))
        // A link inside the cache that points out of it.
        val link = File(cache, "link.png")
        Files.createSymbolicLink(link.toPath(), secret.toPath())
        assertEquals(Src.Refused, ArtSource.resolve("file://${link.path}", roots))
        // The cache folder itself, or a prefix lookalike ("cache-evil"), isn't inside it.
        val evil = File(base, "cache-evil").apply { mkdirs() }
        val evilFile = File(evil, "a.png").apply { writeBytes(byteArrayOf(1)) }
        assertEquals(Src.Refused, ArtSource.resolve("file://${evilFile.path}", roots))
        assertEquals(Src.Refused, ArtSource.resolve("file://${cache.path}", roots))
    }

    @Test fun appFilesAcceptedAndCapped() {
        val ok = File(cache, "img/a.png").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(9, 8, 7)) }
        val got = ArtSource.resolve("file://${ok.path}", roots)
        assertTrue(got.toString(), got is Src.Local)
        assertArrayEquals(byteArrayOf(9, 8, 7), ArtSource.readCapped((got as Src.Local).file, 10))
        val inFiles = File(files, "b.png").apply { writeBytes(byteArrayOf(1)) }
        assertTrue(ArtSource.resolve("file://${inFiles.path}", roots) is Src.Local)
        // Bigger than the cap: refused, not read whole.
        val big = File(cache, "big.png").apply { writeBytes(ByteArray(64)) }
        assertNull(ArtSource.readCapped(big, 32))
        // A missing file is refused.
        assertEquals(Src.Refused, ArtSource.resolve("file://${cache.path}/nope.png", roots))
    }
}

/** final-1.13 H4: the blurred wash can't blow up a narrow image (1x4096 used to scale to 40 x 163,840). */
class WashSizeTest {
    private val target = ImgSpec.WASH.targetPx

    private fun assertSmall(w: Int, h: Int) {
        val (ww, hh) = Images.washSize(w, h, target)
        assertTrue("$w x $h -> $ww x $hh", ww in 1..target && hh in 1..target * Images.WASH_MAX_ASPECT)
        // Never upscale: the wash is drawn stretched anyway.
        assertTrue("$w x $h -> $ww x $hh upscaled", ww <= maxOf(w, 1) && hh <= maxOf(h, 1))
        // The scaled bitmap plus the blur's two int arrays stay tiny (well under 1 MB).
        assertTrue("$w x $h -> $ww x $hh", ww.toLong() * hh * 4 * 3 < 1_000_000)
    }

    @Test fun extremeAspectRatiosStaySmall() {
        for ((w, h) in listOf(1 to 4096, 4096 to 1, 1 to 1, 2 to 16_000, 16_000 to 2, 3 to 9000, 1920 to 1080, 300 to 450, 40 to 40, 10 to 10))
            assertSmall(w, h)
        // Normal art keeps its shape.
        assertEquals(40 to 22, Images.washSize(1920, 1080, target))
        assertEquals(40 to 60, Images.washSize(300, 450, target))
    }
}
