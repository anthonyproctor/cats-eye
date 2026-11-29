package me.proctor.shieldplayer.sync

import android.content.Context
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.PhoneSignInServer
import me.proctor.shieldplayer.PinHash
import me.proctor.shieldplayer.Xtream
import me.proctor.shieldplayer.XtreamClient
import me.proctor.shieldplayer.subs.SubtitleSettings
import java.security.SecureRandom
import java.util.Base64

/** Teams: stable keys ("nfl.den") plus display names. The household defaults are the starting selection. */
object Teams {
    val DEFAULT = listOf("nfl.den", "nba.den", "nhl.col", "nfl.gb", "nba.mil", "mlb.mil", "ncaa.wis")

    private const val NFL = "ari|Cardinals,atl|Falcons,bal|Ravens,buf|Bills,car|Panthers,chi|Bears,cin|Bengals,cle|Browns,dal|Cowboys,den|Broncos,det|Lions,gb|Packers,hou|Texans,ind|Colts,jax|Jaguars,kc|Chiefs,lv|Raiders,lac|Chargers,lar|Rams,mia|Dolphins,min|Vikings,ne|Patriots,no|Saints,nyg|Giants,nyj|Jets,phi|Eagles,pit|Steelers,sf|49ers,sea|Seahawks,tb|Buccaneers,ten|Titans,wsh|Commanders"
    private const val NBA = "atl|Hawks,bos|Celtics,bkn|Nets,cha|Hornets,chi|Bulls,cle|Cavaliers,dal|Mavericks,den|Nuggets,det|Pistons,gs|Warriors,hou|Rockets,ind|Pacers,lac|Clippers,lal|Lakers,mem|Grizzlies,mia|Heat,mil|Bucks,min|Timberwolves,no|Pelicans,ny|Knicks,okc|Thunder,orl|Magic,phi|76ers,phx|Suns,por|Trail Blazers,sac|Kings,sa|Spurs,tor|Raptors,utah|Jazz,wsh|Wizards"
    private const val NHL = "ana|Ducks,bos|Bruins,buf|Sabres,cgy|Flames,car|Hurricanes,chi|Blackhawks,col|Avalanche,cbj|Blue Jackets,dal|Stars,det|Red Wings,edm|Oilers,fla|Panthers,la|Kings,min|Wild,mtl|Canadiens,nsh|Predators,nj|Devils,nyi|Islanders,nyr|Rangers,ott|Senators,phi|Flyers,pit|Penguins,sj|Sharks,sea|Kraken,stl|Blues,tb|Lightning,tor|Maple Leafs,utah|Utah,van|Canucks,vgk|Golden Knights,wsh|Capitals,wpg|Jets"
    private const val MLB = "ari|Diamondbacks,atl|Braves,bal|Orioles,bos|Red Sox,chc|Cubs,cws|White Sox,cin|Reds,cle|Guardians,col|Rockies,det|Tigers,hou|Astros,kc|Royals,laa|Angels,lad|Dodgers,mia|Marlins,mil|Brewers,min|Twins,nym|Mets,nyy|Yankees,oak|Athletics,phi|Phillies,pit|Pirates,sd|Padres,sf|Giants,sea|Mariners,stl|Cardinals,tb|Rays,tex|Rangers,tor|Blue Jays,wsh|Nationals"
    private const val NCAA = "wis|Wisconsin Badgers,mich|Michigan Wolverines,osu|Ohio State Buckeyes,colo|Colorado Buffaloes,ala|Alabama Crimson Tide,uga|Georgia Bulldogs,tex|Texas Longhorns,nd|Notre Dame Fighting Irish"

    val ALL: Map<String, String> = listOf("nfl" to NFL, "nba" to NBA, "nhl" to NHL, "mlb" to MLB, "ncaa" to NCAA).flatMap { (lg, s) ->
        s.split(',').map { e -> "$lg.${e.substringBefore('|')}" to "${e.substringAfter('|')} (${lg.uppercase()})" }
    }.toMap()

    fun selected(store: RecordStore): List<String> =
        (store.value("cfg/teams")?.get("teams") as? List<*>)?.mapNotNull { it as? String } ?: DEFAULT

    fun save(store: RecordStore, keys: List<String>) = store.put("cfg/teams", Json.obj("teams" to keys.filter { it in ALL }.distinct()))
}

/**
 * The setup page the TV offers at http://<tv address>:<port>/setup/<token>: a laptop-first page for logins,
 * profiles, OpenSubtitles, teams, the hub and backups. Same design as phone sign-in: LAN address only, a random
 * 128-bit token, home-network sources only, gone when the TV closes it or after 30 minutes. Never logs.
 */
class SetupServer(private val ctx: Context, private val onChanged: () -> Unit) {
    private val sync = SyncManager.get(ctx)
    val token: String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
    private val started = System.currentTimeMillis()
    private var http: MiniHttp? = null
    var url: String? = null; private set
    private var pendingPairPlan: SyncManager.PairResult.Ask? = null

    fun start(): Boolean {
        val addr = PhoneSignInServer.lanAddress() ?: return false
        val s = MiniHttp(8 * 1024 * 1024) { r -> handle(r) }
        if (!s.start(addr, listOf(8770, 8771, 8772, 0))) return false
        http = s
        url = "http://${addr.hostAddress}:${s.port}/setup/$token"
        return true
    }

    fun stop() { http?.stop(); http = null }

    private val csp = "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; img-src data:; form-action 'none'; base-uri 'none'; frame-ancestors 'none'"

    private fun handle(r: MiniHttp.Req): MiniHttp.Resp {
        if (!HubNet.allowed(r.source)) return MiniHttp.Resp.json(403, "{\"error\":\"not_allowed\"}")
        if (System.currentTimeMillis() - started > 30 * 60_000) return MiniHttp.Resp.html(410, "<h1>This setup link expired. Open it again on the TV.</h1>", csp)
        val path = r.path.substringBefore('?')
        val prefix = "/setup/$token"
        val candidate = path.removePrefix("/setup/").substringBefore('/')
        if (!path.startsWith("/setup/") || !java.security.MessageDigest.isEqual(candidate.toByteArray(), token.toByteArray()))
            return MiniHttp.Resp.json(404, "{\"error\":\"not_found\"}")
        val sub = path.removePrefix(prefix)
        if (r.method == "GET" && (sub == "" || sub == "/")) return MiniHttp.Resp.html(200, ctx.assets.open("setup.html").use { it.readBytes().toString(Charsets.UTF_8) }, csp)
        val m = Json.parseObj(r.body) ?: emptyMap<String, Any>()
        val out = runCatching { api(r.method, sub, m) }.getOrElse { Json.obj("ok" to false, "message" to (it.message ?: "Something went wrong")) }
        return MiniHttp.Resp.json(200, out)
    }

    private fun profiles() = Profiles(sync.store)

    private fun state(): String {
        val st = SubtitleSettings(ctx)
        val pool = sync.pool()
        return Json.obj(
            "device" to sync.deviceName,
            "logins" to pool.map { mapOf("id" to it.id, "label" to it.label, "server" to it.server, "username" to it.username) },
            "profiles" to profiles().list().map { mapOf("id" to it.id, "name" to it.name, "pin" to it.pin.isNotEmpty()) },
            "opensubtitles" to mapOf("key" to st.hasKey, "username" to st.username),
            "teams" to Teams.selected(sync.store), "allTeams" to Teams.ALL,
            "hub" to mapOf("mode" to sync.mode.name, "name" to sync.hubName, "url" to sync.hubUrl, "status" to sync.status.value.text,
                "code" to sync.pairingCode(), "selfUrl" to sync.selfUrl(), "devices" to sync.pairedDevices(),
                "found" to sync.discovered.value.map { mapOf("name" to it.name, "url" to it.url) }, "note" to SyncManager.NOTE),
            "ask" to pendingPairPlan?.let { a -> mapOf("ambiguous" to a.plan.ambiguous.mapValues { (_, ids) -> ids.map { mapOf("id" to it, "name" to a.names[it]) } },
                "names" to a.names) },
        )
    }

    private fun ok(msg: String? = null) = Json.obj("ok" to true, "message" to msg, "state" to Json.Raw(state()))
    private fun fail(msg: String) = Json.obj("ok" to false, "message" to msg)
    private fun s(m: Map<*, *>, k: String) = Json.s(m, k)?.trim().orEmpty()

    private fun api(method: String, sub: String, m: Map<*, *>): String {
        if (method == "GET" && sub == "/api/state") return Json.obj("ok" to true, "state" to Json.Raw(state()))
        if (method != "POST") return fail("Not found")
        val result = when (sub) {
            "/api/logins/add" -> {
                val server = s(m, "server"); val user = s(m, "username"); val pass = Json.s(m, "password").orEmpty()
                if (server.isEmpty() || user.isEmpty()) return fail("Server and username are needed.")
                val norm = if (DemoMode.isDemo(server)) server.lowercase() else runCatching { Xtream.normalizeServer(server) }.getOrElse { return fail("That server address doesn't look right.") }
                val id = ByteArray(6).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
                sync.savePool(sync.pool() + PoolLogin(id, s(m, "label").ifEmpty { "Login ${sync.pool().size + 1}" }, norm, user, pass))
                ok("Login added.")
            }
            "/api/logins/remove" -> { sync.savePool(sync.pool().filter { it.id != s(m, "id") }); ok("Login removed.") }
            "/api/logins/test" -> {
                val l = sync.pool().firstOrNull { it.id == s(m, "id") } ?: return fail("No such login.")
                val info = if (DemoMode.isDemo(l.server)) DemoMode.account else
                    runCatching { XtreamClient(Credentials(l.server, l.username, l.password)).login() }.getOrElse { return fail("Test failed: ${it.message ?: "no answer"}") }
                ok("Works. ${info.status ?: "Active"}, ${info.activeConnections} of ${info.maxConnections} stream${if (info.maxConnections == 1) "" else "s"} in use.")
            }
            "/api/profiles/add" -> { val n = s(m, "name"); if (n.isEmpty()) return fail("Type a name."); profiles().add(n); ok("Added $n.") }
            "/api/profiles/rename" -> { profiles().rename(s(m, "id"), s(m, "name")); ok("Renamed.") }
            "/api/profiles/remove" -> {
                if (profiles().list().size <= 1) return fail("Keep at least one profile.")
                profiles().delete(s(m, "id")); ok("Profile removed (its lists go with it).")
            }
            "/api/profiles/pin" -> {
                val pin = s(m, "pin")
                if (pin.isNotEmpty() && !PinHash.isValidPin(pin)) return fail("A PIN is 4 digits.")
                profiles().setPin(s(m, "id"), if (pin.isEmpty()) "" else PinHash.hash(pin, s(m, "id"))); ok(if (pin.isEmpty()) "PIN removed." else "PIN set.")
            }
            "/api/opensubtitles" -> {
                val st = SubtitleSettings(ctx)
                s(m, "key").takeIf { it.isNotEmpty() }?.let { st.apiKey = it }
                s(m, "username").takeIf { it.isNotEmpty() }?.let { st.username = it }
                Json.s(m, "password")?.takeIf { it.isNotEmpty() }?.let { st.password = it }
                sync.savePool(sync.pool(), mapOf("key" to st.apiKey, "username" to st.username, "password" to st.password))
                ok("Saved.")
            }
            "/api/teams" -> { Teams.save(sync.store, (m["teams"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()); ok("Teams saved.") }
            "/api/device" -> { s(m, "name").takeIf { it.isNotEmpty() }?.let { sync.deviceName = it }; ok("Saved.") }
            "/api/hub" -> when (s(m, "action")) {
                "self" -> { sync.becomeHub(); ok("This device is the hub now. Pair other TVs with the code shown.") }
                "leave" -> { sync.leaveHub(); ok("Not syncing. Everything stays on this device.") }
                "pair" -> when (val r = sync.pair(s(m, "url"), s(m, "code"))) {
                    is SyncManager.PairResult.Done -> ok("Paired. Lists and history are syncing.")
                    is SyncManager.PairResult.Ask -> { pendingPairPlan = r; ok("Paired. One question about profiles below.") }
                    is SyncManager.PairResult.Failed -> fail(r.message)
                }
                "choose" -> {
                    val choices = (m["choices"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value.toString() }.orEmpty()
                    pendingPairPlan = null
                    when (val r = sync.finishJoin(null, choices)) { is SyncManager.PairResult.Ask -> { pendingPairPlan = r; ok("One more question.") }; else -> ok("Profiles merged.") }
                }
                "move" -> ok(sync.moveHubHere(s(m, "url"), s(m, "code")))
                else -> fail("Unknown action")
            }
            "/api/backup/export" -> {
                val withLogins = m["logins"] == true
                val pass = Json.s(m, "passphrase")
                if (withLogins && pass.isNullOrEmpty()) return fail("Pick a passphrase to include logins.")
                return Json.obj("ok" to true, "file" to sync.exportBackup(withLogins, pass))
            }
            "/api/backup/import" -> {
                val choices = (m["choices"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value.toString() }
                val plan = sync.importBackup(Json.s(m, "file") ?: return fail("Choose a backup file."), Json.s(m, "passphrase"), choices)
                if (plan != null) {
                    val names = ProfileMerge.profilesIn(sync.store.all()).associate { it.id to it.name }
                    return Json.obj("ok" to true, "ask" to mapOf("ambiguous" to plan.ambiguous.mapValues { (_, ids) -> ids.map { mapOf("id" to it, "name" to names[it]) } }),
                        "message" to "One question about profiles.")
                }
                ok("Backup merged in. Nothing was removed.")
            }
            else -> fail("Not found")
        }
        onChanged()
        return result
    }
}
