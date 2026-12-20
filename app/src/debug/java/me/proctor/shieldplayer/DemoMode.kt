package me.proctor.shieldplayer

import android.content.Context
import java.io.File
import java.io.Writer
import java.util.Locale
import kotlin.math.abs

/**
 * DEBUG BUILDS ONLY (src/debug). Release builds compile the stub in src/release.
 *
 * Server "demo": uses an optional local catalog sample (not in this repo) at <app files>/demo/real-fixture.json if present (copied there
 * by hand with adb run-as; it is never in the repo), else a small made-up set. Server "stress": synthetic
 * data at the real account's size (about 3,000 live / 8,000 movies / 2,500 series) built from the sample's names
 * and artwork. No stream is ever contacted: every demo channel and title plays a bundled colour-bar clip.
 */
object DemoMode {
    /** 1.40: once at app start: the test-TV season's-end flag (DemoFantasy.installForce reads fantasy_force each poll). */
    fun startHooks(ctx: Context) = DemoFantasy.installForce(ctx)

    const val SERVER = "demo"
    const val STRESS = "stress"
    /** Made-up data only, for public screenshots: never reads the local catalog sample, even if it's on the device. */
    const val PUBLIC = "demo-public"
    private const val BROKEN_ID = "demo-broken"

    /** The bare demo name: a login added through the hub (`catseye logins add`) arrives as "http://demo-public/" (M11). */
    fun bare(server: String): String = server.trim().lowercase(Locale.ROOT).removePrefix("http://").removePrefix("https://").trimEnd('/')
    fun isDemo(serverInput: String): Boolean = me.proctor.shieldplayer.preview.Preview.isPreview(serverInput) || bare(serverInput).let { it == SERVER || it == STRESS || it == PUBLIC || it == LargeDemo.SERVER }
    fun isPublic(server: String) = bare(server) == PUBLIC
    fun isStress(server: String) = bare(server) == STRESS

    fun credentials(server: String = SERVER, user: String = "demo") =
        if (me.proctor.shieldplayer.preview.Preview.isPreview(server)) me.proctor.shieldplayer.preview.Preview.credentials
        else Credentials(bare(server), user.trim().ifEmpty { "demo" }, "demo")

    /** Demo usernames that rehearse the sign-in failures: wrongpass, expired, offline. */
    fun rehearsedLoginError(user: String): Pair<ErrorKind, String?>? = when (user.trim().lowercase(Locale.ROOT)) {
        "wrongpass" -> ErrorKind.BAD_LOGIN to null
        "expired" -> ErrorKind.ACCOUNT_INACTIVE to "Expired"
        "offline" -> ErrorKind.UNREACHABLE to null
        else -> null
    }

    /** Test channels that rehearse playback failures, shown under "Demo Tests" in Live. */
    const val IN_USE_ID = "demo-in-use"
    const val OFFLINE_ID = "demo-offline"
    /** 1.18 Playback doctor: a channel that plays but "pauses" every 15 s, its stream arriving slower than it needs. */
    const val STALL_ID = "demo-stalls"

    /** (arriving, needed) bits per second to report for a simulated stalling channel, or null for any other. */
    fun simulatedStall(streamId: String): Pair<Long, Long>? = if (streamId == STALL_ID) 3_100_000L to 7_800_000L else null

    /**
     * Playback failure to simulate for a test channel, as (HTTP status, network failure, account check);
     * the player feeds it through the same Errors.forPlayback mapping as a real refusal.
     */
    fun simulatedPlaybackError(streamId: String): Triple<Int?, Boolean, AccountCheck?>? = when (streamId) {
        IN_USE_ID -> Triple(403, false, AccountCheck(true, true, 1, 1))
        OFFLINE_ID -> Triple(null, true, null)
        else -> null
    }

    private fun withTestChannels(d: LibraryData): LibraryData {
        val cat = Category("demo-tests", "DEMO TESTS")
        val ch = listOf(
            Channel(IN_USE_ID, "Test: stream in use", cat.id, 9001, null, null),
            Channel(OFFLINE_ID, "Test: service unreachable", cat.id, 9002, null, null),
            Channel(STALL_ID, "Test: keeps pausing", cat.id, 9003, null, null),
        )
        return d.copy(live = d.live + CategoryGroup(cat, ch))
    }

    /**
     * Loads like a real account would, with progress. Stress mode builds the provider's JSON replies at full size
     * and runs them through the real parsers, so the first-run time includes real parsing work (not the network).
     */
    fun loadWithProgress(ctx: Context, server: String, progress: (LoadProgress) -> Unit): LibraryData {
        if (me.proctor.shieldplayer.preview.Preview.isPreview(server)) return me.proctor.shieldplayer.preview.PreviewData.load(progress) // 1.37
        progress(LoadProgress("Signing in", 0.03f))
        if (!isPublic(server)) me.proctor.shieldplayer.ui.MultiviewHooks.acquireForTests = null // QA N8
        if (!isStress(server)) {
            val d = if (isPublic(server)) load(ctx, server) else withTestChannels(load(ctx, server))
            if (isPublic(server)) { DemoScores.install(); DemoFantasy.install(ctx) } // gc-fix: a made-up live game for the Game Companion, no network; 1.34: a made-up fantasy week
            // 1.36 emulator soak only: with the debug flag file (adb: run-as ... touch files/mv_demo_lease) and the
            // demo-public login, tile B gets a stand-in lease, since an emulator here has no paired hub. Debug builds
            // only (this file isn't in a release APK); real leases are 1.35's path and the office Shield pass.
            // QA N8: any other catalog clears it (and the player only uses it for a demo login anyway).
            me.proctor.shieldplayer.ui.MultiviewHooks.acquireForTests = if (isPublic(server) && java.io.File(ctx.filesDir, "mv_demo_lease").exists()) ({
                me.proctor.shieldplayer.sync.Multiview.Result.Ok(Credentials(PUBLIC, "demo", "demo"), "DEMO-B", "demo-b", "demo-b", "Demo B", 45_000, 15_000, 0)
            }) else null
            progress(LoadProgress("Saving for next time", 0.96f, countsLine(d.live.sumOf { it.channels.size }, d.movies.size, d.shows.size)))
            return d
        }
        val src = stress(fixtureFile(ctx).takeIf { it.exists() }?.let { runCatching { parseFixture(it.readText()) }.getOrNull() })
        progress(LoadProgress("Loading live channels", 0.08f))
        val liveJson = buildString {
            append('[')
            src.live.flatMap { it.channels }.forEachIndexed { i, c ->
                if (i > 0) append(',')
                append("{\"num\":${c.number},\"name\":${q(c.name)},\"stream_id\":${q(c.streamId)},\"stream_icon\":${q(c.logo ?: "")},\"epg_channel_id\":${q(c.epgId ?: "")},\"category_id\":${q(c.categoryId)},\"stream_type\":\"live\",\"tv_archive\":0}")
            }
            append(']')
        }
        val live = Xtream.group(src.live.map { it.category }, Xtream.parseStreams(liveJson))
        progress(LoadProgress("Loading movies", 0.35f, countsLine(live.sumOf { it.channels.size }, null, null)))
        val moviesJson = buildString {
            append('[')
            src.movies.forEachIndexed { i, m ->
                if (i > 0) append(',')
                append("{\"num\":$i,\"name\":${q(m.name)},\"stream_id\":${q(m.id)},\"stream_icon\":${q(m.poster ?: "")},\"rating\":\"${m.rating ?: ""}\",\"added\":\"${m.added}\",\"category_id\":${q(m.categoryId)},\"container_extension\":\"mkv\"}")
            }
            append(']')
        }
        val movies = Vod.parseMovies(moviesJson)
        progress(LoadProgress("Loading series", 0.70f, countsLine(live.sumOf { it.channels.size }, movies.size, null)))
        val showsJson = buildString {
            append('[')
            src.shows.forEachIndexed { i, s ->
                if (i > 0) append(',')
                append("{\"num\":$i,\"name\":${q(s.name)},\"series_id\":${q(s.id)},\"cover\":${q(s.cover ?: "")},\"plot\":${q(s.plot ?: "")},\"genre\":${q(s.genre ?: "")},\"rating\":\"${s.rating ?: ""}\",\"backdrop_path\":[${q(s.backdrop ?: "")}],\"category_id\":${q(s.categoryId)},\"last_modified\":\"${s.updated}\"}")
            }
            append(']')
        }
        val shows = Vod.parseShows(showsJson)
        progress(LoadProgress("Saving for next time", 0.96f, countsLine(live.sumOf { it.channels.size }, movies.size, shows.size)))
        return withTestChannels(LibraryData(live, src.movieCats, movies, src.showCats, shows))
    }

    private fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /** Mirrors the real account: one connection at a time, so no live previews. */
    val account = AccountInfo(maxConnections = 1, activeConnections = 0, status = "Active", timeZone = "America/New_York")

    fun fixtureFile(ctx: Context) = File(ctx.filesDir, "demo/real-fixture.json")

    // ---------------------------------------------------------------- catalog

    fun load(ctx: Context, server: String): LibraryData {
        if (me.proctor.shieldplayer.preview.Preview.isPreview(server)) return me.proctor.shieldplayer.preview.PreviewData.load { } // 1.37
        if (isPublic(server)) return PublicDemo.data(File(ctx.filesDir, "demo_new_section").exists()) // checked first: the sample file is never opened
        if (bare(server) == LargeDemo.SERVER) return LargeDemo.data() // generated names only; the sample file is never opened
        val sample = fixtureFile(ctx).takeIf { it.exists() }?.let { runCatching { parseFixture(it.readText()) }.getOrNull() }
        return when {
            isStress(server) -> stress(sample)
            sample != null -> sample
            else -> LibraryData(smallLive(), emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    private fun s(v: Any?): String? = when (v) {
        null -> null
        is String -> v
        is Long -> v.toString()
        is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        else -> v.toString()
    }

    private fun parseFixture(json: String): LibraryData {
        val root = MiniJson.parse(json) as Map<*, *>
        val liveNames = (root["live_categories"] as? List<*>).orEmpty().mapNotNull { s(it) }
        val liveSample = (root["live_sample"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        val liveCats = liveNames.mapIndexed { i, n -> Category("lc$i", n) }
        val catId = liveCats.associate { it.name to it.id }
        val channels = liveSample.mapIndexed { i, m ->
            val num = s(m["num"])?.toIntOrNull()
            Channel(
                streamId = "demo-${num ?: i}",
                name = s(m["name"])?.trim().orEmpty().ifEmpty { "Channel $i" },
                categoryId = catId[s(m["category"])] ?: Xtream.UNCATEGORIZED_ID,
                number = num,
                logo = s(m["stream_icon"])?.takeIf { it.startsWith("http") },
                epgId = s(m["epg_channel_id"])?.trim()?.ifEmpty { null },
                // The sample has no tv_archive field; give a share of channels a 1 day archive, like the real account.
                archiveDays = if (i % 4 == 0 || s(m["category"]) in setOf("NFL", "NHL", "SPORTS")) 1 else 0,
            )
        }
        val vodNames = (root["vod_categories"] as? List<*>).orEmpty().mapNotNull { s(it) }
        val vodCats = vodNames.mapIndexed { i, n -> Category("vc$i", n) }
        val vodId = vodCats.associate { it.name to it.id }
        val movies = (root["vod_sample"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapIndexed { i, m ->
            Movie(
                id = "m$i",
                name = s(m["name"]).orEmpty(),
                poster = s(m["poster"])?.takeIf { it.startsWith("http") },
                rating = s(m["rating"])?.toDoubleOrNull()?.takeIf { it > 0 },
                categoryId = vodId[s(m["category"])] ?: Xtream.UNCATEGORIZED_ID,
                added = s(m["added"])?.toLongOrNull() ?: 0L,
                ext = "mp4",
            )
        }
        val seriesSample = (root["series_sample"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        val showCatNames = seriesSample.mapNotNull { s(it["category"]) }.distinct()
        val showCats = showCatNames.mapIndexed { i, n -> Category("sc$i", n) }
        val showCatId = showCats.associate { it.name to it.id }
        val shows = seriesSample.mapIndexed { i, m ->
            Show(
                id = "s$i",
                name = s(m["name"]).orEmpty(),
                cover = s(m["cover"])?.takeIf { it.startsWith("http") },
                backdrop = s(m["backdrop"])?.takeIf { it.startsWith("http") },
                plot = s(m["plot"])?.trim()?.ifEmpty { null },
                genre = s(m["genre"])?.trim()?.ifEmpty { null },
                rating = s(m["rating"])?.toDoubleOrNull()?.takeIf { it > 0 },
                categoryId = showCatId[s(m["category"])] ?: Xtream.UNCATEGORIZED_ID,
                updated = 1_760_000_000L - i * 3600L,
            )
        }
        return LibraryData(Xtream.group(liveCats, channels), vodCats, movies, showCats, shows)
    }

    /** Full-size synthetic catalog. Names and artwork cycle through the real sample when there is one. */
    private fun stress(sample: LibraryData?): LibraryData {
        val sampleChannels = sample?.live?.flatMap { it.channels }.orEmpty()
        val bigCats = listOf(
            "LOCAL CHANNELS" to 500, "ENTERTAINMENT" to 450, "NEWS" to 400, "MOVIES 24/7" to 350, "INTERNATIONAL" to 300,
            "KIDS" to 150, "SPORTS" to 120, "MUSIC" to 100, "DOCUMENTARY" to 100,
        )
        val rest = listOf(
            "NFL", "NBA", "NHL", "MLB", "UFC", "PPV", "SOCCER", "TENNIS", "GOLF", "MOTORSPORT", "COLLEGE", "BOXING",
            "CYCLING", "RUGBY", "CRICKET", "OUTDOORS", "ESPORTS", "LIFESTYLE", "FOOD", "TRAVEL", "SCIENCE", "HISTORY",
            "COMEDY", "DRAMA", "CLASSICS", "WEATHER", "FAITH", "SHOPPING",
        )
        val sizes = bigCats + rest.mapIndexed { i, n -> n to (32 + if (i < 0) 1 else 0) }
        val liveCats = sizes.mapIndexed { i, (n, _) -> Category("lc$i", n) }
        var num = 1
        val channels = ArrayList<Channel>(3400)
        sizes.forEachIndexed { ci, (n, count) ->
            repeat(count) { k ->
                val base = sampleChannels.getOrNull((num * 7) % sampleChannels.size.coerceAtLeast(1))
                channels += Channel(
                    streamId = "st-$num",
                    name = if (base != null) "${base.name} ${k + 1}" else "$n Channel ${k + 1}",
                    categoryId = liveCats[ci].id,
                    number = num,
                    logo = if (num % 3 == 0) null else base?.logo,
                    epgId = if (num % 2 == 0) "stress.$num" else null,
                )
                num++
            }
        }
        while (channels.size < 3000) channels += Channel("st-$num", "Extra ${num++}", liveCats.last().id, num, null, null)

        val vodCats = (sample?.movieCats ?: emptyList()).ifEmpty { listOf("NEW RELEASES", "Action", "Comedy", "Drama").mapIndexed { i, n -> Category("vc$i", n) } }
        val baseMovies = sample?.movies.orEmpty()
        val movies = List(8000) { i ->
            val b = baseMovies.getOrNull(i % baseMovies.size.coerceAtLeast(1))
            Movie("sm$i", if (b != null) "${b.title} ${i / baseMovies.size.coerceAtLeast(1) + 1}" else "Movie $i",
                b?.poster, b?.rating, vodCats[i % vodCats.size].id, 1_700_000_000L + i * 600L, "mp4")
        }
        val showCats = (sample?.showCats ?: emptyList()).ifEmpty { listOf(Category("sc0", "TV SHOWS")) }
        val baseShows = sample?.shows.orEmpty()
        val shows = List(2500) { i ->
            val b = baseShows.getOrNull(i % baseShows.size.coerceAtLeast(1))
            Show("ss$i", if (b != null) "${b.title} ${i / baseShows.size.coerceAtLeast(1) + 1}" else "Show $i",
                b?.cover, b?.backdrop, b?.plot, b?.genre, b?.rating, showCats[i % showCats.size].id, 1_700_000_000L + i * 900L)
        }
        return LibraryData(Xtream.group(liveCats, channels), vodCats, movies, showCats, shows)
    }

    /** The small made-up set used when no sample file is present. */
    private fun smallLive(): List<CategoryGroup> {
        val cats = listOf(Category("1", "NHL"), Category("2", "NFL"), Category("3", "NEWS"))
        val ch = listOf(
            Channel("demo-1", "Demo Hockey One", "1", 1, "asset:///preview/logos/sports1.png", "demo.hockey1"),
            Channel("demo-2", "Demo Hockey Two", "1", 2, null, "demo.hockey2"),
            Channel("demo-3", "Demo Football", "2", 3, "asset:///preview/logos/golf.png", "demo.football"),
            Channel("demo-4", "Demo News 24", "3", 4, "asset:///preview/logos/news24.png", null),
            Channel(BROKEN_ID, "Demo Broken Channel", "3", 5, null, null),
        )
        return Xtream.group(cats, ch)
    }

    // ---------------------------------------------------------------- guide

    private val titlesBy = mapOf(
        "NHL" to listOf("NHL: Avalanche at Stars", "NHL Hockey", "NHL Tonight", "Pregame Live", "Postgame Live", "Classic Game", "Hockey Highlights"),
        "NFL" to listOf("NFL: Broncos vs Chiefs", "NFL Football", "Pregame Show", "Postgame Show", "Fantasy Hour", "Classic Game", "NFL Live"),
        "NBA" to listOf("NBA: Nuggets at Bucks", "NBA Basketball", "NBA Tonight", "Pregame Live", "Postgame Live", "Classic Game"),
        "MLB" to listOf("MLB Baseball", "Baseball Tonight", "Pregame Live", "Classic Game", "Highlights"),
        "PPV" to listOf("Fight Night Prelims", "Main Card", "Weigh-In Show", "Classic Fights", "Countdown"),
        "SPORTS" to listOf("Sports Center Live", "College Football", "Golf Coverage", "Tennis", "Racing", "Sports Talk"),
    )
    /** Programme art for the demo guide (made-up public-demo backdrops), on about a third of programmes. */
    private val ICONS = listOf("b_comet_season.jpg", "b_copperline.jpg", "b_ember_atlas.jpg", "b_lumen_drift.jpg", "b_paper_satellites.jpg", "b_the_quiet_orbit.jpg")
    private val generic = listOf("Morning News", "Talk Show", "Documentary", "Feature Film", "Evening News", "Late Show", "Weather", "Cooking", "Comedy Hour")

    private fun titles(categoryName: String): List<String> {
        val league = Catalog.leagueOf(categoryName)
        return titlesBy[league] ?: if (Catalog.isSports(categoryName)) titlesBy.getValue("SPORTS") else generic
    }

    private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun stamp(t: Long): String {
        val z = java.time.Instant.ofEpochSecond(t).atZone(java.time.ZoneOffset.UTC)
        return String.format(Locale.ROOT, "%04d%02d%02d%02d%02d00 +0000", z.year, z.monthValue, z.dayOfMonth, z.hour, z.minute)
    }

    /**
     * Writes a fake XMLTV document for the demo channels. Real guide data from this provider is sparse, so the
     * demo is too: about a third of the channels with an epg id get no programmes. Stress: 1,000 channels x 3 days.
     */
    fun writeXmltv(server: String, nowSec: Long, groups: List<CategoryGroup>, out: Writer): Boolean {
        if (isPublic(server) || me.proctor.shieldplayer.preview.Preview.isPreview(server)) return PublicDemo.writeXmltv(nowSec, groups, out)
        val stress = isStress(server)
        val start = (nowSec / 3600) * 3600 - 2 * 3600
        val end = start + if (stress) 3 * 86400 else 26 * 3600
        out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tv generator-info-name=\"shield-iptv demo\">\n")
        var written = 0
        for (g in groups) {
            for (c in g.channels) {
                val id = c.epgId ?: continue
                if (stress && written >= 1000) break
                if (!stress && abs(id.hashCode()) % 3 == 0) continue // sparse on purpose
                written++
                out.write("<channel id=\"${xml(id)}\"><display-name>${xml(c.name)}</display-name></channel>\n")
                val pool = titles(g.category.name)
                var t = start
                var k = abs(id.hashCode())
                while (t < end) {
                    val title = pool[Math.floorMod(k, pool.size)]
                    val minutes = when {
                        title.contains("Hockey") || title.contains("Football") || title.contains("Basketball") || title.contains("Baseball") || title.contains("Main Card") -> 180
                        else -> listOf(30, 30, 60, 60, 90, 120)[k % 6]
                    }
                    val stop = t + minutes * 60
                    out.write("<programme start=\"${stamp(t)}\" stop=\"${stamp(stop)}\" channel=\"${xml(id)}\">" +
                        "<title>${xml(title)}</title>" + (if (Math.floorMod(k, 3) == 0) "<icon src=\"asset:///preview/art/${ICONS[Math.floorMod(k, ICONS.size)]}\"/>" else "") + "<desc>${xml("Demo guide data: $title on ${c.name}. Real descriptions come from your provider's XMLTV.")}</desc></programme>\n")
                    t = stop
                    k = k * 31 + 7
                    if (k < 0) k = -k
                }
            }
        }
        out.write("</tv>\n")
        return true
    }

    /** Fake get_short_epg JSON (used for the guide fallback on channels without XMLTV data). */
    fun epgJson(streamId: String, nowSec: Long): String? = null

    // ---------------------------------------------------------------- VOD

    /** Debug: pretend this many new episodes came out in each show's last season (to show NEW badges). */
    @Volatile var extraEpisodes = 0

    fun seriesInfo(show: Show): SeriesInfo {
        val h = abs(show.id.hashCode())
        val seasons = (1..(1 + h % 4)).toList()
        val eps = seasons.associateWith { s ->
            (1..(6 + (h + s) % 5 + if (s == seasons.last()) extraEpisodes else 0)).map { e ->
                Episode("${show.id}-s$s-e$e", s, e, "Episode $e", "mp4", (40 + (h + e) % 16) * 60, null, null)
            }
        }
        return SeriesInfo(seasons, eps, show.plot, show.backdrop)
    }

    fun movieInfo(movie: Movie): MovieInfo? = PublicDemo.movieInfo(movie) // the sample has no plots; the detail page shows what it has

    /**
     * 1.10 previews: "In this episode" without a TMDB key. Made-up people with generic names (no photos), each
     * "in" a few titles picked from the demo library so the "in your library" panel has something to show.
     */
    fun demoCast(): List<Tmdb.Person> = (1..6).map { Tmdb.Person("Demo Actor $it", "Role $it", null, "demo$it") }

    fun demoCredits(personId: String, movies: List<Movie>, shows: List<Show>): List<CastMatch.Credit>? {
        if (!personId.startsWith("demo")) return null
        val n = personId.removePrefix("demo").toIntOrNull() ?: return null
        if (n % 3 == 0) return emptyList() // some people have nothing else in the library
        return movies.filterIndexed { i, _ -> i % 7 == n }.take(3).map { CastMatch.Credit(false, null, it.title, it.year) } +
            shows.filterIndexed { i, _ -> i % 5 == n }.take(2).map { CastMatch.Credit(true, null, it.title, it.year) }
    }

    /** Adds a few Continue Watching entries the first time so the preview isn't empty. */
    fun seedResume(store: ResumeStore, data: LibraryData) {
        if (store.all().isNotEmpty()) return
        val now = System.currentTimeMillis()
        val movies = data.movies.filter { it.poster != null }
        val picks = movies.take(2)
        picks.getOrNull(0)?.let { store.save(ResumePoint('m', it.id, null, 47 * 60_000L, 118 * 60_000L, now - 1000)) }
        picks.getOrNull(1)?.let { store.save(ResumePoint('m', it.id, null, 82 * 60_000L, 104 * 60_000L, now - 5000)) }
        data.shows.filter { it.cover != null }.take(2).forEachIndexed { i, sh ->
            val info = seriesInfo(sh)
            val ep = info.episodes[info.seasons.last()]!!.getOrNull(2) ?: return@forEachIndexed
            store.save(ResumePoint('e', ep.id, sh.id, 20 * 60_000L, 45 * 60_000L, now - 2000 - i, "S${ep.season}:E${ep.number}"))
        }
    }

    // ---------------------------------------------------------------- playback

    /** Local clip URI for a demo login, or null for a real login. */
    fun streamUri(ctx: Context, creds: Credentials, streamId: String): String? = when {
        !isDemo(creds.server) -> null
        streamId == BROKEN_ID -> "android.resource://${ctx.packageName}/raw/does_not_exist"
        else -> "android.resource://${ctx.packageName}/${R.raw.demo_ts}"
    }

    /** Movies and episodes play a 3 minute clip with English and Spanish audio and subtitle tracks. */
    fun vodUri(ctx: Context, creds: Credentials, itemId: String = ""): String? = when {
        !isDemo(creds.server) -> null
        // The public-domain title plays a copy of the clip with its subtitle tracks removed, so "missing" triggers.
        itemId == PublicDemo.PD_ID -> "android.resource://${ctx.packageName}/${R.raw.demo_vod_nosubs}"
        else -> "android.resource://${ctx.packageName}/${R.raw.demo_vod}"
    }

    /**
     * Debug only: when OpenSubtitles refuses a download because no user login is set (this API consumer has
     * anonymous downloads off), demo sign-ins get this made-up file instead, so the sideload, sync and style paths
     * can be exercised. The picker labels it as a demo file. Release builds never have it.
     */
    fun demoSubtitle(server: String): String? {
        if (!isDemo(server)) return null
        val lines = listOf(
            "[Made-up demo subtitles]", "The road's empty tonight.", "Keep your eyes on the trees.", "Did you hear that?",
            "It's only the wind.", "Then why are the birds quiet?", "Lock the door behind you.", "We wait for morning.",
            "Something's moving by the barn.", "Stay close to the light.", "Morning can't come soon enough.",
        )
        return buildString {
            var t = 2_000L
            var n = 1
            while (t < 178_000L) {
                val text = lines[(n - 1) % lines.size]
                fun ts(ms: Long) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
                append(n).append('\n').append(ts(t)).append(" --> ").append(ts(t + 3_500)).append('\n').append(text).append("\n\n")
                t += 6_000; n++
            }
        }
    }
    /**
     * Debug only, for previews: when files/seed_learning exists, write a made-up finished-watch history for this
     * profile (as if watched over the last few weeks) and a learning state whose signals started 9 days ago, so the
     * next app open can add one learned row. The file is deleted after use.
     */
    fun seedLearning(ctx: Context, store: me.proctor.shieldplayer.sync.RecordStore, profileId: String) {
        val f = File(ctx.filesDir, "seed_learning"); if (!f.exists()) return
        f.delete()
        val now = System.currentTimeMillis(); val day = HomeLearning.DAY
        val ls = HomeLearningStore(store, profileId)
        (1..4).forEach { e -> ls.recordFinished(HomeLearning.Finished('s', "pub-s0-s1-e$e", "Station Twelve Nights", "Drama", false, now - (20 - e) * day)) }
        ls.recordFinished(HomeLearning.Finished('s', "x-harbor-e1", "Harbor Lights", "Drama", false, now - 12 * day))
        ls.recordFinished(HomeLearning.Finished('s', "x-quiet-e1", "Quiet Rooms", "Drama, Mystery", false, now - 11 * day))
        ls.saveState(HomeLearning.State(candidates = mapOf("because" to now - 9 * day, "genre:drama:s" to now - 9 * day), lastChange = now - 8 * day))
    }
}
