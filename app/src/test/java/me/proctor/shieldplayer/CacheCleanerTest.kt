package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * 1.18 Settings > Advanced > Clear cache: only caches go. Logins, profiles, watch history, settings and hub pairing
 * (shared preferences, the sync records, the hub's keys and state) stay byte for byte.
 */
class CacheCleanerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun put(root: File, path: String, bytes: Int = 100): File =
        File(root, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes) { (it % 251).toByte() }) }

    private fun snapshot(root: File): Map<String, String> = root.walkTopDown().filter { it.isFile }.associate { f ->
        f.relativeTo(root).path to MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
    }

    @Test fun clearsCachesAndKeepsEverythingElseByteForByte() {
        val data = tmp.newFolder("data")
        val d = CacheCleaner.Dirs(File(data, "cache"), File(data, "files"), File(data, "no_backup"), data)
        // The viewer's own data.
        val kept = listOf(
            "shared_prefs/vault.xml", "shared_prefs/sync.xml", "shared_prefs/settings.xml", "shared_prefs/profiles.xml", "shared_prefs/live.xml",
            "shared_prefs/doctor.xml", "databases/x.db", "no_backup/hub.key", "no_backup/vault.key", "no_backup/hub/state.json",
            "files/sync/journal.bin", "files/hub/state.json", "files/subtitles/en.srt", "files/whatsnew/acct.tsv", "files/demo/real-fixture.json",
        ).map { put(data, it) }
        // Caches.
        val caches = listOf("cache/img/ab12", "cache/guide/acct/guide.idx", "cache/tmdb/m1.json", "cache/watch/x", "cache/espn/k.json",
            "cache/update/u.apk", "cache/subtitle-sync/a.srt", "files/catalog/acct.bin", "files/imdb/ratings.tsv", "files/services/netflix.tsv")
            .map { put(data, it, 1_000) }
        val before = snapshot(data).filterKeys { k -> kept.any { it.relativeTo(data).path == k } }
        assertEquals(10_000L, CacheCleaner.usage(d).first)

        val freed = CacheCleaner.clear(d)

        assertEquals(10_000L, freed)
        for (c in caches) assertFalse("$c should be gone", c.exists())
        assertEquals("kept files unchanged", before, snapshot(data).filterKeys { it in before })
        assertEquals(kept.size, before.size)
        assertEquals(0L, CacheCleaner.usage(d).first)
    }

    @Test fun aCacheEntryThatPointsAtKeptDataIsSkipped() {
        val data = tmp.newFolder("data")
        val d = CacheCleaner.Dirs(File(data, "cache"), File(data, "files"), File(data, "no_backup"), data)
        val journal = put(data, "files/sync/journal.bin")
        File(data, "cache").mkdirs()
        // A link in the cache folder to the sync records (it shouldn't ever exist, but if it did, it must not be followed).
        val link = File(data, "cache/sync-link")
        java.nio.file.Files.createSymbolicLink(link.toPath(), File(data, "files/sync").toPath())
        CacheCleaner.clear(d)
        assertTrue(journal.exists())
    }

    @Test fun theKeepListNamesEveryPlaceUserDataLives() {
        // If a new folder of the viewer's own data is ever added under files/, it has to be named here and in keepNames.
        assertEquals(listOf("sync", "hub", "subtitles", "whatsnew", "demo"), CacheCleaner.keepNames)
        assertTrue(CacheCleaner.clearNames.none { it in CacheCleaner.keepNames })
    }
}

/** The same promise on the real app: signed in to the demo, with a profile, a watch and settings, then Clear cache. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class CacheCleanerAppTest {
    @Test fun clearCacheKeepsTheLoginProfilesHistorySettingsAndPairing() {
        val h = me.proctor.shieldplayer.shots.ShotHarness()
        val ctx = h.activity.applicationContext
        val st = h.state
        // Watch history, a setting and a profile, made through the app's own paths.
        val movie = st.library.movies.first()
        st.saveResume(ResumePoint('m', movie.id, null, 600_000, 6_000_000, System.currentTimeMillis()))
        Prefs.setHintMode(ctx, "on")
        LivePrefs.setGuideShiftHours(ctx, 1)
        DoctorStore.of(ctx).raise("123")
        h.settle(500)
        // Caches the app made (catalog copy, images, guide) plus some planted ones.
        File(ctx.cacheDir, "img/planted").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(5_000)) }
        File(ctx.filesDir, "imdb/planted").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(5_000)) }
        val credsBefore = Prefs.load(ctx)
        assertNotNull(credsBefore)
        val profilesBefore = st.profiles.map { it.id }
        val data = ctx.filesDir.parentFile!!
        val d = CacheCleaner.dirs(ctx)
        val keep = CacheCleaner.keepRoots(d)
        fun userFiles() = data.walkTopDown().filter { f -> f.isFile && keep.any { f.canonicalPath.startsWith(it.canonicalPath + File.separator) } }
            .associate { it.path to it.readBytes().contentHashCode() }
        val before = userFiles()
        assertTrue("the demo sign-in wrote preferences", before.keys.any { "shared_prefs" in it })

        val freed = CacheCleaner.clear(ctx)

        assertTrue(freed >= 10_000)
        assertEquals("every preference, record and key unchanged", before, userFiles())
        assertFalse(File(ctx.cacheDir, "img/planted").exists())
        assertFalse(File(ctx.filesDir, "imdb/planted").exists())
        assertEquals(credsBefore, Prefs.load(ctx))
        assertEquals("on", Prefs.hintMode(ctx))
        assertEquals(1, LivePrefs.guideShiftHours(ctx))
        assertEquals(profilesBefore, me.proctor.shieldplayer.sync.Profiles(st.sync.store).list().map { it.id })
        assertNotNull(st.resumeFor('m', movie.id))
        // Review LOW 5: the catalog copy is written again from memory, so the next start doesn't do a full load.
        assertTrue(File(ctx.filesDir, "catalog").listFiles().orEmpty().isEmpty())
        st.cacheCleared()
        h.settle(2_000) { File(ctx.filesDir, "catalog").listFiles().orEmpty().any { it.name.endsWith(".bin") } }
        assertTrue("catalog rewritten", File(ctx.filesDir, "catalog").listFiles().orEmpty().any { it.name.endsWith(".bin") && it.length() > 0 })
    }
}
