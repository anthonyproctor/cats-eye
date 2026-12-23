package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.42: "Go to channel now or set a reminder" on a game that starts soon. */
class PregameChannelTest {
    private val hour = 3600_000L
    private val start = 1_800_000_000_000L
    private fun side(short: String, name: String) = SideTeam(short, short.take(3).uppercase(), short, name, null)
    private fun game(net: String?) = Fixture("1", "football/nfl", start, true, "pre", side("Foxes", "Denver Foxes"), side("Owls", "New York Owls"), net)
    private fun row(id: String, name: String, title: String? = null) = PregameChannel.Row(Channel(id, name, "1", null), title)
    private fun ids(l: List<Channel>) = l.map { it.streamId }

    @Test fun offeredFromSixHoursBeforeUntilItStarts() {
        fun o(p: LiveLink.Phase, before: Long, known: Boolean = true) = PregameChannel.offered(p, start, known, start - before)
        assertTrue(o(LiveLink.Phase.UPCOMING, 5 * 60_000L))
        assertTrue(o(LiveLink.Phase.UPCOMING, 6 * hour))
        assertTrue("ESPN still says pre a few minutes past the time", o(LiveLink.Phase.UPCOMING, -10 * 60_000L))
        assertFalse(o(LiveLink.Phase.UPCOMING, 6 * hour + 1))
        assertFalse("no time yet", o(LiveLink.Phase.UPCOMING, hour, known = false))
        assertFalse(o(LiveLink.Phase.LIVE, 0)); assertFalse(o(LiveLink.Phase.FINAL, 0))
    }

    @Test fun theGuideNamingBothTeamsWins() {
        val rows = listOf(row("a", "US: ESPN", "SportsCenter"), row("b", "US: FOX Denver FHD", "NFL Football: Owls at Foxes"), row("c", "US: CBS", "NFL Football: Bears at Lions"))
        assertEquals(listOf("b"), ids(PregameChannel.find(game("ESPN"), rows)))
    }

    @Test fun aGenericGuideTitleFallsBackToTheNetworkByItsExactName() {
        val rows = listOf(row("e2", "US: ESPN 2 HD", "NFL Football"), row("e", "US: ESPN FHD", "Monday Night Football"), row("d", "US: ESPN DEPORTES"), row("e4", "US: ESPN 4K"), row("n", "US: ESPNEWS"))
        assertEquals(listOf("e", "e4"), ids(PregameChannel.find(game("ESPN"), rows)))
        assertEquals("ABC/ESPN is either", listOf("e", "abc"), ids(PregameChannel.find(game("ABC/ESPN"), listOf(row("e", "ESPN"), row("abc", "US| ABC HD")))))
    }

    @Test fun shortNamesAndSpacesMatch() {
        for ((net, name) in listOf("ESPN2" to "US: ESPN 2 HD", "FS1" to "US: FOX SPORTS 1 FHD", "USA Net" to "USA Network", "NFL Net" to "US: NFL NETWORK HD"))
            assertEquals("$net is $name", listOf("x"), ids(PregameChannel.find(game(net), listOf(row("x", name), row("e", "US: ESPN")))))
    }

    /** 1.43: the quick look before a name is taken apart loses nothing: tags, odd letters, spaces and short forms still match. */
    @Test fun theQuickLookLosesNoChannel() {
        for ((net, name) in listOf("ESPN" to "US| E S P N ᶠᴴᴰ", "FS1" to "US: FS1 [FHD]", "Fox Sports 1" to "FS1", "FS1" to "(US) FOX SPORTS 1 4K", "USA" to "USA Net HD", "CBSSN" to "CBS SPORTS NETWORK (Backup 2)",
            "NFLN" to "US: NFL Network", "BTN" to "Big Ten Network", "MLBN" to "MLB Net", "A&E" to "US: A&E HD", "ABC" to "US: ABC ᴴᴰ"))
            assertEquals("$net is $name", listOf("x"), ids(PregameChannel.byNetwork(net, listOf(row("x", name), row("z", "UK: Sky Sports News")))))
    }

    @Test fun theLeagueIsReadOnlyWhenAChannelCouldBeOffered() {
        var reads = 0
        assertEquals(emptyList<String>(), ids(PregameChannel.find(game("CBS"), listOf(row("e", "US: ESPN")), { reads++; emptyList() })))
        assertEquals(0, reads)
        assertEquals(listOf("c"), ids(PregameChannel.find(game("CBS"), listOf(row("c", "US: CBS")), { reads++; emptyList() })))
        assertEquals(1, reads)
    }

    @Test fun aNetworkWithAnotherGameThatHourIsNeverGuessed() {
        val cbs = listOf(row("c", "US: CBS", "NFL Football"))
        val other = game("CBS").copy(id = "2")
        assertEquals(emptyList<String>(), ids(PregameChannel.find(game("CBS"), cbs, { listOf(game("CBS"), other) })))
        assertEquals("a late game on CBS is another slot", listOf("c"), ids(PregameChannel.find(game("CBS"), cbs, { listOf(game("CBS"), other.copy(startMs = start + 2 * hour)) })))
        assertEquals("the league couldn't be read: no guess", emptyList<String>(), ids(PregameChannel.find(game("CBS"), cbs, { null })))
        assertEquals("the guide naming both teams still wins", listOf("c"), ids(PregameChannel.find(game("CBS"), listOf(row("c", "US: CBS", "Owls at Foxes")), { error("not needed") })))
    }

    @Test fun aSharedMascotNamesNeitherAndAForeignFeedNeedsTheTeams() {
        val g = game("ESPN").copy(home = side("Tigers", "Bay Tigers"), away = side("Tigers", "Hill Tigers"))
        assertEquals(listOf("e"), ids(PregameChannel.find(g, listOf(row("t", "US: Zoo", "Tigers of India"), row("e", "US: ESPN")))))
        assertEquals(emptyList<String>(), ids(PregameChannel.find(game("ESPN"), listOf(row("b", "BR: ESPN"))) { false }))
        assertEquals(listOf("b"), ids(PregameChannel.find(game("ESPN"), listOf(row("b", "BR: ESPN", "Owls at Foxes"))) { false }))
    }

    @Test fun neverAChannelWithAnotherGameOnOrNoMatch() {
        assertEquals(emptyList<String>(), ids(PregameChannel.find(game("CBS"), listOf(row("c", "US: CBS", "NFL Football: Bears at Lions"), row("s", "US: CBS Sports Network")))))
        assertEquals(listOf("c"), ids(PregameChannel.find(game("CBS"), listOf(row("c", "US: CBS", "Owls at Denver")))))
        assertEquals(emptyList<String>(), ids(PregameChannel.find(game(null), listOf(row("c", "US: CBS")))))
        assertEquals(emptyList<String>(), ids(PregameChannel.find(game("Prime Video"), listOf(row("c", "US: CBS")))))
    }
}
