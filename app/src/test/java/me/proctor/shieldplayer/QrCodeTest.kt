package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeTest {
    private fun rows(q: QrCode) = (0 until q.size).joinToString(",") { y -> (0 until q.size).joinToString("") { x -> if (q[x, y]) "1" else "0" } }

    /**
     * qr_verified.tsv holds this encoder's output for six texts (versions 1 to 10, with UTF-8). Every matrix in it,
     * and the same texts under all eight forced masks, was decoded back to the exact text by two independent
     * decoders (zxing-cpp 2.x and OpenCV 5.1 QRCodeDetector) when the file was made. This guards against regressions.
     */
    @Test fun matchesDecoderVerifiedOutput() {
        val lines = javaClass.classLoader!!.getResource("qr_verified.tsv")!!.readText().trim().lines()
        assertEquals(6, lines.size)
        for (line in lines) {
            val (text, _, matrix) = line.split('\t')
            assertEquals(text.take(20), matrix, rows(QrCode.encode(text)))
        }
    }

    @Test fun structure() {
        val url = "http://192.168.1.23:8765/s/AbCdEfGhIjKlMnOpQrStUv"
        val q = QrCode.encode(url)
        assertEquals(4, q.version)                       // 49 bytes fit version 4 at level M
        assertEquals(33, q.size)
        for ((ox, oy) in listOf(0 to 0, q.size - 7 to 0, 0 to q.size - 7)) {   // finder patterns
            for (i in 0 until 7) {
                assertTrue(q[ox + i, oy]); assertTrue(q[ox + i, oy + 6]); assertTrue(q[ox, oy + i]); assertTrue(q[ox + 6, oy + i])
            }
            assertTrue(q[ox + 3, oy + 3])
        }
        for (i in 8 until q.size - 8) assertEquals(i % 2 == 0, q[i, 6])           // timing pattern
        assertTrue(q[8, q.size - 8])                                               // dark module
    }

    @Test(expected = IllegalArgumentException::class)
    fun tooLongIsRefused() { QrCode.encode("x".repeat(300)) }
}
