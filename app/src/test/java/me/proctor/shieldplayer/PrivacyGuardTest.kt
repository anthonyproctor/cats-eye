package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.HubCore
import me.proctor.shieldplayer.sync.HubTransport
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Multiview
import me.proctor.shieldplayer.sync.RecordStore
import me.proctor.shieldplayer.sync.SyncClient
import org.junit.Assert.assertEquals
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
        c.logins(); val live = c.lease("live"); c.sync()
        // 1.35 multiview: a second tile's lease and its role on the heartbeat (the built-in hub has one login: busy),
        // and every multiview message and log line.
        val tileB = Multiview.acquire(true, Multiview.ClientApi(c), Multiview.TileA((live as SyncClient.LeaseResult.Got).leaseId, live.login.id, null),
            "provider.example", "TV", { true }, { null }, { true }, {}, {}, {})
        runCatching { c.beat(live.leaseId, Multiview.PURPOSE) }
        val words = (Multiview.Refusal.values().map { Multiview.Result.Refused(it) } + listOf(tileB, Multiview.Result.DeviceLimit)).mapNotNull { Multiview.message(it) }
        val log = ErrorLog.all().joinToString("\n") { it.where + " " + it.what }
        for (p in listOf(secret, user)) for (w in words + log) assertFalse("in a multiview message or log: $p", w.contains(p))
        for (p in listOf(secret, user)) {
            assertFalse("on the wire: $p", wire.contains(p))
            assertFalse("in hub state: $p", h.stateJson().replace(Regex("hsc1\\.[A-Za-z0-9_-]+"), "").contains(p))
        }
    }
}

/** 1.39 (design D, review 1.39 L7): a planted household PIN and pairing code never reach the wire in plain, the hub's
 *  state, the error log, or any words the guide shows. */
class PlantedPinAndCodeGuardTest {
    @Test fun plantedPinAndCodeNeverSurface() {
        val pin = "73915846"
        val h = HubCore("hubP", "Guard", ByteArray(32) { 5 })
        val code = h.newCode()
        val wire = StringBuilder()
        val t = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")).also { wire.append(b).append(it.json) } }
        val c = SyncClient(RecordStore("tvp"), t, null).apply { pair(code, "TV") }
        assertEquals(null, h.createPinHere(pin))
        runCatching { c.household(pin, "priority", "on" to true) }
        runCatching { c.household("00000000", "priority", "on" to true) }
        runCatching { c.tvCode(pin) }
        val words = listOf("wrong_pin", "pin_locked", "no_pin_set", "setup_expired", "pin_exists", "wrong_code", "pairing_closed")
            .map { me.proctor.shieldplayer.SetupCopy.line(me.proctor.shieldplayer.SetupCopy.forHubCode(it)) }
        val log = ErrorLog.all().joinToString("\n") { it.where + " " + it.what }
        for (p in listOf(pin, code)) {
            assertFalse("on the wire: $p", wire.contains(p))
            assertFalse("in hub state: $p", h.stateJson().replace(Regex("hsc1\\.[A-Za-z0-9_-]+"), "").contains(p))
            assertFalse("in the log: $p", log.contains(p))
            for (w in words) assertFalse("in the guide's words: $p", w.contains(p))
        }
    }
}

/** 1.34 (review N5): ESPN cookie markers planted in a fantasy answer never reach anything the TV shows, keeps or logs. */
class FantasyCookieGuardTest {
    @Test fun plantedCookiesNeverSurface() {
        val s2 = "AEB-PLANTED-espn_s2-" + "x".repeat(90)
        val swid = "{PLANTED-SWID-0000-1111}"
        val league = mutableMapOf<String, Any?>("v" to 1, "error" to null, "week_kind" to "regular", "round" to "Week 14", "week" to 14,
            "espn_s2" to s2, "swid" to swid, "SWID" to swid, "cookie" to "espn_s2=$s2; SWID=$swid",
            "me" to mapOf("id" to 1, "name" to "Sample One", "wins" to 1, "losses" to 0, "owners" to listOf(swid), "primaryOwner" to swid, "logo" to "https://i.pinimg.com/$swid.png"),
            "opp" to mapOf("id" to 2, "name" to "Sample Two", "wins" to 0, "losses" to 1, "members" to listOf(mapOf("id" to swid, "firstName" to s2))),
            "lineup" to listOf(mapOf("slot" to "QB", "player_id" to 9200001, "name" to "Sample Player 1", "position" to "QB", "pro_team" to "DEN", "espn_s2" to s2)),
            "standings" to listOf(mapOf("id" to 1, "name" to "Sample One", "wins" to 1, "losses" to 0, "ties" to 0, "seed" to 1, "streak" to "W1", "swid" to swid)),
            "games" to emptyList<Any>())
        val answer = mapOf("stale" to false, "data" to mapOf("league" to league, "rows" to emptyList<Any>(), "espn_s2" to s2))
        val l = me.proctor.shieldplayer.game.FantasyParse.fromFeed(answer)!!
        val shown = listOf(l.toString(), me.proctor.shieldplayer.game.FantasyView.tile(l) { me.proctor.shieldplayer.game.LiveLink.Phase.LIVE }.toString(),
            me.proctor.shieldplayer.game.FantasyView.panel(l, "4:12 PM").toString(), me.proctor.shieldplayer.game.FantasyView.settingsLine(l, true).orEmpty(),
            me.proctor.shieldplayer.game.FantasyView.banner(l).orEmpty(), me.proctor.shieldplayer.game.FantasyView.rows(l).toString(),
            ErrorLog.report(mapOf("summary" to "fantasy")))
        for (text in shown) for (p in listOf("PLANTED", "espn_s2", "SWID", "pinimg")) assertFalse("$p in $text".take(200), text.contains(p))
    }
}
