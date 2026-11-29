package me.proctor.shieldplayer

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EasterEggsTest {
    private val U = KeyEvent.KEYCODE_DPAD_UP; private val D = KeyEvent.KEYCODE_DPAD_DOWN
    private val L = KeyEvent.KEYCODE_DPAD_LEFT; private val R = KeyEvent.KEYCODE_DPAD_RIGHT

    private fun run(w: EasterEggs.CodeWatcher, keys: List<Int>, start: Long = 1_000, gap: Long = 200): Boolean {
        var hit = false
        keys.forEachIndexed { i, k -> if (w.press(k, start + i * gap)) hit = true }
        return hit
    }

    @Test fun remoteCode() {
        assertTrue(run(EasterEggs.CodeWatcher(), listOf(U, U, D, D, L, R, L, R)))
        // Extra presses before it don't matter (an extra Up included).
        assertTrue(run(EasterEggs.CodeWatcher(), listOf(R, U, U, U, D, D, L, R, L, R)))
        // Wrong order or missing a press: nothing.
        assertFalse(run(EasterEggs.CodeWatcher(), listOf(U, D, U, D, L, R, L, R)))
        assertFalse(run(EasterEggs.CodeWatcher(), listOf(U, U, D, D, L, R, L)))
        // Slow presses (ordinary browsing) start over.
        assertFalse(run(EasterEggs.CodeWatcher(), listOf(U, U, D, D, L, R, L, R), gap = 2_000))
        // Once it fires it starts over: the next press alone doesn't fire again.
        val w = EasterEggs.CodeWatcher()
        assertTrue(run(w, listOf(U, U, D, D, L, R, L, R)))
        assertFalse(w.press(R, 3_000))
    }

    @Test fun rainQuery() {
        assertTrue(EasterEggs.isRainQuery("tears in rain"))
        assertTrue(EasterEggs.isRainQuery("  Tears in   RAIN. "))
        assertFalse(EasterEggs.isRainQuery("tears in the rain"))
        assertFalse(EasterEggs.isRainQuery("tears"))
    }

    @Test fun creditsUseTheHouseholdOrGenericNames() {
        val c = EasterEggs.credits(listOf("Alex", " Sam ", "alex", ""), listOf("Biscuit"), demo = false, creditLine = "LINE")
        assertEquals(listOf("Alex", "Sam"), c.first { it.role == "Starring" }.names)
        assertEquals(listOf("Biscuit"), c.first { it.role == "Featuring" }.names)
        // The production line is last and unchanged.
        assertEquals("LINE", c.last().role)
        // The demo never shows household names; no profiles means generic names; no pets means no pet credits.
        val demo = EasterEggs.credits(listOf("Alex"), listOf("Biscuit"), demo = true, creditLine = "LINE")
        assertFalse(demo.any { "Alex" in it.names || "Biscuit" in it.names })
        assertEquals(EasterEggs.GENERIC_PEOPLE, EasterEggs.credits(emptyList(), emptyList(), false, "LINE").first().names)
        assertFalse(EasterEggs.credits(listOf("Alex"), emptyList(), false, "LINE").any { it.role == "Featuring" })
    }

    @Test fun petsAreCleaned() {
        assertEquals(listOf("Biscuit", "Pepper"), EasterEggs.parsePets("Biscuit, pepper;;Pepper, biscuit".replace("pepper", "Pepper")))
        assertEquals(6, EasterEggs.parsePets((1..10).joinToString(",") { "Pet$it" }).size)
        assertEquals(24, EasterEggs.parsePets("x".repeat(40)).first().length)
        assertTrue(EasterEggs.parsePets(null).isEmpty())
    }

    @Test fun theCreditLineIsUnchanged() {
        assertEquals("A Doersam / Proctor Production", me.proctor.shieldplayer.ui.CREDIT)
    }
}
