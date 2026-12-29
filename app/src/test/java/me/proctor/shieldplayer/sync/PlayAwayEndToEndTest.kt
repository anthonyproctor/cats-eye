package me.proctor.shieldplayer.sync

import android.content.Context
import kotlinx.coroutines.runBlocking
import me.proctor.shieldplayer.Credentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket

/** 1.50: the whole way, with a made-up TV service answering over HTTP. Nothing here is new API, so it shows 1.49.2's answer too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlayAwayEndToEndTest {
    @Volatile private var watching = 0
    private val asked = java.util.concurrent.atomic.AtomicInteger()
    private val service = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { ss ->
        Thread {
            while (!ss.isClosed) runCatching {
                ss.accept().use { s ->
                    val r = s.getInputStream().bufferedReader(); while (!r.readLine().isNullOrEmpty()) Unit
                    asked.incrementAndGet()
                    val b = """{"user_info":{"auth":1,"status":"Active","active_cons":"$watching","max_connections":"1"},"server_info":{}}""".toByteArray()
                    s.getOutputStream().run { write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    @Test fun aHubLoginPlaysWhenTheHubIsGoneAndNobodyIsOnIt() = runBlocking {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx)
        val server = "http://127.0.0.1:${service.localPort}"
        val hub = HubCore("hubE", "Cats Eye hub", ByteArray(32) { 7 }).apply {
            writeSecrets(Json.obj("logins" to listOf(mapOf("id" to "L1", "label" to "Main", "server" to server, "username" to "viewer1", "password" to "made-up"))))
        }
        var up = true
        sync.transportFor = { HubTransport { m, p, b, h -> if (!up) throw java.net.ConnectException("no route"); hub.handle(m, p, h.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) } }
        sync.pair("http://192.168.1.80:8765", hub.currentCode(), "Office")
        val own = Credentials(server, "viewer1", "made-up")
        // At home: a lease, and the one look at the account a lease has always had.
        val home = sync.acquire(own, "live") as SyncManager.Access.Ok
        assertEquals(1, asked.get())
        sync.release(home.leaseId); Thread.sleep(300)

        up = false
        val away = sync.acquire(own, "live")
        assertTrue("$away", away is SyncManager.Access.Ok)
        assertEquals(own, (away as SyncManager.Access.Ok).creds)
        // The same login a second time, with the first still on: the service counts it, so no.
        watching = 1
        assertFalse(sync.acquire(own, "vod") is SyncManager.Access.Ok)
        sync.release(away.leaseId)
    }
}
