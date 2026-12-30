package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.cloud.WhoIsWho.Here
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.51: who is in the copy, who is who, what Settings says, and the words. */
class CloudWhoTest {
    private val sam = CopyPerson(SAM, "Sam", false, 1); private val riley = CopyPerson(RILEY, "Riley", true, 2); private val ME = "0e0e0e0e0e0e"
    private fun me(n: Int = 3) = Here(ME, "Me", n, n)

    @Test fun namesAreMatchedAndTheRestIsAsked() {
        WhoIsWho(listOf(Here("1", " sam ", 2, 9), Here(RILEY, "Riley the 2nd", 1, 1)), listOf(sam, riley)).let { w -> assertNull(w.next(emptyMap())); assertEquals(mapOf("1" to SAM), w.people(emptyMap()).same); assertTrue(w.dropped.isEmpty()) }
        val w = WhoIsWho(listOf(me()), listOf(sam, riley)); assertEquals("Me", w.next(emptyMap())!!.name); assertEquals(listOf("Sam", "Riley"), w.options(emptyMap()).map { it.name })
        assertEquals(mapOf(ME to RILEY), w.people(mapOf(ME to RILEY)).same); assertEquals("someone else stays themselves", ME, w.people(mapOf(ME to null)).cloud(ME))
    }

    /** Everybody in the copy is offered once, and nobody is guessed at. */
    @Test fun nobodyIsOfferedTwice() {
        val w = WhoIsWho(listOf(me(), Here("2", "Kid", 1, 1), Here("3", "Guest", 0, 4)), listOf(sam, riley)); val a = LinkedHashMap<String, String?>()
        a[w.next(a)!!.id] = SAM; assertEquals("Kid", w.next(a)!!.name); assertEquals(listOf("Riley"), w.options(a).map { it.name }); a["2"] = RILEY
        assertNull("nobody left to be: Guest is somebody new", w.next(a)); assertEquals("3", w.people(a).cloud("3"))
        assertEquals("two by one name here", 2, WhoIsWho(listOf(Here("1", "Sam", 1, 1), Here("2", "Sam", 1, 1)), listOf(sam)).ask.size); assertEquals("or there", 1, WhoIsWho(listOf(Here("1", "Sam", 1, 1)), listOf(sam, sam.copy(id = "x"))).ask.size)
    }

    @Test fun anEmptyMeIsLeftOut() {
        val w = WhoIsWho(listOf(me(0)), listOf(sam)); assertNull(w.next(emptyMap())); assertEquals(setOf(ME), w.dropped); assertNull("nothing of theirs is sent", w.people(emptyMap()).cloud(ME))
        assertTrue("a hub decides who there is", WhoIsWho(listOf(me(0)), listOf(sam), hub = true).dropped.isEmpty()); assertTrue("never the only one", WhoIsWho(listOf(me(0)), emptyList()).dropped.isEmpty())
    }

    @Test fun whatWasAnsweredBeforeIsntAskedAgain() {
        val before = People(mapOf(ME to SAM), left = setOf("old")); val w = WhoIsWho(listOf(me()), listOf(sam, riley, sam.copy(id = "old")), before)
        assertNull(w.next(emptyMap())); w.people(emptyMap()).let { assertEquals(before.same, it.same); assertEquals(setOf("old"), it.left) }
    }

    @Test fun theCopyIsReadWithoutTouchingIt() {
        val h = House(withHub = false)
        fun look() = CloudPeek.look(FakeDrive(h.folder), h.t)!!
        assertEquals(CloudPeek.Home.NONE, look().home)
        val a = h.tv("a", joined = false); a.person(SAM, "Sam"); a.person(RILEY, "Riley", pin = "HASH"); a.connect(); a.check(); val b = h.tv("b", joined = false); b.connect(); b.check(); h.t += MINUTE; b.person(SAM, "Samuel"); b.check(); val w = h.folder.writes
        look().let { assertEquals(CloudPeek.Home.ON, it.home); assertEquals("the latest name, once", listOf("Riley", "Samuel"), it.people.map { p -> p.name }.sorted()); assertEquals(listOf("Riley"), it.people.filter { p -> p.pin }.map { p -> p.name }) }; assertEquals(w, h.folder.writes)
        h.t += MINUTE; b.put("profile/$SAM", null); b.check(); assertEquals(listOf("Riley"), look().people.map { it.name }); assertNull("told to stop", CloudPeek.look(FakeDrive(h.folder), h.t) { true })
        for (f in h.folder.files.values.filter { CloudFiles.slotIn(it.name) != null }) f.body = byteArrayOf(1, 2, 3); assertEquals("damaged files are nobody", emptyList<CopyPerson>(), look().people)
        a.run.deleteCopy(); assertEquals(CloudPeek.Home.DELETED, look().home); h.folder.files.values.single().body = "{\"f\":\"catseye-home\",\"v\":9,\"state\":\"moved\"}".toByteArray(); assertEquals(CloudPeek.Home.NEWER, look().home)
    }

    @Test fun deletingTellsTheOthersAndLeavesNothing() {
        val h = House(withHub = false); val a = h.tv("a", joined = false); val b = h.tv("b", joined = false); a.person(SAM, "Sam"); a.fav("n1"); a.connect(); a.check(); b.connect(); b.check(); b.fav("n2"); b.check()
        a.run.deleteCopy(); assertEquals(listOf("home.json"), h.folder.files.values.map { it.name }); assertTrue("\"stopped\"" in String(h.folder.files.values.single().body)); assertTrue(a.hasFav("n1")); assertFalse(a.book.connected || a.book.deleting)
        assertEquals(CloudRun.Result.GONE, b.check()); assertTrue("on purpose", b.run.deletedThere); b.fav("n3"); b.check(); assertEquals("never filled again by itself", 1, h.folder.files.size); assertTrue(b.hasFav("n1") && b.hasFav("n3"))
        assertEquals("nor by turning it on", CloudRun.Result.GONE, a.connect()); assertEquals(CloudRun.Result.OK, a.connect(again = true)); assertTrue(a.run.made); a.check(); assertEquals(CloudRun.Result.OK, b.connect()); assertFalse(b.run.made); b.check(); a.check(); assertTrue(a.hasFav("n3"))
        val x = House(withHub = false); val c = x.tv("c", joined = false); c.person(SAM, "Sam"); c.connect(); c.check(); c.run.deleteCopy(mark = false); assertTrue("taken out of the wrong account: nothing stays", x.folder.files.isEmpty())
    }

    /** Cut off at every call: the copy is never filled again, and the next try finishes it, over a restart too. */
    @Test fun aDeleteThatStopsHalfwayIsFinishedLater() {
        var cut = 0
        for (f in listOf(Fault.OFFLINE, Fault.TIMED_OUT_AFTER)) for (at in 1..8) {
            val h = House(withHub = false); val a = h.tv("a", joined = false); a.person(SAM, "Sam"); a.connect(); a.check(); h.tv("b", joined = false).also { it.connect(); it.check() }; val files = h.folder.files.size; var n = 0; a.drive.fault = { if (++n == at) f else null }
            val e = runCatching { a.run.deleteCopy() }.exceptionOrNull(); a.drive.fault = { null }; if (e == null) { assertEquals("$f at $at", 1, h.folder.files.size); continue }
            cut++; if (h.folder.files.size < files) assertTrue("said before anything goes", "stopped" in String(h.folder.files.values.first { it.name == "home.json" }.body))
            a.restart(); a.run.deleteCopy(); assertEquals("$f at $at", listOf("home.json"), h.folder.files.values.map { it.name }); assertFalse(a.book.deleting)
        }
        assertTrue("$cut", cut >= 8)
    }

    @Test fun aLineForEveryState() {
        val n = listOf("Sam", "Riley"); fun line(s: CloudState?, ok: Long = 1_000_000 - 2 * MINUTE, syncing: Boolean = false) = CloudLine.of(s?.let { CloudSync.Status(it, ok) }, 1_000_000, "samandriley@example.com", n, syncing = syncing)
        assertEquals("Off.", line(null).text); assertEquals("Off. The Google copy was deleted on another TV.", CloudLine.of(null, 0, null, n, deleted = true).text)
        assertEquals("Up to date, 2 min ago.", line(CloudState.ON).text); assertEquals("samandriley@example.com. Keeping Sam and Riley.", line(CloudState.ON).sub); assertEquals("nothing is claimed before it's known", CloudCopy.NOT_YET, line(CloudState.ON, 0).text); assertEquals("Syncing\u2026", line(CloudState.ON, syncing = true).text)
        assertEquals("There's more here than Google sync can carry. New changes still sync.", line(CloudState.TOO_BIG).text); assertEquals("Google needs you to sign in again.", line(CloudState.SIGN_IN).text); assertEquals("Can't reach Google right now.", line(CloudState.WAITING).text)
        for (s in CloudState.entries) line(s).let { l -> assertTrue("$s", l.text.isNotBlank() && l.acts.isNotEmpty() && l.sub!!.isNotBlank()); if (s.stopped && s !in setOf(CloudState.OFF, CloudState.CODE, CloudState.CHOOSING)) assertTrue("$s: somebody has to do something", l.warn && l.primary && CloudAct.SYNC_NOW !in l.acts) }
        assertEquals("Up to date, just now.", CloudCopy.upToDate(20_000)); assertEquals("Up to date, 3 h ago.", CloudCopy.upToDate(3 * HOUR + MINUTE)); assertEquals("Up to date, 4 days ago.", CloudCopy.upToDate(4 * DAY))
        assertEquals("Sam, Riley and Kim", CloudCopy.list(listOf("Sam", "Riley", "Kim"))); assertEquals("Sam, Riley and 3 others", CloudCopy.list(listOf("Sam", "Riley", "Kim", "Al", "Bo")))
    }

    /** Plain words: no dashes, nothing of the machinery, and nothing that says the files are hidden: the owner can see them. */
    @Test fun theWordsArePlainAndTrue() {
        val all = CloudCopy::class.java.declaredFields.filter { it.type == String::class.java }.map { it.isAccessible = true; it.get(null) as String } + GoogleSignIn.Outcome.entries.flatMap { CloudCopy.ended(it).toList() } + CloudCopy.facts(listOf("Sam")).flatMap { it.toList() }
        assertTrue("${all.size}", all.size > 90)
        for (t in all) { assertFalse(t, Regex("[\u2013\u2014]| - |\\b(token|OAuth|JSON|vault|engine|API|config|error|private folder|hidden folder|only Cats Eye opens)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)); assertTrue(t, t.length <= 230) }
    }
}
