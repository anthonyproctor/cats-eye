package me.proctor.shieldplayer


import android.content.Context
import me.proctor.shieldplayer.StoragePlan.GB
import me.proctor.shieldplayer.StoragePlan.MB
import me.proctor.shieldplayer.StoragePlan.Tier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 1.19 (spec "storage on small devices"): the size classes, every cap, the subtitle limits (200 files, 90 days from last
 * use), the account folders, the stale update APK, and the worst-case footprint on an 8 GB device versus the Shield.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StoragePlanTest {
    private val day = 24 * 3_600_000L

    @After fun reset() { StorageGuard.override = null }

    @Test fun sizeClasses() {
        assertEquals(Tier.NORMAL, StoragePlan.tier(32 * GB, 10 * GB)) // a Shield
        assertEquals(Tier.SMALL, StoragePlan.tier(8 * GB, 4 * GB))    // a Fire TV Stick
        assertEquals(Tier.SMALL, StoragePlan.tier(32 * GB, 900 * MB)) // a big device that's nearly full
        assertEquals(Tier.LOW, StoragePlan.tier(32 * GB, 200 * MB))   // under the floor
        assertEquals(Tier.LOW, StoragePlan.tier(8 * GB, 299 * MB))
    }

    @Test fun capsShrinkWithTheClassAndNeverGrow() {
        val n = StoragePlan.caps(Tier.NORMAL); val s = StoragePlan.caps(Tier.SMALL); val l = StoragePlan.caps(Tier.LOW)
        assertEquals(160 * MB, n.imageBytes); assertEquals(40 * MB, s.imageBytes); assertEquals(10 * MB, l.imageBytes)
        assertEquals(200, n.subtitleFiles); assertEquals(200, s.subtitleFiles)
        for ((a, b) in listOf(n to s, s to l)) {
            assertTrue(b.imageBytes <= a.imageBytes && b.tmdbBytes <= a.tmdbBytes && b.tmdbFiles <= a.tmdbFiles)
            assertTrue(b.watchBytes <= a.watchBytes && b.servicesBytes <= a.servicesBytes && b.guideDescBytes <= a.guideDescBytes)
            assertTrue(b.guideProgrammes <= a.guideProgrammes && b.otherCatalogs <= a.otherCatalogs && b.subtitleBytes <= a.subtitleBytes)
        }
        // Never above the 1.12 guide caps or the 1.17 cache caps.
        assertTrue(n.guideProgrammes <= me.proctor.shieldplayer.guide.GuideBuilder.MAX_TOTAL)
        assertTrue(n.tmdbBytes <= Tmdb.CACHE_BYTES && n.servicesBytes <= Services.DISK_BYTES && n.watchBytes <= WhereToWatch.DISK_BYTES)
    }

    @Test fun subtitlesKeep200AndNinetyDaysFromLastUse() {
        val now = 1_000 * day
        val caps = StoragePlan.caps(Tier.NORMAL)
        // 250 small files used over the last 250 hours: the 50 least recently used go.
        val files = (0 until 250).map { DiskTrim.Entry("s$it.srt", 40_000, now - it * 3_600_000L) }
        val gone = StoragePlan.subtitlePrune(files, now, caps).toSet()
        assertEquals(50, gone.size)
        assertTrue((200 until 250).all { "s$it.srt" in gone })
        // Downloaded long ago but used yesterday: kept. Unused for 91 days: gone. A stray temp file: gone.
        val aged = listOf(DiskTrim.Entry("old-but-used.srt", 1_000, now - day), DiskTrim.Entry("stale.srt", 1_000, now - 91 * day),
            DiskTrim.Entry("x.tmp", 10, now))
        assertEquals(setOf("stale.srt", "x.tmp"), StoragePlan.subtitlePrune(aged, now, caps).toSet())
        // Bytes: on a small device 20 MB, newest kept first.
        val big = (0 until 10).map { DiskTrim.Entry("b$it.srt", 3 * MB, now - it * 1000L) }
        val left = big.filter { it.name !in StoragePlan.subtitlePrune(big, now, StoragePlan.caps(Tier.SMALL)) }
        assertEquals(6, left.size)
        assertTrue(left.sumOf { it.bytes } <= 20 * MB)
    }

    @Test fun catalogsAndSyncCopies() {
        val now = 100 * day
        val cats = listOf(DiskTrim.Entry("me.bin", 5 * MB, now - 10 * day), DiskTrim.Entry("a.bin", 5 * MB, now - day), DiskTrim.Entry("b.bin", 5 * MB, now - 2 * day))
        assertEquals(setOf("b.bin"), StoragePlan.catalogPrune(cats, "me", 1).toSet())
        assertEquals(setOf("a.bin", "b.bin"), StoragePlan.catalogPrune(cats, "me", 0).toSet())
        val sync = (0 until 30).map { DiskTrim.Entry("c$it.srt", 1, now - it) }
        assertEquals(10, StoragePlan.keepNewest(sync, 20).size)
    }

    @Test fun onTheDeviceSubtitlesStaleUpdatesAndOtherAccounts() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val now = System.currentTimeMillis()
        val subs = File(ctx.filesDir, "subtitles").apply { deleteRecursively(); mkdirs() }
        repeat(205) { i -> File(subs, "s$i.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nhi\n"); setLastModified(now - i * 60_000L) } }
        File(subs, "ancient.srt").apply { writeText("x"); setLastModified(now - 120 * day) }
        // Reuse touches the file: a subtitle downloaded long ago and opened now survives the prune.
        File(subs, "s204.srt").setLastModified(now - 100 * day)
        val fetcher = me.proctor.shieldplayer.subs.SubtitleFetcher(ctx)
        assertTrue(fetcher.cached("s204.srt") != null)
        File(ctx.cacheDir, "update").apply { mkdirs(); File(this, "cats-eye-1.18.0.apk").writeText("stale") }
        File(ctx.cacheDir, "subtitle-sync").apply { mkdirs(); File(this, "x.off500.srt").writeText("1") }
        File(ctx.cacheDir, "guide/me").mkdirs(); File(ctx.cacheDir, "guide/old").mkdirs()
        val cat = File(ctx.filesDir, "catalog").apply { mkdirs() }
        File(cat, "me.bin").writeText("c"); File(cat, "a.bin").apply { writeText("c"); setLastModified(now - day) }; File(cat, "b.bin").apply { writeText("c"); setLastModified(now - 2 * day) }

        StorageGuard.override = 32 * GB to 10 * GB
        StorageGuard.startup(ctx)
        assertEquals(Tier.NORMAL, StorageGuard.tier)
        assertFalse("a stale update APK goes at start", File(ctx.cacheDir, "update").exists())
        assertFalse("sync-nudged copies go at start (review 1.19 C6)", File(ctx.cacheDir, "subtitle-sync").exists())
        val (n, bytes) = StorageGuard.subtitleUsage(ctx)
        assertEquals(200, n)
        assertTrue(bytes > 0)
        assertTrue("reused, kept", File(subs, "s204.srt").exists())
        assertFalse("unused for 120 days", File(subs, "ancient.srt").exists())
        StorageGuard.keepAccount(ctx, "me")
        assertFalse(File(ctx.cacheDir, "guide/old").exists()); assertTrue(File(ctx.cacheDir, "guide/me").exists())
        assertTrue(File(cat, "me.bin").exists() && File(cat, "a.bin").exists()); assertFalse(File(cat, "b.bin").exists())

        // A Fire TV Stick (8 GB): one catalog; under the floor: everything trimmed to the Low caps at once.
        StorageGuard.override = 8 * GB to 3 * GB
        assertEquals(Tier.SMALL, StorageGuard.refresh(ctx, force = true))
        StorageGuard.keepAccount(ctx, "me")
        assertFalse(File(cat, "a.bin").exists())
        StorageGuard.override = 8 * GB to 100 * MB
        assertEquals(Tier.LOW, StorageGuard.refresh(ctx, force = true))
        assertEquals(100, StorageGuard.subtitleUsage(ctx).first)
        StorageGuard.override = 32 * GB to 10 * GB
        StorageGuard.refresh(ctx, force = true)
    }

    @Test fun worstCaseFootprint() {
        // One catalog copy assumed at 20 MB (generous: the "stress" catalog, 8,000 movies and 2,500 shows, is 0.9 MB on the
        // emulator, and its guide 10 MB).
        val catalog = 20 * MB
        val shield = StoragePlan.worstCase(Tier.NORMAL, catalog)
        val stick = StoragePlan.worstCase(Tier.SMALL, catalog)
        println("worst case: Shield (Normal) ${shield / MB} MB, 8 GB device (Small) ${stick / MB} MB, under the floor ${StoragePlan.worstCase(Tier.LOW, catalog) / MB} MB")
        assertTrue("an 8 GB device stays under 200 MB of caches ($stick)", stick < 200 * MB)
        assertTrue(shield < 600 * MB)
    }
}
