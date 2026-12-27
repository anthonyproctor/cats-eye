package me.proctor.shieldplayer

import android.content.Context
import android.os.Looper
import me.proctor.shieldplayer.sync.SyncManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.ServerSocket

/**
 * 1.48.1: the app opens from the saved catalog and refreshes behind it. A show that came with the refresh (listed twice,
 * no year, no TMDB id, as the provider sent it) has to save like any other. Everything here is made up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NewShowSaveTest {
    private val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
    private val socket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))

    private fun newProcess() { SyncManager::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null) }

    @Before fun start() {
        newProcess()
        Thread {
            while (true) {
                val s = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching {
                    s.use {
                        val r = it.getInputStream().bufferedReader()
                        val req = r.readLine().orEmpty()
                        while (!r.readLine().isNullOrEmpty()) { }
                        val body = when {
                            "action=get_series_categories" in req -> """[{"category_id":"1","category_name":"Drama"}]"""
                            "action=get_series&" in req || "action=get_series " in req -> """[{"series_id":"1","name":"Old Show","category_id":"1"},{"series_id":"8","name":"Comet School","category_id":"1"},{"series_id":"9","name":"Comet School","category_id":"1"}]"""
                            "action=get_live_categories" in req -> """[{"category_id":"5","category_name":"News"}]"""
                            "action=get_live_streams" in req -> """[{"stream_id":"50","name":"News One","category_id":"5","num":1}]"""
                            "action=" in req || "xmltv" in req -> "[]"
                            else -> """{"user_info":{"auth":1,"status":"Active","max_connections":"1"},"server_info":{}}"""
                        }.toByteArray()
                        it.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    @After fun stop() { socket.close(); newProcess() }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end && !done()) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(20) }
        assertTrue(what, done())
    }

    @Test fun aShowThatCameWithTheQuietRefreshSaves() {
        val c = Credentials("http://127.0.0.1:${socket.localPort}", "u", "p")
        Prefs.save(ctx, c); Prefs.setFirstRunDone(ctx)
        val old = LibraryData(emptyList(), emptyList(), emptyList(), listOf(Category("1", "Drama")), listOf(Show("1", "Old Show", null, null, null, null, null, "1", 0)))
        CatalogCache.write(java.io.File(ctx.filesDir, "catalog/${LibraryStore.accountKey(c.server, c.username)}.bin"), old, 1L)
        val a = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.Job())
        try {
            val state = AppState(a.applicationContext, scope).also { it.start() }
            until("the quiet refresh came in") { state.syncStatus is SyncStatus.Updated }
            val (first, second) = state.library.shows.filter { it.title == "Comet School" }.map { Tile.Series(it) }
            assertFalse(state.inMyList(first))

            state.toggleMyList(second) // the + on the page of the second listing
            assertEquals("in My Shows as a show this service has", listOf("8"), state.myShows)
            assertTrue("the listing it was saved from", state.inMyList(second))
            assertTrue("and the other one", state.inMyList(first))

            state.toggleMyList(second)
            assertEquals(emptyList<String>(), state.myShows)
            assertFalse(state.inMyList(first)); assertFalse(state.inMyList(second))
        } finally { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
    }
}
