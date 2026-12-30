package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.LibraryStore
import me.proctor.shieldplayer.Movie
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.ResumeStore
import me.proctor.shieldplayer.Show
import java.security.SecureRandom

/** A person using the app. [pin] is a salted hash or empty. */
data class Profile(val id: String, val name: String, val pin: String, val order: Long, val color: Long? = null, val avatar: String? = null,
    /** 1.51: when somebody last set or took off the PIN ([Pins]); null when that was on an older version. */
    val pinAt: Long? = null) {
    /** The profile's color (picked on the setup page), else one from the palette by position. */
    fun colorOr(index: Int): Long = color ?: PALETTE[index.coerceAtLeast(0) % PALETTE.size]
    companion object { val PALETTE = listOf(0xFF4F7DF3, 0xFFE0703A, 0xFF3AAE7A, 0xFFB25FD6, 0xFFD8B13A, 0xFF3AA7C9, 0xFFE0457B, 0xFF7A8794) }
}

/** Profiles live in the synced records ("profile/<id>"), so every device sees the same people. */
class Profiles(private val store: RecordStore) {
    fun list(): List<Profile> = store.live("profile/").mapNotNull { r ->
        val m = Json.parseObj(r.value) ?: return@mapNotNull null
        Profile(r.key.removePrefix("profile/"), Json.s(m, "name") ?: "Profile", Json.s(m, "pin").orEmpty(), Json.l(m, "order") ?: r.ts, Json.l(m, "color"), Json.s(m, "avatar"), Json.l(m, Pins.AT))
    }.sortedBy { it.order }

    fun add(name: String, id: String = newId()): Profile {
        val p = Profile(id, name.trim().ifEmpty { "Profile" }.take(24), "", store.now())
        save(p); return p
    }

    /** 1.51: what's there already isn't written again. It would be the later record, and say "no PIN" on a TV that only hadn't heard of it. */
    fun save(p: Profile) {
        if (list().any { it == p }) return
        store.put("profile/${p.id}", Json.obj(listOf("name" to p.name, "pin" to p.pin, "order" to p.order, "color" to p.color, "avatar" to p.avatar) + listOfNotNull(p.pinAt?.let { Pins.AT to it })))
    }
    /** Only the avatar's id is stored and synced; the pictures are built into the app. */
    fun setAvatar(id: String, avatar: String?) { list().firstOrNull { it.id == id }?.let { save(it.copy(avatar = avatar)) } }
    fun setColor(id: String, color: Long?) { list().firstOrNull { it.id == id }?.let { save(it.copy(color = color)) } }
    fun rename(id: String, name: String) { list().firstOrNull { it.id == id }?.let { save(it.copy(name = name.trim().take(NAME_MAX))) } }
    /** Later than anything this TV knows about the person, whatever its own clock says ([Pins]). */
    fun setPin(id: String, hash: String) = synchronized(store) {
        list().firstOrNull { it.id == id }?.let { save(it.copy(pin = hash, pinAt = maxOf(store.now(), (it.pinAt ?: 0) + 1, (store.get("profile/$id")?.ts ?: 0) + 1))) }; Unit
    }

    /** Deleting a profile is explicit: its records become tombstones so every device drops them. */
    fun delete(id: String) {
        store.delete("profile/$id")
        store.live("p/$id/").forEach { store.delete(it.key) }
    }

    companion object {
        /** The longest name, on the TV and on the setup page. */
        const val NAME_MAX = 24
        fun newId() = ByteArray(6).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }
}

/**
 * 1.51: a PIN goes only when somebody takes it off. A person's name, color, picture and PIN are one record, the later one
 * wins, so a TV that didn't know the PIN yet took it off by changing the color. Now the record also says when the PIN itself
 * was last set or taken off ([AT]), and a TV that still knows a PIN puts it back when what replaced it knew less.
 *
 * A PIN from before 1.51 has no [AT], and is as it was then: the later record wins. It's protected once it has been set again. Guessing
 * instead brought back PINs that had been taken off: a hub hands on only the last record, so a TV that slept sees "no PIN" and a new color in one step,
 * the same as an edit by a TV that never knew.
 *
 * Versions 1.46 to 1.50 don't read [AT], and drop it with any edit. A TV that has it writes it back. When one of them lost the PIN too: a record that differs in nothing
 * but the PIN is somebody taking it off (that's all its PIN pad writes); one that differs in something else as well just didn't know.
 */
object Pins {
    const val AT = "pinAt"
    private val REST = listOf("name", "order", "color", "avatar")

    /** The value [now] should have instead, now that it replaced (or beat) [was]; null: it's right as it is. */
    fun kept(was: Record, now: Record): String? {
        val a = Json.parseObj(was.value) ?: return null; val b = Json.parseObj(now.value) ?: return null
        val had = Json.s(a, "pin").orEmpty(); val has = Json.s(b, "pin").orEmpty()
        // "set" stands for a PIN this TV doesn't know (Google Drive): it says nothing about what the PIN should be.
        if (had == me.proctor.shieldplayer.cloud.CloudFiles.PIN_SET || has == me.proctor.shieldplayer.cloud.CloudFiles.PIN_SET) return null
        val at = Json.l(a, AT) ?: return null; val at2 = Json.l(b, AT)
        // The same moment with another PIN: a tool from before 1.51 changed the PIN and left the rest of the record as it found it.
        if (at2 != null) return if (at2 >= at) null else with(b, had, at)
        if (had == has) return with(b, had, at)
        // An older app's. Somebody made one, changed it, or took it off there: that has no time yet, so it's given one, or the next TV to wake wouldn't know.
        if (had.isEmpty() || has.isNotEmpty() || REST.all { a[it] == b[it] }) return with(b, has, maxOf(at + 1, now.ts))
        return with(b, had, at)
    }
    private fun with(b: Map<*, *>, pin: String, at: Long) = Json.obj(REST.take(1).map { it to b[it] } + ("pin" to pin) + REST.drop(1).map { it to number(b[it]) } + (AT to at))
    private fun number(v: Any?) = if (v is Number) v.toLong() else v
}

/** The current catalog, for matching neutral ids back to this provider's items. */
class CatalogView(val channels: List<Channel>, val movies: List<Movie>, val shows: List<Show>) {
    val ch = ChannelIndex(channels, { it.name }, { it.epgId })
    val mv = TitleIndex(movies, 'm', { it.tmdb }, { null }, { it.title }, { it.year })
    val sh = TitleIndex(shows, 's', { it.tmdb }, { null }, { it.title }, { it.year })
    val movieById = movies.associateBy { it.id }
    val showById = shows.associateBy { it.id }
    val channelById = channels.associateBy { it.streamId }
}

/**
 * One profile's lists, history and resume points, stored as provider-neutral records. Three lists: Favorite
 * Channels, My Movies, My Shows. [provider] tells episode ids from this provider apart from another's.
 */
/** An episode code as [NewEpisodes.code] writes it: "s01e02". */
private val EPISODE_CODE = Regex("s(\\d{1,4})e(\\d{1,5})")

class ProfileLibrary(private val store: RecordStore, val profileId: String, private val cat: CatalogView, private val provider: String) {
    private fun pfx(kind: String) = "p/$profileId/$kind/"

    /** An item saved here that this provider doesn't have. */
    data class Missing(val key: String, val title: String)

    // ---------------------------------------------------------------- channels
    fun channelKey(c: Channel) = NeutralId.live(c.name, c.epgId)
    private fun channelValue(c: Channel) = Json.obj("name" to c.name, "epg" to c.epgId)
    private fun matchChannel(m: Map<*, *>?) = cat.ch.find(Json.s(m, "name"), Json.s(m, "epg"))

    fun isFavorite(c: Channel) = store.get(pfx("fav") + channelKey(c))?.deleted == false

    fun toggleFavorite(c: Channel): Boolean {
        val k = pfx("fav") + channelKey(c)
        val now = !isFavorite(c)
        store.put(k, if (now) channelValue(c) else null)
        return now
    }

    /**
     * In the profile's chosen order (1.40.1: Move left, right or to front on Home), then any not placed yet in the order
     * they were added. The order is one synced record of channel keys, so every TV in the household shows the same.
     */
    fun favorites(): List<Channel> {
        val pos = favoriteOrder().withIndex().associate { it.value to it.index }
        return store.live(pfx("fav")).sortedWith(compareBy({ pos[it.key.removePrefix(pfx("fav"))] ?: Int.MAX_VALUE }, { it.ts }))
            .mapNotNull { matchChannel(Json.parseObj(it.value)) }.distinctBy { it.streamId }
    }

    private val favOrderKey get() = pfx("favorder") + "list"
    /** The saved order of favorite channel keys (may name some this provider doesn't have, or that were removed). */
    fun favoriteOrder(): List<String> = (store.value(favOrderKey)?.get("keys") as? List<*>)?.mapNotNull { it as? String }.orEmpty()

    /** Every favorite's stored key in the order shown, with the channel it stands for here (null: not on this service). */
    private fun storedFavorites(): List<Pair<String, Channel?>> {
        val pos = favoriteOrder().withIndex().associate { it.value to it.index }
        return store.live(pfx("fav")).map { it.key.removePrefix(pfx("fav")) to it }.sortedWith(compareBy({ pos[it.first] ?: Int.MAX_VALUE }, { it.second.ts }))
            .map { (k, r) -> k to matchChannel(Json.parseObj(r.value)) }
    }

    /**
     * 1.40.1: saves [ordered] as the favorites' order. Keys saved from another provider that aren't in [ordered] keep
     * their relative place after them, so one TV's lineup never drops another's. 1.45: by the key each favorite is stored
     * under, which isn't today's when the guide id has changed since (those lost their place).
     */
    fun setFavoriteOrder(ordered: List<Channel>) {
        val stored = storedFavorites().filter { it.second != null }.groupBy({ it.second!!.streamId }, { it.first })
        val keys = ordered.flatMap { stored[it.streamId] ?: listOf(channelKey(it)) }.distinct()
        val rest = favoriteOrder().filter { it !in keys && store.get(pfx("fav") + it)?.deleted == false }
        store.put(favOrderKey, Json.obj("keys" to keys + rest))
    }

    /** What [addFavorites] did: the new [keys], and channels left out because another favorite is stored under the same key. */
    class Added(val keys: List<String>, val clash: List<Channel>)

    /**
     * 1.45 (Bring your favorites): adds [channels] after the favorites already here, in the order given. A channel that's a
     * favorite already is left as it is. Each is its own record plus the one order record, exactly as adding and moving
     * them by hand writes it, so it syncs the same way and a TV still on 1.44 reads it. Two stations with one cleaned
     * name and no guide id share a key, so only one can be stored: the other is returned in [Added.clash], never swapped in.
     */
    fun addFavorites(channels: List<Channel>): Added {
        val before = storedFavorites()
        val have = before.mapNotNullTo(HashSet()) { it.second?.streamId }
        val taken = before.mapTo(HashSet()) { it.first }
        val new = ArrayList<String>(); val clash = ArrayList<Channel>()
        for (c in channels.distinctBy { it.streamId }) {
            if (c.streamId in have) continue
            val k = channelKey(c)
            // One guide id is one channel: listed twice, it's a favorite already.
            if (!taken.add(k)) { if (NeutralId.epg(c.epgId) == null) clash += c; continue }
            store.put(pfx("fav") + k, channelValue(c)); new += k
        }
        if (new.isNotEmpty()) store.put(favOrderKey, Json.obj("keys" to before.map { it.first } + new))
        return Added(new, clash)
    }

    /** Takes back [keys] from [addFavorites]. Anything changed since, here or on another TV, stays. */
    fun removeFavorites(keys: List<String>) {
        keys.forEach { store.delete(pfx("fav") + it) }
        val left = favoriteOrder().filter { it !in keys }
        if (left.isEmpty()) store.delete(favOrderKey) else store.put(favOrderKey, Json.obj("keys" to left))
    }

    fun favoritesMissing(): List<Missing> = store.live(pfx("fav")).filter { matchChannel(Json.parseObj(it.value)) == null }
        .map { Missing(it.key, Json.s(Json.parseObj(it.value), "name") ?: "Channel") }

    fun addRecent(c: Channel, at: Long = store.now()) {
        store.put(pfx("recent") + channelKey(c), channelValue(c), at)
        // Keep the history short: the oldest entries beyond 30 become tombstones.
        store.live(pfx("recent")).sortedByDescending { it.ts }.drop(30).forEach { store.delete(it.key) }
    }

    fun recents(): List<Channel> = store.live(pfx("recent")).sortedByDescending { it.ts }
        .mapNotNull { matchChannel(Json.parseObj(it.value)) }.distinctBy { it.streamId }.take(LibraryStore.MAX_RECENTS)

    // ---------------------------------------------------------------- titles
    fun movieKey(m: Movie) = NeutralId.title('m', m.tmdb, null, m.title, m.year)
    fun showKey(s: Show) = NeutralId.title('s', s.tmdb, null, s.title, s.year)
    private fun titleValue(title: String, year: Int?, tmdb: String?) = Json.obj("title" to title, "year" to year, "tmdb" to tmdb)
    private fun matchMovie(m: Map<*, *>?) = cat.mv.find(Json.s(m, "tmdb"), Json.s(m, "imdb"), Json.s(m, "title"), Json.l(m, "year")?.toInt())
    private fun matchShow(m: Map<*, *>?) = cat.sh.find(Json.s(m, "tmdb"), Json.s(m, "imdb"), Json.s(m, "title"), Json.l(m, "year")?.toInt())

    fun inMovies(m: Movie) = store.get(pfx("movies") + movieKey(m))?.deleted == false
    fun inShows(s: Show) = store.get(pfx("shows") + showKey(s))?.deleted == false

    fun toggleMovie(m: Movie): Boolean {
        val now = !inMovies(m)
        store.put(pfx("movies") + movieKey(m), if (now) titleValue(m.title, m.year, m.tmdb) else null)
        return now
    }

    fun toggleShow(s: Show): Boolean {
        val now = !inShows(s)
        store.put(pfx("shows") + showKey(s), if (now) titleValue(s.title, s.year, s.tmdb) else null)
        if (now) follow(s)
        return now
    }

    /**
     * Followed from now on: every episode there is today counts as seen. 1.46: also for a show watched a little before it was
     * added (one episode seen used to make the other 116 "new"). When the episodes aren't known yet, what was seen is
     * dropped, so the first check takes them all as the start ([saveLatest]).
     */
    private fun follow(s: Show) {
        val latest = latestCodes(s)
        if (latest != null) markSeen(s, latest) else if (seen(s) != null) store.delete(pfx("seen") + showKey(s))
    }

    /**
     * 1.46 (Bring your favorites): adds movies and shows to My Movies and My Shows in the order given, the first one first,
     * each its own record as adding by hand writes it. What's in the list already is left as it is. Returns the keys written.
     */
    fun addTitles(items: List<Any>, now: Long = store.now()): List<String> {
        val out = ArrayList<String>()
        // The lists show the newest first, so each is a moment older than the one before it.
        items.forEachIndexed { i, x ->
            when (x) {
                is Movie -> if (!inMovies(x)) (pfx("movies") + movieKey(x)).let { store.put(it, titleValue(x.title, x.year, x.tmdb), now - i); out += it }
                is Show -> if (!inShows(x)) (pfx("shows") + showKey(x)).let { store.put(it, titleValue(x.title, x.year, x.tmdb), now - i); out += it; follow(x) }
            }
        }
        return out
    }

    /** Takes back what [addTitles] wrote. */
    fun removeTitles(keys: List<String>) = keys.forEach { store.delete(it) }

    /** Newest first. */
    fun movies(): List<Movie> = store.live(pfx("movies")).sortedByDescending { it.ts }.mapNotNull { matchMovie(Json.parseObj(it.value)) }.distinctBy { it.id }
    fun shows(): List<Show> = store.live(pfx("shows")).sortedByDescending { it.ts }.mapNotNull { matchShow(Json.parseObj(it.value)) }.distinctBy { it.id }
    fun moviesMissing() = store.live(pfx("movies")).filter { matchMovie(Json.parseObj(it.value)) == null }.map { Missing(it.key, label(Json.parseObj(it.value))) }
    fun showsMissing() = store.live(pfx("shows")).filter { matchShow(Json.parseObj(it.value)) == null }.map { Missing(it.key, label(Json.parseObj(it.value))) }
    private fun label(m: Map<*, *>?) = (Json.s(m, "title") ?: "Title") + (Json.l(m, "year")?.let { " ($it)" } ?: "")

    // ---------------------------------------------------------------- new episodes
    /** Shared for the household: the episodes a show has (codes), last check and change times. */
    fun latestKey(s: Show) = "cfg/eps/${showKey(s)}"
    fun latestCodes(s: Show): List<String>? = Json.codes(store.get(latestKey(s))?.value)
    fun latestChanged(s: Show): Long = Json.l(store.value(latestKey(s)), "changed") ?: 0
    fun seen(s: Show): Set<String>? = Json.codes(store.get(pfx("seen") + showKey(s))?.value)?.toSet()
    fun newCodes(s: Show): List<String> = NewEpisodes.newCodes(latestCodes(s) ?: return emptyList(), seen(s))

    /** Records a fresh episode list (keeps the old "changed" time unless episodes were added). */
    fun saveLatest(s: Show, codes: List<String>, modified: Long, now: Long = System.currentTimeMillis()) {
        val old = latestCodes(s)
        val changed = if (old == null || codes.any { it !in old }) now else latestChanged(s)
        store.put(latestKey(s), Json.obj("codes" to codes, "modified" to modified, "checked" to now, "changed" to changed))
        // Following without a baseline: everything current counts as seen.
        if (inShows(s) && seen(s) == null) markSeen(s, codes)
    }

    // 1.51: read and written with nothing in between: a list that arrives in that moment would be taken back episode by episode.
    fun markSeen(s: Show, codes: Collection<String>) = synchronized(store) {
        val cur = seen(s).orEmpty()
        if (!cur.containsAll(codes)) store.put(pfx("seen") + showKey(s), Json.obj("codes" to (cur + codes).sorted()))
    }

    fun checkedAt(s: Show): Long? = Json.l(store.value(latestKey(s)), "checked")

    // ---------------------------------------------------------------- watched (checkmarks), synced per profile
    fun watchedCodes(s: Show): Set<String> = Json.codes(store.get(pfx("watched") + showKey(s))?.value)?.toSet().orEmpty()

    /**
     * Mark episodes watched or unwatched. Watched also clears them from "new", and (1.18, review C3) drops their resume
     * points, so a progress bar or a stale "Resume" never outlives a checkmark, whichever screen marked it.
     */
    fun setWatched(s: Show, codes: Collection<String>, watched: Boolean) = synchronized(store) {
        val cur = watchedCodes(s)
        val next = if (watched) cur + codes else cur - codes.toSet()
        if (next != cur) store.put(pfx("watched") + showKey(s), Json.obj("codes" to next.sorted()))
        if (watched) { markSeen(s, codes); clearEpisodeResume(s, codes) }
    }

    /** Deletes the resume point of each episode code ("s01e02") of [s]; codes that aren't episode codes are skipped. */
    private fun clearEpisodeResume(s: Show, codes: Collection<String>) {
        val sk = showKey(s)
        for (c in codes) {
            val m = EPISODE_CODE.matchEntire(c) ?: continue
            store.delete(pfx("resume") + NeutralId.episode(sk, m.groupValues[1].toInt(), m.groupValues[2].toInt()))
        }
    }

    /** 1.17: the show's episode codes as last seen on its page, so rows can tell a fully watched show (per profile). */
    fun episodeList(s: Show): List<String>? = Json.codes(store.get(pfx("eplist") + showKey(s))?.value)
    fun saveEpisodeList(s: Show, codes: List<String>) { if (codes.isNotEmpty() && episodeList(s) != codes) store.put(pfx("eplist") + showKey(s), Json.obj("codes" to codes)) }
    /**
     * Every known episode watched: the page's list, else the household's latest list. 1.45: for a show in My List the
     * latest check counts too, so the check mark goes when a new episode drops, not when the page is next opened.
     * Specials added later never take it away, the same as [NewEpisodes].
     */
    fun showFullyWatched(s: Show): Boolean {
        val latest = latestCodes(s)
        val page = episodeList(s)
        val dropped = if (page != null && latest != null && inShows(s)) latest.filter { (NewEpisodes.parse(it)?.first ?: 0) > 0 } else emptyList()
        val all = (page ?: latest ?: return false) + dropped
        return all.isNotEmpty() && watchedCodes(s).containsAll(all)
    }

    fun watchedMovieIds(): Set<String> = store.live(pfx("done")).mapNotNull { r -> Json.parseObj(r.value)?.let { m -> cat.mv.find(null, null, Json.s(m, "title"), Json.l(m, "year")?.toInt()) }?.id }.toSet()
    fun movieWatched(m: Movie) = store.get(pfx("done") + movieKey(m))?.deleted == false
    fun setMovieWatched(m: Movie, watched: Boolean) {
        val k = pfx("done") + movieKey(m)
        if (watched) store.put(k, Json.obj("title" to m.title, "year" to m.year, "tmdb" to m.tmdb)) else store.delete(k)
        if (watched) store.delete(pfx("resume") + movieKey(m)) // C3: a watched movie has no progress bar
    }

    /** Lineup trimming rules for this profile (hidden categories and languages). */
    fun lineup(): String? = store.get(pfx("lineup") + "rules")?.value
    fun setLineup(json: String) = store.put(pfx("lineup") + "rules", json)
    /** 1.14 hide rules (sections, prefixes): their own record, which TVs on 1.13 or older never write. */
    fun lineupHide(): String? = store.get(pfx("lineup") + "hide")?.value
    fun setLineupHide(json: String) = store.put(pfx("lineup") + "hide", json)
    /** 1.48: the sections shown by hand under a language rule. */
    fun lineupShow(): String? = store.get(pfx("lineup") + "show")?.value
    fun setLineupShow(json: String) = store.put(pfx("lineup") + "show", json)

    // ---------------------------------------------------------------- resume
    private fun resumeKey(p: ResumePoint): String? = when (p.kind) {
        'm' -> cat.movieById[p.id]?.let { movieKey(it) }
        'e' -> {
            val show = cat.showById[p.seriesId ?: return null] ?: return null
            val (s, e) = NeutralId.seasonEpisode(p.label) ?: return null
            NeutralId.episode(showKey(show), s, e)
        }
        else -> null
    }

    /** Under 30 s or past 95% clears the entry (a tombstone), as before. */
    fun saveResume(p: ResumePoint) {
        val k = pfx("resume") + (resumeKey(p) ?: return)
        val finished = p.durationMs > 0 && p.progress >= ResumeStore.DONE
        // Living room review #8 (1.17): after E2, Next to E3 left "Resume S1:E2" everywhere, because E3's first
        // seconds were under the 30 s floor. The episode played most recently wins, even early on: under 30 s it's
        // kept when the show already has a resume point, so it is the newest one.
        val newerEpisode = p.kind == 'e' && !finished && p.seriesId != null && all().any { it.kind == 'e' && it.seriesId == p.seriesId && it.id != p.id }
        // 1.25.2: the next episode after a finished one keeps the show on Continue Watching (it's never "not started"),
        // and it stays when that episode is opened and left within 30 s.
        if (!finished && p.positionMs < ResumeStore.MIN_MS && !p.isUpNext && all().any { it.isUpNext && it.id == p.id && it.seriesId == p.seriesId }) return
        val keep = (p.isUpNext || p.positionMs >= ResumeStore.MIN_MS || newerEpisode) && !finished
        // Finished (past 95%): it gets its checkmark.
        if (p.durationMs > 0 && p.progress >= ResumeStore.DONE) when (p.kind) {
            'm' -> cat.movieById[p.id]?.let { setMovieWatched(it, true) }
            'e' -> p.seriesId?.let { cat.showById[it] }?.let { sh -> NeutralId.seasonEpisode(p.label)?.let { (se, ep) -> setWatched(sh, listOf(NewEpisodes.code(se, ep)), true) } }
        }
        if (!keep) { store.delete(k); return }
        // Played again: a "removed from Continue Watching" marker for this title clears (owner, 1.17).
        cwTitleKey(p)?.let { tk -> if (store.get(pfx("cwhide") + tk)?.deleted == false) store.delete(pfx("cwhide") + tk) }
        val title = when (p.kind) { 'm' -> cat.movieById[p.id]; else -> null }
        val show = p.seriesId?.let { cat.showById[it] }
        store.put(k, Json.obj(
            "kind" to p.kind.toString(), "pos" to p.positionMs, "dur" to p.durationMs, "label" to p.label,
            "lid" to p.id, "prov" to provider,
            "title" to (title?.title ?: show?.title), "year" to (title?.year ?: show?.year), "tmdb" to (title?.tmdb ?: show?.tmdb),
        ), p.updatedAt)
    }

    fun removeResume(kind: Char, id: String) { all().firstOrNull { it.kind == kind && it.id == id }?.let { p -> resumeKey(p)?.let { store.delete(pfx("resume") + it) } } }

    /** Newest first. Episodes from another provider keep their show but not the episode id (opening goes to the show). */
    fun all(): List<ResumePoint> = store.live(pfx("resume")).sortedByDescending { it.ts }.mapNotNull { r ->
        val m = Json.parseObj(r.value) ?: return@mapNotNull null
        val pos = Json.l(m, "pos") ?: return@mapNotNull null
        val dur = Json.l(m, "dur") ?: 0
        when (Json.s(m, "kind")) {
            "m" -> matchMovie(m)?.let { ResumePoint('m', it.id, null, pos, dur, r.ts, Json.s(m, "label")) }
            "e" -> matchShow(m)?.let { s -> ResumePoint('e', if (Json.s(m, "prov") == provider) Json.s(m, "lid").orEmpty() else "", s.id, pos, dur, r.ts, Json.s(m, "label")) }
            else -> null
        }
    }

    fun resumeFor(kind: Char, id: String) = all().firstOrNull { it.kind == kind && it.id == id }

    fun continueWatching(): List<ResumePoint> {
        val seen = HashSet<String>()
        val hidden = store.live(pfx("cwhide")).associate { it.key.removePrefix(pfx("cwhide")) to it.ts }
        return all().filter { p -> p.kind == 'm' || seen.add(p.seriesId ?: p.id) }
            .filter { p -> val at = cwTitleKey(p)?.let { hidden[it] }; at == null || p.updatedAt > at }
    }

    /** The title a resume point belongs to: the movie, or the whole show for an episode (provider neutral). */
    private fun cwTitleKey(p: ResumePoint): String? = when (p.kind) {
        'm' -> cat.movieById[p.id]?.let { movieKey(it) }
        'e' -> p.seriesId?.let { cat.showById[it] }?.let { showKey(it) }
        else -> null
    }

    /**
     * Hold OK > Remove from Continue Watching (owner, 1.17): a per-profile, synced marker for the movie or the WHOLE
     * show, so an older episode's resume point can't bring the show back. Resume points stay (playing resumes);
     * playing the title again clears the marker ([saveResume]), and a point newer than the marker shows anyway.
     */
    fun dismissContinue(p: ResumePoint, now: Long = store.now()) {
        val tk = cwTitleKey(p) ?: return
        store.put(pfx("cwhide") + tk, Json.obj("kind" to p.kind.toString()), maxOf(now, p.updatedAt))
    }

    /**
     * One-time move of the old per-login data (favorites, My List, recents, resume) into this profile. Old
     * timestamps are kept where they exist, and list order is preserved.
     */
    fun migrateFrom(old: LibraryStore, oldResume: ResumeStore, baseTime: Long = store.now() - 86_400_000L): Int {
        var n = 0
        old.favorites().forEachIndexed { i, id -> cat.channelById[id]?.let { c -> store.put(pfx("fav") + channelKey(c), channelValue(c), baseTime + i); n++ } }
        val my = old.myList()
        my.reversed().forEachIndexed { i, k ->
            val at = baseTime + 1000 + i
            when {
                k.startsWith("m:") -> cat.movieById[k.drop(2)]?.let { m -> store.put(pfx("movies") + movieKey(m), titleValue(m.title, m.year, m.tmdb), at); n++ }
                k.startsWith("s:") -> cat.showById[k.drop(2)]?.let { s -> store.put(pfx("shows") + showKey(s), titleValue(s.title, s.year, s.tmdb), at); n++ }
            }
        }
        old.recents().reversed().forEachIndexed { i, id -> cat.channelById[id]?.let { c -> addRecent(c, baseTime + 2000 + i); n++ } }
        oldResume.all().forEach { p -> if (resumeKey(p) != null) { saveResume(p); n++ } }
        return n
    }
}

/** Light mode: simpler motion, smaller images, fewer preloaded rows. */
object Perf {
    enum class Mode { FULL, LIGHT }

    /**
     * Light when the system says it's a low-RAM device, when total RAM is under 1.6 GB (Fire TV Stick Lite and
     * 4K have 1 to 1.5 GB), or when the per-app memory class is 128 MB or less. A media performance class of 12+
     * (API 31+) always counts as full. The Shield (3 GB) comes out full.
     */
    /** This device: the override from Settings, or detection. */
    fun detected(ctx: android.content.Context): Mode {
        val am = ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val pc = if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.VERSION.MEDIA_PERFORMANCE_CLASS else 0
        return detect(am.isLowRamDevice, mi.totalMem, am.memoryClass, pc)
    }

    fun isLight(ctx: android.content.Context) = when (me.proctor.shieldplayer.Prefs.performance(ctx)) {
        "light" -> true; "full" -> false; else -> detected(ctx) == Mode.LIGHT
    }

    /** "Performance: Light (automatic)" for About. */
    fun label(ctx: android.content.Context): String {
        val choice = me.proctor.shieldplayer.Prefs.performance(ctx)
        val light = isLight(ctx)
        return "Performance: ${if (light) "Light" else "Full"} (${if (choice == "auto") "automatic" else "set in Settings"})"
    }

    fun detect(lowRamDevice: Boolean, totalMemBytes: Long, memoryClassMb: Int, mediaPerformanceClass: Int): Mode = when {
        mediaPerformanceClass >= 31 -> Mode.FULL
        lowRamDevice -> Mode.LIGHT
        totalMemBytes in 1 until 1_600L * 1024 * 1024 -> Mode.LIGHT
        memoryClassMb in 1..128 -> Mode.LIGHT
        else -> Mode.FULL
    }
}
