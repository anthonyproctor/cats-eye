package me.proctor.shieldplayer

object Monogram {
    private val noise = setOf("HD", "FHD", "UHD", "4K", "SD", "TV", "HEVC", "H265", "RAW")
    private val prefix = Regex("""^\W*[A-Za-z]{2,3}\s*[|:\-]\s*""")

    /** Two-letter tile text for a channel with no logo, e.g. "US: Demo News HD" -> "DN". */
    fun of(name: String): String {
        val cleaned = name.replace(prefix, "").ifBlank { name }
        val words = cleaned.split(' ', '-', '_', '|', ':', '.')
            .filter { it.isNotBlank() && it.uppercase() !in noise && it.first().isLetterOrDigit() }
        return when {
            words.isEmpty() -> cleaned.filter { it.isLetterOrDigit() }.take(2).uppercase().ifEmpty { "TV" }
            words.size == 1 -> words[0].take(2).uppercase()
            else -> "${words[0].first()}${words[1].first()}".uppercase()
        }
    }

    /** Index into a small palette, stable per name. */
    fun colorIndex(name: String, paletteSize: Int): Int = Math.floorMod(name.hashCode(), paletteSize)
}
