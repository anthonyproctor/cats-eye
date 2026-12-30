package me.proctor.shieldplayer.cloud

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.51: the copy is ordinary files in the owner's own Drive (Google refuses a TV the hidden folder). What the owner does to them, through the real requests, against [FakeGoogle]. */
class OwnersDriveTest {
    private val g = FakeGoogle(); private val v = MemoryVault(); private val http = GoogleHttp(g.url, g.url); private val s = GoogleSignIn(FakeGoogle.ID, FakeGoogle.SECRET, http, v, { 0 }, {})
    private val d = GoogleDrive(s, http); private val one = "{\"n\":1}".toByteArray(); private val two = "{\"n\":2}".toByteArray()
    init { assertEquals(GoogleSignIn.Outcome.DONE, s.await(s.start())) }
    @After fun off() = g.close()
    private fun make(name: String = "home.json", by: GoogleDrive = d) = by.newIds(1).single().also { by.create(it, name, one) }
    private fun missing(f: () -> Unit) = assertTrue(runCatching(f).exceptionOrNull() is CloudError.Missing)

    @Test fun everythingIsInOneFolderNamedCatsEye() {
        val a = make(); val b = make("tv-0011223344556677-full.json.gz"); val f = g.folders.values.single(); assertEquals("Cats Eye", f.name); assertEquals(listOf(f.id, f.id), listOf(a, b).map { g.files.getValue(it).parent }); assertEquals("the folder is no file of the copy", listOf(a, b), d.list().map { it.id })
        make(by = GoogleDrive(s, http)); assertEquals("another TV finds the same one", 1, g.folders.size)
    }

    /** Listed by the app's files, never by the folder: two of them, moved files, or none at all do no harm. */
    @Test fun theFolderDoesntMatter() {
        val a = make(); g.folders["other"] = FakeGoogle.Kept("other", "Cats Eye", ByteArray(0), 0, 0, "folder", folder = true); g.files.getValue(a).parent = "somewhere"; assertEquals(listOf(a), d.list().map { it.id }); assertArrayEquals(one, d.read(a, 100)); d.update(a, two); assertArrayEquals(two, d.read(a, 100))
        g.folders.clear(); val b = make("tv-0011223344556677-new.json.gz"); assertEquals("its folder is gone: beside the owner's own files", null, g.files.getValue(b).parent); assertEquals(2, d.list().size)
        g.say("folders", FakeGoogle.Say(500, "", "text/plain")); val c = make("x", GoogleDrive(s, http)); assertEquals(null, g.files.getValue(c).parent)
    }

    @Test fun aNewNameChangesNothing() { val a = make(); g.files.getValue(a).let { g.files[a] = FakeGoogle.Kept(a, "My TV stuff", it.body, it.modified, it.created, it.tag, it.parent) }; assertEquals("home.json", d.list().single().name); assertEquals("home.json", d.update(a, two).name) }

    @Test fun theBinIsGone() {
        val a = make(); g.files.getValue(a).binned = true; assertTrue(d.list().isEmpty()); missing { d.read(a, 100) }; missing { d.update(a, two) }; missing { d.create(a, "home.json", two) }
        val b = make(); assertEquals(b, d.list().single().id); g.files.getValue(b).binned = true; assertTrue(d.list().isEmpty()); missing { d.read(b, 100) }; g.files.getValue(b).binned = false; assertArrayEquals("taken out again", one, d.read(b, 100))
        d.delete(a); d.delete(b); assertTrue(g.files.isEmpty())
    }

    /** Somebody else's, or a file without this app's mark (made by an earlier test, say): not ours, and never a home. */
    @Test fun whatIsntOursIsntThere() {
        val a = make(); g.files.getValue(a).mine = false; assertTrue(d.list().isEmpty()); missing { d.read(a, 100) }
        g.files["x"] = FakeGoogle.Kept("x", "home.json", one, FakeGoogle.NOW, FakeGoogle.NOW, null); assertTrue(d.list().isEmpty()); assertEquals(CloudPeek.Home.NONE, CloudPeek.look(d, FakeGoogle.NOW)!!.home); missing { d.read("x", 100) }
    }

    /** No extra request for a file the listing has just shown. */
    @Test fun readingCostsOneRequest() { val a = make(); d.list(); val n = g.asked.size; d.read(a, 100); assertEquals(n + 1, g.asked.size) }

    /** A sign-in with another account isn't answered with the short token of the one before. */
    @Test fun anotherAccountIsAnotherToken() { assertEquals("access-1", s.token()); g.refresh = "refresh-PLANTED-2"; g.access = "access-2"; v.put(GoogleSignIn.REFRESH, "refresh-PLANTED-2"); assertEquals("access-2", s.token()); assertEquals("access-2", s.token()) }
}
