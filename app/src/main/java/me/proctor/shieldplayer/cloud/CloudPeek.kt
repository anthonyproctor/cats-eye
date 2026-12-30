package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.ProfileMerge
import me.proctor.shieldplayer.sync.Record

/** Somebody in the household's copy. [pin]: they have one, somewhere; the copy never says which. */
data class CopyPerson(val id: String, val name: String, val pin: Boolean, val order: Long = 0)

/** 1.51: who is in an account's copy, read before anything here is mixed with it. Nothing is written, and nothing is remembered. */
object CloudPeek {
    enum class Home { /** Nobody has saved anything there. */ NONE, ON, /** It was deleted, by somebody who meant to. */ DELETED, /** A newer Cats Eye wrote it. */ NEWER }
    class Copy(val home: Home, val people: List<CopyPerson> = emptyList())

    /** [look], and again for as long as the copy has a home and nobody in it: another TV may have made it a moment ago. [wait] is between two looks. */
    fun lookWell(cloud: CloudStore, now: () -> Long, stopped: () -> Boolean = { false }, wait: () -> Unit): Copy? {
        repeat(LOOKS) { val c = look(cloud, now(), stopped) ?: return null; if (c.home != Home.ON || c.people.isNotEmpty()) return c; if (stopped()) return null; wait() }
        return look(cloud, now(), stopped)
    }
    private const val LOOKS = 12

    /** Null when [stopped] said so. Blocks. */
    fun look(cloud: CloudStore, now: Long, stopped: () -> Boolean = { false }): Copy? {
        val items = cloud.list()
        val homes = ArrayList<Pair<CloudStore.Item, CloudFiles.Home>>()
        for (f in items.filter { it.name == CloudFiles.HOME }.take(CloudFiles.MAX_FILES)) {
            if (stopped()) return null
            when (val r = CloudFiles.readHome(try { cloud.read(f.id, 4_096) } catch (e: CloudError.Missing) { continue })) {
                is CloudFiles.Read.Ok -> homes += f to r.value
                is CloudFiles.Read.TooNew -> return Copy(Home.NEWER)
                is CloudFiles.Read.Skip -> {}
            }
        }
        // The one every TV follows ([CloudRun.connect]): the first made.
        val home = homes.filter { it.second.on }.minWithOrNull(compareBy({ it.first.created }, { it.first.id }))?.second ?: return Copy(if (homes.isEmpty()) Home.NONE else Home.DELETED)
        val best = LinkedHashMap<String, Record>()
        for (f in items.filter { CloudFiles.slotIn(it.name) != null && now - it.modified <= CloudRun.SILENT_MS }.sortedByDescending { it.modified }.take(CloudFiles.MAX_FILES)) {
            if (stopped()) return null
            val b = try { cloud.read(f.id, CloudFiles.MAX_PACKED) } catch (e: CloudError.Missing) { continue } catch (e: CloudError.Broken) { continue }
            when (val r = CloudFiles.readTv(b)) {
                is CloudFiles.Read.TooNew -> return Copy(Home.NEWER)
                is CloudFiles.Read.Ok -> if (r.value.home == home.home) for (x in r.value.records) if (CloudKind.of(x.key) == CloudKind.PROFILE && best[x.key]?.let(x::beats) != false) best[x.key] = x
                is CloudFiles.Read.Skip -> {}
            }
        }
        return Copy(Home.ON, best.values.filter { !it.deleted }.mapNotNull { r ->
            val m = Json.parseObj(r.value) ?: return@mapNotNull null
            CopyPerson(r.key.removePrefix("profile/"), Json.s(m, "name") ?: "Profile", !Json.s(m, "pin").isNullOrEmpty(), Json.l(m, "order") ?: r.ts)
        }.sortedWith(compareBy({ it.order }, { it.id })))
    }
}

/**
 * 1.51: who is who, the first time this TV meets a copy that has people in it (build spec, 6.3). The same id is the same person, and so is a name that's there
 * once on each side. Anybody else with something of their own here is asked about ([ask]), and each person in the copy is offered once ([options]).
 *
 * [known]: what was answered before, with this very copy. [hub]: a hub is in charge of who there is, so nobody is dropped here.
 */
class WhoIsWho(here: List<Here>, private val copy: List<CopyPerson>, private val known: People = People(), hub: Boolean = false) {
    /** Somebody on this TV. [items]: how much is theirs; nobody with nothing (the "Me" a new TV makes) is asked about. */
    data class Here(val id: String, val name: String, val favorites: Int = 0, val items: Int = 0)

    private val sure = LinkedHashMap<String, String>()
    val ask: List<Here>
    /** Nothing in them and nobody in the copy: left out, as joining a hub does. */
    val dropped: Set<String>
    private val stays: Set<String>
    private val offered: List<CopyPerson>

    init {
        val people = copy.filter { it.id !in known.left || it.id in known.same.values }
        fun free() = people.filter { it.id !in sure.values }
        for (h in here) known.same[h.id]?.takeIf { c -> free().any { it.id == c } }?.let { sure[h.id] = it }
        for (h in here) if (h.id !in sure && free().any { it.id == h.id }) sure[h.id] = h.id
        val names = here.filter { it.id !in sure }.groupBy { ProfileMerge.norm(it.name) }
        for ((n, l) in names) l.singleOrNull()?.let { h -> free().filter { ProfileMerge.norm(it.name) == n }.singleOrNull()?.let { sure[h.id] = it.id } }
        val rest = here.filter { it.id !in sure }
        dropped = if (hub || people.isEmpty()) emptySet() else rest.filter { it.items == 0 }.mapTo(LinkedHashSet()) { it.id }
        ask = if (free().isEmpty()) emptyList() else rest.filter { it.id !in dropped }
        stays = here.mapTo(HashSet()) { it.id } - dropped
        offered = people
    }

    /** Who in the copy can still be somebody here, after [answers]. */
    fun options(answers: Map<String, String?>): List<CopyPerson> = offered.filter { it.id !in sure.values && it.id !in answers.values }

    /** The next one to ask about; null when there's nothing left to ask (or nobody left to offer). */
    fun next(answers: Map<String, String?>): Here? = if (options(answers).isEmpty()) null else ask.firstOrNull { it.id !in answers }

    /** [answers]: this TV's person to the copy's, or null for "someone else". */
    fun people(answers: Map<String, String?>): People {
        val same = LinkedHashMap(sure); for ((h, c) in answers) if (c != null) same[h] = c
        return People(same.filter { (a, b) -> a != b }, emptySet(), known.left - stays - same.values.toSet() + dropped)
    }
}
