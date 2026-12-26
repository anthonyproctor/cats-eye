package me.proctor.shieldplayer

import android.content.Context
import me.proctor.shieldplayer.sync.Json

/**
 * The viewer's own changes to the live lineup (1.12): hide a channel, rename it, reorder a category, and make
 * custom groups. Kept on this device, per account and profile (per profile since 1.14; see ChannelEditStore.migrate). The provider's list is never changed; these are
 * applied on top every time the catalog loads, so "Reset" always gets the provider's version back.
 */
data class ChannelEdits(
    val hidden: Set<String> = emptySet(),
    val renamed: Map<String, String> = emptyMap(),
    /** Category id (provider or custom) to stream ids in the viewer's order. Ids not listed keep provider order after. */
    val order: Map<String, List<String>> = emptyMap(),
    val groups: List<Group> = emptyList(),
) {
    data class Group(val id: String, val name: String, val streamIds: List<String>)

    val isEmpty get() = hidden.isEmpty() && renamed.isEmpty() && order.isEmpty() && groups.isEmpty()

    /** The lineup as the viewer sees it: custom groups first (in the order made), then the provider's categories. */
    fun apply(live: List<CategoryGroup>): List<CategoryGroup> {
        if (isEmpty) return live
        val byId = HashMap<String, Channel>()
        live.forEach { g -> g.channels.forEach { byId.putIfAbsent(it.streamId, it) } }
        fun fix(c: Channel) = renamed[c.streamId]?.let { c.copy(name = it) } ?: c
        val custom = groups.map { g ->
            val chans = g.streamIds.mapNotNull { byId[it] }.filter { it.streamId !in hidden }.map(::fix)
            CategoryGroup(Category(CUSTOM_PREFIX + g.id, g.name), chans)
        }
        val provider = live.map { g ->
            val visible = g.channels.filter { it.streamId !in hidden }.map(::fix)
            CategoryGroup(g.category, reorderChannels(visible, order[g.category.id]))
        }
        return custom + provider
    }

    fun withHidden(id: String, hide: Boolean) = copy(hidden = if (hide) (hidden + id).take(MAX_HIDDEN).toSet() else hidden - id)
    /** Hides or shows several ids at once (every feed of one grouped channel, 1.16.2 M3). */
    fun withHiddenAll(ids: Collection<String>, hide: Boolean) = copy(hidden = if (hide) (hidden + ids).take(MAX_HIDDEN).toSet() else hidden - ids.toSet())

    fun withName(id: String, name: String?): ChannelEdits {
        val n = cleanName(name)
        return copy(renamed = if (n == null) renamed - id else (renamed + (id to n)).entries.take(MAX_RENAMED).associate { it.key to it.value })
    }

    /** Moves [id] one place up (-1) or down (+1) within [current], the category's channels as now shown. */
    fun moved(categoryId: String, current: List<String>, id: String, delta: Int): ChannelEdits {
        val list = current.toMutableList()
        val i = list.indexOf(id)
        val j = i + delta
        if (i < 0 || j !in list.indices) return this
        list.removeAt(i); list.add(j, id)
        if (categoryId.startsWith(CUSTOM_PREFIX)) {
            val gid = categoryId.removePrefix(CUSTOM_PREFIX)
            // A custom group's own list is its order; members hidden elsewhere move to its end.
            return copy(groups = groups.map { g -> if (g.id != gid) g else g.copy(streamIds = reorderIds(g.streamIds, list)) })
        }
        return copy(order = order + (categoryId to list.take(MAX_PER_GROUP)))
    }

    fun withGroup(name: String, newId: String): ChannelEdits {
        val n = cleanName(name) ?: return this
        if (groups.size >= MAX_GROUPS) return this
        return copy(groups = groups + Group(newId, n, emptyList()))
    }

    fun renameGroup(id: String, name: String): ChannelEdits {
        val n = cleanName(name) ?: return this
        return copy(groups = groups.map { if (it.id == id) it.copy(name = n) else it })
    }

    fun deleteGroup(id: String) = copy(groups = groups.filter { it.id != id }, order = order - (CUSTOM_PREFIX + id))

    fun addToGroup(groupId: String, streamId: String) = copy(groups = groups.map { g ->
        if (g.id != groupId || streamId in g.streamIds || g.streamIds.size >= MAX_PER_GROUP) g else g.copy(streamIds = g.streamIds + streamId)
    })

    fun removeFromGroup(groupId: String, streamId: String) = copy(groups = groups.map { g -> if (g.id == groupId) g.copy(streamIds = g.streamIds - streamId) else g })

    /** These edits and [o]'s: everything hidden, renamed, ordered or grouped in either; this one's where both say something. */
    fun with(o: ChannelEdits) = ChannelEdits(hidden + o.hidden, o.renamed + renamed, o.order + order, (groups + o.groups).distinctBy { it.id }.take(MAX_GROUPS))

    fun toJson(): String = Json.obj(
        "v" to 1,
        "hidden" to hidden.sorted(),
        "renamed" to renamed,
        "order" to order,
        "groups" to groups.map { mapOf("id" to it.id, "name" to it.name, "ids" to it.streamIds) },
    )

    companion object {
        const val CUSTOM_PREFIX = "cg:"
        const val MAX_NAME = 60
        const val MAX_GROUPS = 50
        const val MAX_PER_GROUP = 2_000
        const val MAX_HIDDEN = 20_000
        const val MAX_RENAMED = 5_000

        fun isCustom(categoryId: String) = categoryId.startsWith(CUSTOM_PREFIX)

        /** Trims, drops control characters, caps the length. Null when nothing is left. */
        fun cleanName(raw: String?): String? = raw?.filter { !it.isISOControl() }?.trim()?.take(MAX_NAME)?.takeIf { it.isNotEmpty() }

        /** [items] in [wanted] order first, then the rest in their original order. */
        fun <T> reorder(items: List<T>, wanted: List<String>?, id: (T) -> String): List<T> {
            if (wanted.isNullOrEmpty()) return items
            val pos = HashMap<String, Int>(); wanted.forEachIndexed { i, s -> pos.putIfAbsent(s, i) }
            val (known, rest) = items.partition { id(it) in pos }
            return known.sortedBy { pos[id(it)] } + rest
        }

        private fun reorderChannels(items: List<Channel>, wanted: List<String>?) = reorder(items, wanted) { it.streamId }
        private fun reorderIds(items: List<String>, wanted: List<String>) = reorder(items, wanted) { it }

        fun parse(json: String?): ChannelEdits {
            val m = Json.parseObj(json) ?: return ChannelEdits()
            fun strings(v: Any?) = (v as? List<*>)?.mapNotNull { it as? String }.orEmpty()
            val hidden = strings(m["hidden"]).take(MAX_HIDDEN).toSet()
            val renamed = (m["renamed"] as? Map<*, *>)?.entries?.mapNotNull { (k, v) ->
                val n = cleanName(v as? String); if (k is String && n != null) k to n else null
            }?.take(MAX_RENAMED)?.toMap().orEmpty()
            val order = (m["order"] as? Map<*, *>)?.entries?.mapNotNull { (k, v) -> (k as? String)?.let { it to strings(v).take(MAX_PER_GROUP) } }?.toMap().orEmpty()
            val groups = (m["groups"] as? List<*>)?.mapNotNull { g ->
                val gm = g as? Map<*, *> ?: return@mapNotNull null
                val id = Json.s(gm, "id")?.take(40) ?: return@mapNotNull null
                val name = cleanName(Json.s(gm, "name")) ?: return@mapNotNull null
                Group(id, name, strings(gm["ids"]).distinct().take(MAX_PER_GROUP))
            }?.distinctBy { it.id }?.take(MAX_GROUPS).orEmpty()
            return ChannelEdits(hidden, renamed, order, groups)
        }
    }
}

/** Where [ChannelEdits] are kept: this device's private storage, one entry per account and profile (1.14). */
object ChannelEditStore {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("channel_edits", Context.MODE_PRIVATE)
    fun key(accountKey: String, profile: String?) = "$accountKey/${profile ?: "-"}"

    /**
     * 1.12 kept one set of edits per account (key = the account key alone). Copies it into every profile on that
     * account that has none of its own yet, then retires it, so nobody loses a hidden channel, a rename or a group.
     * Pure over [get]/[put]/[remove] so it's tested without Android. Returns how many profiles got a copy.
     */
    fun migrate(get: (String) -> String?, put: (String, String) -> Unit, remove: (String) -> Unit, accountKey: String, profileIds: List<String>): Int {
        if (profileIds.isEmpty()) return 0
        val legacy = get(accountKey) ?: return 0
        var n = 0
        for (p in profileIds.distinct()) { val k = key(accountKey, p); if (get(k) == null) { put(k, legacy); n++ } }
        remove(accountKey)
        return n
    }

    /** True when it copied anything (the caller re-applies edits then: review L1). */
    fun migrateToProfiles(ctx: Context, accountKey: String, profileIds: List<String>): Boolean {
        val p = prefs(ctx)
        val ed = p.edit()
        val staged = HashMap<String, String?>()
        val n = migrate({ k -> if (k in staged) staged[k] else p.getString(k, null) }, { k, v -> staged[k] = v; ed.putString(k, v) }, { k -> staged[k] = null; ed.remove(k) }, accountKey, profileIds)
        if (staged.isNotEmpty()) ed.apply()
        return n > 0
    }
    /** 1.48: a profile matched to a household one takes its channel edits along; what the other already has here stays first. */
    fun moveProfile(ctx: Context, from: String, to: String) {
        val p = prefs(ctx)
        val keys = p.all.keys.filter { it.endsWith("/$from") }
        if (keys.isEmpty() || from == to) return
        p.edit().apply { for (k in keys) {
            val nk = key(k.removeSuffix("/$from"), to)
            putString(nk, ChannelEdits.parse(p.getString(nk, null)).with(ChannelEdits.parse(p.getString(k, null))).toJson()); remove(k)
        } }.apply()
    }
    fun load(ctx: Context, key: String): ChannelEdits = ChannelEdits.parse(prefs(ctx).getString(key, null))
    fun save(ctx: Context, key: String, e: ChannelEdits) {
        prefs(ctx).edit().apply { if (e.isEmpty) remove(key) else putString(key, e.toJson()) }.apply()
    }
}
