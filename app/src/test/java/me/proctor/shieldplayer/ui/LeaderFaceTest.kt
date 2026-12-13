package me.proctor.shieldplayer.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.32: the leader face circle's fixed sizes and the initials fallback. */
class LeaderFaceTest {
    @Test fun sizesMatchTheSpec() {
        assertEquals(28.dp, LeaderSizes.face)
        assertEquals(30.dp, LeaderSizes.line)
        assertEquals(10.dp, LeaderSizes.gap)
        assertTrue(LeaderSizes.face < LeaderSizes.line) // the circle fits the fixed line, so a picture can't grow it
    }

    @Test fun initialsAreAtMostTwoLetters() {
        assertEquals("KA", initials("Kimi Antonelli"))
        assertEquals("M", initials("Mercedes"))
        assertEquals("RB", initials("Red Bull"))
        assertEquals("DC", initials("Dominic Calvert-Lewin"))
        assertEquals("AM", initials("Andrea Kimi Antonelli Mercedes"))
        assertEquals("", initials(""))
        assertEquals("E", initials("Evanilson"))
    }

    @Test fun branchOrderFaceThenLogoThenInitials() {
        // Light mode: initials, whatever has loaded (the Game Companion's rule).
        assertEquals(FaceShow.INITIALS, faceShow(light = true, face = true, faceGone = false, logo = true, logoGone = false))
        // A face wins, and nothing is shown over a face still loading (no logo asked for yet).
        assertEquals(FaceShow.FACE, faceShow(false, face = true, faceGone = false, logo = false, logoGone = true))
        assertEquals(FaceShow.LOADING, faceShow(false, face = false, faceGone = false, logo = false, logoGone = true))
        assertEquals(FaceShow.LOADING, faceShow(false, face = false, faceGone = false, logo = true, logoGone = false))
        // Face gone for good: the logo, an empty disc while it loads, initials when it's gone too.
        assertEquals(FaceShow.LOGO, faceShow(false, face = false, faceGone = true, logo = true, logoGone = false))
        assertEquals(FaceShow.LOADING, faceShow(false, face = false, faceGone = true, logo = false, logoGone = false))
        assertEquals(FaceShow.INITIALS, faceShow(false, face = false, faceGone = true, logo = false, logoGone = true))
    }
}
