package me.proctor.shieldplayer

/**
 * Small pure-Kotlin QR code encoder: byte mode only, error correction M, versions 1 to 10 (up to 213 bytes),
 * mask picked by the standard penalty rules. Follows ISO/IEC 18004 and the structure of Project Nayuki's
 * public reference implementation (MIT). Enough for a sign-in URL; no dependency.
 */
class QrCode private constructor(val version: Int, val size: Int, private val modules: Array<BooleanArray>, val mask: Int) {

    operator fun get(x: Int, y: Int): Boolean = modules[y][x]

    companion object {
        private val ECC_PER_BLOCK_M = intArrayOf(-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26)
        private val BLOCKS_M = intArrayOf(-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5)
        private const val ECL_M_BITS = 0 // format bits for M

        /** Encodes [text] as UTF-8. [forceMask] is for tests; -1 picks the best mask. */
        fun encode(text: String, forceMask: Int = -1): QrCode {
            val data = text.toByteArray(Charsets.UTF_8)
            var version = 1
            while (true) {
                require(version <= 10) { "Text too long for a version 10 QR code" }
                val capBits = dataCodewords(version) * 8
                val ccBits = if (version <= 9) 8 else 16
                if (4 + ccBits + data.size * 8 <= capBits) break
                version++
            }
            val bits = ArrayList<Boolean>()
            fun put(v: Int, n: Int) { for (i in n - 1 downTo 0) bits.add((v ushr i) and 1 == 1) }
            put(0x4, 4)
            put(data.size, if (version <= 9) 8 else 16)
            data.forEach { put(it.toInt() and 0xFF, 8) }
            val cap = dataCodewords(version) * 8
            put(0, minOf(4, cap - bits.size))
            put(0, (8 - bits.size % 8) % 8)
            var pad = 0xEC
            while (bits.size < cap) { put(pad, 8); pad = pad xor 0xEC xor 0x11 }
            val codewords = ByteArray(bits.size / 8)
            for (i in bits.indices) if (bits[i]) codewords[i / 8] = (codewords[i / 8].toInt() or (1 shl (7 - i % 8))).toByte()
            return build(version, addEcc(version, codewords), forceMask)
        }

        private fun rawModules(ver: Int): Int {
            var r = (16 * ver + 128) * ver + 64
            if (ver >= 2) {
                val align = ver / 7 + 2
                r -= (25 * align - 10) * align - 55
                if (ver >= 7) r -= 36
            }
            return r
        }

        private fun dataCodewords(ver: Int) = rawModules(ver) / 8 - ECC_PER_BLOCK_M[ver] * BLOCKS_M[ver]

        private fun addEcc(ver: Int, data: ByteArray): ByteArray {
            val numBlocks = BLOCKS_M[ver]
            val eccLen = ECC_PER_BLOCK_M[ver]
            val rawCodewords = rawModules(ver) / 8
            val numShort = numBlocks - rawCodewords % numBlocks
            val shortLen = rawCodewords / numBlocks
            val div = rsDivisor(eccLen)
            val blocks = ArrayList<ByteArray>()
            var k = 0
            for (i in 0 until numBlocks) {
                val dLen = shortLen - eccLen + if (i < numShort) 0 else 1
                val dat = data.copyOfRange(k, k + dLen)
                k += dLen
                val ecc = rsRemainder(dat, div)
                val block = ByteArray(shortLen + 1)
                System.arraycopy(dat, 0, block, 0, dat.size)
                // Short blocks leave a gap at index shortLen - eccLen; it is skipped when interleaving.
                System.arraycopy(ecc, 0, block, block.size - eccLen, eccLen)
                blocks += block
            }
            val out = ByteArray(rawCodewords)
            var n = 0
            for (i in 0 until shortLen + 1) for (j in blocks.indices) {
                if (i != shortLen - eccLen || j >= numShort) out[n++] = blocks[j][i]
            }
            return out
        }

        private fun rsMul(x: Int, y: Int): Int {
            var z = 0
            for (i in 7 downTo 0) {
                z = (z shl 1) xor ((z ushr 7) * 0x11D)
                z = z xor (((y ushr i) and 1) * x)
            }
            return z
        }

        private fun rsDivisor(degree: Int): IntArray {
            val r = IntArray(degree); r[degree - 1] = 1
            var root = 1
            for (i in 0 until degree) {
                for (j in r.indices) {
                    r[j] = rsMul(r[j], root)
                    if (j + 1 < r.size) r[j] = r[j] xor r[j + 1]
                }
                root = rsMul(root, 0x02)
            }
            return r
        }

        private fun rsRemainder(data: ByteArray, div: IntArray): ByteArray {
            val r = IntArray(div.size)
            for (b in data) {
                val factor = (b.toInt() and 0xFF) xor r[0]
                System.arraycopy(r, 1, r, 0, r.size - 1); r[r.size - 1] = 0
                for (i in r.indices) r[i] = r[i] xor rsMul(div[i], factor)
            }
            return ByteArray(r.size) { r[it].toByte() }
        }

        private fun build(ver: Int, codewords: ByteArray, forceMask: Int): QrCode {
            val size = ver * 4 + 17
            val m = Array(size) { BooleanArray(size) }
            val fn = Array(size) { BooleanArray(size) }
            fun setFn(x: Int, y: Int, v: Boolean) { m[y][x] = v; fn[y][x] = true }

            for (i in 0 until size) { setFn(6, i, i % 2 == 0); setFn(i, 6, i % 2 == 0) }
            fun finder(cx: Int, cy: Int) {
                for (dy in -4..4) for (dx in -4..4) {
                    val d = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    val x = cx + dx; val y = cy + dy
                    if (x in 0 until size && y in 0 until size) setFn(x, y, d != 2 && d != 4)
                }
            }
            finder(3, 3); finder(size - 4, 3); finder(3, size - 4)
            val align = alignmentPositions(ver)
            for (i in align.indices) for (j in align.indices) {
                if (i == 0 && j == 0 || i == 0 && j == align.size - 1 || i == align.size - 1 && j == 0) continue
                for (dy in -2..2) for (dx in -2..2) setFn(align[i] + dx, align[j] + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
            }
            fun drawFormat(mask: Int) {
                val data = (ECL_M_BITS shl 3) or mask
                var rem = data
                for (i in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
                val bits = ((data shl 10) or rem) xor 0x5412
                fun bit(i: Int) = (bits ushr i) and 1 != 0
                for (i in 0..5) setFn(8, i, bit(i))
                setFn(8, 7, bit(6)); setFn(8, 8, bit(7)); setFn(7, 8, bit(8))
                for (i in 9 until 15) setFn(14 - i, 8, bit(i))
                for (i in 0 until 8) setFn(size - 1 - i, 8, bit(i))
                for (i in 8 until 15) setFn(8, size - 15 + i, bit(i))
                setFn(8, size - 8, true)
            }
            drawFormat(0) // reserve the areas
            if (ver >= 7) {
                var rem = ver
                for (i in 0 until 12) rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
                val bits = (ver shl 12) or rem
                for (i in 0 until 18) {
                    val b = (bits ushr i) and 1 != 0
                    val a = size - 11 + i % 3; val c = i / 3
                    setFn(a, c, b); setFn(c, a, b)
                }
            }
            // Data, in the zigzag order.
            var i = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (vert in 0 until size) for (j in 0..1) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!fn[y][x] && i < codewords.size * 8) {
                        m[y][x] = ((codewords[i ushr 3].toInt() ushr (7 - (i and 7))) and 1) != 0
                        i++
                    }
                }
                right -= 2
            }
            fun applyMask(mask: Int) {
                for (y in 0 until size) for (x in 0 until size) {
                    if (fn[y][x]) continue
                    val inv = when (mask) {
                        0 -> (x + y) % 2 == 0
                        1 -> y % 2 == 0
                        2 -> x % 3 == 0
                        3 -> (x + y) % 3 == 0
                        4 -> (x / 3 + y / 2) % 2 == 0
                        5 -> x * y % 2 + x * y % 3 == 0
                        6 -> (x * y % 2 + x * y % 3) % 2 == 0
                        else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                    }
                    if (inv) m[y][x] = !m[y][x]
                }
            }
            var best = forceMask
            if (best < 0) {
                var minPenalty = Int.MAX_VALUE
                for (k in 0 until 8) {
                    applyMask(k); drawFormat(k)
                    val p = penalty(m, size)
                    if (p < minPenalty) { best = k; minPenalty = p }
                    applyMask(k)
                }
            }
            applyMask(best); drawFormat(best)
            return QrCode(ver, size, m, best)
        }

        private fun alignmentPositions(ver: Int): IntArray {
            if (ver == 1) return IntArray(0)
            val num = ver / 7 + 2
            val step = if (ver == 32) 26 else (ver * 4 + num * 2 + 1) / (num * 2 - 2) * 2
            val size = ver * 4 + 17
            val r = IntArray(num)
            r[0] = 6
            var pos = size - 7
            for (i in num - 1 downTo 1) { r[i] = pos; pos -= step }
            return r
        }

        private fun penalty(m: Array<BooleanArray>, size: Int): Int {
            var result = 0
            fun lines(get: (Int, Int) -> Boolean) {
                for (a in 0 until size) {
                    var runColor = false; var run = 0
                    val history = IntArray(7)
                    fun addHistory(len: Int) {
                        var l = len
                        if (history[0] == 0) l += size
                        System.arraycopy(history, 0, history, 1, 6); history[0] = l
                    }
                    fun countPatterns(): Int {
                        val n = history[1]
                        val core = n > 0 && history[2] == n && history[3] == n * 3 && history[4] == n && history[5] == n
                        return (if (core && history[0] >= n * 4 && history[6] >= n) 1 else 0) + (if (core && history[6] >= n * 4 && history[0] >= n) 1 else 0)
                    }
                    for (b in 0 until size) {
                        if (get(a, b) == runColor) {
                            run++
                            if (run == 5) result += 3 else if (run > 5) result++
                        } else {
                            addHistory(run)
                            if (!runColor) result += countPatterns() * 40
                            runColor = get(a, b); run = 1
                        }
                    }
                    // terminate
                    var r = run
                    if (runColor) { addHistory(r); r = 0 }
                    r += size
                    addHistory(r)
                    result += countPatterns() * 40
                }
            }
            lines { a, b -> m[a][b] }
            lines { a, b -> m[b][a] }
            for (y in 0 until size - 1) for (x in 0 until size - 1) {
                val c = m[y][x]
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) result += 3
            }
            var dark = 0
            for (row in m) for (c in row) if (c) dark++
            val total = size * size
            val k = (kotlin.math.abs(dark * 20 - total * 10) + total - 1) / total - 1
            result += k * 10
            return result
        }
    }
}
