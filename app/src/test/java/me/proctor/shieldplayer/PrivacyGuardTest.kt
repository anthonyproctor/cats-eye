package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.HubCore
import me.proctor.shieldplayer.sync.HubTransport
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.RecordStore
import me.proctor.shieldplayer.sync.SyncClient
import org.junit.Assert.assertFalse
import org.junit.Test
import java.net.InetAddress

/** Plants a login and checks it never appears in error logs, problem reports or anything the hub sends or stores in the clear. */
class PrivacyGuardTest {
    private val secret = "pw-PLANTED-7Q2x"
    private val user = "user-PLANTED-k3"

    @Test fun plantedLoginNeverLeaks() {
        ErrorLog.add("live", "http://provider.example:8080/live/$user/$secret/123.ts failed")
        ErrorLog.add("vod", "GET http://provider.example/player_api.php?username=$user&password=$secret timed out")
        ErrorLog.add("update", "token=$secret")
        val report = ErrorLog.report(mapOf("summary" to ErrorLog.all().last().let { "${it.where}: ${it.what}" }))
        for (p in listOf(secret, user)) assertFalse(p, report.contains(p))

        val h = HubCore("hubG", "Guard", ByteArray(32) { 3 })
        h.writeSecrets(Json.obj("logins" to listOf(mapOf("id" to "L1", "label" to "Planted", "server" to "http://provider.example", "username" to user, "password" to secret))))
        val wire = StringBuilder()
        val t = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")).also { wire.append(b).append(it.json) } }
        val c = SyncClient(RecordStore("tvg"), t, null).apply { pair(h.currentCode(), "TV") }
        c.logins(); c.lease("live"); c.sync()
        for (p in listOf(secret, user)) {
            assertFalse("on the wire: $p", wire.contains(p))
            assertFalse("in hub state: $p", h.stateJson().replace(Regex("hsc1\\.[A-Za-z0-9_-]+"), "").contains(p))
        }
    }
}
