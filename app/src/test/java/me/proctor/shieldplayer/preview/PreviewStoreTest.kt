package me.proctor.shieldplayer.preview

import me.proctor.shieldplayer.Prefs
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.VodItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 1.37 A4 check 6: nothing from preview outlives it, and nothing reaches the real store. A preview session that signs
 * in, watches, saves a favorite, a resume point and a reminder writes only inside the preview folders and settings;
 * the real files (Prefs, catalog/, the record store, channel edits, rate memory, the problem log) don't change; the
 * system's Play Next is never written; and the next ordinary start wipes every preview folder and setting.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class PreviewStoreTest {
    /** Review N7: each test starts with preview off, whatever ran before it in this JVM. */
    @org.junit.Before fun previewOff() = Preview.resetForTest()

    @Test fun aRealReminderThatFiresDuringPreviewIsPutOffNotUsedUp() { // review N6
        val real = org.robolectric.RuntimeEnvironment.getApplication()
        real.getSharedPreferences("reminders", 0).edit().putString("probe", "real").commit()
        val before = real.getSharedPreferences("reminders", 0).all
        Preview.enterForTest()
        me.proctor.shieldplayer.ReminderReceiver().onReceive(PreviewContext(real, real), android.content.Intent())
        val am = shadowOf(real.getSystemService(android.app.AlarmManager::class.java))
        val next = am.scheduledAlarms.maxByOrNull { it.triggerAtTime }
        assertNotNull("the alarm is armed again", next)
        val inMs = next!!.triggerAtTime - System.currentTimeMillis()
        assertTrue("about a minute later ($inMs ms)", inMs in 50_000L..70_000L)
        assertEquals("the real reminder list is untouched", before, real.getSharedPreferences("reminders", 0).all)
        assertTrue("nothing written to the preview's list either", Preview.prefsNames(real).none { it.contains("reminders") })
    }

    @Test fun previewWritesOnlyItsOwnFoldersAndTheNextStartWipesThem() {
        val h = PreviewHarness()
        val s = h.state
        // Use it like a person would: watch a film and a channel, favorite it, add to My List, set a reminder.
        val movie = s.library.movies.first()
        s.playVod(VodItem.Film(movie), 0); h.settle(4_000)
        s.go(Tab.HOME); h.settle(1_000)
        val ch = s.library.live.flatMap { it.channels }.first()
        s.play("Live", "live:all", listOf(ch), 0); h.settle(3_000)
        s.go(Tab.LIVE); h.settle(1_000)
        s.toggleFavorite(ch); h.settle(2_000)
        h.settle(3_000) // the store's journal flush and Play Next's debounce

        // The real side is exactly as it was: no settings, no catalog, no records, no logs.
        val after = h.snapshot()
        assertEquals("files the preview wrote outside its folders: ${after - h.before}", emptySet<String>(), after - h.before)
        assertNull("no real sign-in saved", Prefs.load(h.real))
        assertFalse("no real catalog", File(h.real.filesDir, "catalog").exists() && File(h.real.filesDir, "catalog").list()?.isNotEmpty() == true)
        // The system's Play Next (TvContract.WatchNextPrograms) was never written or cleared.
        val cr = shadowOf(h.real.contentResolver)
        assertTrue("Play Next untouched: ${cr.insertStatements.size} inserts", cr.insertStatements.isEmpty())
        assertTrue("Play Next untouched: ${cr.deleteStatements.size} deletes", cr.deleteStatements.isEmpty())
        // And preview did write: its own folders hold the session.
        assertTrue("preview left its data in its own folders", Preview.leftovers(h.real).isNotEmpty())
        assertNotNull(Prefs.load(h.pctx))

        // The next ordinary start (no marker) wipes it all.
        val ctx = Preview.onProcessStart(h.real)
        assertTrue("an ordinary start gets the real context", ctx === h.real)
        assertEquals("nothing left after leaving", emptyList<String>(), Preview.leftovers(h.real))
        assertNull(Prefs.load(PreviewContext(h.real)))
    }

    @Test fun onlyTheButtonsMarkerStartsAPreview() {
        val real = org.robolectric.RuntimeEnvironment.getApplication()
        assertFalse(Preview.isPreview(Preview.SERVER)) // not active: the preview server means nothing
        assertTrue("no marker: real", Preview.onProcessStart(real) === real)
        assertFalse(Preview.active)
        File(real.filesDir, "preview.next").createNewFile()
        val c = Preview.onProcessStart(real)
        assertTrue(c is PreviewContext)
        assertTrue(Preview.active)
        assertFalse("the marker is used once", File(real.filesDir, "preview.next").exists())
        assertTrue(Preview.isPreview(Preview.SERVER))
        assertFalse(Preview.isPreview("demo-public"))
        // The wrapper keeps settings and files apart, and its application context stays inside preview.
        c.getSharedPreferences("main", 0).edit().putString("k", "v").commit()
        assertNull(real.getSharedPreferences("main", 0).getString("k", null))
        assertTrue(c.applicationContext is PreviewContext)
        assertTrue(c.filesDir.path.endsWith("/files/preview"))
        // On the TV, CatsEyeApp hands itself in: AndroidX casts applicationContext to Application (the first emulator
        // run crashed in ProcessLifecycleInitializer without this).
        (c as PreviewContext).app = real
        assertTrue(c.applicationContext is android.app.Application)
    }
}
