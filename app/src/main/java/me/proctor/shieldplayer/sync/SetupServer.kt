package me.proctor.shieldplayer.sync

import android.content.Context
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.PhoneSignInServer
import me.proctor.shieldplayer.PinHash
import me.proctor.shieldplayer.Xtream
import me.proctor.shieldplayer.subs.SubtitleSettings
import java.security.SecureRandom
import java.util.Base64

/** Teams: stable keys ("nfl.den") plus display names. */
object Teams {
    /**
     * What every install followed until its household picked teams, up to 1.45 (nothing was saved until someone did, so
     * "never picked" shows as no record). A TV on a home hub before 1.46 keeps them; any other starts with none.
     */
    val BEFORE_146 = listOf("nfl.den", "nba.den", "nhl.col", "nfl.gb", "nba.mil", "mlb.mil", "ncaa.wis")

    /** The teams followed while nothing was ever saved (decided at the app's start). */
    @Volatile var starting: List<String> = emptyList()

    private const val NFL = "ari|Cardinals,atl|Falcons,bal|Ravens,buf|Bills,car|Panthers,chi|Bears,cin|Bengals,cle|Browns,dal|Cowboys,den|Broncos,det|Lions,gb|Packers,hou|Texans,ind|Colts,jax|Jaguars,kc|Chiefs,lv|Raiders,lac|Chargers,lar|Rams,mia|Dolphins,min|Vikings,ne|Patriots,no|Saints,nyg|Giants,nyj|Jets,phi|Eagles,pit|Steelers,sf|49ers,sea|Seahawks,tb|Buccaneers,ten|Titans,wsh|Commanders"
    private const val NBA = "atl|Hawks,bos|Celtics,bkn|Nets,cha|Hornets,chi|Bulls,cle|Cavaliers,dal|Mavericks,den|Nuggets,det|Pistons,gs|Warriors,hou|Rockets,ind|Pacers,lac|Clippers,lal|Lakers,mem|Grizzlies,mia|Heat,mil|Bucks,min|Timberwolves,no|Pelicans,ny|Knicks,okc|Thunder,orl|Magic,phi|76ers,phx|Suns,por|Trail Blazers,sac|Kings,sa|Spurs,tor|Raptors,utah|Jazz,wsh|Wizards"
    private const val NHL = "ana|Ducks,bos|Bruins,buf|Sabres,cgy|Flames,car|Hurricanes,chi|Blackhawks,col|Avalanche,cbj|Blue Jackets,dal|Stars,det|Red Wings,edm|Oilers,fla|Panthers,la|Kings,min|Wild,mtl|Canadiens,nsh|Predators,nj|Devils,nyi|Islanders,nyr|Rangers,ott|Senators,phi|Flyers,pit|Penguins,sj|Sharks,sea|Kraken,stl|Blues,tb|Lightning,tor|Maple Leafs,utah|Utah,van|Canucks,vgk|Golden Knights,wsh|Capitals,wpg|Jets"
    private const val MLB = "ari|Diamondbacks,atl|Braves,bal|Orioles,bos|Red Sox,chc|Cubs,cws|White Sox,cin|Reds,cle|Guardians,col|Rockies,det|Tigers,hou|Astros,kc|Royals,laa|Angels,lad|Dodgers,mia|Marlins,mil|Brewers,min|Twins,nym|Mets,nyy|Yankees,oak|Athletics,phi|Phillies,pit|Pirates,sd|Padres,sf|Giants,sea|Mariners,stl|Cardinals,tb|Rays,tex|Rangers,tor|Blue Jays,wsh|Nationals"
    private const val NCAA = "wis|Wisconsin Badgers,mich|Michigan Wolverines,osu|Ohio State Buckeyes,colo|Colorado Buffaloes,ala|Alabama Crimson Tide,uga|Georgia Bulldogs,tex|Texas Longhorns,nd|Notre Dame Fighting Irish"

    val ALL: Map<String, String> = listOf("nfl" to NFL, "nba" to NBA, "nhl" to NHL, "mlb" to MLB, "ncaa" to NCAA).flatMap { (lg, s) ->
        s.split(',').map { e -> "$lg.${e.substringBefore('|')}" to "${e.substringAfter('|')} (${lg.uppercase()})" }
    }.toMap()

    /**
     * 1.46: right after a sync that worked, on a TV that still follows [BEFORE_146] for its household: saves that list for the
     * house, so a TV new to it starts with the same teams and adding one doesn't make a list of one. Only when neither this TV
     * nor the hub has a record, not even an empty or deleted one. It's dated long ago, so a list anyone picks, or picked a
     * moment before on another TV, always wins. True when it's settled: a record was there already.
     */
    fun adopt(store: RecordStore): Boolean {
        if (store.get(KEY) != null) return true
        store.put(KEY, Json.obj("teams" to BEFORE_146), LONG_AGO)
        return false
    }
    private const val KEY = "cfg/teams"
    /** On purpose, and the only such time in the app: [me.proctor.shieldplayer.cloud.TrustedClock] knows it isn't a wrong clock. */
    internal const val LONG_AGO = 1_000_000_000_000L // 2001

    /** What the record holds, as written (keys, or legacy display names). Null when nothing was ever saved. */
    fun stored(store: RecordStore): List<String>? = (store.value("cfg/teams")?.get("teams") as? List<*>)?.mapNotNull { it as? String }

    /**
     * 1.18: the household's teams as keys. A record written with display names ("Broncos", "Brewers (MLB)",
     * "Wisconsin Badgers") is read as the keys those names mean (`keyFor`), so Home, Sports Now and the Game
     * Companion still see them; names that can't be told apart ("Giants") are skipped here and kept in the record.
     */
    fun selected(store: RecordStore): List<String> = stored(store)?.mapNotNull { keyFor(it) }?.distinct() ?: starting

    /**
     * Saves [keys] (names are mapped first). 1.18 (the wiped household teams, 2026-11-30): a legacy entry that can't be
     * mapped is kept as it was rather than dropped, and the old entries are migrated to keys first, so a save can never
     * turn a non-empty selection into an empty one just because the old record used names.
     */
    fun save(store: RecordStore, keys: List<String>) {
        val clean = keys.mapNotNull { keyFor(it) }.distinct()
        val unknown = stored(store).orEmpty().filter { keyFor(it) == null }
        store.put("cfg/teams", Json.obj("teams" to (clean + unknown).distinct()))
    }

    /** Stored entries no team can be read from (shown on the setup page, the TV and `teams list`, so they can be dropped). */
    fun unreadable(store: RecordStore): List<String> = stored(store).orEmpty().filter { keyFor(it) == null }

    /** Drops the unreadable entries, keeping every team (review 1.18-b LOW C). Returns how many went. */
    fun dropUnreadable(store: RecordStore): Int {
        val gone = unreadable(store)
        if (gone.isEmpty()) return 0
        store.put("cfg/teams", Json.obj("teams" to selected(store)))
        return gone.size
    }

    /** Why the setup page refuses a teams list (an entry that is no single team), or null when every entry maps to a key. */
    fun refusal(asked: List<String>): String? {
        val unknown = asked.filter { keyFor(it) == null }
        return if (unknown.isEmpty()) null else "Not a team (use keys like nfl.den): " + unknown.take(5).joinToString(", ") { it.take(40) }
    }

    /** Display name without the league ("Broncos (NFL)" is "Broncos"), lower case. */
    private fun bare(v: String) = v.substringBeforeLast(" (").trim().lowercase()

    /**
     * The key an entry stands for: a key itself; a full display name ("Broncos (NFL)"); a name ("Broncos",
     * "Wisconsin Badgers"); or the name's last word ("Badgers"). A name shared by teams in two leagues ("Giants",
     * "Kings") counts only with its league ("Giants (MLB)"). Null when it stands for no team, or not one only.
     */
    fun keyFor(entry: String): String? {
        val e = entry.trim()
        if (e in ALL) return e
        if (e.isEmpty() || e.length > 60) return null
        ALL.entries.firstOrNull { it.value.equals(e, true) }?.let { return it.key }
        val lg = Regex("\\(([A-Za-z]+)\\)\\s*$").find(e)?.groupValues?.get(1)?.lowercase()
        val name = if (lg != null) e.substringBeforeLast(" (").trim().lowercase() else e.lowercase()
        val pool = ALL.entries.filter { lg == null || it.key.startsWith("$lg.") }
        pool.filter { bare(it.value) == name }.takeIf { it.size == 1 }?.let { return it.single().key }
        pool.filter { bare(it.value).substringAfterLast(' ') == name }.takeIf { it.size == 1 }?.let { return it.single().key }
        return null
    }
}

/**
 * The setup page the TV offers at http://<tv address>:<port>/setup/<token>: a laptop-first page for logins,
 * profiles, OpenSubtitles, teams, the hub and backups. Same design as phone sign-in: LAN address only, a random
 * 128-bit token, home-network sources only, gone when the TV closes it or after 30 minutes. Never logs.
 */
class SetupServer(private val ctx: Context, private val categories: () -> List<String> = { emptyList() }, private val onChanged: () -> Unit) {
    private val sync = SyncManager.get(ctx)
    val token: String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
    private val started = System.currentTimeMillis()
    private var http: MiniHttp? = null
    var url: String? = null; private set
    /** What the TV shows: a short address (catseye.local:port), the plain IP fallback, and a QR that includes the code. */
    var shortUrl: String? = null; private set
    var ipUrl: String? = null; private set
    val auth = SetupAuth()
    private var mdns: MiniMdns? = null
    private var mlock: android.net.wifi.WifiManager.MulticastLock? = null
    var onLocked: () -> Unit = {}
    fun qrUrl() = ipUrl?.let { "$it/?code=${auth.currentCode()}" }
    private var pendingPairPlan: SyncManager.PairResult.Ask? = null

    fun start(): Boolean {
        val addr = PhoneSignInServer.lanAddress() ?: return false
        val s = MiniHttp(cap = { _, path, h -> setupCap(path, auth.sessionValid(h["cookie"])) },
            formPaths = setOf("/login")) { r -> handle(r) }
        if (!s.start(addr, listOf(8770, 8771, 8772, 0))) return false
        http = s
        url = "http://${addr.hostAddress}:${s.port}/setup/$token"
        ipUrl = "http://${addr.hostAddress}:${s.port}"
        val others = (sync.pairedDevices().size - 1).coerceAtLeast(0) + sync.discovered.value.size
        val host = MiniMdns.hostFor(sync.deviceName, sync.mode == SyncManager.Mode.SELF, others)
        (addr as? java.net.Inet4Address)?.let { a ->
            runCatching { (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)?.createMulticastLock("catseye-setup")?.apply { setReferenceCounted(false); acquire() } }.getOrNull()?.let { mlock = it }
            mdns = MiniMdns(host, a).takeIf { it.start() }
        }
        shortUrl = "$host:${s.port}"
        return true
    }

    companion object {
        const val PREAUTH_CAP = 16 * 1024
        const val NOBODY = "Nobody is picked on the TV. Close this there, pick who's watching, and open setup again."
        /** 4 MB for a signed-in import; everything before sign-in is small (N-H2). */
        fun setupCap(path: String, signedIn: Boolean) = when {
            !signedIn -> PREAUTH_CAP
            path.endsWith("/api/backup/import") || path.endsWith("/api/custom") -> 4 * 1024 * 1024
            else -> 64 * 1024
        }
    }

    fun stop() { http?.stop(); http = null; mdns?.stop(); mdns = null; runCatching { mlock?.release() }; mlock = null }

    private fun nonce() = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })

    /** No inline script or style runs unless it carries this response's nonce; nothing else can load. */
    private fun csp(nonce: String, form: Boolean = false) =
        "default-src 'none'; style-src 'nonce-$nonce'; script-src 'nonce-$nonce'; connect-src 'self'; img-src data: blob:; " +
            "form-action ${if (form) "'self'" else "'none'"}; base-uri 'none'; frame-ancestors 'none'"

    private fun page(): MiniHttp.Resp {
        val n = nonce()
        return MiniHttp.Resp.html(200, ctx.assets.open("setup.html").use { it.readBytes().toString(Charsets.UTF_8) }.replace("__NONCE__", n), csp(n))
    }

    private fun codePage(message: String? = null, status: Int = 200): MiniHttp.Resp {
        val n = nonce()
        return MiniHttp.Resp.html(status, """<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Cats Eye setup</title>
<style nonce="$n">body{font-family:-apple-system,system-ui,Segoe UI,Roboto,sans-serif;background:#0f1424;color:#eef2ff;display:flex;min-height:100vh;align-items:center;justify-content:center;margin:0}
main{background:#182036;border-radius:18px;padding:36px 40px;max-width:420px;width:calc(100% - 32px);box-sizing:border-box}h1{margin:0 0 8px;font-size:26px}
p{color:#aab4d4;line-height:1.5}input{font-size:34px;letter-spacing:6px;text-align:center;width:100%;box-sizing:border-box;padding:12px;border-radius:12px;border:2px solid #3a4670;background:#0f1424;color:#fff}
button{margin-top:16px;width:100%;font-size:18px;padding:14px;border:0;border-radius:12px;background:#8fb4ff;color:#0f1424;font-weight:700}.err{color:#ffb27a}.small{font-size:13px}</style></head>
<body><main><h1>Cats Eye setup</h1><p>Type the 8-digit code shown on the TV.</p>${message?.let { "<p class=\"err\">${esc(it)}</p>" } ?: ""}
<form method="post" action="/login"><input name="code" inputmode="numeric" autocomplete="one-time-code" maxlength="9" placeholder="0000 0000" autofocus aria-label="Code"><button type="submit">Continue</button></form>
<p class="small">Home network only. The code works once and changes every 5 minutes.</p></main></body></html>""", csp(n, form = true))
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun loginResult(r: SetupAuth.Result): MiniHttp.Resp = when (r) {
        is SetupAuth.Result.Ok -> MiniHttp.Resp(303, "text/plain", ByteArray(0), listOf("Location" to "/", "Set-Cookie" to auth.setCookie(r.session)))
        SetupAuth.Result.Wrong -> codePage("That code didn't match. Check the TV and try again.", 401)
        SetupAuth.Result.Expired -> codePage("That code expired. The TV shows a new one now.", 401)
        SetupAuth.Result.Locked -> { onLocked(); codePage("Too many wrong codes, so setup closed. Open it again on the TV.", 403) }
    }

    private fun handle(r: MiniHttp.Req): MiniHttp.Resp {
        if (!HubNet.allowed(r.source)) return MiniHttp.Resp.json(403, "{\"error\":\"not_allowed\"}")
        if (System.currentTimeMillis() - started > 30 * 60_000) return MiniHttp.Resp.html(410, "<h1>This setup link expired. Open it again on the TV.</h1>", csp(nonce()))
        val path = r.path.substringBefore('?')
        // Short address: code first, then a 30-minute session cookie.
        if (!path.startsWith("/setup/")) {
            if (auth.locked) return codePage("Setup closed after too many wrong codes. Open it again on the TV.", 403)
            val signedIn = auth.sessionValid(r.headers["cookie"])
            if (path == "/" && r.method == "GET") {
                r.path.substringAfter("?code=", "").takeIf { r.path.contains("?code=") }?.let { return loginResult(auth.tryCode(it.substringBefore('&'))) }
                return if (signedIn) page() else codePage()
            }
            if (path == "/login" && r.method == "POST") return loginResult(auth.tryCode(java.net.URLDecoder.decode(r.body.substringAfter("code=", "").substringBefore('&'), "UTF-8")))
            if (!signedIn) return MiniHttp.Resp.json(401, "{\"error\":\"sign_in\"}")
            val m = Json.parseObj(r.body) ?: emptyMap<String, Any>()
            val out = runCatching { api(r.method, path, m) }.getOrElse { me.proctor.shieldplayer.ErrorLog.add("setup", it.javaClass.simpleName); fail("Something went wrong. Try again.") }
            return MiniHttp.Resp.json(200, out)
        }
        val prefix = "/setup/$token"
        val candidate = path.removePrefix("/setup/").substringBefore('/')
        if (!path.startsWith("/setup/") || !java.security.MessageDigest.isEqual(candidate.toByteArray(), token.toByteArray()))
            return MiniHttp.Resp.json(404, "{\"error\":\"not_found\"}")
        val sub = path.removePrefix(prefix)
        if (r.method == "GET" && (sub == "" || sub == "/")) return page()
        val m = Json.parseObj(r.body) ?: emptyMap<String, Any>()
        val out = runCatching { api(r.method, sub, m) }.getOrElse { me.proctor.shieldplayer.ErrorLog.add("setup", it.javaClass.simpleName); fail("Something went wrong. Try again.") }
        return MiniHttp.Resp.json(200, out)
    }

    private fun profiles() = Profiles(sync.store)
    private fun validId(v: Any?) = (v as? String)?.matches(Regex("[A-Za-z0-9_-]{1,64}")) == true
    /** A profile id from the page: well formed and one that exists. */
    private fun profileId(m: Map<*, *>, k: String = "id"): String? = id(m, k)?.takeIf { pid -> profiles().list().any { it.id == pid } }

    private fun state(): String {
        val st = SubtitleSettings(ctx)
        return Json.obj(
            "device" to sync.deviceName,
            // Labels and hosts only: never a full provider address, a username or a password.
            "logins" to sync.loginLabels().map { mapOf("id" to it.id, "label" to it.label, "host" to it.host) },
            "profiles" to profiles().list().mapIndexed { i, p -> mapOf("id" to p.id, "name" to p.name, "pin" to p.pin.isNotEmpty(),
                "color" to "#%06X".format(p.colorOr(i) and 0xFFFFFF), "avatar" to p.avatar) },
            "avatars" to me.proctor.shieldplayer.ui.Avatars.ALL.map { mapOf("id" to it.id, "label" to it.label, "group" to it.group) },
            "opensubtitles" to mapOf("key" to st.hasKey, "username" to st.username),
            "teams" to Teams.selected(sync.store), "allTeams" to Teams.ALL, "unreadableTeams" to Teams.unreadable(sync.store),
            "hub" to mapOf("mode" to sync.mode.name, "name" to sync.hubName, "url" to sync.hubUrl, "status" to sync.status.value.text,
                "code" to sync.pairingCode(), "selfUrl" to sync.selfUrl(), "devices" to sync.pairedDevices(), "fingerprint" to sync.hubFingerprint,
                "holdsLogins" to (sync.mode != SyncManager.Mode.CLIENT), "canShare" to (sync.mode != SyncManager.Mode.NONE && sync.localPool().isNotEmpty()),
                "found" to sync.discovered.value.map { mapOf("name" to it.name, "url" to it.url) }, "note" to SyncManager.NOTE),
            "lineup" to lineupState(),
            "tmdb" to me.proctor.shieldplayer.Tmdb.hasKey(ctx), "tmdbFromHub" to sync.tmdbFromHub,
            "custom" to customNow(),
            "ask" to (pendingPairPlan ?: sync.pendingAsk)?.let { a -> mapOf("ambiguous" to a.plan.ambiguous.mapValues { (_, ids) -> ids.map { mapOf("id" to it, "name" to a.names[it]) } },
                "names" to a.names) },
        )
    }

    /** 1.48: what this profile uses now, as a setup file: Export current gave a bare one when none was ever loaded. */
    private fun customNow(): String {
        val p = "p/${sync.currentProfile}"
        val c = sync.store.get("$p/home/config")?.value?.let { me.proctor.shieldplayer.CustomSetup.parse(it).config }
            ?: me.proctor.shieldplayer.CustomSetup.Config(null, emptyList(), emptyList(), emptyList(), null, null, null)
        val pins = sync.currentProfile?.let { me.proctor.shieldplayer.HomeLearningStore(sync.store, it).pins().keys }.orEmpty()
        val plan = me.proctor.shieldplayer.HomePlan
        return me.proctor.shieldplayer.CustomSetup.export(c.copy(layout = me.proctor.shieldplayer.LayoutStyle.parse(Json.s(sync.store.value("$p/cfg/layout"), "layout")),
            rows = c.rows.ifEmpty { plan.settingsRows(plan.fullOrder(null), pins) }))
    }

    /** Lineup trimming for one profile (default: the one watching on this TV). */
    private fun lineupKey(pid: String?) = "p/${pid ?: sync.currentProfile}/lineup/rules"
    private fun lineupState(pid: String? = null): Map<String, Any?> {
        val p = "p/${pid ?: sync.currentProfile}/lineup"
        val rules = me.proctor.shieldplayer.Lineup.parse(sync.store.get("$p/rules")?.value, sync.store.get("$p/hide")?.value, sync.store.get("$p/show")?.value)
        val cats = categories()
        return mapOf("profile" to (pid ?: sync.currentProfile), "only" to rules.keepOnly, "langs" to rules.hiddenLanguages.toList(),
            // 1.48: "hidden" is only what's hidden by name, the part this page edits and sends back. What a language rule hides is
            // "foreign": sent back as names, it stayed hidden for good after English only was turned off.
            "categories" to cats.map { mapOf("name" to it, "hidden" to rules.hidesByName(it), "foreign" to rules.languageHidesName(it), "lang" to me.proctor.shieldplayer.Lineup.language(it)) })
    }

    private fun ok(msg: String? = null) = Json.obj("ok" to true, "message" to msg, "state" to Json.Raw(state()))
    private fun fail(msg: String) = Json.obj("ok" to false, "message" to msg)
    private fun s(m: Map<*, *>, k: String) = Json.s(m, k)?.trim().orEmpty()
    /** Ids from the page are checked here, not trusted: letters, digits, dash and underscore only. */
    private fun id(m: Map<*, *>, k: String = "id"): String? = s(m, k).takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) }

    /** 1.48: who's watching on this TV, when that's somebody (they may just have been removed on this very page). */
    private fun watching(): String? = sync.currentProfile?.takeIf { pid -> profiles().list().any { it.id == pid } }

    @androidx.annotation.VisibleForTesting
    internal fun api(method: String, sub: String, m: Map<*, *>): String {
        if (method == "GET" && sub == "/api/state") return Json.obj("ok" to true, "state" to Json.Raw(state()))
        if (method != "POST") return fail("Not found")
        val result = when (sub) {
            "/api/logins/add" -> {
                val server = s(m, "server"); val user = s(m, "username"); val pass = Json.s(m, "password").orEmpty()
                if (server.isEmpty() || user.isEmpty()) return fail("Server and username are needed.")
                if (server.length > 300 || user.length > 200 || pass.length > 300) return fail("That's too long.")
                val norm = if (DemoMode.isDemo(server)) server.lowercase() else runCatching { Xtream.normalizeServer(server) }.getOrElse { return fail("That server address doesn't look right.") }
                val newId = ByteArray(6).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
                val label = HubCore.clean(s(m, "label")).ifEmpty { "Login ${sync.poolSize() + 1}" }
                if (!sync.addLogin(PoolLogin(newId, label, norm, user, pass))) return fail("The hub didn't take it. Try again.")
                ok("Login added.")
            }
            "/api/logins/remove" -> { val lid = id(m) ?: return fail("No such login."); if (!sync.removeLogin(lid)) return fail("The hub didn't take it. Try again."); ok("Login removed.") }
            "/api/logins/test" -> ok(sync.testLogin(id(m) ?: return fail("No such login.")))
            "/api/profiles/add" -> { val n = HubCore.clean(s(m, "name"), 24); if (n.isEmpty()) return fail("Type a name."); profiles().add(n); ok("Added $n.") }
            "/api/profiles/rename" -> { val pid = profileId(m) ?: return fail("No such profile."); val n = HubCore.clean(s(m, "name"), 24).ifEmpty { return fail("Type a name.") }; profiles().rename(pid, n); ok("Renamed.") }
            "/api/profiles/remove" -> {
                val pid = profileId(m) ?: return fail("No such profile.")
                if (profiles().list().size <= 1) return fail("Keep at least one profile.")
                val here = pid == sync.currentProfile
                profiles().delete(pid); ok("Profile removed (its lists go with it)." + if (here) " The TV asks who's watching once setup is closed there." else "")
            }
            "/api/profiles/pin" -> {
                val pid = profileId(m) ?: return fail("No such profile.")
                val pin = s(m, "pin")
                if (pin.isNotEmpty() && !PinHash.isValidPin(pin)) return fail("A PIN is 4 digits.")
                profiles().setPin(pid, if (pin.isEmpty()) "" else PinHash.hash(pin, pid)); ok(if (pin.isEmpty()) "PIN removed." else "PIN set.")
            }
            "/api/opensubtitles" -> {
                val st = SubtitleSettings(ctx)
                s(m, "key").takeIf { it.isNotEmpty() }?.let { if (it.length > 80 || !it.matches(Regex("[A-Za-z0-9]+"))) return fail("That doesn't look like an OpenSubtitles key."); st.apiKey = it }
                s(m, "username").takeIf { it.isNotEmpty() }?.let { st.username = HubCore.clean(it, 80) }
                Json.s(m, "password")?.takeIf { it.isNotEmpty() && it.length <= 200 }?.let { st.password = it }
                sync.setOpenSubtitles(mapOf("key" to st.apiKey, "username" to st.username, "password" to st.password))
                ok("Saved.")
            }
            "/api/tmdb" -> {
                val k = s(m, "key")
                if (sync.tmdbFromHub) return fail("Your home hub keeps this key for every TV, so it can't be changed here.")
                if (k.isEmpty()) { me.proctor.shieldplayer.Tmdb.setKey(ctx, null); return ok("TMDB key removed.") }
                if (!me.proctor.shieldplayer.Tmdb.validKeyShape(k)) return fail("That doesn't look like a TMDB key. Use the API key (32 letters and numbers) or the API read access token.")
                me.proctor.shieldplayer.Tmdb.setKey(ctx, k); ok("TMDB key saved. Artwork fills in as you open titles.")
            }
            "/api/profiles/look" -> {
                val id = profileId(m) ?: return fail("No such profile.")
                Json.s(m, "color")?.let { c -> Regex("#?([0-9a-fA-F]{6})").matchEntire(c.trim())?.groupValues?.get(1)?.toLong(16)?.let { profiles().setColor(id, it or 0xFF000000) } }
                if (m.containsKey("avatar")) profiles().setAvatar(id, Json.s(m, "avatar")?.takeIf { a -> me.proctor.shieldplayer.ui.Avatars.def(a) != null })
                ok("Saved.")
            }
            "/api/teams" -> {
                // 1.18: names are mapped to keys; anything that isn't one team is refused, never saved (or dropped).
                val problem = Teams.refusal((m["teams"] as? List<*>)?.mapNotNull { it as? String }.orEmpty().take(40))
                if (problem != null) return fail(problem)
                // Review 1.18-b MED B: an empty list empties the household's teams, so only with an explicit clear.
                if ((m["teams"] as? List<*>).isNullOrEmpty() && m["clear"] != true) return fail("That would remove every team. Send clear to do that on purpose.")
                Teams.save(sync.store, (m["teams"] as? List<*>)?.mapNotNull { it as? String }.orEmpty().take(40)); ok("Teams saved.")
            }
            "/api/teams/drop-unreadable" -> { val n = Teams.dropUnreadable(sync.store); ok(if (n == 0) "Nothing to drop." else "Dropped $n entr${if (n == 1) "y" else "ies"} that named no team.") }
            "/api/lineup" -> {
                val pid = if (m.containsKey("profile")) profileId(m, "profile") ?: return fail("No such profile.") else watching() ?: return fail(NOBODY)
                val cats = (m["hidden"] as? List<*>)?.mapNotNull { (it as? String)?.let(me.proctor.shieldplayer.Lineup::key) }?.toSet().orEmpty()
                // 1.14: hidden sections and prefixes live in their own record (lineup/hide); this page only writes the rules record.
                val before = me.proctor.shieldplayer.Lineup.parse(sync.store.get(lineupKey(pid))?.value)
                val langs = if (m.containsKey("langs")) (m["langs"] as? List<*>)?.mapNotNull { it as? String }?.toSet().orEmpty() else before.hiddenLanguages // the page doesn't send them
                var r = before.copy(hiddenCategories = cats, hiddenLanguages = langs, keepOnly = Json.s(m, "only")?.ifBlank { null })
                if (m["preset"] == "loops") r = me.proctor.shieldplayer.Lineup.hideLoops(r, categories())
                sync.store.put(lineupKey(pid), r.toJson())
                ok("Lineup saved.")
            }
            "/api/custom" -> {
                // The custom setup file: validate, then save for this profile. Friendly errors come back as a list.
                val text = Json.s(m, "text").orEmpty()
                if (watching() == null) return fail(NOBODY)
                if (text.isBlank()) { sync.store.delete("p/${sync.currentProfile}/home/config"); onChanged(); return ok("Custom setup removed: the standard rows, color and keys again. Categories it hid stay hidden (Lineup, above).") }
                val r = me.proctor.shieldplayer.CustomSetup.parse(text)
                val c = r.config ?: return Json.obj("ok" to false, "message" to r.errors.first(), "errors" to r.errors)
                // Anything wrong (other than an unknown, ignored setting) means nothing is applied.
                val blocking = me.proctor.shieldplayer.CustomSetup.blocking(r.errors)
                if (blocking.isNotEmpty()) return Json.obj("ok" to false, "message" to "Not applied: fix ${blocking.size} problem${if (blocking.size == 1) "" else "s"} below.", "errors" to r.errors)
                sync.store.put("p/${sync.currentProfile}/home/config", me.proctor.shieldplayer.CustomSetup.export(c))
                c.layout?.let { sync.store.put("p/${sync.currentProfile}/cfg/layout", Json.obj("layout" to it.name)) }
                if (c.hiddenCategories.isNotEmpty()) {
                    val k = "p/${sync.currentProfile}/lineup/rules"
                    val rules = me.proctor.shieldplayer.Lineup.parse(sync.store.get(k)?.value)
                    sync.store.put(k, rules.copy(hiddenCategories = rules.hiddenCategories + c.hiddenCategories.map(me.proctor.shieldplayer.Lineup::key)).toJson())
                }
                onChanged()
                return Json.obj("ok" to true, "message" to if (r.errors.isEmpty()) "Custom setup applied." else "Applied, with ${r.errors.size} note(s).",
                    "errors" to r.errors, "state" to Json.Raw(state()))
            }
            "/api/device" -> {
                // 1.48: the home hub hears it too. One that can't take names yet (an old one, or a TV's own hub): it's kept here, and said.
                val n = HubCore.clean(s(m, "name")).trim().take(40).ifEmpty { return fail("Type a name.") }
                when (val code = sync.renameSelfCode(n)) {
                    null -> ok("Saved.")
                    "not_found" -> { sync.deviceName = n; ok("Saved on this TV only. " + LeasePolicy.RENAME_UNSUPPORTED) }
                    else -> return fail(LeasePolicy.renameMessage(code))
                }
            }
            "/api/hub" -> when (s(m, "action")) {
                "self" -> { sync.becomeHub(); ok("This device is the hub now. Pair other TVs with the code shown.") }
                "leave" -> { sync.leaveHub(); ok("Not syncing. Everything stays on this device.") }
                "pair" -> when (val r = sync.pair(s(m, "url").take(80), s(m, "code").take(12))) {
                    is SyncManager.PairResult.Done -> ok(if (r.canShare) "Paired. Lists and history are syncing. This TV's own logins stay here unless you share them below." else "Paired. Lists and history are syncing.")
                    is SyncManager.PairResult.Ask -> { pendingPairPlan = r; ok("Paired. One question about profiles below.") }
                    is SyncManager.PairResult.OtherHome -> ok(me.proctor.shieldplayer.cloud.CloudCopy.HOME_ON_TV)
                    is SyncManager.PairResult.Failed -> fail(r.message)
                }
                "choose" -> {
                    val choices = (m["choices"] as? Map<*, *>)?.entries?.filter { validId(it.key) && (validId(it.value) || it.value == "new") }
                        ?.associate { it.key.toString() to it.value.toString() }.orEmpty()
                    pendingPairPlan = null
                    when (val r = sync.finishJoin(null, choices)) { is SyncManager.PairResult.Ask -> { pendingPairPlan = r; ok("One more question.") }; is SyncManager.PairResult.OtherHome -> ok(me.proctor.shieldplayer.cloud.CloudCopy.HOME_ON_TV); else -> ok("Profiles merged.") }
                }
                "move" -> ok(sync.moveHubHere(s(m, "url").take(80), s(m, "code").take(12)))
                "share" -> { val n = sync.shareLocalLogins(); ok(if (n == 0) "Nothing shared." else "Shared $n login${if (n == 1) "" else "s"} with the hub.") }
                else -> fail("Unknown action")
            }
            "/api/backup/export" -> {
                val withLogins = m["logins"] == true
                val pass = Json.s(m, "passphrase")
                if (withLogins && pass.isNullOrEmpty()) return fail("Pick a passphrase to include logins.")
                // 1.48: a TV that uses another hub has no logins to put in; it used to leave them out without a word.
                val n = if (withLogins) sync.loginsToBackUp() ?: return fail("Your home hub keeps the logins, so a backup made on this TV can't include them.") else 0
                return Json.obj("ok" to true, "file" to sync.exportBackup(withLogins, pass), "logins" to n)
            }
            "/api/backup/import" -> {
                val choices = (m["choices"] as? Map<*, *>)?.entries?.filter { validId(it.key) && (validId(it.value) || it.value == "new") }
                    ?.associate { it.key.toString() to it.value.toString() }
                val file = Json.s(m, "file") ?: return fail("Choose a backup file.")
                val plan = try { sync.importBackup(file, Json.s(m, "passphrase"), choices) }
                    catch (e: Backup.WrongPassphrase) { return fail("That passphrase doesn't open this backup's logins. Nothing was merged. Try it again, or leave it empty to bring in everything but the logins.") }
                    catch (e: Backup.NotABackup) { return fail("That file isn't a Cats Eye backup.") }
                if (plan != null) {
                    val names = ProfileMerge.profilesIn(sync.store.all()).associate { it.id to it.name }
                    return Json.obj("ok" to true, "ask" to mapOf("ambiguous" to plan.ambiguous.mapValues { (_, ids) -> ids.map { mapOf("id" to it, "name" to names[it]) } }),
                        "message" to "One question about profiles.")
                }
                val left = Json.s(m, "passphrase").isNullOrEmpty() && (Json.parseObj(file)?.get("logins") as? Map<*, *>) != null
                ok("Backup merged in. Nothing was removed." + if (left) " Its logins were left out: they need the passphrase." else "")
            }
            else -> fail("Not found")
        }
        onChanged()
        return result
    }
}
