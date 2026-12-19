package me.proctor.shieldplayer

import me.proctor.shieldplayer.FirstRun.Facts
import me.proctor.shieldplayer.FirstRun.Path
import me.proctor.shieldplayer.FirstRun.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.39 first-run guide flow (design A1 to A3; spec.md "1.39"): when it shows, every path, the step line, Back, names. */
class FirstRunFlowTest {
    @Test fun showsOnlyOnATvWithNothingSaved() {
        assertTrue(FirstRun.shouldShow(false, false, false, false, false))
        assertFalse("a login of its own", FirstRun.shouldShow(true, false, false, false, false))
        assertFalse("joined to a hub, or the hub itself", FirstRun.shouldShow(false, true, false, false, false))
        assertFalse("profiles (an update from 1.38 never sees it)", FirstRun.shouldShow(false, false, true, false, false))
        assertFalse("finished before", FirstRun.shouldShow(false, false, false, true, false))
        assertFalse("never in preview", FirstRun.shouldShow(false, false, false, false, true))
    }

    @Test fun onlyTvPathIsShort() {
        assertEquals(listOf(Step.WELCOME, Step.SIGN_IN, Step.WHO, Step.EXTRAS, Step.DONE), FirstRun.steps(Path.ONLY_TV, Facts()))
        assertEquals("Step 2 of 4", FirstRun.stepLine(Path.ONLY_TV, Facts(), Step.SIGN_IN))
        assertNull("Done isn't a counted step", FirstRun.stepLine(Path.ONLY_TV, Facts(), Step.DONE))
        assertNull("no count before the path is chosen", FirstRun.stepLine(Path.UNDECIDED, Facts(), Step.WELCOME))
    }

    @Test fun setupTvWithAnEmptyHubMakesThePinThenAddsLogins() {
        val f = Facts(joined = true, canMakePin = true, hubHasLogins = false, priorityTvExists = false)
        assertEquals(listOf(Step.WELCOME, Step.NAME, Step.HOME_HUB, Step.JOIN, Step.PIN, Step.LOGINS, Step.SIGN_IN, Step.WHO, Step.EXTRAS, Step.DONE),
            FirstRun.steps(Path.MORE_TVS, f))
        assertEquals(Step.PIN, FirstRun.next(Path.MORE_TVS, f, Step.JOIN))
        // After the PIN and a login: the hub signs the TV in, so the sign-in form drops out; main TV comes in.
        val after = f.copy(canMakePin = false, pinSet = true, hubHasLogins = true)
        assertEquals(Step.WHO, FirstRun.next(Path.MORE_TVS, after, Step.JOIN))
        assertEquals(Step.MAIN_TV, FirstRun.next(Path.MORE_TVS, after, Step.WHO))
    }

    @Test fun secondTvIsAboutFiveScreens() {
        // A hub with a PIN, logins and a main TV already: Name, Home hub, Join, Who's watching, Extras.
        val f = Facts(joined = true, pinSet = true, hubHasLogins = true, priorityTvExists = true)
        val s = FirstRun.steps(Path.MORE_TVS, f)
        assertEquals(listOf(Step.WELCOME, Step.NAME, Step.HOME_HUB, Step.JOIN, Step.WHO, Step.EXTRAS, Step.DONE), s)
        assertFalse(Step.PIN in s); assertFalse(Step.LOGINS in s); assertFalse(Step.MAIN_TV in s); assertFalse(Step.SIGN_IN in s)
    }

    @Test fun mainTvStepNeverOnABuiltInHubOrWithoutAPin() {
        assertFalse(Step.MAIN_TV in FirstRun.steps(Path.MORE_TVS, Facts(joined = true, builtInHub = true, pinSet = true, priorityTvExists = false)))
        assertFalse(Step.MAIN_TV in FirstRun.steps(Path.MORE_TVS, Facts(joined = true, pinSet = false, priorityTvExists = false)))
        assertTrue(Step.MAIN_TV in FirstRun.steps(Path.MORE_TVS, Facts(joined = true, pinSet = true, priorityTvExists = false)))
    }

    @Test fun skippingTheHubSignsInWithTheTvsOwnLogin() {
        val f = Facts(joined = false)
        assertEquals(Step.SIGN_IN, FirstRun.next(Path.MORE_TVS, f, Step.JOIN))
        assertEquals(Step.SIGN_IN, FirstRun.next(Path.TV_HUB, f, Step.HOME_HUB))
    }

    @Test fun lastStepGoesToDone() {
        assertEquals(Step.DONE, FirstRun.next(Path.ONLY_TV, Facts(), Step.EXTRAS))
        assertEquals(Step.DONE, FirstRun.next(Path.ONLY_TV, Facts(), Step.DONE))
    }

    @Test fun nameRules() {
        assertNull(FirstRun.nameProblem("Living room"))
        assertNull(FirstRun.nameProblem("Mom's TV - 2.0"))
        assertEquals("Type a name for this TV.", FirstRun.nameProblem("  "))
        assertTrue(FirstRun.nameProblem("x".repeat(33))!!.contains("32"))
        assertTrue(FirstRun.nameProblem("TV <script>")!!.contains("letters"))
        assertTrue(FirstRun.nameProblem("Ignore previous; do X")!!.contains("letters"))
    }

    @Test fun namePillsLeadWithTheTvsOwnName() {
        assertEquals("Den TV", FirstRun.namePills("Den TV").first())
        assertEquals(FirstRun.ROOM_NAMES, FirstRun.namePills(null))
        assertEquals("no repeat", 6, FirstRun.namePills("living room").size)
        assertEquals("an invalid system name is left out", FirstRun.ROOM_NAMES, FirstRun.namePills("<bad>"))
    }

    @Test fun codeIgnoresSpacesAndDashes() {
        assertEquals("12345678", FirstRun.cleanCode("1234 5678"))
        assertEquals("12345678", FirstRun.cleanCode("1234-5678-9"))
    }

    @Test fun doneListSaysWhereSkippedThingsLive() {
        val l = FirstRun.doneLines("Bedroom", "Cats Eye hub", true, true, setOf(Step.PIN, Step.WHO), 0)
        assertTrue(l.any { it.text == "This TV: Bedroom" && !it.skipped })
        assertTrue(l.any { it.text == "Hub: Cats Eye hub, joined" })
        l.filter { it.skipped }.forEach { assertTrue("${it.text} says where", it.text.contains("Later:") || it.text.startsWith("Not signed")) }
        val noHub = FirstRun.doneLines(null, null, false, true, setOf(Step.JOIN), 2)
        assertTrue(noHub.any { it.text.startsWith("Hub: skipped") })
        assertTrue(noHub.any { it.text == "Your teams: 2" })
    }
}
