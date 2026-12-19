package me.proctor.shieldplayer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.38 review M2: the built-in hub's TV never claims a PIN protects anything there. */
class BuiltInPinNoteTest {
    @Test fun noteNeverPromisesProtection() {
        val n = BUILT_IN_PIN_NOTE.lowercase()
        assertTrue(n.contains("has no household pin"))
        for (claim in listOf("anyone who knows it", "protects", "locked", "guards")) assertFalse(claim, n.contains(claim))
        // 1.38 re-check R3: it says plainly that any paired TV can change the logins, and never that only this TV can.
        assertTrue(n.contains("any tv paired with it can add or change the household's logins"))
        for (wrong in listOf("happen here", "only this tv", "at this tv", "add a tv with it")) assertFalse(wrong, n.contains(wrong))
        // Plain sentences: none run on past 30 words.
        for (sentence in BUILT_IN_PIN_NOTE.split(". ")) assertTrue(sentence, sentence.split(" ").size <= 30)
    }
}
