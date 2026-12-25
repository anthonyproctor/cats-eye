package me.proctor.shieldplayer.game

import android.content.Context

/** A small ordered map in one string ("k=v;k=v"), newest last, trimmed to [cap] entries. Pure, so it's unit tested. */
object SmallMap {
    fun parse(s: String?): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        s?.split(';')?.forEach { e -> val i = e.indexOf('='); if (i > 0) out[e.substring(0, i)] = e.substring(i + 1) }
        return out
    }

    fun put(s: String?, k: String, v: String?, cap: Int): String {
        val m = parse(s)
        m.remove(k)
        if (v != null) m[k] = v
        while (m.size > cap) m.remove(m.keys.first())
        return m.entries.joinToString(";") { "${it.key}=${it.value}" }
    }

    /** Keys from app data only (stream ids, ESPN ids): anything else is refused. */
    fun safeKey(k: String) = k.length in 1..40 && k.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
}

/**
 * This TV's Game Companion choices: the Settings default, the panel delay per channel and the per-game toggle.
 * Kept on this device (not synced): it's a viewing preference, and nothing that matters for security lives in a
 * synced record. Written only when a value changes.
 */
class CompanionPrefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("game_companion", Context.MODE_PRIVATE)

    var mode: CompanionMode
        get() = runCatching { CompanionMode.valueOf(sp.getString("mode", null) ?: "") }.getOrDefault(CompanionMode.DEFAULT)
        set(v) { if (v != mode) sp.edit().putString("mode", v.name).apply() }

    /** stadium: Full / Compact / Chip only. Unset: Full on a 4K TV, else Compact ([CompanionStyle.defaultFor]). */
    fun style(maxModeWidthPx: Int): CompanionStyle = CompanionStyle.parse(sp.getString("style", null)) ?: CompanionStyle.defaultFor(maxModeWidthPx)
    fun setStyle(v: CompanionStyle) { if (sp.getString("style", null) != v.name) sp.edit().putString("style", v.name).apply() }

    fun delayS(streamId: String): Int = SmallMap.parse(sp.getString("delays", null))[streamId]?.toIntOrNull()?.coerceIn(0, CompanionRules.MAX_DELAY_S) ?: CompanionRules.DEFAULT_DELAY_S

    fun setDelay(streamId: String, s: Int) {
        if (!SmallMap.safeKey(streamId) || s == delayS(streamId)) return
        sp.edit().putString("delays", SmallMap.put(sp.getString("delays", null), streamId, s.toString(), 200)).apply()
    }

    /** The game picked on this channel ("Which game?" or Pick game), so it isn't asked again on every open. */
    fun pick(streamId: String): String? = SmallMap.parse(sp.getString("picks", null))[streamId]
    fun setPick(streamId: String, gameId: String) {
        if (!SmallMap.safeKey(streamId) || !SmallMap.safeKey(gameId) || pick(streamId) == gameId) return
        sp.edit().putString("picks", SmallMap.put(sp.getString("picks", null), streamId, gameId, 50)).apply()
    }

    /** 1.23: the Full strip's page (Matchup, Bets or Lines), kept when they flip it. */
    var stripPage: StripPage
        get() = StripPage.parse(sp.getString("strip_page", null))
        set(v) { if (v != stripPage) sp.edit().putString("strip_page", v.name).apply() }

    fun perGame(gameId: String): Boolean? = SmallMap.parse(sp.getString("games", null))[gameId]?.let { it == "1" }

    fun setPerGame(gameId: String, on: Boolean) {
        if (!SmallMap.safeKey(gameId) || perGame(gameId) == on) return
        sp.edit().putString("games", SmallMap.put(sp.getString("games", null), gameId, if (on) "1" else "0", 50)).apply()
    }
}
