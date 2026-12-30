package me.proctor.shieldplayer.sync

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress

/**
 * 1.51, the other half of [DriveOffGateTest]: the app's own SyncManager, as it's put together, with Drive off. Its clock is
 * the real one, so times are left out of the comparison (they're looked at by themselves); everything else it sends is held
 * against what 1.50.0's own code sent, request by request: how many, which, and what was in them.
 *
 * Never record it again to make this pass. (It was made with CATSEYE_RECORD_150=1.)
 *
 * As in [DriveOffGateTest], the renaming's delete marks are gone on purpose. They're put back into what's compared, where 1.50.0 had them, so they're the only difference.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DriveOffManagerGateTest {
    @Test fun theAppsOwnSyncAsksWhat150Asked() {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("device_id", DriveOffGateTest.TV).putString("device_name", "Office").commit()
        val sync = SyncManager.get(ctx); val hub = HubCore("hubGATE", "Hub", ByteArray(32) { 9 })
        val seen = java.util.Collections.synchronizedList(ArrayList<String>()); val late = java.util.Collections.synchronizedList(ArrayList<Long>())
        val marks = listOf("profile/${DriveOffGateTest.SAM}") + (1..5).map { "p/${DriveOffGateTest.SAM}/watched/s:t$it" } + "p/${DriveOffGateTest.SAM}/fav/e:one"; val sentMarks = java.util.concurrent.atomic.AtomicBoolean()
        sync.transportFor = { HubTransport { m, p, b, h ->
            h["X-CE-Ts"]?.let { late += System.currentTimeMillis() - it.toLong() }
            val raw = b.replace(Regex("(\"now\":|\"t\":)\\d{13}"), "$1T"); if (marks.any { "{\"k\":\"$it\"" in raw }) sentMarks.set(true)
            val said = if (p.substringBefore('?') != "/v1/sync") raw else Regex("\"cursor\":(\\d+),\"changes\":\\[").replace(raw) { x ->
                val c = x.groupValues[1].toLong()
                // The first that brings anything had the marks in front; the hub counted them, so later ones began that much further on.
                if (c > 0) "\"cursor\":${c + marks.size},\"changes\":[" else if (raw.endsWith("\"changes\":[]}")) x.value else x.value + marks.joinToString("") { "{\"k\":\"$it\",\"v\":null,\"t\":T,\"o\":\"${DriveOffGateTest.TV}\"}," }
            }
            seen += "$m ${p.substringBefore('?')} " + if ("pair" in p) "" else "${said.toByteArray().size} ${Hsc1.sha256Hex(said).take(16)}" + if (said.length < 200) " $said" else ""
            hub.handle(m, p, h.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9"))
        } }
        val out = ArrayList<String>()
        /** Until nothing more has been asked for a while. What runs side by side may come in any order. */
        fun part(name: String, quietMs: Long = 3_500, f: () -> Unit) {
            f(); var n = -1; val end = System.currentTimeMillis() + 40_000
            while (n != seen.size && System.currentTimeMillis() < end) { n = seen.size; Thread.sleep(quietMs) }
            out += "== $name"; out += seen.toList().sorted(); seen.clear(); out += "waiting ${sync.store.dirtyCount()}"
        }
        val other = RecordStore("othertv"); val HOME = DriveOffGateTest.HOME; val SAM = DriveOffGateTest.SAM
        other.put("profile/$HOME", Json.obj("name" to "Sam", "pin" to "HASH", "order" to 1L, "color" to null, "avatar" to null)); other.put("p/$HOME/watched/s:t1", "{\"codes\":[\"s01e01\"]}")
        check(hub.importFrom(Json.obj("hub_id" to "before", "records" to Json.Raw(other.all().joinToString(",", "[", "]") { Json.recordToJson(it) })), emptyMap<String, Any>()))
        sync.store.put("profile/$SAM", Json.obj("name" to "Sam", "pin" to "", "order" to 1L, "color" to null, "avatar" to null)); for (i in 1..5) sync.store.put("p/$SAM/watched/s:t$i", "{\"codes\":[\"s01e02\"]}"); sync.store.put("p/$SAM/fav/e:one", "{}")

        part("pairing, with a rename") { assertTrue(sync.pair("http://192.168.1.80:8765", hub.currentCode()) is SyncManager.PairResult.Done) }
        part("start") { sync.start() }
        part("one change") { sync.store.put("p/$HOME/watched/s:t1", "{\"codes\":[\"s01e01\",\"s01e03\"]}") }
        part("300 changes") { for (i in 1..300) sync.store.put("p/$HOME/movies/m:t$i", Json.obj("title" to "Movie $i")) }
        part("Sync now, three times, with nothing to say", 500) { repeat(3) { assertTrue(sync.syncNow()) } }
        val now = out.joinToString("\n") + "\n"
        assertTrue("no delete mark of the renaming goes up", !sentMarks.get())
        assertTrue("every request is stamped with the TV's own time: ${late.maxOrNull()}", late.all { it in 0..1_000 })
        val file = listOf(File("src/test/resources/sync-1.50-manager.txt"), File("app/src/test/resources/sync-1.50-manager.txt")).let { l -> l.firstOrNull { it.parentFile.isDirectory } ?: l[0] }
        if (System.getenv("CATSEYE_RECORD_150") == "1") { file.writeText(now); println(now); return }
        assertEquals(file.readText(), now); println("the gate, SyncManager: ${out.count { it.startsWith("POST") || it.startsWith("GET") }} requests as 1.50.0's")
    }
}
