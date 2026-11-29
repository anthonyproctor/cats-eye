package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpgTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test fun base64Decoding() {
        assertEquals("Morning News", Epg.decodeBase64("TW9ybmluZyBOZXdz"))
        assertEquals("Weather ☀ Update", Epg.decodeBase64("V2VhdGhlciDimIAgVXBkYXRl")) // UTF-8 multi-byte
        assertEquals("ab", Epg.decodeBase64("YWI")) // missing padding
        assertEquals("ab", Epg.decodeBase64("YW\nI=")) // whitespace
        assertEquals(Epg.decodeBase64("w7/Dvg=="), Epg.decodeBase64("w7_Dvg")) // url-safe alphabet
        assertEquals("\u00ff\u00fe", Epg.decodeBase64("w7/Dvg=="))
        assertNull(Epg.decodeBase64("not*base64"))
        assertEquals("", Epg.decodeBase64(""))
    }

    @Test fun parsesFixture() {
        val e = Epg.parseShortEpg(fixture("short_epg.json"))
        assertEquals(3, e.size) // entry without timestamps and the empty one are dropped
        assertEquals(EpgEntry("Morning News", 1764316800, 1764320400), e[0])
        assertEquals("Weather ☀ Update", e[1].title)
        assertEquals("Late Show", e[2].title)
    }

    @Test fun plainTextTitlesSurvive() {
        val json = """{"epg_listings":[{"title":"Live: Big Game!","start_timestamp":"10","stop_timestamp":"20"}]}"""
        assertEquals("Live: Big Game!", Epg.parseShortEpg(json)[0].title)
    }

    @Test fun badInputMeansNoGuide() {
        assertTrue(Epg.parseShortEpg(null).isEmpty())
        assertTrue(Epg.parseShortEpg("").isEmpty())
        assertTrue(Epg.parseShortEpg("<html>").isEmpty())
        assertTrue(Epg.parseShortEpg("[]").isEmpty())
        assertTrue(Epg.parseShortEpg("""{"epg_listings":[]}""").isEmpty())
    }

    @Test fun nowAndNext() {
        val e = Epg.parseShortEpg(fixture("short_epg.json"))
        val mid = Epg.nowNext(e, 1764318000)
        assertEquals("Morning News", mid.now?.title)
        assertEquals("Weather ☀ Update", mid.next?.title)

        val gap = Epg.nowNext(e, 1764316000) // before anything starts
        assertNull(gap.now)
        assertEquals("Morning News", gap.next?.title)

        val last = Epg.nowNext(e, 1764323000)
        assertEquals("Late Show", last.now?.title)
        assertNull(last.next)

        assertTrue(Epg.nowNext(e, 1764400000).isEmpty)
    }
}
