package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.net.InetAddress

/** 1.50: joining a hub keeps each item's own time, so three month old data here never beats yesterday's there. */
class JoinKeepsTimesTest {
    private val day = 86_400_000L
    private fun direct(h: HubCore) = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) }

    @Test fun theLaterResumePointWins() {
        val now = 1_800_000_000_000
        val h = HubCore("hubT", "Hub", ByteArray(32) { 3 }, clock = { now })
        fun person(s: RecordStore, id: String) = s.put("profile/$id", Json.obj("name" to "Sam", "pin" to "", "order" to 1), now - 100 * day)
        val living = RecordStore("living", { now })
        person(living, "person1"); living.put("p/person1/resume/m.1", "{\"min\":99}", now - day); living.put("p/person1/resume/m.2", "{\"min\":5}", now - 90 * day)
        SyncClient(living, direct(h), null, { now }).apply { pair(h.currentCode(), "Living room"); join { null } }

        val office = RecordStore("office", { now })
        person(office, "here")
        office.put("p/here/resume/m.1", "{\"min\":10}", now - 90 * day) // three months ago
        office.put("p/here/resume/m.2", "{\"min\":50}", now - 2 * day)  // later than the household's
        office.put("p/here/movies/m.3", "{\"title\":\"Only here\"}", now - 200 * day)
        val c = SyncClient(office, direct(h), null, { now }).apply { pair(h.currentCode(), "Office") }
        assertEquals(null, c.join { null })
        for (s in listOf(office, RecordStore("fresh", { now }).also { it.merge(c.peek()) })) {
            assertEquals("yesterday's", "{\"min\":99}", s.get("p/person1/resume/m.1")?.value)
            assertEquals("the later one from here", "{\"min\":50}", s.get("p/person1/resume/m.2")?.value)
            assertEquals("a title only this TV had", now - 200 * day, s.get("p/person1/movies/m.3")?.ts)
        }
        assertFalse("nothing left under the old person", office.live("p/here/").isNotEmpty())
    }
}
