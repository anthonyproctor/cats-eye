package me.proctor.shieldplayer

import android.content.Context
import android.view.KeyEvent

/**
 * 1.10 Easter eggs, the pure parts (EasterEggsTest). All three are off in Light mode, take no focus and consume
 * no keys, so they're never in the way:
 * - Hold OK on the credit line in Settings > About rolls end credits made from the household's own profile
 *   names and the optional Pets setting. No real names live in code; the demo and the default use generic ones.
 * - Up Up Down Down Left Right Left Right on Home: one minute of cat mode.
 * - Searching "tears in rain": a brief amber and teal rain wash.
 */
object EasterEggs {
    const val CAT_MODE_MS = 60_000L

    // ---------------------------------------------------------------- remote code

    val CODE = intArrayOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)

    /** Watches key-downs for [CODE]. A pause longer than [maxGapMs] between presses starts over. Held keys (repeats) don't count. */
    class CodeWatcher(private val code: IntArray = CODE, private val maxGapMs: Long = 1_500) {
        private val keys = ArrayDeque<Int>()
        private var last = 0L

        /** True when this press completes the code. */
        fun press(keyCode: Int, atMs: Long): Boolean {
            if (atMs - last > maxGapMs) keys.clear()
            last = atMs
            keys.addLast(keyCode)
            while (keys.size > code.size) keys.removeFirst()
            if (keys.size == code.size && keys.indices.all { keys[it] == code[it] }) { keys.clear(); return true }
            return false
        }
    }

    // ---------------------------------------------------------------- search

    /** "tears in rain", any case, any punctuation or spacing. */
    fun isRainQuery(q: String) = q.lowercase().replace(Regex("[^a-z]+"), " ").trim() == "tears in rain"

    // ---------------------------------------------------------------- end credits

    val GENERIC_PEOPLE = listOf("Viewer One", "Viewer Two")
    val GENERIC_PETS = listOf("The Cat")

    /** Up to 8 names: trimmed, 24 characters at most, no blanks, no repeats. */
    fun cleanNames(names: List<String>, max: Int = 8) = names.map { it.trim().take(24) }.filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }.take(max)

    /** The Pets setting is a comma-separated list. */
    fun parsePets(s: String?) = cleanNames(s.orEmpty().split(',', ';', '\n'), max = 6)

    data class Credit(val role: String, val names: List<String>)

    /**
     * The roll: the household's people (or generic names in the demo, or when there are none), the pets if any,
     * then the production credit line, unchanged.
     */
    fun credits(profileNames: List<String>, pets: List<String>, demo: Boolean, creditLine: String): List<Credit> {
        val people = if (demo) GENERIC_PEOPLE else cleanNames(profileNames).ifEmpty { GENERIC_PEOPLE }
        val animals = if (demo) GENERIC_PETS else cleanNames(pets, max = 6)
        val out = ArrayList<Credit>()
        out += Credit("Starring", people)
        out += Credit("Keeper of the Remote", listOf(people.first()))
        if (people.size > 1) out += Credit("Snack Department", people.drop(1))
        out += Credit("Continuity (“Wait, who is that?”)", people)
        if (animals.isNotEmpty()) {
            out += Credit("Featuring", animals)
            out += Credit("Warming the Couch", animals)
        }
        out += Credit("Filmed on Location", listOf("The Living Room"))
        out += Credit("No cats were harmed in the making of this evening", emptyList())
        out += Credit(creditLine, emptyList())
        return out
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences("eggs", Context.MODE_PRIVATE)
    fun pets(ctx: Context): String = sp(ctx).getString("pets", "").orEmpty()
    /** Written only when it changed. */
    fun setPets(ctx: Context, v: String) { val clean = v.take(200); if (clean != pets(ctx)) sp(ctx).edit().putString("pets", clean).apply() }
}
