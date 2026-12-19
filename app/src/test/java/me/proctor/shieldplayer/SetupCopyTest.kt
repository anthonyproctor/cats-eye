package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.39 error copy (design "Error copy"; F11): every known hub code gets its row, unknown ones the generic line, and
 *  no raw code, status number or "Shield" ever reaches the screen. */
class SetupCopyTest {
    private val known = listOf("wrong_code", "bad_code", "proof_failed", "run_gone", "expired", "code_used", "no_code", "pairing_closed",
        "too_many_attempts", "rate_limited", "slow_down", "bad_time", "clock_skew", "name_taken", "pin_exists", "setup_expired",
        "pin_admin_only", "no_pin_set", "wrong_pin", "pin_locked", "bad_pin", "no_logins", "untrusted", "not_private", "not_a_hub",
        "too_old", "not_found", "wrong_role", "unreachable", "bad_login", "id_taken", "code_busy")

    private fun all(): List<SetupCopy.Err> = known.map { SetupCopy.forHubCode(it, "Living room") } + listOf(
        SetupCopy.NO_HUB, SetupCopy.unreachable("http://192.168.1.20:8765/v1/hello?x=1"), SetupCopy.NOT_HOME, SetupCopy.NOT_A_HUB,
        SetupCopy.HUB_TOO_OLD, SetupCopy.PIN_MISMATCH, SetupCopy.ALL_BUSY, SetupCopy.HUB_LOST, SetupCopy.PHONE_NO_NET,
        SetupCopy.PHONE_EXPIRED, SetupCopy.PREVIEW_FULL, SetupCopy.GENERIC, SetupCopy.SIGNED_OUT)

    @Test fun everyKnownCodeHasItsOwnWords() {
        known.forEach { assertTrue("$it got the generic line", SetupCopy.forHubCode(it) !== SetupCopy.GENERIC) }
        assertEquals("That code didn't match.", SetupCopy.forHubCode("wrong_code").title)
        assertEquals("Your hub has paused pairing.", SetupCopy.forHubCode("pairing_closed").title)
        assertEquals("Another TV is already called Living room.", SetupCopy.forHubCode("name_taken", "Living room").title)
        assertEquals("Your hub has no logins yet.", SetupCopy.forHubCode("no_logins").title)
    }

    @Test fun unknownCodesGetTheGenericLine() {
        listOf(null, "", "refused", "boom_42", "HTTP 500").forEach { assertSame(SetupCopy.GENERIC, SetupCopy.forHubCode(it)) }
    }

    @Test fun noRawCodeOrShieldOnScreen() {
        val codes = known.filter { '_' in it }
        all().forEach { e ->
            val words = SetupCopy.line(e) + " " + e.buttons.joinToString(" ")
            codes.forEach { c -> assertFalse("raw code $c in: $words", words.contains(c)) }
            assertFalse("a status number in: $words", Regex("\\b(4|5)\\d\\d\\b").containsMatchIn(words))
            assertFalse("Shield in: $words", words.contains("Shield"))
            assertTrue("says what happened: $words", e.title.endsWith(".") || e.title.endsWith("?"))
        }
    }

    @Test fun everyErrorButTheMismatchKeepsWhatWasTyped() {
        all().filter { it !== SetupCopy.PIN_MISMATCH }.forEach { assertTrue(it.title, it.keepsInput) }
        assertFalse(SetupCopy.PIN_MISMATCH.keepsInput)
    }

    @Test fun anAddressInATitleIsHostAndPortOnly() {
        assertEquals("Can't reach a hub at 192.168.1.20:8765.", SetupCopy.unreachable("http://192.168.1.20:8765/v1/hello?x=1").title)
    }

    @Test fun signInErrorsSayThisTv() {
        val u = SetupCopy.signIn(ErrorKind.UNREACHABLE)
        assertEquals("Check this TV\u2019s internet connection.", u.body)
        assertEquals("Try again", u.retry)
        assertEquals("Edit sign-in", SetupCopy.signIn(ErrorKind.BAD_LOGIN).retry)
        assertTrue(SetupCopy.signIn(ErrorKind.ACCOUNT_INACTIVE, "Expired").body.contains("expired"))
        ErrorKind.entries.forEach { k -> val f = SetupCopy.signIn(k); assertFalse(f.title + f.body, (f.title + f.body).contains("Shield")) }
        assertFalse(Errors.friendly(ErrorKind.UNREACHABLE).body.contains("Shield"))
    }

    @Test fun skipIntroPromisesOnlyWhatStillExists() {
        // The hub's intro finder was removed in 1.36: nothing may tell the viewer to turn it on.
        listOf(SetupCopy.SKIP_INTRO_LINE, SetupCopy.SETTINGS_SKIP_INTRO).forEach {
            assertFalse(it, it.contains("hub", ignoreCase = true)); assertFalse(it, it.contains("find", ignoreCase = true))
            assertTrue(it, it.contains("chapter markers"))
        }
    }

    @Test fun betsIsNeverOffered() {
        val all = SetupCopy::class.java.declaredFields.filter { it.type == String::class.java }.map { it.isAccessible = true; it.get(null) as String }
        assertTrue(all.isNotEmpty())
        all.forEach { assertFalse(it, it.contains("Bets", ignoreCase = true) || it.contains("Kalshi", ignoreCase = true)) }
    }

    @Test fun hubNamesFromTheNetworkAreCappedAndCleaned() { // 1.39 second opinion Q1-3
        assertEquals("Cats Eye hub", SetupCopy.safeHubName(null))
        assertEquals("Cats Eye hub", SetupCopy.safeHubName("\u202e\u0000!!!"))
        assertEquals("Your hub tap Join", SetupCopy.safeHubName("Your hub, tap \"Join\"!"))
        assertEquals(32, SetupCopy.safeHubName("x".repeat(80)).length)
        // A Cyrillic look-alike "а" (U+0430) doesn't pass as the Latin letter.
        assertEquals("C ts Eye hub", SetupCopy.safeHubName("C\u0430ts Eye hub"))
        assertEquals("Basement's hub-2.0", SetupCopy.safeHubName("Basement's hub-2.0"))
        assertTrue(SetupCopy.peekLine("Cats Eye hub", "2BC2 1702 8494 4D96").contains("fingerprint 2BC2 1702 8494 4D96"))
    }
}
